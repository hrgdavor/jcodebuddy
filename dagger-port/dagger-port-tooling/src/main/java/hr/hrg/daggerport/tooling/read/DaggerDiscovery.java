package hr.hrg.daggerport.tooling.read;

import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;
import org.openrewrite.java.tree.Expression;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.Statement;
import org.openrewrite.java.tree.TypeTree;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Discovers the Dagger graph in a source root: {@code @Component} interfaces, {@code @Module}
 * classes, {@code @Inject} constructors, qualifiers, scopes and multibindings.
 *
 * <p>The pass is source-visible by construction: every {@code .java} file is read through
 * {@link SourceReader} (DEC-030), type declarations are indexed by FQN and package, and simple
 * names are resolved against the declaring file's imports, its own package, its wildcard imports
 * and {@code java.lang}. There is no classpath walk: a simple name that resolves nowhere is an
 * {@code unresolved_type} divergence, never a guess.</p>
 *
 * <p><strong>Refuse, never guess.</strong> A feature outside the ported subset — component
 * {@code dependencies}, field/method injection, map multibindings, module {@code includes},
 * unknown qualifiers — is reported as a divergence with its location and the action taken.
 * Discovery records what it saw; deciding what the graph means is the model's job, and the
 * emitter's.</p>
 *
 * <p><strong>Generated output is not read.</strong> A compilation unit whose first line is
 * DEC-035's file marker ({@code // @generated file ...}) is dropped before parsing, so a tree
 * that generates into itself never parses its own output.</p>
 */
public final class DaggerDiscovery {

    static final String COMPONENT = "dagger.Component";
    static final String COMPONENT_BUILDER = "dagger.Component.Builder";
    static final String BINDS_INSTANCE = "dagger.BindsInstance";
    static final String MODULE = "dagger.Module";
    static final String PROVIDES = "dagger.Provides";
    static final String BINDS = "dagger.Binds";
    static final String LAZY = "dagger.Lazy";
    static final String INTO_SET = "dagger.multibindings.IntoSet";
    static final String ELEMENTS_INTO_SET = "dagger.multibindings.ElementsIntoSet";
    static final String INTO_MAP = "dagger.multibindings.IntoMap";
    static final String MULTIBINDS = "dagger.multibindings.Multibinds";
    static final String INJECT = "javax.inject.Inject";
    static final String SINGLETON = "javax.inject.Singleton";
    static final String NAMED = "javax.inject.Named";
    static final String PROVIDER = "javax.inject.Provider";
    static final String NAMED_JAKARTA = "jakarta.inject.Named";
    static final String PROVIDER_JAKARTA = "jakarta.inject.Provider";

    /**
     * Annotations that carry no Dagger meaning here and never produce a divergence: the
     * {@code java.lang} meta-annotations a source file may carry on any element.
     */
    private static final Set<String> IGNORED_ANNOTATIONS = Set.of(
            "java.lang.Override", "java.lang.Deprecated", "java.lang.SuppressWarnings",
            "java.lang.FunctionalInterface", "java.lang.SafeVarargs");

    /** Directories a source walk never enters. */
    private static final Set<String> SKIP_DIRECTORIES = Set.of(
            "target", ".git", ".jcodebuddy", ".idea", "node_modules", "build", "out", "bin");

    private static final String FILE_MARKER_PREFIX = "// @generated file";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    private DaggerDiscovery() {
    }

    /**
     * What one pass found. Every list is sorted by FQN; {@code divergences} keeps discovery order
     * (which is source-path order, so it is deterministic).
     */
    public record Result(List<ComponentSource> components, List<ModuleSource> modules,
                         List<InjectSource> injectTypes, List<String> divergences) {
        public Result {
            components = List.copyOf(components);
            modules = List.copyOf(modules);
            injectTypes = List.copyOf(injectTypes);
            divergences = List.copyOf(divergences);
        }
    }

    /**
     * A {@code @Component} interface.
     *
     * @param moduleFqns the modules named in {@code @Component(modules = ...)}, in written order
     * @param accessors  the interface's accessor methods, in declaration order
     * @param builder    the nested {@code @Component.Builder} interface, or {@code null} when the
     *                   component declares none (Dagger 2.55 still generates a builder shape)
     * @param singleton  whether the component itself carries {@code @Singleton}
     */
    public record ComponentSource(String fqn, String packageName, String simpleName,
                                  List<String> moduleFqns, List<AccessorSource> accessors,
                                  BuilderSource builder, boolean singleton, String sourcePath) {
        public ComponentSource {
            moduleFqns = List.copyOf(moduleFqns);
            accessors = List.copyOf(accessors);
        }
    }

    /** One component accessor: a no-parameter method whose return type is a binding to fetch. */
    public record AccessorSource(String name, String typeText, String typeFqn,
                                 String sourcePath) {
    }

    /** A {@code @Component.Builder} nested interface. */
    public record BuilderSource(String fqn, List<BuilderMethodSource> methods, String sourcePath) {
        public BuilderSource {
            methods = List.copyOf(methods);
        }
    }

    /**
     * One builder method. A {@code @BindsInstance} method contributes an instance binding; a
     * plain method that returns the builder is a configuration setter; {@code build()} returns
     * the component.
     */
    public record BuilderMethodSource(String name, boolean bindsInstance,
                                      ParameterSource instanceParameter, String sourcePath) {
    }

    /**
     * A {@code @Module} class.
     *
     * @param abstractModule whether the class is abstract (the {@code @Binds} shape)
     */
    public record ModuleSource(String fqn, String packageName, String simpleName,
                               boolean abstractModule, List<ProvidesSource> provides,
                               List<BindsSource> binds, String sourcePath) {
        public ModuleSource {
            provides = List.copyOf(provides);
            binds = List.copyOf(binds);
        }
    }

    /**
     * One {@code @Provides} method.
     *
     * @param isStatic        a static provides — called without a module instance
     * @param singleton       {@code @Singleton} on the method: the binding is scoped
     * @param intoSet         {@code @IntoSet}: one element contributed to a {@code Set} multibinding
     * @param elementsIntoSet {@code @ElementsIntoSet}: a {@code Set} contributed element-wise
     */
    public record ProvidesSource(String name, boolean isStatic, boolean singleton,
                                 boolean intoSet, boolean elementsIntoSet,
                                 String returnTypeText, String returnTypeFqn,
                                 List<ParameterSource> parameters, String sourcePath) {
        public ProvidesSource {
            parameters = List.copyOf(parameters);
        }
    }

    /**
     * One {@code @Binds} method of an abstract module: the parameter type is bound to the return
     * type (interface to implementation).
     */
    public record BindsSource(String name, boolean singleton, String returnTypeText,
                              String returnTypeFqn, ParameterSource parameter, String sourcePath) {
    }

    /**
     * A constructor (or method) parameter with everything the graph needs: the type as written and
     * type-resolved, the {@code dagger.Lazy}/{@code javax.inject.Provider} wrapper when the type is
     * one of those, and the qualifier when annotated.
     *
     * @param wrapper      the wrapper type FQN ({@code dagger.Lazy}, {@code javax.inject.Provider}
     *                     or {@code jakarta.inject.Provider}), or {@code null} for a plain type
     * @param wrapperInner the type inside the wrapper's type argument, resolved the same way
     */
    public record ParameterSource(String name, String typeText, String typeFqn,
                                  String wrapper, String wrapperInnerTypeText, String wrapperInnerTypeFqn,
                                  QualifierSource qualifier, String sourcePath) {
    }

    /** A qualifier annotation: its resolved FQN and its written {@code value} (for {@code @Named}). */
    public record QualifierSource(String annotationFqn, String value) {
    }

    /**
     * A class with an {@code @Inject} constructor.
     *
     * @param singleton             whether the class itself carries {@code @Singleton}: every
     *                              instance of the binding is the one instance
     * @param constructorParameters the {@code @Inject} constructor's parameters, in order
     * @param typeParameters        the class declaration's type parameters, in order; empty for a
     *                              non-generic class
     */
    public record InjectSource(String fqn, String packageName, String simpleName,
                               boolean singleton, List<ParameterSource> constructorParameters,
                               String sourcePath, List<TypeParameterSource> typeParameters) {
        public InjectSource {
            constructorParameters = List.copyOf(constructorParameters);
            typeParameters = List.copyOf(typeParameters);
        }
    }

    /**
     * One class type parameter: its name as written, and its bound resolved to FQN type text —
     * {@code null} when the parameter has no bound. The emitter renders the declaration
     * ({@code C extends Bound}) and the usage witness ({@code <C, E>}) from these.
     */
    public record TypeParameterSource(String name, String boundFqn) {
    }

    /** Read one source root, resolving simple names through the source tree alone. */
    public static Result discover(Path sourceRoot) throws IOException {
        return discover(sourceRoot, TypeOracle.empty());
    }

    /**
     * Read one source root. A simple name the source tree cannot resolve — a wildcard import of a
     * package with no sources in the tree, the JDK's or a library's — falls through to the
     * {@link TypeOracle}; an empty oracle leaves those names as {@code unresolved_type}
     * divergences.
     */
    public static Result discover(Path sourceRoot, TypeOracle oracle) throws IOException {
        if (sourceRoot == null || !Files.isDirectory(sourceRoot)) {
            throw new IOException("not a source directory: " + sourceRoot);
        }
        Pass pass = new Pass(sourceRoot, oracle);
        pass.run();
        return pass.result();
    }

    private static final class Pass {
        private final Path sourceRoot;
        private final TypeOracle oracle;
        private final List<String> divergences = new ArrayList<>();
        private final List<ComponentSource> components = new ArrayList<>();
        private final List<ModuleSource> modules = new ArrayList<>();
        private final List<InjectSource> injectTypes = new ArrayList<>();

        /** package -> top-level simple name -> FQN, for same-package and wildcard resolution. */
        private final Map<String, Map<String, String>> byPackage = new LinkedHashMap<>();

        private Pass(Path sourceRoot, TypeOracle oracle) {
            this.sourceRoot = sourceRoot;
            this.oracle = oracle;
        }

        void run() throws IOException {
            // Two passes, because resolution needs the whole tree indexed before anything is
            // extracted: a file read early references types declared in files read later, and a
            // single pass would report those as unresolved. Pass one parses and indexes; pass two
            // extracts the graph. Both walk in path order, so divergences stay deterministic.
            List<Compilation> compilations = new ArrayList<>();
            for (Path file : javaFiles(sourceRoot)) {
                Compilation compilation = read(file);
                if (compilation != null) {
                    compilations.add(compilation);
                }
            }
            for (Compilation compilation : compilations) {
                for (TreeQueries.EnclosedType enclosed : TreeQueries.typesWithEnclosing(compilation.unit())) {
                    indexAndExtract(compilation, enclosed);
                }
            }
            components.sort(Comparator.comparing(ComponentSource::fqn));
            modules.sort(Comparator.comparing(ModuleSource::fqn));
            injectTypes.sort(Comparator.comparing(InjectSource::fqn));
        }

        Result result() {
            return new Result(components, modules, injectTypes, divergences);
        }

        private List<Path> javaFiles(Path root) throws IOException {
            try (Stream<Path> walk = Files.walk(root)) {
                return walk
                        .filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".java"))
                        .filter(path -> !isGenerated(path))
                        .filter(path -> !inSkippedDirectory(root, path))
                        .sorted()
                        .toList();
            }
        }

        private boolean inSkippedDirectory(Path root, Path path) {
            Path relative = root.relativize(path);
            for (int i = 0; i < relative.getNameCount() - 1; i++) {
                if (SKIP_DIRECTORIES.contains(relative.getName(i).toString())) {
                    return true;
                }
            }
            return false;
        }

        private boolean isGenerated(Path file) {
            try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
                return lines.findFirst().orElse("").startsWith(FILE_MARKER_PREFIX);
            } catch (IOException e) {
                return false;
            }
        }

        private Compilation read(Path file) {
            SourceReader.Read read;
            try {
                read = SourceReader.read(file);
            } catch (Exception e) {
                divergence("unreadable_source", relative(file), "cause=" + e.getMessage(),
                        "file skipped");
                return null;
            }
            if (!read.readable()) {
                divergence("unreadable_source", relative(file), null, "file skipped");
                return null;
            }
            Compilation compilation = new Compilation(relative(file),
                    TreeQueries.packageName(read.unit()), importsOf(read.unit()),
                    wildcardPackagesOf(read.unit()), read.unit());
            for (TreeQueries.EnclosedType enclosed : TreeQueries.typesWithEnclosing(read.unit())) {
                if (enclosed.enclosing().isEmpty()) {
                    byPackage.computeIfAbsent(compilation.packageName(), key -> new LinkedHashMap<>())
                            .put(enclosed.declaration().getName().getSimpleName(),
                                    fqnOf(compilation, enclosed));
                }
            }
            return compilation;
        }

        private void indexAndExtract(Compilation compilation, TreeQueries.EnclosedType enclosed) {
            J.ClassDeclaration declaration = enclosed.declaration();
            String fqn = fqnOf(compilation, enclosed);
            List<Annotation> annotations =
                    annotationsOf(compilation, declaration.getLeadingAnnotations());
            if (TreeQueries.isKind(declaration, J.ClassDeclaration.Kind.Type.Interface)) {
                Annotation component = find(annotations, COMPONENT);
                if (component != null) {
                    components.add(componentOf(compilation, fqn, component, annotations, enclosed));
                }
                return;
            }
            Annotation module = find(annotations, MODULE);
            if (module != null) {
                modules.add(moduleOf(compilation, fqn, declaration, module, annotations));
                return;
            }
            injectTypeOf(compilation, fqn, declaration, annotations);
        }

        private ComponentSource componentOf(Compilation compilation, String fqn,
                                            Annotation component, List<Annotation> annotations,
                                            TreeQueries.EnclosedType enclosed) {
            J.ClassDeclaration declaration = enclosed.declaration();
            String relativePath = compilation.relativePath();
            for (Annotation annotation : annotations) {
                if (!IGNORED_ANNOTATIONS.contains(annotation.fqn())
                        && !COMPONENT.equals(annotation.fqn())
                        && !SINGLETON.equals(annotation.fqn())) {
                    divergence("unsupported_component_annotation", relativePath,
                            "component=" + fqn + ", annotation=" + annotation.written(),
                            "component kept, divergence reported");
                }
            }
            if (component.hasArgument("dependencies")) {
                divergence("component_dependencies", relativePath,
                        "component=" + fqn,
                        "component not generated: subcomponent dependencies are out of scope");
            }
            List<String> moduleFqns = new ArrayList<>();
            for (Expression element : arrayElements(component.argumentExpression("modules"))) {
                String name = classLiteralTarget(element);
                ResolvedType resolved = resolveType(name, compilation);
                if (resolved == null || !resolved.unresolved().isEmpty()) {
                    divergence("unresolved_type", relativePath, "type=" + name,
                            "module reference dropped");
                } else {
                    moduleFqns.add(resolved.fqn());
                }
            }
            boolean singleton = has(annotations, SINGLETON);
            List<AccessorSource> accessors = new ArrayList<>();
            for (J.MethodDeclaration method : TreeQueries.methodsOf(declaration)) {
                if (TreeQueries.isDefaultMethod(method) || TreeQueries.isStaticMethod(method)) {
                    continue;
                }
                for (Annotation annotation :
                        annotationsOf(compilation, method.getLeadingAnnotations())) {
                    if (!IGNORED_ANNOTATIONS.contains(annotation.fqn())) {
                        divergence("unsupported_accessor_annotation", relativePath,
                                "component=" + fqn
                                        + ", accessor=" + method.getName().getSimpleName()
                                        + ", annotation=" + annotation.written(),
                                "accessor kept, divergence reported");
                    }
                }
                if (!TreeQueries.hasNoParameters(method) || method.getReturnTypeExpression() == null) {
                    continue;
                }
                String typeText = TreeQueries.typeText(method.getReturnTypeExpression());
                ResolvedType resolved = resolveType(typeText, compilation);
                if (resolved == null || !resolved.unresolved().isEmpty()) {
                    divergence("unresolved_type", relativePath,
                            "component=" + fqn + ", accessor=" + method.getName().getSimpleName()
                                    + ", type=" + typeText,
                            "accessor kept with its written type");
                    accessors.add(new AccessorSource(method.getName().getSimpleName(), typeText,
                            typeText, relativePath));
                } else {
                    accessors.add(new AccessorSource(method.getName().getSimpleName(), typeText,
                            resolved.fqn(), relativePath));
                }
            }
            BuilderSource builder = null;
            if (declaration.getBody() != null) {
                for (Statement statement : declaration.getBody().getStatements()) {
                    if (statement instanceof J.ClassDeclaration nested
                            && has(annotationsOf(compilation,
                            nested.getLeadingAnnotations()), COMPONENT_BUILDER)) {
                        builder = builderOf(compilation, fqn, nested);
                    }
                }
            }
            return new ComponentSource(fqn, compilation.packageName(),
                    declaration.getName().getSimpleName(), moduleFqns, accessors, builder,
                    singleton, relativePath);
        }

        private BuilderSource builderOf(Compilation compilation, String componentFqn,
                                        J.ClassDeclaration builderDeclaration) {
            String relativePath = compilation.relativePath();
            List<BuilderMethodSource> methods = new ArrayList<>();
            for (J.MethodDeclaration method : TreeQueries.methodsOf(builderDeclaration)) {
                List<Annotation> annotations =
                        annotationsOf(compilation, method.getLeadingAnnotations());
                for (Annotation annotation : annotations) {
                    if (!IGNORED_ANNOTATIONS.contains(annotation.fqn())
                            && !BINDS_INSTANCE.equals(annotation.fqn())) {
                        divergence("unsupported_builder_annotation", relativePath,
                                "component=" + componentFqn
                                        + ", method=" + method.getName().getSimpleName()
                                        + ", annotation=" + annotation.written(),
                                "method kept, divergence reported");
                    }
                }
                boolean bindsInstance = has(annotations, BINDS_INSTANCE);
                ParameterSource instanceParameter = null;
                if (bindsInstance) {
                    List<ParameterSource> parameters = parametersOf(compilation, method);
                    if (parameters.size() != 1) {
                        divergence("binds_instance_shape", relativePath,
                                "component=" + componentFqn
                                        + ", method=" + method.getName().getSimpleName(),
                                "@BindsInstance method must take exactly one parameter; "
                                        + "binding dropped");
                        continue;
                    }
                    instanceParameter = parameters.get(0);
                }
                methods.add(new BuilderMethodSource(method.getName().getSimpleName(), bindsInstance,
                        instanceParameter, relativePath));
            }
            return new BuilderSource(componentFqn + ".Builder", methods, relativePath);
        }

        private ModuleSource moduleOf(Compilation compilation, String fqn,
                                      J.ClassDeclaration declaration, Annotation module,
                                      List<Annotation> annotations) {
            String relativePath = compilation.relativePath();
            for (Annotation annotation : annotations) {
                if (!IGNORED_ANNOTATIONS.contains(annotation.fqn())
                        && !MODULE.equals(annotation.fqn())) {
                    divergence("unsupported_module_annotation", relativePath,
                            "module=" + fqn + ", annotation=" + annotation.written(),
                            "module kept, divergence reported");
                }
            }
            if (module.hasArgument("includes")) {
                divergence("module_includes", relativePath, "module=" + fqn,
                        "module not generated: includes are out of scope");
            }
            boolean abstractModule = declaration.getModifiers().stream()
                    .anyMatch(modifier -> modifier.getType() == J.Modifier.Type.Abstract);
            List<ProvidesSource> provides = new ArrayList<>();
            List<BindsSource> binds = new ArrayList<>();
            for (J.MethodDeclaration method : TreeQueries.methodsOf(declaration)) {
                List<Annotation> methodAnnotations =
                        annotationsOf(compilation, method.getLeadingAnnotations());
                if (has(methodAnnotations, PROVIDES)) {
                    ProvidesSource source = providesOf(compilation, relativePath, method,
                            methodAnnotations);
                    if (source != null) {
                        provides.add(source);
                    }
                } else if (has(methodAnnotations, BINDS)) {
                    BindsSource source = bindsOf(compilation, relativePath, method,
                            methodAnnotations);
                    if (source != null) {
                        binds.add(source);
                    }
                }
            }
            if (declaration.getBody() != null) {
                for (Statement statement : declaration.getBody().getStatements()) {
                    if (statement instanceof J.VariableDeclarations variables
                            && has(annotationsOf(compilation,
                            variables.getLeadingAnnotations()), INJECT)) {
                        divergence("field_injection", relativePath, "module=" + fqn,
                                "field injection is out of scope");
                    }
                }
            }
            return new ModuleSource(fqn, compilation.packageName(),
                    declaration.getName().getSimpleName(), abstractModule, provides, binds,
                    relativePath);
        }

        private ProvidesSource providesOf(Compilation compilation, String relativePath,
                                          J.MethodDeclaration method, List<Annotation> annotations) {
            String name = method.getName().getSimpleName();
            for (Annotation annotation : annotations) {
                if (IGNORED_ANNOTATIONS.contains(annotation.fqn()) || PROVIDES.equals(annotation.fqn())
                        || SINGLETON.equals(annotation.fqn()) || INTO_SET.equals(annotation.fqn())
                        || ELEMENTS_INTO_SET.equals(annotation.fqn())) {
                    continue;
                }
                divergence("unsupported_provides_annotation", relativePath,
                        "provides=" + name + ", annotation=" + annotation.written(),
                        "provides kept, divergence reported");
            }
            if (has(annotations, INTO_MAP) || has(annotations, MULTIBINDS)) {
                divergence("map_multibinding", relativePath, "provides=" + name,
                        "map multibindings are out of scope; binding dropped");
                return null;
            }
            if (method.getReturnTypeExpression() == null) {
                divergence("provides_shape", relativePath, "provides=" + name,
                        "@Provides method must have a return type; binding dropped");
                return null;
            }
            String returnTypeText = TreeQueries.typeText(method.getReturnTypeExpression());
            ResolvedType returnType = resolveType(returnTypeText, compilation);
            if (returnType == null || !returnType.unresolved().isEmpty()) {
                divergence("unresolved_type", relativePath,
                        "provides=" + name + ", type=" + returnTypeText,
                        "binding kept with its written type");
            }
            List<ParameterSource> parameters = parametersOf(compilation, method);
            return new ProvidesSource(name, TreeQueries.isStaticMethod(method),
                    has(annotations, SINGLETON), has(annotations, INTO_SET),
                    has(annotations, ELEMENTS_INTO_SET),
                    returnTypeText,
                    returnType == null ? returnTypeText : returnType.fqn(),
                    parameters, relativePath);
        }

        private BindsSource bindsOf(Compilation compilation, String relativePath,
                                    J.MethodDeclaration method, List<Annotation> annotations) {
            String name = method.getName().getSimpleName();
            if (!TreeQueries.hasOneParameter(method) || method.getReturnTypeExpression() == null) {
                divergence("binds_shape", relativePath, "binds=" + name,
                        "@Binds method must take one parameter and return a type; binding dropped");
                return null;
            }
            List<ParameterSource> parameters = parametersOf(compilation, method);
            if (parameters.size() != 1) {
                divergence("binds_shape", relativePath, "binds=" + name,
                        "@Binds parameter unreadable; binding dropped");
                return null;
            }
            ParameterSource parameter = parameters.get(0);
            String returnTypeText = TreeQueries.typeText(method.getReturnTypeExpression());
            ResolvedType returnType = resolveType(returnTypeText, compilation);
            if (returnType == null || !returnType.unresolved().isEmpty()) {
                divergence("unresolved_type", relativePath,
                        "binds=" + name + ", type=" + returnTypeText,
                        "binding kept with its written type");
            }
            return new BindsSource(name, has(annotations, SINGLETON), returnTypeText,
                    returnType == null ? returnTypeText : returnType.fqn(), parameter,
                    relativePath);
        }

        private void injectTypeOf(Compilation compilation, String fqn,
                                  J.ClassDeclaration declaration, List<Annotation> annotations) {
            String relativePath = compilation.relativePath();
            boolean classLevelInject = has(annotations, INJECT);
            List<J.MethodDeclaration> constructors = new ArrayList<>();
            if (declaration.getBody() != null) {
                for (Statement statement : declaration.getBody().getStatements()) {
                    if (statement instanceof J.MethodDeclaration method) {
                        boolean injected = has(annotationsOf(compilation,
                                method.getLeadingAnnotations()), INJECT);
                        if (method.isConstructor()) {
                            if (injected) {
                                constructors.add(method);
                            }
                        } else if (injected) {
                            divergence("method_injection", relativePath, "type=" + fqn,
                                    "method injection is out of scope");
                        }
                    } else if (statement instanceof J.VariableDeclarations variables
                            && has(annotationsOf(compilation,
                            variables.getLeadingAnnotations()), INJECT)) {
                        divergence("field_injection", relativePath, "type=" + fqn,
                                "field injection is out of scope");
                    }
                }
            }
            if (classLevelInject) {
                divergence("type_level_inject", relativePath, "type=" + fqn,
                        "@Inject on a type is out of scope; type ignored");
                return;
            }
            if (constructors.isEmpty()) {
                return;
            }
            // Only dagger.* annotations at the type position can alter the binding graph: Dagger
            // consults its own annotations plus JSR-330 scope/qualifier meta-annotations, which
            // carry no type-position meaning. Third-party markers on application classes (an RPC
            // endpoint annotation, a metrics tag) are ignored exactly as Dagger ignores them.
            for (Annotation annotation : annotations) {
                if (annotation.fqn().startsWith("dagger.")) {
                    divergence("unsupported_type_annotation", relativePath,
                            "type=" + fqn + ", annotation=" + annotation.written(),
                            "type kept, divergence reported");
                }
            }
            if (constructors.size() > 1) {
                divergence("multiple_inject_constructors", relativePath, "type=" + fqn,
                        "a type has at most one @Inject constructor; type ignored");
                return;
            }
            J.MethodDeclaration constructor = constructors.get(0);
            List<ParameterSource> parameters = parametersOf(compilation, constructor);
            injectTypes.add(new InjectSource(fqn, compilation.packageName(),
                    declaration.getName().getSimpleName(), has(annotations, SINGLETON),
                    parameters, relativePath, typeParametersOf(compilation, declaration)));
        }

        private List<ParameterSource> parametersOf(Compilation compilation,
                                                   J.MethodDeclaration method) {
            List<ParameterSource> parameters = new ArrayList<>();
            List<Statement> written = method.getParameters();
            if (written == null) {
                return parameters;
            }
            for (Statement parameter : written) {
                if (parameter instanceof J.Empty) {
                    continue;
                }
                if (parameter instanceof J.VariableDeclarations declarations) {
                    ParameterSource source = parameterOf(compilation, declarations);
                    if (source != null) {
                        parameters.add(source);
                    }
                    continue;
                }
                divergence("parameter_shape", compilation.relativePath(),
                        "parameter=" + TreeQueries.typeText(parameter),
                        "parameter shape not modelled; dropped");
            }
            return parameters;
        }

        private ParameterSource parameterOf(Compilation compilation,
                                            J.VariableDeclarations declarations) {
            String relativePath = compilation.relativePath();
            String name = declarations.getVariables() == null || declarations.getVariables().isEmpty()
                    ? "" : declarations.getVariables().get(0).getSimpleName();
            if (declarations.getTypeExpression() == null) {
                divergence("parameter_shape", relativePath, "parameter=" + name,
                        "parameter without a type; dropped");
                return null;
            }
            String typeText = TreeQueries.typeText(declarations.getTypeExpression());
            QualifierSource qualifier = null;
            for (Annotation annotation :
                    annotationsOf(compilation, declarations.getLeadingAnnotations())) {
                if (IGNORED_ANNOTATIONS.contains(annotation.fqn())) {
                    continue;
                }
                if (NAMED.equals(annotation.fqn()) || NAMED_JAKARTA.equals(annotation.fqn())) {
                    qualifier = new QualifierSource(annotation.fqn(), annotation.argument("value"));
                    continue;
                }
                divergence("unsupported_qualifier", relativePath,
                        "parameter=" + name + ", annotation=" + annotation.written(),
                        "unknown qualifier annotation; parameter kept unqualified");
            }
            ResolvedType resolved = resolveType(typeText, compilation);
            if (resolved == null || !resolved.unresolved().isEmpty()) {
                divergence("unresolved_type", relativePath,
                        "parameter=" + name + ", type=" + typeText,
                        "parameter kept with its written type");
                return new ParameterSource(name, typeText, typeText, null, null, null, qualifier,
                        relativePath);
            }
            String wrapper = null;
            String wrapperInnerTypeText = null;
            String wrapperInnerTypeFqn = null;
            if (isWrapper(resolved.raw())) {
                String inner = singleTypeArgument(typeText);
                if (inner == null) {
                    divergence("wrapper_shape", relativePath,
                            "parameter=" + name + ", type=" + typeText,
                            "wrapper type argument unreadable; wrapper dropped");
                } else {
                    wrapper = resolved.raw();
                    wrapperInnerTypeText = inner;
                    ResolvedType innerResolved = resolveType(inner, compilation);
                    if (innerResolved == null || !innerResolved.unresolved().isEmpty()) {
                        divergence("unresolved_type", relativePath,
                                "parameter=" + name + ", type=" + inner,
                                "wrapper inner type kept as written");
                        wrapperInnerTypeFqn = inner;
                    } else {
                        wrapperInnerTypeFqn = innerResolved.fqn();
                    }
                }
            }
            return new ParameterSource(name, typeText, resolved.fqn(), wrapper,
                    wrapperInnerTypeText, wrapperInnerTypeFqn, qualifier, relativePath);
        }

        /**
         * The class declaration's type parameters: the name as written and the first bound
         * resolved the way every other type text is. An unreadable bound is an unresolved_type
         * divergence and is kept as written; intersection bounds ({@code T extends A &amp; B})
         * are not modelled and refuse the pass rather than guess.
         */
        private List<TypeParameterSource> typeParametersOf(Compilation compilation,
                                                           J.ClassDeclaration declaration) {
            List<J.TypeParameter> written = declaration.getTypeParameters();
            List<TypeParameterSource> parameters = new ArrayList<>();
            if (written == null) {
                return parameters;
            }
            for (J.TypeParameter parameter : written) {
                String name = TreeQueries.expressionText(parameter.getName()).trim();
                List<TypeTree> bounds = parameter.getBounds();
                if (bounds != null && bounds.size() > 1) {
                    divergence("type_parameter_intersection_bound", compilation.relativePath(),
                            "typeParameter=" + name,
                            "intersection bounds are not modelled; pass refused");
                    continue;
                }
                String boundFqn = null;
                if (bounds != null && !bounds.isEmpty()) {
                    String boundText = TreeQueries.typeText(bounds.get(0));
                    ResolvedType resolved = resolveType(boundText, compilation);
                    if (resolved == null || !resolved.unresolved().isEmpty()) {
                        divergence("unresolved_type", compilation.relativePath(),
                                "typeParameter=" + name + ", bound=" + boundText,
                                "bound kept with its written type");
                        boundFqn = boundText;
                    } else {
                        boundFqn = resolved.fqn();
                    }
                }
                parameters.add(new TypeParameterSource(name, boundFqn));
            }
            return parameters;
        }

        /**
         * The elements of an annotation argument that holds a list: an array initializer's own
         * elements, or the single argument when it is not an array ({@code @Component(modules =
         * X.class)}), or nothing when the argument is absent or empty.
         */
        private List<Expression> arrayElements(Expression argument) {
            if (argument == null || argument instanceof J.Empty) {
                return List.of();
            }
            if (argument instanceof J.NewArray array) {
                return array.getInitializer() == null ? List.of() : array.getInitializer();
            }
            return List.of(argument);
        }

        /**
         * The type name a class literal element names: {@code X.class} unwraps to {@code X}; any
         * other element contributes its own text. The text goes through the same resolver as every
         * other type, so an unreadable element is an unresolved_type divergence, not a guess.
         */
        private String classLiteralTarget(Expression expression) {
            if (expression instanceof J.FieldAccess access
                    && "class".equals(access.getName().getSimpleName())) {
                return TreeQueries.typeText(access.getTarget());
            }
            return TreeQueries.typeText(expression);
        }

        private String singleTypeArgument(String typeText) {
            int open = typeText.indexOf('<');
            int close = typeText.lastIndexOf('>');
            if (open < 0 || close <= open) {
                return null;
            }
            return typeText.substring(open + 1, close).trim();
        }

        /**
         * Resolve every resolvable simple name in a type expression to its FQN, leaving the text
         * otherwise as written. A type whose leftmost-or-any segment resolves nowhere is reported
         * through {@link ResolvedType#unresolved()} and kept as written at that spot.
         */
        private ResolvedType resolveType(String typeText, Compilation compilation) {
            if (typeText == null || typeText.isBlank()) {
                return null;
            }
            StringBuilder out = new StringBuilder();
            List<String> unresolved = new ArrayList<>();
            Matcher matcher = IDENTIFIER.matcher(typeText);
            int last = 0;
            while (matcher.find()) {
                int start = matcher.start();
                if (start > 0
                        && (typeText.charAt(start - 1) == '.' || typeText.charAt(start - 1) == '$')) {
                    continue;
                }
                String simple = matcher.group();
                if (Character.isLowerCase(simple.charAt(0)) || isKeyword(simple)) {
                    continue;
                }
                String fqn = resolveSimple(simple, compilation);
                out.append(typeText, last, start);
                if (fqn == null) {
                    unresolved.add(simple);
                    out.append(simple);
                } else {
                    out.append(fqn);
                }
                last = matcher.end();
            }
            out.append(typeText.substring(last));
            String text = out.toString();
            return new ResolvedType(text, rawType(text), unresolved);
        }

        /**
         * Resolve one simple type name the way javac would: single-type import first, then the
         * declaring file's own package, then the wildcard imports, then {@code java.lang}. A
         * wildcard package the source tree does not contain — the JDK's or a library's — yields the
         * candidate {@code package.Simple}, which the oracle verifies against the classpath: the
         * name resolves only if that exact type exists there. The classpath is never searched for
         * <em>any</em> type with the simple name — javac does not do that, and a scan would pick
         * {@code okhttp3.Connection} over the {@code java.sql.Connection} the wildcard import names.
         */
        private String resolveSimple(String simple, Compilation compilation) {
            String imported = compilation.imports().get(simple);
            if (imported != null) {
                return imported;
            }
            String samePackage =
                    byPackage.getOrDefault(compilation.packageName(), Map.of()).get(simple);
            if (samePackage != null) {
                return samePackage;
            }
            String wildcardHit = null;
            boolean ambiguous = false;
            for (String wildcard : compilation.wildcardPackages()) {
                String candidate = byPackage.getOrDefault(wildcard, Map.of()).get(simple);
                if (candidate == null && oracle != null && !oracle.isEmpty()) {
                    String classpathCandidate = wildcard + "." + simple;
                    if (oracle.resolve(simple).candidates().contains(classpathCandidate)) {
                        candidate = classpathCandidate;
                    }
                }
                if (candidate == null) {
                    continue;
                }
                if (wildcardHit != null && !wildcardHit.equals(candidate)) {
                    ambiguous = true;
                }
                wildcardHit = candidate;
            }
            if (!ambiguous && wildcardHit != null) {
                return wildcardHit;
            }
            if (isJavaLang(simple)) {
                return "java.lang." + simple;
            }
            return null;
        }

        private List<Annotation> annotationsOf(Compilation compilation, List<J.Annotation> leading) {
            List<Annotation> annotations = new ArrayList<>();
            for (J.Annotation annotation : leading) {
                String written = TreeQueries.typeText(annotation.getAnnotationType());
                String fqn = resolveAnnotationType(written, compilation);
                Map<String, Expression> arguments = new LinkedHashMap<>();
                if (annotation.getArguments() != null) {
                    for (Expression argument : annotation.getArguments()) {
                        if (argument instanceof J.Empty) {
                            continue;
                        }
                        if (argument instanceof J.Assignment assignment) {
                            arguments.put(TreeQueries.assignmentName(assignment),
                                    assignment.getAssignment());
                            continue;
                        }
                        arguments.put("value", argument);
                    }
                }
                annotations.add(new Annotation(written, normalizeJsr330(
                        fqn == null ? written : fqn), arguments));
            }
            return annotations;
        }

        /**
         * Dagger recognises both JSR-330 namespaces at once: {@code jakarta.inject.Inject} and
         * {@code jakarta.inject.Singleton} carry exactly the Dagger meaning their
         * {@code javax.inject} counterparts carry, and generated code is namespace-blind for
         * both, so they normalise to the javax FQN every check matches on. Qualifiers are NOT
         * normalised: {@code jakarta.inject.Named} and {@code javax.inject.Named} are different
         * annotation types and therefore different qualifiers, exactly as Dagger treats them.
         */
        private static String normalizeJsr330(String fqn) {
            if ("jakarta.inject.Inject".equals(fqn)) {
                return INJECT;
            }
            if ("jakarta.inject.Singleton".equals(fqn)) {
                return SINGLETON;
            }
            return fqn;
        }

        private String resolveAnnotationType(String written, Compilation compilation) {
            if (written == null || written.isBlank()) {
                return null;
            }
            int dot = written.indexOf('.');
            String head = dot < 0 ? written : written.substring(0, dot);
            String tail = dot < 0 ? "" : written.substring(dot);
            String headFqn = resolveSimple(head, compilation);
            if (headFqn == null) {
                return null;
            }
            return headFqn + tail;
        }

        private static Annotation find(List<Annotation> annotations, String fqn) {
            for (Annotation annotation : annotations) {
                if (fqn.equals(annotation.fqn())) {
                    return annotation;
                }
            }
            return null;
        }

        private static boolean has(List<Annotation> annotations, String fqn) {
            return find(annotations, fqn) != null;
        }

        private void divergence(String kind, String location, String detail, String action) {
            StringBuilder line = new StringBuilder(kind).append(", location=").append(location);
            if (detail != null) {
                line.append(", ").append(detail);
            }
            line.append(", action=").append(action);
            divergences.add(line.toString());
        }

        private String relative(Path file) {
            return sourceRoot.relativize(file).toString().replace('\\', '/');
        }
    }

    record Annotation(String written, String fqn, Map<String, Expression> expressions) {
        /** The argument's value as source text; {@code null} when the argument is absent. */
        String argument(String name) {
            Expression expression = expressions.get(name);
            return expression == null ? null
                    : stripQuotes(TreeQueries.expressionText(expression).trim());
        }

        /** The argument's expression node, for arguments read structurally (a module list). */
        Expression argumentExpression(String name) {
            return expressions.get(name);
        }

        boolean hasArgument(String name) {
            return expressions.containsKey(name);
        }
    }

    record ResolvedType(String fqn, String raw, List<String> unresolved) {
        ResolvedType {
            unresolved = List.copyOf(unresolved);
        }
    }

    private record Compilation(String relativePath, String packageName,
                               Map<String, String> imports, List<String> wildcardPackages,
                               J.CompilationUnit unit) {
    }

    private static String stripQuotes(String text) {
        String value = text.trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static boolean isWrapper(String rawTypeFqn) {
        return LAZY.equals(rawTypeFqn) || PROVIDER.equals(rawTypeFqn)
                || PROVIDER_JAKARTA.equals(rawTypeFqn);
    }

    private static String rawType(String type) {
        String raw = type;
        int generic = raw.indexOf('<');
        if (generic >= 0) {
            raw = raw.substring(0, generic);
        }
        int array = raw.indexOf('[');
        if (array >= 0) {
            raw = raw.substring(0, array);
        }
        return raw.trim();
    }

    private static boolean isKeyword(String word) {
        return switch (word) {
            case "int", "long", "short", "byte", "float", "double", "boolean", "char", "void",
                 "extends", "super", "this", "null", "true", "false", "class", "record" -> true;
            default -> false;
        };
    }

    private static boolean isJavaLang(String simple) {
        return switch (simple) {
            case "String", "Object", "Boolean", "Byte", "Short", "Integer", "Long", "Float",
                 "Double", "Character", "Void", "Class", "Enum", "Record", "Iterable",
                 "Throwable", "Exception", "RuntimeException", "Error", "StringBuilder",
                 "StringBuffer", "CharSequence", "Comparable", "Number", "Thread", "Runnable",
                 "ThreadLocal", "Process", "ProcessBuilder", "Package", "Module", "AutoCloseable",
                 "Appendable", "Readable", "Cloneable", "Deprecated", "Override",
                 "FunctionalInterface", "SafeVarargs", "SuppressWarnings" -> true;
            default -> false;
        };
    }

    private static Map<String, String> importsOf(J.CompilationUnit unit) {
        Map<String, String> imports = new LinkedHashMap<>();
        for (String line : TreeQueries.importLines(unit)) {
            String text = line.trim();
            if (!text.startsWith("import ")
                    || text.startsWith("import static ")
                    || text.endsWith(".*;")) {
                continue;
            }
            String fqn = text.substring("import ".length(), text.length() - 1).trim();
            int dot = fqn.lastIndexOf('.');
            if (dot > 0) {
                imports.put(fqn.substring(dot + 1), fqn);
            }
        }
        return Map.copyOf(imports);
    }

    private static List<String> wildcardPackagesOf(J.CompilationUnit unit) {
        List<String> packages = new ArrayList<>();
        for (String line : TreeQueries.importLines(unit)) {
            String text = line.trim();
            if (text.startsWith("import ") && !text.startsWith("import static ") && text.endsWith(".*;")) {
                packages.add(text.substring("import ".length(), text.length() - 3).trim());
            }
        }
        return List.copyOf(packages);
    }

    private static String fqnOf(Compilation compilation, TreeQueries.EnclosedType enclosed) {
        List<String> names = new ArrayList<>();
        for (J.ClassDeclaration parent : enclosed.enclosing()) {
            names.add(parent.getName().getSimpleName());
        }
        names.add(enclosed.declaration().getName().getSimpleName());
        StringBuilder fqn = new StringBuilder();
        if (!compilation.packageName().isEmpty()) {
            fqn.append(compilation.packageName()).append('.');
        }
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                fqn.append('.');
            }
            fqn.append(names.get(i));
        }
        return fqn.toString();
    }
}