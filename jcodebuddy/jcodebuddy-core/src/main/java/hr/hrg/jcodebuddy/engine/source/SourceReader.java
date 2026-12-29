package hr.hrg.jcodebuddy.engine.source;

import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.ParseExceptionResult;
import org.openrewrite.Parser;
import org.openrewrite.SourceFile;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.tree.J;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import hr.hrg.jcodebuddy.engine.DiagnosticSink;
import java.util.ArrayList;
import java.util.List;

/**
 * The one place the generator reads an existing source file (plan.dsflash § 8.7/3.20 and DR-7).
 *
 * <h3>Why a shared read exists at all</h3>
 * <p>JavaParser was <strong>error tolerant</strong>: for genuinely broken source it still returned a
 * <em>partial</em> compilation unit. Treating "the parse returned a result" as "the file is readable"
 * is therefore wrong in a way that is invisible — notes F-34 records the worst instance, where a
 * syntax error inside an enum's constant list produced a unit with <strong>no constants</strong>, the
 * R1 ledger planner read that as "a fresh enum", and rebuilt the constant list from the resolved
 * fields: a silent renumbering of a persisted positional array, reached by the code written to
 * prevent it.</p>
 *
 * <p>The fail-safe direction is therefore <em>always</em> "the file could not be read": preserve what
 * is on disk, emit a divergence, and let a human look. This class makes that the only way the
 * generator opens an existing file, so a new call site cannot forget the check — the {@code
 * orElse(null)} pattern it replaces had been copied into five places, each with the same latent
 * defect and only one of them (the ledger) fixed.</p>
 *
 * <h3>The Phase 6 port, and what deliberately did not change</h3>
 * <p>This class now parses with OpenRewrite instead of JavaParser. The <strong>contract is unchanged
 * on purpose</strong>: {@link Read} still distinguishes "there is no file" from "there is a file and
 * it is broken" through {@link Read#readable()} and {@link Read#unparseable()}, because that
 * distinction — not the parser — is what the five call sites depend on. Only the tree type moved,
 * from {@code com.github.javaparser.ast.CompilationUnit} to
 * {@link org.openrewrite.java.tree.J.CompilationUnit}.</p>
 *
 * <p>Two things are genuinely different, and neither is optional:</p>
 * <ol>
 *   <li><strong>Two failure channels, not one.</strong> JavaParser reported failure through a single
 *       {@code isSuccessful()} flag. OpenRewrite reports it two ways and <em>both</em> must be
 *       checked: it <em>throws</em> where JavaParser was tolerant, and a tree that is not a
 *       {@link J.CompilationUnit} means the input did not become Java at all. Checking only one
 *       silently reintroduces F-34.</li>
 *   <li><strong>The language level is not configured here.</strong> There is no
 *       {@code ParserConfiguration} to set and none is needed: the level <em>is</em> the parser
 *       artifact on the classpath ({@code rewrite-java-25}, pinned in this module's POM). That is
 *       the same {@code maven.compiler.release=25} the root POM sets, and the regression it guards is
 *       why {@link #readText} insists on a real {@link J.CompilationUnit} rather than accepting any
 *       {@code SourceFile}: a parser below the project's level could not read the generator's own
 *       output (switch expressions, records, {@code sealed}) — exactly the F-23 failure, where a
 *       JavaParser too old for {@code sealed} made five example files generate nothing, with no error
 *       at all.</li>
 * </ol>
 *
 * <p>What has no equivalent is the old {@code parser()} accessor, which handed out a live
 * {@code com.github.javaparser.JavaParser} for callers to parse snippets with. Each such caller now
 * asks this class for the tree it actually wanted; there is deliberately no replacement accessor,
 * because handing out the parser is how the single-read guarantee leaks.</p>
 */
public final class SourceReader {

    /**
     * The OpenRewrite parser for <strong>this thread</strong>, told about the project's own compiled classes.
     *
     * <p>Per thread because the javac visitor keeps state between {@code parse} calls: one shared instance is
     * what made a file that parses alone fail after thousands of parses in the index pass (measured 2026-11-27),
     * and it is also why that pass could not parse in parallel. A thread's first parse pays one classpath read;
     * after that it is reused, and {@link #resetParser()} replaces only that thread's instance.</p>
     *
     * <p>Unlike JavaParser, OpenRewrite's parser carries no language-level setting — the level comes from the
     * {@code rewrite-java-25} artifact on the classpath, which is why that dependency is pinned rather than left
     * to the parent's managed version.</p>
     *
     * <p>{@code runtimeClasspath()} rather than the default empty classpath so JDK types attribute.
     * It is <em>not</em> a source-root classpath: a type that exists only as source in this tree stays
     * unattributed, so no caller may depend on {@code getType()} being non-null.</p>
     */
    private static final ThreadLocal<JavaParser> PARSERS = ThreadLocal.withInitial(SourceReader::newParser);

    /**
     * A parser of the same kind as the shared one: same Java level, same classpath.
     *
     * <p>OpenRewrite's javac-visitor carries state between {@code parse} calls that {@code reset()} does not
     * clear (the javac {@code Symtab}/{@code Log} and the visitor's Lombok table). Measured 2026-11-27: a file
     * that parses in a fresh JVM fails with {@code NullPointerException … "node.sym" is null} after a few
     * thousand parses in one JVM — the same input, a different answer. {@link #resetParser()} gives a caller a
     * way to get a clean one without starting a process.</p>
     */
    private static JavaParser newParser() {
        return JavaParser.fromJavaVersion()
                .classpath(JavaParser.runtimeClasspath())
                .build();
    }

    /**
     * Replaces <strong>this thread's</strong> parser with a fresh one (same configuration).
     *
     * <p>The one caller is the index pass's retry: a file whose first parse failed is re-read on a clean
     * parser, because a failure after thousands of parses can be the visitor's accumulated state rather than
     * the file. A file that fails again really is unreadable. Other threads keep theirs, which is what makes a
     * parallel pass safe without a lock around parsing.</p>
     */
    public static void resetParser() {
        PARSERS.set(newParser());
    }

    /**
     * Execution context for reading something that is <em>not required to print back to itself</em>.
     *
     * <p>{@code org.openrewrite.requirePrintEqualsInput} is disabled deliberately, for the reason
     * recorded in {@code merge-syntax/java/.../ResolvedTypeReader}: it normally guards code
     * <em>generation</em>, where a tree that does not round-trip would corrupt a refactoring pass.
     * Nothing here is written back — the tree is read for its shape. Disabling it does not weaken the
     * signal that matters: text that cannot be parsed yields no {@link J.CompilationUnit} and is
     * reported as unparseable rather than silently accepted.</p>
     *
     * <p>The one caller for which this is not merely convenient is the fragment path
     * ({@link #readFragmentUnit}), where the supplied text is an expression and cannot round-trip by
     * definition. That method narrows the relaxation itself rather than relying on this context: see
     * {@link #parseFragment}.</p>
     */
    static final ExecutionContext PARSE_CONTEXT = parseContext();

    private static ExecutionContext parseContext() {
        InMemoryExecutionContext context = new InMemoryExecutionContext();
        context.putMessage("org.openrewrite.requirePrintEqualsInput", false);
        return context;
    }

    private SourceReader() {
    }

    /**
     * The outcome of reading a file: either a compilation unit that parsed cleanly, or the reason it
     * could not be read.
     *
     * <p>{@code unparseable} is a separate signal rather than a {@code null} unit because the callers
     * need to distinguish "there is no file" from "there is a file and it is broken": the first is
     * normal (a fresh generation), the second must be reported.</p>
     */
    public record Read(J.CompilationUnit unit, boolean unparseable) {

        public boolean readable() {
            return unit != null;
        }

        static Read of(J.CompilationUnit unit) {
            return new Read(unit, false);
        }

        /**
         * Not named {@code unparseable()}: a static method with a record component's name and a
         * different return type is rejected by javac ("invalid accessor method in record") � which is
         * the compiler usefully refusing to let a factory be mistaken for an accessor.
         */
        static Read ofUnparseable() {
            return new Read(null, true);
        }
    }

    /** Reads a path if it exists; a missing file is not an error and yields an empty read. */
    public static Read read(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return Read.of(null);
        }
        return readText(Files.readString(file));
    }

    /**
     * The source text without a leading UTF-8 byte-order mark, which is what a file saved by a Windows
     * editor may carry and what both halves of the read would otherwise reject.
     *
     * <h3>Why this is here rather than in a Windows-only editor's business</h3>
     * <p><strong>Measured on JDK 25</strong>, with the tree one commit before this method existed: a
     * file whose first three bytes are {@code EF BB BF} is <em>rejected by both halves</em> of the read.
     * OpenRewrite attaches no {@code ParseExceptionResult} and throws nothing, so
     * {@link #problemsIn} returns an empty list while the tree it produced is not a
     * {@link J.CompilationUnit}; javac reports a syntax error on the text with the mark
     * ({@code '\ufeff'} is not a legal token in the position the mark occupies, even though javac
     * tolerates the mark when it reads a file itself, through the file's encoding). The verdict was
     * therefore "could not be read" with <em>no</em> reason available to report.</p>
     *
     * <p>The consequence is the one this class exists to prevent, pointing the safe way round: every
     * caller treats an unreadable file as "leave it alone and report it", so a BOM'd generated file is
     * never regenerated. The R1 ledger path is the sharp case — it is exactly "the previous revision
     * kept as it is on disk" for the artifact that carries the ordinal contract.</p>
     *
     * <h3>Why stripping is the correct reading rather than a papering-over</h3>
     * <p>{@code U+FEFF} at the start of a compilation unit is a byte-order mark and nothing else: it is
     * not part of the program, every Java toolchain (javac, Eclipse, IntelliJ) ignores it, and the
     * author's intent is the source that follows. It is also <em>not</em> an identifier character, so
     * no legal program starts with it. Exactly one character is stripped, and the reversed mark
     * (U+FFFE) is deliberately <strong>not</strong> accepted: it is a Unicode noncharacter, a sign the
     * bytes were decoded with the wrong endianness, and a file that decoded that way has its characters
     * interleaved with NULs — so it fails as unreadable on its own, which is the answer wanted.</p>
     *
     * <p><strong>NUL characters are deliberately left alone</strong>, for that same reason: a text
     * carrying NULs is a UTF-16 file misread as UTF-8 or genuinely corrupt, and neither is a legal
     * program. Removing them would invent a reading for bytes nobody wrote, and "unreadable, and the
     * caller must report it" is the right answer.</p>
     *
     * <p>The mark is stripped from the <em>whole</em> text at the one entry point rather than from each
     * parsed input, so the parser and {@link JavaSyntaxCheck} cannot be asked about two different
     * strings; a second strip site would be a second place to keep in step.</p>
     */
    private static String withoutByteOrderMark(String source) {
        if (!source.isEmpty() && source.charAt(0) == '\uFEFF') {
            return source.substring(1);
        }
        return source;
    }

    /**
     * {@link #read(Path)} for a caller outside this package � the class index, which has to describe a
     * generated artifact's types by parsing the file the pass just wrote.
     *
     * <p>The record it returns is deliberately <strong>not</strong> public: a caller outside this
     * package only needs the {@link J.CompilationUnit}, and widening the record's visibility would
     * invite a second reader to depend on the {@code unparseable} flag's exact meaning.</p>
     *
     * @return the parsed unit, or {@code null} when the file is absent or could not be read cleanly
     */
    public static J.CompilationUnit readUnit(Path file) throws IOException {
        Read read = read(file);
        return read.readable() ? read.unit() : null;
    }

    /**
     * {@link #readText(String)} for a caller outside this package: the parsed unit, or {@code null}
     * when the text could not be read cleanly.
     */
    public static J.CompilationUnit readSourceText(String source) {
        Read read = readText(source);
        return read.readable() ? read.unit() : null;
    }


    /**
     * Parses source text, distinguishing a clean parse from a partial one.
     *
     * <p>The old implementation existed to use JavaParser's {@code isSuccessful()} rather than
     * {@code getResult().isPresent()}. OpenRewrite has no such flag, so the equivalent question is
     * asked in the two places it can be answered: did the parse throw, and is the result actually a
     * Java compilation unit.</p>
     *
     * <p>The text is normalised once, before any parse, by {@link #withoutByteOrderMark}: the parser
     * and the javac guard must see the <em>same</em> characters, or the guard answers a question about
     * text nobody parsed.</p>
     */
    public static Read readText(String source) {
        return readText(source, true);
    }

    /**
     * {@link #readText(String)} with the javac syntax check optional.
     *
     * <p>{@code checkSyntax=false} trusts OpenRewrite''s tree. It exists for a measurement pass that trades the
     * F-34 guard for speed, never for a generator: OpenRewrite <em>recovers</em> from some syntax errors and
     * returns a well-formed tree with no marker, so without javac a file with a broken declaration can be read as
     * a complete one and its types silently go missing. The caller that disables it must say so in its output.
     */
    public static Read readText(String source, boolean checkSyntax) {
        if (source == null) {
            return Read.ofUnparseable();
        }
        source = withoutByteOrderMark(source);
        ParseOutcome outcome = parse(source);
        // A parse failure is one of three things, and checking only the first two silently
        // reintroduces F-34 — that is a measured finding, not a precaution:
        //
        //   1. the parser threw (it does throw for some inputs);
        //   2. it attached a ParseExceptionResult marker;
        //   3. it *recovered*: it returned a well-formed J.CompilationUnit for source with a
        //      syntax error in it, with no throw and no marker.
        //
        // Case 3 is the one OpenRewrite adds over JavaParser, and it is invisible from the
        // tree: verified on F-34's own fixture (`id(java.lang.Long.class;` inside an enum),
        // which yields exactly one well-formed enum and an empty marker list. So the
        // question the old isSuccessful() call answered has to be asked of something that
        // still knows the difference — see JavaSyntaxCheck.
        if (!outcome.failures().isEmpty()) {
            return Read.ofUnparseable();
        }
        for (SourceFile sourceFile : outcome.files()) {
            if (sourceFile instanceof J.CompilationUnit unit) {
                return !checkSyntax || JavaSyntaxCheck.isSyntacticallyValid(source)
                        ? Read.of(unit) : Read.ofUnparseable();
            }
        }
        // Nothing parsed, or nothing that is Java: "could not be read", never "empty file".
        return Read.ofUnparseable();
    }

    /**
     * The parse failures for {@code source}, or an empty list when it read cleanly.
     *
     * <p>Exists so a caller that wants the parser's own words can have them, without being handed the
     * parser itself. The messages are the {@link ParseExceptionResult} markers OpenRewrite attaches to
     * a failed tree, plus the exception message when the parse threw.</p>
     *
     * <p><strong>Public</strong> because reporting "why" is a real caller need rather than a debugging
     * aid: {@code devrig}'s validation reports a file it could not read, and a report line
     * that says only "unreadable" sends a reader to inspect a file the parser may already have described.
     * The list can still be empty for source that {@link #readText(String)} rejects — the recovered-syntax
     * case § 1.1 of {@code MIGRATION-CAVEATS.md} records, where the parser succeeds and javac is the only
     * witness — so a caller must treat "readable" as the verdict and these messages as detail.</p>
     */
    public static List<String> problemsIn(String source) {
        if (source == null) {
            return List.of("the source was null");
        }
        ParseOutcome outcome = parse(source);
        List<String> problems = new ArrayList<>(outcome.failures());
        if (problems.isEmpty()) {
            for (SourceFile sourceFile : outcome.files()) {
                if (!(sourceFile instanceof J.CompilationUnit)) {
                    problems.add("the source did not parse as a Java compilation unit");
                }
            }
        }
        if (problems.isEmpty() && outcome.files().isEmpty()) {
            problems.add("the source produced no parse result");
        }
        return problems;
    }

    /**
     * What one parse produced: the trees it yielded, and the failures it reported.
     *
     * <p>One parse, not two — {@link #readText} and {@link #problemsIn} both ask "did this read
     * cleanly", and asking it twice by parsing twice was a real defect in the first draft of this
     * port.</p>
     */
    private record ParseOutcome(List<SourceFile> files, List<String> failures) {
    }

    /**
     * Parse {@code source} into whatever OpenRewrite produced, capturing rather than propagating the
     * throw.
     *
     * <p>The throw is captured <em>here</em> rather than at each call site because OpenRewrite throws
     * where JavaParser was tolerant, and every caller needs the same translation: a throw is a read
     * failure, not a crash. The message is kept so {@link #problemsIn} can report the parser's own
     * words.</p>
     *
     * <p>A parser caches the sources it has parsed and refuses a second set declaring the same fully
     * qualified names, so this shared instance is safe only because each call is self-contained and no
     * caller relies on cross-call attribution. A caller that needs several revisions of the
     * <em>same</em> file to attribute must build its own parser, as
     * {@code merge-syntax/java/.../ResolvedTypeReader} does.</p>
     */
    private static ParseOutcome parse(String source) {
        return parse(source, PARSE_CONTEXT);
    }

    private static ParseOutcome parse(String source, ExecutionContext context) {
        String text = source == null ? "" : source;
        JavaParser parser = PARSERS.get();
        Path inputPath = parser.sourcePathFromSourceText(Path.of("SourceReader.java"), text);
        try {
            List<SourceFile> files = parser.parseInputs(
                    List.of(input(inputPath, text)), null, context).toList();
            List<String> failures = new ArrayList<>();
            for (SourceFile sourceFile : files) {
                sourceFile.getMarkers().findAll(ParseExceptionResult.class).forEach(marker ->
                        failures.add(marker.getExceptionType() + ": " + marker.getMessage()));
            }
            return new ParseOutcome(files, failures);
        } catch (RuntimeException e) {
            return new ParseOutcome(List.of(), List.of(describe(e)));
        } finally {
            // A parser caches the sources it has parsed and refuses a second set declaring
            // the same fully qualified names ("Call reset() on JavaParser before parsing
            // another set of source files that have some of the same fully qualified
            // names"). This reader is called once per file *and* once per re-read of the
            // same file, which is exactly that case — without the reset, the second read of
            // any type fails and every generator sees "unparseable" for its own previous
            // output. merge-syntax/java/.../ResolvedTypeReader hit the same wall and chose a fresh
            // parser per read; resetting is the cheaper equivalent for a shared instance.
            parser.reset();
        }
    }

    private static String describe(RuntimeException e) {
        String message = e.getMessage();
        return e.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static Parser.Input input(Path path, String source) {
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        return new Parser.Input(path, () -> new ByteArrayInputStream(bytes));
    }

    /**
     * Reads an expression or type fragment such as {@code new Class<?>[0]}.
     *
     * <p>Replaces the old {@code SourceReader.parser().parseExpression(source)} escape hatch, which is
     * the only reason the parser accessor existed. OpenRewrite has no standalone expression parser, so
     * the fragment is wrapped in the smallest compilation unit that can hold it and read back out;
     * {@link #readFragment} does the extraction and documents how.</p>
     *
     * <p>Kept package-private and deliberately narrow: it returns the whole wrapper unit rather than
     * guessing which node the caller wanted, so the extraction stays at the call site where the
     * expected shape is known.</p>
     *
     * @return the wrapper unit, never {@code null}
     * @throws IllegalArgumentException if the fragment does not parse
     */
    public static J.CompilationUnit readFragmentUnit(String fragment) {
        // The wrapper must itself be print-idempotent (it is ordinary Java), so the
        // relaxed context is not needed for correctness here — only for the fact that
        // a *caller* may pass a fragment whose formatting the printer would normalise.
        ParseOutcome outcome = parse(fragmentWrapper(fragment));
        for (SourceFile sourceFile : outcome.files()) {
            if (sourceFile instanceof J.CompilationUnit unit) {
                return unit;
            }
        }
        throw new IllegalArgumentException(
                "unable to parse expression fragment: " + fragment
                        + (outcome.failures().isEmpty() ? "" : " (" + String.join("; ", outcome.failures()) + ")"));
    }

    /**
     * The compilation unit that holds one expression fragment.
     *
     * <p>A static field initialiser rather than a method body, because the generator parses
     * <em>expressions</em> and an initialiser is the shortest context that accepts any expression
     * without also requiring a return type or a statement terminator.</p>
     */
    private static String fragmentWrapper(String fragment) {
        return "class $Fragment { Object $value = " + fragment + "; }";
    }

    /**
     * Reports the fail-safe decision for a file that could not be read.
     *
     * <p>The message names what was <em>not</em> done, because that is the consequence a reader has to
     * act on: a pass over an unreadable file must not look like a pass over a fresh one.</p>
     */
    public static void reportUnparseable(DiagnosticSink divergences, String kind, String location,
                                  String cause, String notDone) {
        if (divergences == null) {
            return;
        }
        divergences.report(kind, location, cause, "unparseable source",
                "the previous revision kept as it is on disk",
                "inspect the file by hand: this pass did NOT " + notDone);
    }
}
