// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.ClassFile;
import org.eclipse.jdt.internal.compiler.CompilationResult;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * {@link ICompilerRequestor} that receives compiled class files from the ECJ
 * {@code Compiler}, records the problems it saw and writes the class files to the
 * output directory.
 *
 * <p>One writer is reused across compiles: {@link #reset()} clears the problems of
 * the previous round, then {@link #hasErrors()} and {@link #errors()} describe the
 * round that just finished. This is the other half of the incremental design — a
 * fresh ECJ {@code Compiler} per call, but no new writer.
 *
 * <p>A unit with errors gets no class files written, which is why a failed compile
 * cannot leave a half-written class behind for the next round to resolve.
 */
final class ClassFileWriter implements ICompilerRequestor {

    private static final Logger log = System.getLogger(ClassFileWriter.class.getName());

    private final Path binDir;
    /** Told about every unit as it compiles, so a caller need not scan the class files afterwards. */
    private CompiledUnitListener unitListener;
    private final List<String> errors = new ArrayList<>();
    /** Every problem of the last round, in ECJ's own terms: file, position, severity. */
    private final List<CompileProblem> problems = new ArrayList<>();
    private boolean hasErrors;

    /**
     * Whether a unit with errors still writes what ECJ generated for it (ECJ's {@code proceedOnError}).
     *
     * <p>Off by default, because a class file written from a failed unit is a promise about a type whose source does
     * not compile: the next compile resolves that broken structure instead of the previous good one. It is on where
     * the caller would rather have the partial structure — the IDE's incremental build, so that a single missing type
     * does not cascade "refers to the missing type" through every user of the class that declares it.</p>
     */
    private boolean writeOnError;
    private boolean writeIdentical = true;
    private int classes;
    private int changed;
    private int unchanged;
    private int written;
    /** Package name to its output directory, resolved once per package rather than once per class. */
    private final java.util.Map<String, Path> packageDirectories = new java.util.concurrent.ConcurrentHashMap<>();

    /** Concurrent because several streaming writers create directories at once. */
    private final java.util.Set<Path> createdDirs = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** The class files of the current round, per bucket, so a caller can list what the counts cover. */
    private final List<String> changedFiles = new ArrayList<>();
    private final List<String> unchangedFiles = new ArrayList<>();
    /** Output-side I/O of the current round: bytes produced, and the time the comparison and the write took. */
    private long classBytes;
    private long compareNanos;

    /** When true, {@link #writeClassFile} hands each class file to the streaming writer thread. */
    private volatile boolean streaming;
    private java.util.concurrent.BlockingQueue<PendingWrite> queue;
    private Thread writerThread;
    private RuntimeException writeFailure;

    /**
     * True when the output directory held no class files when this compile started (a clean build, a fresh
     * benchmark run). Then no class can be identical and the per-file stat that decides it is skipped: measured
     * 276 ms of comparison on a 3,720-file clean build, all of it a stat that could not find a file.
     */
    private volatile boolean outputEmpty;

    private static final PendingWrite POISON = new PendingWrite(null, "", new byte[0]);
    private final java.util.List<PendingWrite> pendingWrites = new java.util.ArrayList<>();
    private final Object writeLock = new Object();

    /** One class file waiting to be written: its target, its relative path for the report, and its bytes. */
    private record PendingWrite(Path out, String relative, byte[] bytes) {
    }
    private long writeNanos;
    /** A dump of a huge build must not grow the heap without a bound; counts stay exact, lists stop here. */
    private static final int MAX_REMEMBERED = Integer.getInteger("jcodebuddy.compile.rememberedOutputs", 20_000);

    ClassFileWriter(Path binDir) {
        this.binDir = Objects.requireNonNull(binDir, "binDir").toAbsolutePath().normalize();
    }

    /**
     * When false, a class whose bytes equal the file already on disk is left untouched. Incremental
     * consumers use this so an unchanged output does not wake an external file watcher; a forced rebuild
     * leaves it true.
     */
    void setUnitListener(CompiledUnitListener unitListener) {
        this.unitListener = unitListener;
    }

    void setWriteIdentical(boolean writeIdentical) {
        this.writeIdentical = writeIdentical;
    }

    /** Clears the problems of the previous compile round. */
    void reset() {
        errors.clear();
        hasErrors = false;
        problems.clear();
        classes = 0;
        changed = 0;
        unchanged = 0;
        written = 0;
        classBytes = 0;
        compareNanos = 0;
        writeNanos = 0;
        changedFiles.clear();
        unchangedFiles.clear();
    }

    /**
     * The output accounting of the last round: how many class files ECJ produced, how many of them differ
     * from the file on disk (or are new), how many are byte-identical, and how many were actually written.
     *
     * <p>An incremental compile ({@code writeIdentical=false}) leaves the identical ones alone, so
     * {@code written == changed}; a rebuild writes all of them, so {@code written == classes} while
     * {@code unchanged} still counts the ones whose bytes did not change. That difference is what makes a
     * rebuild report meaningful: it separates "the source changed" from "the class file changed".</p>
     */
    EcjIncrementalCompiler.WriteStats writeStats() {
        return new EcjIncrementalCompiler.WriteStats(classes, changed, unchanged, written,
                List.copyOf(changedFiles), List.copyOf(unchangedFiles), classBytes, compareNanos, writeNanos);
    }

    /** Whether the last round reported an error or failed to write a class file. */
    boolean hasErrors() {
        return hasErrors;
    }

    /** Enables ECJ's {@code proceedOnError} for the write side; see {@link #writeOnError}. */
    void setWriteOnError(boolean writeOnError) {
        this.writeOnError = writeOnError;
    }

    /**
     * The diagnostics of the last round, in the order ECJ reported them. Each is
     * {@code "&lt;file&gt;:&lt;line&gt;  &lt;message&gt;"}, or a write-failure message.
     * The returned list is a snapshot and never null.
     */
    List<String> errors() {
        return List.copyOf(errors);
    }

    /** Every error of the last round, with its position; warnings are not collected, see {@link #acceptResult}. */
    List<CompileProblem> problems() {
        return List.copyOf(problems);
    }

    @Override
    public void acceptResult(CompilationResult result) {
        List<String> unitErrors = new ArrayList<>();
        if (result.hasProblems()) {
            for (IProblem problem : result.getProblems()) {
                if (problem.isError()) {
                    hasErrors = true;
                    String diagnostic = diagnostic(problem);
                    errors.add(diagnostic);
                    unitErrors.add(diagnostic);
                    problems.add(structured(problem));
                } else if (problem.isWarning()) {
                    // Warnings are not collected (latency plan, Phase 2 item 2): this pass's contract is "did it
                    // compile" — a full compile reported 2,727 warnings that changed no byte of output, and the
                    // caller turns errors into diagnostics and nothing else. The DEBUG line keeps them
                    // inspectable for a run that asks; error reporting is untouched.
                    if (log.isLoggable(Level.DEBUG)) {
                        log.log(Level.DEBUG, diagnostic(problem));
                    }
                }
            }
        }

        List<CompiledUnitListener.CompiledClass> compiled = new ArrayList<>();
        // By default a unit with errors must not leave class files behind: the next compile would otherwise resolve a
        // type whose source no longer compiles. A caller that opted into proceedOnError wants exactly that partial
        // structure kept, because its dependents can then compile against the members that did parse.
        if (!result.hasErrors() || writeOnError) {
            ClassFile[] classFiles = result.getClassFiles();
            // ECJ 3.46 can report null here for a unit that produced no code (for
            // example a package-info or an empty source); older releases returned an
            // empty array. Both mean "nothing to write".
            if (classFiles != null) {
                for (ClassFile classFile : classFiles) {
                    byte[] bytes = classFile.getBytes();
                    if (unitListener != null) {
                        compiled.add(new CompiledUnitListener.CompiledClass(compoundName(classFile), bytes));
                    }
                    writeClassFile(classFile, bytes);
                }
            }
        }
        if (unitListener != null && result.getCompilationUnit() != null) {
            char[] fileName = result.getCompilationUnit().getFileName();
            unitListener.unit(fileName == null ? null : Path.of(new String(fileName)), List.copyOf(compiled),
                    List.copyOf(unitErrors));
        }
    }

    /** One ECJ problem as the compiler states it, without rendering it to text and parsing it back. */
    private static CompileProblem structured(IProblem problem) {
        Path file;
        try {
            char[] name = problem.getOriginatingFileName();
            file = name == null ? Path.of("") : Path.of(new String(name)).toAbsolutePath().normalize();
        } catch (RuntimeException invalid) {
            file = Path.of("");
        }
        if (file.toString().isEmpty()) {
            file = Path.of("<unknown>");
        }
        // This ECJ reports a line and a source offset, not a column; the line is what a reader needs, and the offset
        // stays with the problem so a caller that wants a precise range has it without parsing text.
        int line = problem.getSourceLineNumber();
        return new CompileProblem(file,
                line,
                0,
                line,
                problem.getMessage(),
                problem.isError());
    }

    /** The package of a class file, from the compound name ECJ already splits. */
    private static String packageName(char[][] compoundName) {
        StringBuilder name = new StringBuilder();
        for (int index = 0; index < compoundName.length - 1; index++) {
            name.append(name.length() == 0 ? "" : ".").append(compoundName[index]);
        }
        return name.toString();
    }

    /** The dotted name of a class file, from the compound name ECJ already splits. */
    private static String compoundName(ClassFile classFile) {
        char[][] compoundName = classFile.getCompoundName();
        StringBuilder name = new StringBuilder();
        for (char[] part : compoundName) {
            name.append(name.length() == 0 ? "" : ".").append(new String(part));
        }
        return name.toString();
    }

    private static String diagnostic(IProblem problem) {
        char[] originatingFile = problem.getOriginatingFileName();
        String file = originatingFile == null ? "<unknown>" : new String(originatingFile);
        String message = problem.getMessage() == null ? "<no message>" : problem.getMessage();
        return file + ":" + problem.getSourceLineNumber() + "  " + message;
    }

    /** Per-writer counters; merged by {@link #finishStreamingWrites}. */
    private static final class Slice {
        long bytes;
        int classes;
        int changed;
        int unchanged;
        int written;
        long compareNanos;
        long writeNanos;
        final java.util.List<String> changedFiles = new java.util.ArrayList<>();
        final java.util.List<String> unchangedFiles = new java.util.ArrayList<>();
    }

    /** One writer thread: its queue, its native writer, its counters. */
    private record Writer(Thread thread, java.util.concurrent.BlockingQueue<PendingWrite> queue, Slice slice) {
    }

    private final java.util.List<Writer> writers = new java.util.ArrayList<>();
    private final java.util.List<Writer> writersSnapshot = new java.util.ArrayList<>();
    private int nextWriter;

    /**
     * Starts several background writers and lets {@link #acceptResult} hand each class file to them as ECJ
     * produces it, so writing overlaps code generation.
     *
     * <p>Streaming is off by default: the default arrangement has each generating thread write its own class
     * files inline, and several such threads run in parallel (see the pair compilation in the IntelliJ plugin).
     * Measured on the reference machine for 3,000 six-kilobyte files into 600 directories, a single writer takes
     * ~440 ms and four parallel writers ~200 ms; with sixteen generating threads the filesystem is the limit, so
     * an extra writer thread only takes CPU from generation.</p>
     */
    public void startStreamingWrites(int writerCount) {
        if (streaming) {
            return;
        }
        streaming = true;
        int count = Math.max(1, Math.min(writerCount, 8));
        for (int index = 0; index < count; index++) {
            java.util.concurrent.BlockingQueue<PendingWrite> queue =
                    new java.util.concurrent.ArrayBlockingQueue<>(512);
            Slice slice = new Slice();
            Writer writer = new Writer(null, queue, slice);
            Thread thread = new Thread(() -> {
                try {
                    while (true) {
                        PendingWrite pending = queue.take();
                        if (pending == POISON) {
                            return;
                        }
                        writeQueued(pending, slice);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException failed) {
                    writeFailure = failed;
                }
            }, "jcodebuddy-class-writer-" + index);
            thread.setDaemon(true);
            writers.add(new Writer(thread, writer.queue(), writer.slice()));
            writersSnapshot.add(writer);
            thread.start();
        }
        nextWriter = 0;
    }

    /** Drains every queue, stops the writers and merges their counters. */
    public void finishStreamingWrites() {
        if (!streaming) {
            return;
        }
        try {
            for (Writer writer : writers) {
                writer.queue().put(POISON);
            }
            for (Writer writer : writers) {
                writer.thread().join();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            streaming = false;
            writers.clear();
        }
        for (Writer writer : writersSnapshot) {
            Slice slice = writer.slice();
            classBytes += slice.bytes;
            classes += slice.classes;
            changed += slice.changed;
            unchanged += slice.unchanged;
            written += slice.written;
            compareNanos += slice.compareNanos;
            writeNanos += slice.writeNanos;
            for (String relative : slice.changedFiles) {
                if (changedFiles.size() < MAX_REMEMBERED) {
                    changedFiles.add(relative);
                }
            }
            for (String relative : slice.unchangedFiles) {
                if (unchangedFiles.size() < MAX_REMEMBERED) {
                    unchangedFiles.add(relative);
                }
            }
        }
        if (log.isLoggable(Level.DEBUG)) {
            log.log(Level.DEBUG, "class writes: " + written + " file(s), " + (classBytes / (1024 * 1024))
                    + " MiB in " + (writeNanos / 1_000_000) + " ms (writers, compare " + (compareNanos / 1_000_000)
                    + " ms)");
        }
        writersSnapshot.clear();
        if (writeFailure != null) {
            hasErrors = true;
            errors.add("class-file write failed: " + writeFailure);
            writeFailure = null;
        }
    }

    /** Tells the writer whether the output directory was empty when the compile started. */
    public void setOutputEmpty(boolean outputEmpty) {
        this.outputEmpty = outputEmpty;
    }

    /** Whether writes are being streamed right now. */
    public boolean isStreamingWrites() {
        return streaming;
    }

    /** Writes one queued class file on a writer thread, updating that writer's counters. */
    private void writeQueued(PendingWrite pending, Slice slice) {
        try {
            byte[] bytes = pending.bytes();
            slice.bytes += bytes.length;
            long compareStart = System.nanoTime();
            boolean identical = !outputEmpty && Files.isRegularFile(pending.out())
                    && Arrays.equals(Files.readAllBytes(pending.out()), bytes);
            slice.compareNanos += System.nanoTime() - compareStart;
            slice.classes++;
            if (identical) {
                slice.unchanged++;
                slice.unchangedFiles.add(pending.relative());
            } else {
                slice.changed++;
                slice.changedFiles.add(pending.relative());
            }
            if (!identical || writeIdentical) {
                long writeStart = System.nanoTime();
                Files.write(pending.out(), bytes);
                slice.writeNanos += System.nanoTime() - writeStart;
                slice.written++;
                log.log(Level.DEBUG, "wrote " + pending.relative());
            } else {
                log.log(Level.DEBUG, "unchanged " + pending.relative());
            }
            // After the file's state is settled, exactly as in writeClassFile: the WriteRegistry bump must not
            // precede the bytes reaching the disk a sibling module's index may re-read.
            if (writtenListener != null) {
                String relative = pending.relative();
                writtenListener.written(binDir, relative.substring(0, relative.length() - ".class".length()),
                        bytes);
            }
        } catch (IOException failed) {
            hasErrors = true;
            errors.add("I/O error writing " + pending.out() + ": " + failed.getMessage());
        }
    }

    /**
     * Writes one class file under {@code binDir}.
     *
     * <p>The {@linkplain ClassFile#getCompoundName() compound name} already encodes
     * inner-class separators in its last segment, e.g.
     * {@code ["hr","hrg","sample","Foo$Bar"]}, so no extra splitting is needed.
     */
    /**
     * Told about every class file this writer produces, with the bytes it just had in hand.
     *
     * <p>The name environment caches the parsed reader from those bytes, so a class this build produced is answered
     * from memory: no stat, no read, no second parse. A lookup must never go back to the disk for a file the
     * compiler has just written.</p>
     *
     * <p>Fires AFTER the file's state is settled — the bytes written, or the existing file proven identical — and
     * never after a failed write. The name environment records this as the moment the on-disk state changed
     * ({@link WriteRegistry}), and a sibling module's index re-reads a class on seeing that bump: it must never
     * find the old bytes behind the new sequence number.</p>
     */
    private WrittenListener writtenListener;

    /**
     * When true, a class file is written without reading the existing one to decide whether it is identical.
     *
     * <p>A rebuild that has already compared the whole output tree knows which classes differ; re-reading each of
     * them inside the writer is a second pass over 20 MiB that answers a question already answered.</p>
     */
    private boolean skipComparison;

    void setSkipComparison(boolean skipComparison) {
        this.skipComparison = skipComparison;
    }

    /** Receives each class file this writer produces. */
    public interface WrittenListener {
        void written(Path binDir, String typeKey, byte[] bytes);
    }

    void setWrittenListener(WrittenListener listener) {
        this.writtenListener = listener;
    }

    private void writeClassFile(ClassFile classFile, byte[] bytes) {
        char[][] compoundName = classFile.getCompoundName();
        String packageName = packageName(compoundName);
        // One directory per package, resolved once: the compound name's segments are the same for every class of
        // a package, and building them again per class is pure garbage on a producer that runs thousands of times.
        Path directory = packageDirectories.computeIfAbsent(packageName, ignored -> {
            Path resolved = binDir;
            for (int index = 0; index < compoundName.length - 1; index++) {
                resolved = resolved.resolve(new String(compoundName[index]));
            }
            return resolved;
        });
        String fileName = new String(compoundName[compoundName.length - 1]) + ".class";
        Path out = directory.resolve(fileName);
        String relative = packageName.isEmpty() ? fileName : packageName.replace('.', '/') + '/' + fileName;

        try {
            if (streaming) {
                // Create the parent here, on the single generating thread: a writer thread must never see a
                // directory as "already created" while another writer is still creating it (that race failed
                // real class writes with ERROR_PATH_NOT_FOUND).
                if (createdDirs.add(directory)) {
                    Files.createDirectories(directory);
                }
                try {
                    Writer writer = writers.get(nextWriter++ % writers.size());
                    writer.queue().put(new PendingWrite(out, relative, bytes));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("writer thread interrupted", interrupted);
                }
                return;
            }
            classBytes += bytes.length;
            // Compute "identical" even when writeIdentical is true: a rebuild still rewrites the file, but the
            // caller's report must be able to say how much of the output actually changed.
            long compareStart = System.nanoTime();
            boolean identical = !skipComparison && Files.isRegularFile(out) && Arrays.equals(Files.readAllBytes(out), bytes);
            compareNanos += System.nanoTime() - compareStart;
            classes++;
            if (identical) {
                unchanged++;
                if (unchangedFiles.size() < MAX_REMEMBERED) {
                    unchangedFiles.add(relative);
                }
            } else {
                changed++;
                if (changedFiles.size() < MAX_REMEMBERED) {
                    changedFiles.add(relative);
                }
            }
            long writeStart = System.nanoTime();
            try {
                if (createdDirs.add(directory)) {
                    Files.createDirectories(directory);
                }
                if (!identical || writeIdentical) {
                    Files.write(out, bytes);
                    written++;
                    log.log(Level.DEBUG, "wrote " + relative);
                } else {
                    log.log(Level.DEBUG, "unchanged " + relative);
                }
            } finally {
                writeNanos += System.nanoTime() - writeStart;
            }
            // The listener fires once the file's state is settled — written, or proven identical to what is already
            // on disk — never before and never after a failed write: the name environment's WriteRegistry bump is
            // the moment the on-disk state changed, and a sibling module's index that re-reads on seeing it must
            // never find the old bytes. A write failure leaves the previous content on disk and reports nothing.
            if (writtenListener != null) {
                writtenListener.written(binDir, relative.substring(0, relative.length() - ".class".length()), bytes);
            }
        } catch (IOException e) {
            hasErrors = true;
            errors.add("I/O error writing " + out + ": " + e.getMessage());
        }
    }

}
