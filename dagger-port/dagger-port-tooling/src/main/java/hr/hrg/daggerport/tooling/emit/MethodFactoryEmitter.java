package hr.hrg.daggerport.tooling.emit;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.BindsSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ModuleSource;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery.ProvidesSource;

import java.util.ArrayList;
import java.util.List;

/**
 * Emits the {@code <Module>_<Method>Factory} files for every {@code @Provides} and {@code @Binds}
 * method of a wired module, in the shape the Dagger 2.55 oracle writes them: the module field and
 * the dependency fields, the constructor, {@code get()} delegating to the static helper, the two
 * {@code create} overloads, and the helper itself calling
 * {@code Preconditions.checkNotNullFromProvides(instance.method(...))} — or
 * {@code Module.method(...)} for a static method.
 *
 * <p>The class name capitalises the method name ({@code appInit} to {@code AppInit}); the helper
 * keeps it as written. A {@code @Binds} factory has no oracle in this tree: it is emitted with the
 * same plumbing minus the module field and the null check — the value passes through the helper
 * untouched, which is what a {@code @Binds} method does.</p>
 */
final class MethodFactoryEmitter {

    private MethodFactoryEmitter() {
    }

    /** The factory class name of one module method: {@code <Module>_<Method>Factory}. */
    static String factoryClassName(ModuleSource module, String methodName) {
        return module.simpleName() + "_" + capitalize(methodName) + "Factory";
    }

    /** Renders the factory of one {@code @Provides} method of a wired module. */
    static EmittedFile providesFactory(ModuleSource module, ProvidesSource provides) {
        String className = factoryClassName(module, provides.name());
        List<FactoryEmitter.FactoryDependency> dependencies =
                FactoryEmitter.dependencies(provides.parameters());
        boolean instance = !provides.isStatic();

        JavaSourceWriter w = EmitterSupport.writer();
        TypeFormatter fmt = new TypeFormatter(module.packageName());
        String returnType = fmt.format(provides.returnTypeFqn());
        addImports(fmt, dependencies);
        fmt.add(FactoryEmitter.PRECONDITIONS);

        EmitterSupport.writeHeader(w, module.packageName(), fmt.imports());
        EmitterSupport.writeFactoryAnnotations(w,
                provides.singleton() ? FactoryEmitter.SINGLETON : null,
                FactoryEmitter.parameterQualifiers(dependencies));
        w.line("public final class " + className + " implements Factory<" + returnType + "> {");
        w.indent();
        writeBody(w, fmt, className, module, provides.name(), dependencies, instance, returnType);
        w.unindent();
        w.line("}");
        return new EmittedFile(module.packageName(), className + ".java", w.finish());
    }

    /** Renders the factory of one {@code @Binds} method of a wired abstract module. */
    static EmittedFile bindsFactory(ModuleSource module, BindsSource binds) {
        String className = factoryClassName(module, binds.name());
        List<FactoryEmitter.FactoryDependency> dependencies =
                FactoryEmitter.dependencies(List.of(binds.parameter()));

        JavaSourceWriter w = EmitterSupport.writer();
        TypeFormatter fmt = new TypeFormatter(module.packageName());
        String returnType = fmt.format(binds.returnTypeFqn());
        addImports(fmt, dependencies, false);
        fmt.add(FactoryEmitter.PROVIDER);
        fmt.add(FactoryEmitter.PROVIDERS);

        EmitterSupport.writeHeader(w, module.packageName(), fmt.imports());
        EmitterSupport.writeFactoryAnnotations(w,
                binds.singleton() ? FactoryEmitter.SINGLETON : null,
                FactoryEmitter.parameterQualifiers(dependencies));
        w.line("public final class " + className + " implements Factory<" + returnType + "> {");
        w.indent();
        FactoryEmitter.writeDependencyFields(w, dependencies, fmt);
        FactoryEmitter.writeConstructor(w, className, List.of(), dependencies, fmt);
        w.blank();
        w.line("@Override");
        w.line("public " + returnType + " get() {");
        w.indent();
        w.line("return " + binds.name() + "(" + valueArgument(dependencies) + ");");
        w.unindent();
        w.line("}");
        w.blank();
        FactoryEmitter.writeCreateOverloads(w, className, List.of(), dependencies, fmt);
        w.blank();
        w.line("public static " + returnType + " " + binds.name() + "("
                + dependencies.get(0).helperParameterType(fmt) + " "
                + binds.parameter().name() + ") {");
        w.indent();
        w.line("return " + binds.parameter().name() + ";");
        w.unindent();
        w.line("}");
        w.unindent();
        w.line("}");
        return new EmittedFile(module.packageName(), className + ".java", w.finish());
    }

    /**
     * The body shared by every {@code @Provides} factory: the module field (instance methods
     * only), the dependency fields, the constructor, {@code get()}, the two {@code create}
     * overloads and the static helper. The helper calls the module method — on the instance for
     * an instance method, statically on the module class for a static one — and wraps the result
     * in {@code Preconditions.checkNotNullFromProvides}, exactly as the oracle does.
     */
    private static void writeBody(JavaSourceWriter w, TypeFormatter fmt, String className,
                                  ModuleSource module, String methodName,
                                  List<FactoryEmitter.FactoryDependency> dependencies,
                                  boolean instance, String returnType) {
        String moduleType = fmt.format(module.fqn());
        List<String> prefixParameters = instance ? List.of(moduleType + " module") : List.of();

        if (instance) {
            w.line("private final " + moduleType + " module;");
            w.blank();
        }
        FactoryEmitter.writeDependencyFields(w, dependencies, fmt);
        FactoryEmitter.writeConstructor(w, className, prefixParameters, dependencies, fmt);
        w.blank();

        w.line("@Override");
        w.line("public " + returnType + " get() {");
        w.indent();
        String callArguments = instance
                ? "module" + (dependencies.isEmpty() ? "" : ", " + valueArgument(dependencies))
                : valueArgument(dependencies);
        w.line("return " + methodName + "(" + callArguments + ");");
        w.unindent();
        w.line("}");
        w.blank();

        FactoryEmitter.writeCreateOverloads(w, className, prefixParameters, dependencies, fmt);
        w.blank();

        List<String> helperParameters = new ArrayList<>();
        if (instance) {
            helperParameters.add(moduleType + " instance");
        }
        for (FactoryEmitter.FactoryDependency dependency : dependencies) {
            helperParameters.add(dependency.helperParameterType(fmt) + " "
                    + dependency.parameter().name());
        }
        String invocation = (instance ? "instance." : moduleType + ".") + methodName + "("
                + joinParameterNames(dependencies) + ")";
        w.line("public static " + returnType + " " + methodName + "("
                + String.join(", ", helperParameters) + ") {");
        w.indent();
        w.line("return Preconditions.checkNotNullFromProvides(" + invocation + ");");
        w.unindent();
        w.line("}");
    }

    /** Registers the imports every dependency type text needs, before the header is written. */
    private static void addImports(TypeFormatter fmt,
                                   List<FactoryEmitter.FactoryDependency> dependencies) {
        addImports(fmt, dependencies, true);
    }

    /**
     * As {@link #addImports(TypeFormatter, List)}, but {@code providerImports} decides whether the
     * {@code Provider}/{@code Providers} runtime imports are added here; the {@code @Binds} path
     * adds them itself. The annotation-block and {@code Factory} imports every generated file
     * carries are registered unconditionally.
     */
    private static void addImports(TypeFormatter fmt,
                                   List<FactoryEmitter.FactoryDependency> dependencies,
                                   boolean providerImports) {
        fmt.add(FactoryEmitter.DAGGER_GENERATED);
        fmt.add(FactoryEmitter.FACTORY);
        fmt.add(FactoryEmitter.SCOPE_METADATA);
        fmt.add(FactoryEmitter.QUALIFIER_METADATA);
        fmt.add(FactoryEmitter.GENERATED);
        for (FactoryEmitter.FactoryDependency dependency : dependencies) {
            fmt.format(dependency.innerTypeFqn());
            if (dependency.lazy()) {
                fmt.add(FactoryEmitter.LAZY);
                fmt.add(FactoryEmitter.DOUBLE_CHECK);
            }
        }
        if (providerImports && !dependencies.isEmpty()) {
            fmt.add(FactoryEmitter.PROVIDER);
            fmt.add(FactoryEmitter.PROVIDERS);
        }
    }

    /** The {@code get()} argument list: each dependency's value unwrapped from its field. */
    private static String valueArgument(List<FactoryEmitter.FactoryDependency> dependencies) {
        return String.join(", ", dependencies.stream()
                .map(dependency -> dependency.valueArgument()).toList());
    }

    /** The helper's call arguments: the source parameter names, in order. */
    private static String joinParameterNames(List<FactoryEmitter.FactoryDependency> dependencies) {
        return String.join(", ", dependencies.stream()
                .map(dependency -> dependency.parameter().name()).toList());
    }

    /** The first letter uppercased: {@code appInit} to {@code AppInit}, as the factory name does. */
    private static String capitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}