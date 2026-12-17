package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.emit.ComponentImplEmitter;
import hr.hrg.daggerport.tooling.emit.EmitRefusal;
import hr.hrg.daggerport.tooling.emit.EmittedFile;
import hr.hrg.daggerport.tooling.emit.FactorySetEmitter;
import hr.hrg.daggerport.tooling.model.ComponentGraph;
import hr.hrg.daggerport.tooling.model.GraphAssembler;
import hr.hrg.daggerport.tooling.read.DaggerDiscovery;
import hr.hrg.daggerport.tooling.read.TypeOracle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The Dagger port generator.
 *
 * <p>A jcodebuddy generator that replaces {@code dagger.internal.codegen.ComponentProcessor} for
 * projects using only the Dagger features this port implements: it reads Dagger-annotated sources
 * and writes the same generated shapes Dagger 2.55 would — {@code Dagger<X>} component
 * implementations, {@code <Type>_Factory} for constructor-injected types and
 * {@code <Module>_<Method>Factory} for each {@code @Provides} — against the unmodified
 * {@code com.google.dagger:dagger} runtime. A feature outside the ported subset is refused with a
 * divergence report, never guessed.</p>
 *
 * <p>There are two entry points over the same pass, the split {@code HipsterSqlGenerator}
 * established: {@link #render(RenderRequest)} reads the source tree and returns every file it would
 * write, without touching the disk; the CLI writes or compares those files. That split is what lets
 * the JCodeBuddy agent tool propose exactly what the CLI would write, through the write coordinator,
 * instead of maintaining a second generator.</p>
 */
public final class DaggerPortGenerator {

    public static final String VERSION = "0.1.0-tool";

    private DaggerPortGenerator() {
    }

    /**
     * One generation request. Every path is used as given; a caller that needs absolute paths (the
     * agent tool does) resolves them first.
     *
     * @param sourceRoot the source tree to read — the tree the {@code @Component}/{@code @Module}/
     *                   {@code @Inject} sources live in; generated output is never an input here
     * @param javaOut    where generated {@code .java} is written, mirroring the source packages
     * @param oracle     the classpath name oracle for simple names the source tree cannot resolve
     *                   (wildcard imports of JDK and library packages); {@code null} means empty
     */
    public record RenderRequest(Path sourceRoot, Path javaOut, TypeOracle oracle) {

        public RenderRequest {
            oracle = oracle == null ? TypeOracle.empty() : oracle;
        }

        /** The minimal request: source in, generated Java out, no classpath oracle. */
        public RenderRequest(Path sourceRoot, Path javaOut) {
            this(sourceRoot, javaOut, TypeOracle.empty());
        }
    }

    /** One file the pass would write. The path is not created by {@link #render}. */
    public record OutputFile(Path path, String text) {
    }

    /**
     * The whole pass result.
     *
     * @param files       the files to write, in deterministic order; empty when {@code refused}
     * @param divergences every condition the pass would not guess about
     * @param components  the number of components the pass assembled a binding graph for; each
     *                    contributes one {@code Dagger<X>} implementation file to {@code files}
     * @param factories   the number of factories generated ({@code <Type>_Factory} and
     *                    {@code <Module>_<Method>Factory} together); the {@code Dagger<X>}
     *                    implementations are in {@code files} but are not counted here
     * @param refused     a divergence stopped the whole pass, so nothing may be written
     */
    public record RenderResult(List<OutputFile> files, List<String> divergences, int components,
                               int factories, boolean refused) {
        public RenderResult {
            files = List.copyOf(files);
            divergences = List.copyOf(divergences);
        }
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (Exception e) {
            System.err.println("[dagger-port] " + e.getMessage());
            exit = 2;
        }
        System.exit(exit);
    }

    /** The CLI as a function, so tests can run it without exiting the JVM. */
    public static int run(String[] args) throws IOException {
        Path sourceRoot = null;
        Path javaOut = null;
        String classpath = null;
        boolean check = false;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--source-root" -> {
                    if (++i >= args.length) return usage("--source-root needs a value");
                    sourceRoot = Path.of(args[i]);
                }
                case "--java-out" -> {
                    if (++i >= args.length) return usage("--java-out needs a value");
                    javaOut = Path.of(args[i]);
                }
                case "--classpath" -> {
                    if (++i >= args.length) return usage("--classpath needs a value");
                    classpath = args[i];
                }
                case "--check" -> check = true;
                case "--version" -> {
                    System.out.println("dagger-port-tooling " + VERSION);
                    return 0;
                }
                case "--help", "-h" -> {
                    printUsage();
                    return 0;
                }
                default -> {
                    return usage("unknown argument: " + args[i]);
                }
            }
        }

        if (sourceRoot == null || javaOut == null) {
            return usage("both --source-root and --java-out are required");
        }

        RenderResult result = render(new RenderRequest(sourceRoot, javaOut, oracleOf(classpath)));
        if (result.refused()) {
            for (String divergence : result.divergences()) {
                System.err.println("[dagger-port] divergence: " + divergence);
            }
            System.out.println("[dagger-port] components=0 factories=0 written=0"
                    + (check ? " differing=0" : "")
                    + " divergences=" + result.divergences().size()
                    + " status=refused");
            return 1;
        }

        int written = 0;
        int unchanged = 0;
        int differing = 0;
        for (OutputFile file : result.files()) {
            Status fileStatus = writeOrCompare(file.path(), file.text(), check);
            written += fileStatus.written;
            unchanged += fileStatus.unchanged;
            differing += fileStatus.differing;
        }
        System.out.println("[dagger-port] components=" + result.components()
                + " factories=" + result.factories()
                + " written=" + written
                + " unchanged=" + unchanged
                + (check ? " differing=" + differing : "")
                + " divergences=" + result.divergences().size());
        return check && differing > 0 ? 1 : 0;
    }

    /** Read the tree and return every output, without writing anything. */
    public static RenderResult render(RenderRequest request) throws IOException {
        if (request.sourceRoot() == null || !Files.isDirectory(request.sourceRoot())) {
            throw new IOException("not a source directory: " + request.sourceRoot());
        }
        DaggerDiscovery.Result discovery =
                DaggerDiscovery.discover(request.sourceRoot(), request.oracle());
        List<String> divergences = new ArrayList<>(discovery.divergences());
        List<ComponentGraph> graphs = GraphAssembler.assembleAll(discovery);
        for (ComponentGraph graph : graphs) {
            divergences.addAll(graph.divergences());
        }
        // Any divergence — a feature outside the ported subset, a duplicate or missing binding —
        // stops the whole pass: nothing is guessed, nothing is written.
        if (!divergences.isEmpty()) {
            return new RenderResult(List.of(), divergences, 0, 0, true);
        }
        List<EmittedFile> emitted;
        int factoryCount;
        try {
            List<EmittedFile> factoryFiles = FactorySetEmitter.emitAll(discovery, graphs);
            factoryCount = factoryFiles.size();
            List<EmittedFile> componentFiles = new ArrayList<>();
            for (ComponentGraph graph : graphs) {
                componentFiles.add(ComponentImplEmitter.componentImpl(graph));
            }
            emitted = new ArrayList<>(factoryFiles);
            emitted.addAll(componentFiles);
        } catch (EmitRefusal refusal) {
            divergences.add(refusal.divergence());
            return new RenderResult(List.of(), divergences, 0, 0, true);
        }
        List<OutputFile> files = new ArrayList<>();
        for (EmittedFile file : emitted) {
            files.add(new OutputFile(outputPath(request.javaOut(), file), file.text()));
        }
        return new RenderResult(files, divergences, graphs.size(), factoryCount, false);
    }

    /** The concrete output path of one emitted file: {@code javaOut/<package as dirs>/<file>}. */
    private static Path outputPath(Path javaOut, EmittedFile file) {
        Path packageDir = file.packageName().isEmpty()
                ? javaOut
                : javaOut.resolve(file.packageName().replace('.', File.separatorChar));
        return packageDir.resolve(file.fileName());
    }

    private static TypeOracle oracleOf(String classpath) throws IOException {
        if (classpath == null || classpath.isBlank()) {
            return TypeOracle.empty();
        }
        List<Path> entries = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(Path.of(entry));
            }
        }
        return TypeOracle.ofClasspathAndJdk(entries);
    }

    private record Status(int written, int unchanged, int differing) {
    }

    private static Status writeOrCompare(Path target, String text, boolean check) throws IOException {
        boolean same = Files.isRegularFile(target) && Files.readString(target).equals(text);
        if (check) {
            if (same) {
                return new Status(0, 1, 0);
            }
            System.out.println("[check] differs: " + target);
            return new Status(0, 0, 1);
        }
        if (same) {
            return new Status(0, 1, 0);
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, text, StandardCharsets.UTF_8);
        return new Status(1, 0, 0);
    }

    private static int usage(String problem) {
        System.err.println("[dagger-port] " + problem);
        printUsage();
        return 2;
    }

    private static void printUsage() {
        System.err.println("""
                usage: DaggerPortGenerator --source-root <dir> --java-out <dir> [--classpath <path>] [--check] [--version]

                  --source-root   the source tree to read
                  --java-out      where generated .java is written
                  --classpath     jars/dirs the simple-name oracle resolves against (plus the JVM's own modules)
                  --check         compare instead of writing; exit 1 on a difference
                  --version       print the generator identity
                """);
    }
}