package hr.hrg.daggerport.tooling.emit;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.InjectSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ParameterSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.TypeParameterSource;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Emits the {@code <Type>_Factory} files for every discovered {@code @Inject} type, in the shape
 * the Dagger 2.55 oracle writes them: one {@code Provider} field per constructor parameter (named
 * after the parameter), a constructor assigning them, {@code get()} delegating to the static
 * {@code newInstance} helper, and the two {@code create} overloads — the {@code javax.inject} one
 * wrapping each provider through {@code Providers.asDaggerProvider}, present only when the factory
 * has parameters at all. A type with no parameters gets the {@code InstanceHolder} singleton
 * form and no constructor.
 *
 * <p>A generic {@code @Inject} type carries its type parameters through the whole shape — the
 * class declaration, both {@code create} overloads and {@code newInstance} — with the bound
 * types imported like any other. The oracle shape of a parameterless generic factory is not
 * evidenced, so that combination is refused.</p>
 *
 * <p>The dependency plumbing is shared with {@link MethodFactoryEmitter}: a {@code dagger.Lazy}
 * parameter becomes a {@code Provider} field of the inner type, unwrapped with
 * {@code DoubleCheck.lazy} at the call site and declared {@code Lazy} on the helper. A
 * {@code javax.inject.Provider} parameter is a refusal — the port does not guess at it.</p>
 */
final class FactoryEmitter {

    static final String DAGGER_GENERATED = "dagger.internal.DaggerGenerated";
    static final String FACTORY = "dagger.internal.Factory";
    static final String PROVIDER = "dagger.internal.Provider";
    static final String PROVIDERS = "dagger.internal.Providers";
    static final String QUALIFIER_METADATA = "dagger.internal.QualifierMetadata";
    static final String SCOPE_METADATA = "dagger.internal.ScopeMetadata";
    static final String PRECONDITIONS = "dagger.internal.Preconditions";
    static final String DOUBLE_CHECK = "dagger.internal.DoubleCheck";
    static final String LAZY = "dagger.Lazy";
    static final String GENERATED = "javax.annotation.processing.Generated";
    static final String SINGLETON = "javax.inject.Singleton";

    /** One factory dependency: a constructor (or method) parameter, resolved for emission. */
    record FactoryDependency(ParameterSource parameter, boolean lazy, String innerTypeFqn,
                             String fieldName) {

        /** The {@code Provider<Inner>} field/parameter type text, rendered by {@code fmt}. */
        String daggerProviderType(TypeFormatter fmt) {
            return "Provider<" + fmt.format(innerTypeFqn) + ">";
        }

        /** The {@code javax.inject.Provider<Inner>} text of the backwards-compat overload. */
        String javaxProviderType(TypeFormatter fmt) {
            return "javax.inject.Provider<" + fmt.format(innerTypeFqn) + ">";
        }

        /** The helper's own parameter type: {@code Lazy<Inner>} when lazy, the plain type else. */
        String helperParameterType(TypeFormatter fmt) {
            return lazy ? "Lazy<" + fmt.format(innerTypeFqn) + ">" : fmt.format(innerTypeFqn);
        }

        /** The argument passed where the helper wants the value: unwrapped when lazy. */
        String valueArgument() {
            return lazy ? "DoubleCheck.lazy(" + fieldName + ")" : fieldName + ".get()";
        }
    }

    private FactoryEmitter() {
    }

    /** Resolves the factory dependencies of one constructor or method, refusing what it cannot emit. */
    static List<FactoryDependency> dependencies(List<ParameterSource> parameters) {
        List<FactoryDependency> dependencies = new ArrayList<>();
        for (ParameterSource parameter : parameters) {
            dependencies.add(dependency(parameter));
        }
        return dependencies;
    }

    private static FactoryDependency dependency(ParameterSource parameter) {
        if (parameter.name() == null || parameter.name().isBlank()) {
            throw new EmitRefusal("parameter_name_missing",
                    "a factory parameter has no readable name; the field cannot be named");
        }
        if (parameter.wrapper() != null && !"dagger.Lazy".equals(parameter.wrapper())) {
            throw new EmitRefusal("provider_wrapper_parameter",
                    "parameter " + parameter.name() + " of type " + parameter.typeText()
                            + " takes a JSR-330 Provider; the port emits dagger.Lazy only");
        }
        boolean lazy = parameter.wrapper() != null;
        if (lazy && (parameter.wrapperInnerTypeFqn() == null || parameter.wrapperInnerTypeFqn().isBlank())) {
            throw new EmitRefusal("wrapper_inner_missing",
                    "parameter " + parameter.name() + " has an unreadable dagger.Lazy type argument");
        }
        String innerTypeFqn = lazy ? parameter.wrapperInnerTypeFqn() : parameter.typeFqn();
        if (innerTypeFqn == null || innerTypeFqn.isBlank()) {
            throw new EmitRefusal("unresolved_dependency",
                    "parameter " + parameter.name() + " has no resolved type");
        }
        String fieldName = frameworkFieldName(dependencyVariableBase(parameter, lazy));
        return new FactoryDependency(parameter, lazy, innerTypeFqn, fieldName);
    }

    /**
     * The base name Dagger's {@code DependencyVariableNamer} picks for a dependency: the source
     * parameter name, lower-camel when it starts upper case, with the {@code lazy} prefix stripped
     * for {@code dagger.Lazy} parameters — then the framework suffix rule of {@code FrameworkField}.
     */
    static String dependencyVariableBase(ParameterSource parameter, boolean lazy) {
        String name = parameter.name();
        if (Character.isUpperCase(name.charAt(0))) {
            name = decapitalize(name);
        }
        if (lazy && name.startsWith("lazy") && !name.equals("lazy")) {
            name = decapitalize(name.substring(4));
        }
        return name;
    }

    /**
     * {@code FrameworkField.frameworkFieldName}: the framework class suffix is appended unless the
     * base name already carries it — the method {@code provideSqlConnectionProvider} therefore
     * yields the field {@code provideSqlConnectionProvider}, not one with two suffixes.
     */
    static String frameworkFieldName(String base) {
        return base.endsWith("Provider") ? base : base + "Provider";
    }

    /** The qualifier FQNs of the factory's parameters, in parameter order, distinct. */
    static List<String> parameterQualifiers(List<FactoryDependency> dependencies) {
        LinkedHashSet<String> qualifiers = new LinkedHashSet<>();
        for (FactoryDependency dependency : dependencies) {
            if (dependency.parameter().qualifier() != null) {
                qualifiers.add(dependency.parameter().qualifier().annotationFqn());
            }
        }
        return List.copyOf(qualifiers);
    }

    private static String decapitalize(String name) {
        return EmitterSupport.decapitalize(name);
    }

    /**
     * The variable name of a parameter declaration: the text after the last space. The module
     * prefix parameter is carried as a full declaration ({@code OrgModule module}) for signatures;
     * assignments and constructor arguments need the bare name ({@code module}).
     */
    static String variableName(String declaration) {
        int space = declaration.lastIndexOf(' ');
        return space < 0 ? declaration : declaration.substring(space + 1);
    }

    /** Renders the {@code <Type>_Factory} file for one {@code @Inject} type. */
    static EmittedFile typeFactory(InjectSource type) {
        JavaSourceWriter w = EmitterSupport.writer();
        TypeFormatter fmt = new TypeFormatter(type.packageName());
        String className = type.simpleName() + "_Factory";
        List<FactoryDependency> dependencies = dependencies(type.constructorParameters());
        List<TypeParameterSource> typeParameters = type.typeParameters();
        String typeParameterDeclaration = typeParameters.isEmpty() ? ""
                : "<" + String.join(", ", typeParameters.stream()
                        .map(parameter -> fmt.formatTypeParameter(
                                parameter.name(), parameter.boundFqn()))
                        .toList()) + ">";
        String witness = typeParameters.isEmpty() ? ""
                : "<" + String.join(", ", typeParameters.stream()
                        .map(TypeParameterSource::name).toList()) + ">";
        if (!typeParameterDeclaration.isEmpty() && dependencies.isEmpty()) {
            throw new EmitRefusal("generic_noarg_factory",
                    "generic type " + type.fqn() + " has no constructor parameters; the oracle "
                            + "shape of that combination is not evidenced");
        }

        fmt.add(DAGGER_GENERATED);
        fmt.add(FACTORY);
        fmt.add(SCOPE_METADATA);
        fmt.add(QUALIFIER_METADATA);
        fmt.add(GENERATED);
        if (!dependencies.isEmpty()) {
            fmt.add(PROVIDER);
            fmt.add(PROVIDERS);
        }
        for (FactoryDependency dependency : dependencies) {
            fmt.format(dependency.innerTypeFqn());
            if (dependency.lazy()) {
                fmt.add(LAZY);
                fmt.add(DOUBLE_CHECK);
            }
        }
        String returnType = fmt.format(type.fqn());

        EmitterSupport.writeHeader(w, type.packageName(), fmt.imports());
        EmitterSupport.writeFactoryAnnotations(w,
                type.singleton() ? SINGLETON : null, parameterQualifiers(dependencies));
        w.line("public final class " + className + typeParameterDeclaration
                + " implements Factory<" + returnType + witness + "> {");
        w.indent();
        writeDependencyFields(w, dependencies, fmt);
        if (dependencies.isEmpty()) {
            writeNoArgBody(w, className, returnType);
        } else {
            writeConstructor(w, className, List.of(), dependencies, fmt);
            w.blank();
            w.line("@Override");
            w.line("public " + returnType + witness + " get() {");
            w.indent();
            w.line("return newInstance(" + joinArguments(dependencies, FactoryDependency::valueArgument) + ");");
            w.unindent();
            w.line("}");
            w.blank();
            writeCreateOverloads(w, className, typeParameterDeclaration, witness,
                    List.of(), dependencies, fmt);
            w.blank();
            w.line("public static " + staticGenericPrefix(typeParameterDeclaration) + returnType
                    + witness + " newInstance(" + joinHelperParameters(dependencies, fmt) + ") {");
            w.indent();
            w.line("return new " + returnType + witness + "(" + joinParameterNames(dependencies) + ");");
            w.unindent();
            w.line("}");
        }
        w.unindent();
        w.line("}");
        return new EmittedFile(type.packageName(), className + ".java", w.finish());
    }

    /** One {@code private final Provider<Inner> name;} field per dependency, blank lines between. */
    static void writeDependencyFields(JavaSourceWriter w, List<FactoryDependency> dependencies,
                                      TypeFormatter fmt) {
        for (FactoryDependency dependency : dependencies) {
            w.line("private final " + dependency.daggerProviderType(fmt) + " "
                    + dependency.fieldName() + ";");
            w.blank();
        }
    }

    /**
     * The factory constructor: the optional leading {@code <Module> module} parameter (method
     * factories of instance methods), then one parameter per dependency, assigning each field.
     */
    static void writeConstructor(JavaSourceWriter w, String className, List<String> prefixParameters,
                                 List<FactoryDependency> dependencies, TypeFormatter fmt) {
        List<String> parameters = new ArrayList<>(prefixParameters);
        for (FactoryDependency dependency : dependencies) {
            parameters.add(dependency.daggerProviderType(fmt) + " " + dependency.fieldName());
        }
        w.line("public " + className + "(" + String.join(", ", parameters) + ") {");
        w.indent();
        if (!prefixParameters.isEmpty()) {
            String moduleField = variableName(prefixParameters.get(0));
            w.line("this." + moduleField + " = " + moduleField + ";");
        }
        for (FactoryDependency dependency : dependencies) {
            w.line("this." + dependency.fieldName() + " = " + dependency.fieldName() + ";");
        }
        w.unindent();
        w.line("}");
    }

    /**
     * The two {@code create} overloads. The {@code javax.inject} one exists only when the factory
     * has parameters (Dagger's {@code hasDaggerProviderParams}: the module parameter alone does not
     * qualify), remapping every {@code dagger.internal.Provider} to {@code javax.inject.Provider}
     * and wrapping each through {@code Providers.asDaggerProvider}.
     */
    static void writeCreateOverloads(JavaSourceWriter w, String className,
                                     List<String> prefixParameters,
                                     List<FactoryDependency> dependencies, TypeFormatter fmt) {
        writeCreateOverloads(w, className, "", "", prefixParameters, dependencies, fmt);
    }

    /**
     * The two {@code create} overloads with the generic declaration and usage witness threaded
     * through for a generic {@code @Inject} type — both empty for the common case:
     * {@code public static <C extends Bound> Foo_Factory<C> create(...)} returning
     * {@code new Foo_Factory<C>(...)}.
     */
    static void writeCreateOverloads(JavaSourceWriter w, String className,
                                     String typeParameterDeclaration, String witness,
                                     List<String> prefixParameters,
                                     List<FactoryDependency> dependencies, TypeFormatter fmt) {
        String staticPrefix = staticGenericPrefix(typeParameterDeclaration);
        if (!dependencies.isEmpty()) {
            List<String> javaxParameters = new ArrayList<>(prefixParameters);
            for (FactoryDependency dependency : dependencies) {
                javaxParameters.add(dependency.javaxProviderType(fmt) + " " + dependency.fieldName());
            }
            w.line("public static " + staticPrefix + className + witness + " create("
                    + String.join(", ", javaxParameters) + ") {");
            w.indent();
            List<String> wrapped = new ArrayList<>();
            if (!prefixParameters.isEmpty()) {
                wrapped.add(variableName(prefixParameters.get(0)));
            }
            for (FactoryDependency dependency : dependencies) {
                wrapped.add("Providers.asDaggerProvider(" + dependency.fieldName() + ")");
            }
            w.line("return new " + className + witness + "(" + String.join(", ", wrapped) + ");");
            w.unindent();
            w.line("}");
            w.blank();
        }
        List<String> daggerParameters = new ArrayList<>(prefixParameters);
        for (FactoryDependency dependency : dependencies) {
            daggerParameters.add(dependency.daggerProviderType(fmt) + " " + dependency.fieldName());
        }
        w.line("public static " + staticPrefix + className + witness + " create("
                + String.join(", ", daggerParameters) + ") {");
        w.indent();
        List<String> passed = new ArrayList<>();
        if (!prefixParameters.isEmpty()) {
            passed.add(variableName(prefixParameters.get(0)));
        }
        for (FactoryDependency dependency : dependencies) {
            passed.add(dependency.fieldName());
        }
        w.line("return new " + className + witness + "(" + String.join(", ", passed) + ");");
        w.unindent();
        w.line("}");
    }

    /** The {@code <C extends Bound>} declaration before a generic factory's static methods. */
    private static String staticGenericPrefix(String typeParameterDeclaration) {
        return typeParameterDeclaration.isEmpty() ? "" : typeParameterDeclaration + " ";
    }

    /** The zero-parameter form: no constructor, {@code create()} returns the held instance. */
    static void writeNoArgBody(JavaSourceWriter w, String className, String returnType) {
        w.line("@Override");
        w.line("public " + returnType + " get() {");
        w.indent();
        w.line("return newInstance();");
        w.unindent();
        w.line("}");
        w.blank();
        w.line("public static " + className + " create() {");
        w.indent();
        w.line("return InstanceHolder.INSTANCE;");
        w.unindent();
        w.line("}");
        w.blank();
        w.line("public static " + returnType + " newInstance() {");
        w.indent();
        w.line("return new " + returnType + "();");
        w.unindent();
        w.line("}");
        w.blank();
        w.line("private static final class InstanceHolder {");
        w.indent();
        w.line("static final " + className + " INSTANCE = new " + className + "();");
        w.unindent();
        w.line("}");
    }

    private static String joinArguments(List<FactoryDependency> dependencies,
                                        java.util.function.Function<FactoryDependency, String> mapper) {
        return String.join(", ", dependencies.stream().map(mapper).toList());
    }

    /** The source parameter names, in order — what the static helper's body passes on. */
    private static String joinParameterNames(List<FactoryDependency> dependencies) {
        return String.join(", ", dependencies.stream()
                .map(dependency -> dependency.parameter().name()).toList());
    }

    private static String joinHelperParameters(List<FactoryDependency> dependencies, TypeFormatter fmt) {
        return String.join(", ", dependencies.stream()
                .map(dependency -> dependency.helperParameterType(fmt) + " "
                        + dependency.parameter().name())
                .toList());
    }
}