// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.env.ICompilationUnit;
import org.eclipse.jdt.internal.compiler.lookup.LookupEnvironment;
import org.eclipse.jdt.internal.compiler.lookup.ModuleBinding;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One source file to compile, expressed as an {@link ICompilationUnit} for the
 * ECJ internal {@code Compiler} API.
 *
 * <p>The contents are read eagerly at construction time, so the file is handed to
 * the compiler without further I/O. The package and type name are derived from the
 * file's location under the source root, once, and cached.
 *
 * <h2>Why {@link Path#toRealPath()} and not just {@code normalize()}</h2>
 * On a case-insensitive filesystem (Windows) a caller may hand in
 * {@code src/DEMO/Hello.java} for {@code src/demo/Hello.java}. {@code Path.relativize} is
 * case-insensitive there, but it keeps the <em>caller's</em> spelling of the
 * directory, which would make the expected package {@code DEMO} and fail against the
 * {@code package demo;} declaration ECJ finds in the file. {@link Path#toRealPath()}
 * answers with the on-disk spelling, so the package and main-type names the compiler
 * compares are the real ones. It also resolves symlinks, which keeps a source root
 * reached through a link consistent with the files under it.
 */
final class SourceUnit implements ICompilationUnit {

    /** Source root to its on-disk spelling, shared by every unit of one compile. */
    /** Directory to its children, by lower-cased name, so a differently-cased spelling resolves to the real one. */
    private static final java.util.concurrent.ConcurrentHashMap<Path, java.util.Map<String, String>> CHILDREN =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** The child of {@code directory} whose real name matches {@code name} ignoring case, or {@code name}. */
    private static Path actualChild(Path directory, String name) {
        java.util.Map<String, String> children = CHILDREN.computeIfAbsent(directory, key -> {
            java.util.Map<String, String> names = new java.util.HashMap<>();
            try (java.util.stream.Stream<Path> listing = Files.list(key)) {
                listing.forEach(child -> {
                    Path fileName = child.getFileName();
                    if (fileName != null) {
                        names.put(fileName.toString().toLowerCase(java.util.Locale.ROOT), fileName.toString());
                    }
                });
            } catch (IOException unreadable) {
                // An unreadable directory contributes no names; the caller's spelling is then used as it is.
            }
            return names;
        });
        String real = children.get(name.toLowerCase(java.util.Locale.ROOT));
        return directory.resolve(real == null ? name : real);
    }

    private static final java.util.concurrent.ConcurrentHashMap<Path, Path> REAL_ROOTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Absolute, normalized path as the caller gave it; used for diagnostics. */
    private final Path file;
    private final char[] contents;
    private final char[] mainTypeName;
    private final char[][] packageName;
    private final String internalTypeName;

    /**
     * @param file       the {@code .java} file to compile
     * @param sourceRoot the source root the file's package is relative to
     * @throws IOException              if the file or the source root cannot be read
     * @throws IllegalArgumentException if the file is not a {@code .java} file under the source root
     */
    SourceUnit(Path file, Path sourceRoot) throws IOException {
        this(file, sourceRoot, null);
    }

    /**
     * @param file       the {@code .java} file to compile
     * @param sourceRoot the source root the file's package is relative to
     * @param io         the counters to add this unit's read and setup to, or {@code null} for none
     * @throws IOException              if the file or the source root cannot be read
     * @throws IllegalArgumentException if the file is not a {@code .java} file under the source root
     */
    SourceUnit(Path file, Path sourceRoot, SourceIo io) throws IOException {
        long setupStart = io == null ? 0L : System.nanoTime();
        Path absoluteFile = file.toAbsolutePath().normalize();
        Path absoluteRoot = sourceRoot.toAbsolutePath().normalize();
        this.file = absoluteFile;

        // A root's real path is asked once per compile instead of once per file: `toRealPath()` on the root is
        // two syscalls and it is the same answer for every file under it. Measured 2026-11-27 on 3,042 files:
        // setup was 636 ms, i.e. 0.2 ms per file of which half was this call.
        Path realRoot = REAL_ROOTS.computeIfAbsent(absoluteRoot, root -> {
            try {
                return root.toRealPath();
            } catch (IOException unresolvable) {
                return root;
            }
        });
        // The file's place under the root, with each directory's real casing taken from a cached listing. The
        // package name ECJ compares against is the directory name on disk, so a caller that spells a root
        // differently ("DEMO" for "demo") must still produce "demo"; resolving that per file with toRealPath()
        // cost 451 ms on a 3,042-file cold build, while one directory listing answers the whole compile.
        Path realFile = realRoot;
        for (Path segment : absoluteRoot.relativize(absoluteFile)) {
            realFile = actualChild(realFile, segment.toString());
        }
        Path relative = realRoot.relativize(realFile);

        String relativeName = relative.toString().replace('\\', '/');
        if (!relativeName.endsWith(".java")) {
            throw new IllegalArgumentException("not a .java source file: " + absoluteFile);
        }
        String typeKey = relativeName.substring(0, relativeName.length() - 5);
        if (typeKey.isEmpty()) {
            throw new IllegalArgumentException("source file has no type name: " + absoluteFile);
        }
        this.internalTypeName = typeKey;

        int lastSlash = typeKey.lastIndexOf('/');
        String simpleName = lastSlash < 0 ? typeKey : typeKey.substring(lastSlash + 1);
        this.mainTypeName = simpleName.toCharArray();

        String packagePath = lastSlash < 0 ? "" : typeKey.substring(0, lastSlash);
        this.packageName = packagePath.isEmpty() ? new char[0][] : split(packagePath);
        if (io != null) {
            io.setupNanos += System.nanoTime() - setupStart;
        }

        // The one read of the file: measured, because reading every source is a real share of a cold build and
        // the first thing an optimisation would change (cache bytes, mmap, or read the file once for both the
        // hash and the parse).
        long readStart = io == null ? 0L : System.nanoTime();
        this.contents = Files.readString(absoluteFile, StandardCharsets.UTF_8).toCharArray();
        if (io != null) {
            io.readNanos += System.nanoTime() - readStart;
            io.sourceBytes += Files.size(absoluteFile);
        }
    }

    /** Full source text (read at construction time). */
    @Override
    public char[] getContents() {
        return contents;
    }

    /**
     * Simple class name without the package prefix, e.g. {@code "SampleMain"}.
     * For a source file with inner classes this is still the outer type, because the
     * name comes from the file name.
     */
    @Override
    public char[] getMainTypeName() {
        return mainTypeName;
    }

    /**
     * Package components derived from the file path relative to the source root.
     * e.g. {@code src/hr/hrg/sample/SampleMain.java} → {@code ["hr","hrg","sample"]},
     * and a file directly in the source root gets an empty array.
     */
    @Override
    public char[][] getPackageName() {
        return packageName;
    }

    /** Absolute path as a char array (used in ECJ diagnostics). */
    @Override
    public char[] getFileName() {
        return file.toString().toCharArray();
    }

    /** {@code false} — problems in the caller's own sources are always reported. */
    @Override
    public boolean ignoreOptionalProblems() {
        return false;
    }

    /**
     * ECJ 3.46 asks every unit for its module when the environment is not module-aware. These are
     * classpath sources, not module-path sources, so they belong to the unnamed module. Without this
     * override ECJ treats the absent module answer as a missing named module and reports a problem for
     * every file.
     */
    @Override
    public ModuleBinding module(LookupEnvironment environment) {
        return environment.getModule(ModuleBinding.UNNAMED);
    }

    /**
     * Internal type name in slash form, e.g. {@code "hr/hrg/sample/SampleMain"}.
     * Used as the key in {@link CachingNameEnvironment} for cross-unit resolution.
     */
    String getInternalTypeName() {
        return internalTypeName;
    }


    private static char[][] split(String packagePath) {
        String[] parts = packagePath.split("/");
        char[][] result = new char[parts.length][];
        for (int i = 0; i < parts.length; i++) {
            result[i] = parts[i].toCharArray();
        }
        return result;
    }
}
