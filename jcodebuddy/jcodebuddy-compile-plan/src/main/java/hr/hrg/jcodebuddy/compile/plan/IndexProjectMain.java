// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code index} step of the parallel-compile planner: index a project's modules so a dependency-aware
 * compile plan can be computed from resolved type references.
 *
 * <p>This is the Java half of {@code scripts/compile-plan.js index} (P1.1 of
 * <a href="../../../../../../../../plans/ecj-parallel-compile.md">plans/ecj-parallel-compile.md</a>), and it
 * is the only entry point the user runs directly. The plan's § 4.2 contract:</p>
 *
 * <pre>
 * index → java hr.hrg.jcodebuddy.compile.plan.IndexProjectMain
 *         SourceReader + ClassIndex.forPass(...) per module
 *         writes &lt;out&gt;/index/&lt;module&gt;/{classes,imports,type-refs}.json
 * </pre>
 *
 * <p>Usage:</p>
 *
 * <pre>
 * IndexProjectMain --project &lt;dir&gt; [--maven-root &lt;dir&gt;] [--module &lt;dir&gt;]... --out &lt;dir&gt;
 *                  [--allow-unreadable] [--no-syntax-check] [--quiet]
 * </pre>
 *
 * <p><strong>A file that cannot be read fails the run</strong> (exit 3) unless
 * {@code --allow-unreadable} is given. The index is what the plan's groups are computed from, so a file
 * missing from it would silently vanish from every group and the plan would look complete while mis-measuring
 * the module. {@code classFileWriter}'s rule from P0 applies here too: a fast, wrong measurement is worse than
 * a failed one.</p>
 */
public final class IndexProjectMain {

    private static final String USAGE = String.join("\n",
            "usage: IndexProjectMain --project <dir> [--module <dir>]... --out <dir>",
            "                       [--allow-unreadable] [--no-syntax-check] [--quiet]");

    private IndexProjectMain() {
    }

    public static void main(String[] args) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException invalid) {
            System.err.println(invalid.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        if (!options.quiet && !options.syntaxCheck) {
            System.err.println("index: --no-syntax-check: OpenRewrite's recovered trees are accepted, so a "
                    + "file with a syntax error may be indexed with missing types (F-34 guard off)");
        }
        ProjectIndexer.Result result;
        try {
            // Progress goes to stderr, so the summary on stdout stays parseable, and --quiet silences both.
            result = ProjectIndexer.index(options.project, options.modules, options.out,
                    options.quiet ? null : message -> System.err.println(message), options.mavenRoot,
                    options.syntaxCheck);
        } catch (IOException failed) {
            System.err.println("index failed: " + failed.getMessage());
            System.exit(4);
            return;
        }

        if (!options.quiet) {
            for (ProjectIndexer.ModuleIndex module : result.modules()) {
                // Module and counts only: a project's file names are its own, and this line is often pasted.
                System.out.println("index " + module.module() + ": " + module.files() + " files, "
                        + module.types() + " types, " + module.referenceSites() + " reference sites ("
                        + module.unresolvedSites() + " unresolved)");
            }
            System.out.println("index total: " + result.modules().size() + " module(s), " + result.files()
                    + " files, " + result.types() + " types");
        }

        List<String> problems = result.problems();
        if (problems.isEmpty()) {
            return;
        }
        // A count and the packages here; the paths and reasons are written to unreadable.txt and printed by the
        // launcher as the LAST block of the run. In an `all` pass this step is followed by the plan, the bench
        // and the report, so a path list printed here would sit in the middle of the log — the one place it is
        // hardest to leave out of a paste.
        System.err.println("index: " + problems.size() + " file(s) could not be read; their types are missing "
                + "from the graph, so a reference to one of them is unresolved and a grouped compile may fail "
                + "rather than silently differ. Packages: " + packages(problems));
        System.err.println("index: the files and reasons are listed at the end of this run (and in "
                + options.out.resolve("index").resolve(ProjectIndexer.UNREADABLE_FILE_NAME) + ")");
        if (options.allowUnreadable) {
            System.err.println("index: --allow-unreadable was given; the index was written and plan.json carries "
                    + "the packages under planning.unreadablePackages");
            return;
        }
        System.exit(3);
    }

    /** The distinct packages named by {@code package=…} problem lines, sorted, for a one-line summary. */
    private static String packages(List<String> problems) {
        java.util.TreeSet<String> packages = new java.util.TreeSet<>();
        for (String problem : problems) {
            int at = problem.indexOf("package=");
            if (at < 0) continue;
            String rest = problem.substring(at + "package=".length());
            int space = rest.indexOf(' ');
            packages.add(space < 0 ? rest : rest.substring(0, space));
        }
        return String.join(", ", packages);
    }

    /** Parsed command line; every default is stated so a caller (and the plan) can name it. */
    private static final class Options {
        Path project;
        final List<Path> modules = new ArrayList<>();
        Path out;
        /** The directory holding the aggregator pom, when it is not the project root (discovery follows it). */
        Path mavenRoot;
        boolean allowUnreadable;
        boolean quiet;
        /** The F-34 guard: javac confirms that a tree OpenRewrite recovered from is really valid source. */
        boolean syntaxCheck = true;

        static Options parse(String[] args) {
            Options options = new Options();
            Path project = null;
            Path out = null;
            for (int index = 0; index < args.length; index++) {
                switch (args[index]) {
                    case "--project" -> project = Path.of(required(args, ++index, "--project"));
                    case "--module" -> options.modules.add(Path.of(required(args, ++index, "--module")));
                    case "--out" -> out = Path.of(required(args, ++index, "--out"));
                case "--maven-root" -> options.mavenRoot = Path.of(required(args, ++index, "--maven-root"));
                    case "--allow-unreadable" -> options.allowUnreadable = true;
                    case "--quiet" -> options.quiet = true;
                case "--no-syntax-check" -> options.syntaxCheck = false;
                    case "--help", "-h" -> {
                        System.out.println(USAGE);
                        System.exit(0);
                    }
                    default -> throw new IllegalArgumentException("unknown argument: " + args[index]);
                }
            }
            if (project == null) {
                throw new IllegalArgumentException("--project is required");
            }
            if (out == null) {
                throw new IllegalArgumentException("--out is required");
            }
            options.project = project.toAbsolutePath().normalize();
            options.out = out.toAbsolutePath().normalize();
            if (!Files.isDirectory(options.project)) {
                throw new IllegalArgumentException("--project is not a directory: " + options.project);
            }
            return options;
        }

        private static String required(String[] args, int index, String flag) {
            if (index >= args.length || args[index].startsWith("--")) {
                throw new IllegalArgumentException(flag + " needs a value");
            }
            return args[index];
        }
    }
}
