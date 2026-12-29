package hr.hrg.hipster.sql.tooling.coop;

import hr.hrg.hipster.sql.tooling.options.GenerationConfig;
import hr.hrg.jcodebuddy.engine.source.SourceReader;
import hr.hrg.jcodebuddy.engine.source.TreeQueries;
import org.openrewrite.java.tree.J;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cooperative codegen for the hipster-sql generator: recognise a previous emission by <strong>shape</strong>
 * and carry the developer's own additions through it (DEC-020, DEC-021 § 6, DEC-018).
 *
 * <h3>Why this class exists</h3>
 *
 * <p>Every hipster-sql artifact is a whole generated file the developer is expected to live next to:
 * {@code <Entity>Immutable}, {@code <Entity>Update}, {@code <Entity>Builder}, {@code <Entity>Meta},
 * {@code <Entity>Visitor} and {@code AllEntitiesInPackage}. Before this pass existed, the emitters
 * rewrote those files from scratch, so any member a developer had added — a helper method, a nested
 * extension point — disappeared on the next pass, and an {@code enabled:false} header was a promise
 * the generator did not keep.</p>
 *
 * <h3>The contract (the reference's three states, plus the freeze)</h3>
 *
 * <p>This is the same mechanism {@code hipster-entity-tooling}'s {@code CooperativeCodegen}
 * implements, and the port plan (§ 9.4) chose an in-module shape check over a dependency on that
 * module: the two runtimes are separate products, and a second implementation is the signal the plan
 * reserved for a promotion decision (see {@code plans/hipster-sql-generator-followups.md} F6). The
 * engine half is shared, not duplicated: the verbatim slice comes from {@link TreeQueries#memberText}
 * — javac's line map, never a re-printed tree — exactly as the reference takes it.</p>
 *
 * <ol>
 *   <li><strong>A member the canonical emission does not contain is the developer's</strong> and is
 *       preserved verbatim, comment attached above it included, inserted before the generated
 *       type's closing brace. Deleting it is the only way back into regeneration (DEC-020 § 1).</li>
 *   <li><strong>A member the generator owns that was edited</strong> keeps the canonical body and is
 *       reported as {@code generated_member_diverged} — the direction is deliberate: silently keeping
 *       the edit would leave the file compiling against a stale shape the next time the emitter
 *       changes. The report is a one-off; the next pass has nothing to say about a healthy file.</li>
 *   <li><strong>An identical member</strong> is left alone, and a clean regeneration is byte-identical
 *       (DEC-020 § 8).</li>
 * </ol>
 *
 * <p>Above all three sits the <strong>whole-file freeze</strong>: {@code enabled:false} in the
 * DEC-021 header returns the file byte-for-byte unchanged, reported as {@code file_frozen}, and the
 * freeze outranks {@link #reconcile}'s force flag — the two say opposite things about who owns the
 * file, and a file cannot be both.</p>
 *
 * <h3>Verbatim means verbatim</h3>
 *
 * <p>Preserved members are cut out of the original file as <strong>text</strong> by the parsed
 * declaration's javac span, never re-printed: a print round-trip normalises the member's own
 * formatting, and a re-printed extension point is not the text the developer wrote. Because the
 * carry-over re-inserts exactly the slice it extracted, the preserved block is a fixed point — a
 * regeneration loop cannot erode it one pass at a time.</p>
 *
 * <h3>The recognition rule (published per DEC-020's acceptance criteria)</h3>
 *
 * <p>A block the generator previously emitted is recognised by the shape it emitted: the <em>direct</em>
 * members of the generated top-level type — nested types ({@code t:Name}), methods
 * ({@code m:name/arity}, constructors keyed by the class name {@code c:Name/arity}) and fields
 * ({@code f:name}). A member whose identity matches a canonical one is generator-owned; anything else
 * in the previous file is the developer's. A member whose <em>identity</em> changed between revisions
 * (a renamed property's getter, a different arity) does not match, so it reads as the developer's and
 * is preserved; deleting it by hand, or {@code --force}, is the documented remedy — the same contract
 * the reference publishes. No hint comment is emitted: DEC-020 permits one as a UX aid, but here it
 * would sit outside every preserved member's range and could never be stable.</p>
 */
public final class CooperativePass {

    /** The DEC-021 header blob can only live above the package declaration; the scan stays near it. */
    private static final int HEADER_SCAN_LINES = 10;

    private CooperativePass() {
    }

    /**
     * One member the generator did not emit, carried over from the file's previous revision.
     *
     * @param name   the declared simple name, used only for reporting
     * @param source the member's source text, characters and comments exactly as the developer wrote
     *               them
     */
    public record Preserved(String name, String source) {
    }

    /**
     * The text to write, plus what the reconciliation found.
     *
     * @param source      the text the caller should write; for a frozen file this is the file's own
     *                    current text, byte for byte
     * @param divergences the DEC-022 lines the reconciliation produced
     * @param frozen      whether the file was frozen and therefore left untouched
     */
    public record Reconciled(String source, List<String> divergences, boolean frozen) {
        public Reconciled {
            divergences = List.copyOf(divergences);
        }
    }

    /**
     * Reconcile the canonical emission with the file already on disk at {@code target}.
     *
     * <p>A missing file yields the canonical text: there is nothing to carry over. An unreadable
     * previous file yields the canonical text <em>and a report</em> — the safe answer is the emitted
     * text, because a partial compilation unit from an error-tolerant parse must never be the basis
     * for "nothing to preserve" (that is how a user's member gets deleted), but silence about the
     * overwrite would be worse than the overwrite itself.</p>
     *
     * @param target        the file this pass would write, or where it would write
     * @param topLevelName  the simple name of the generated top-level type in that file
     * @param canonical     the text the emitter produced this pass
     * @param force         force mode: skip reconciliation and emit the canonical text, reporting every
     *                      member that goes with it (see {@link #forceReplace})
     */
    public static Reconciled reconcile(Path target, String topLevelName, String canonical,
                                       boolean force) throws IOException {
        if (target == null || !Files.isRegularFile(target)) {
            return new Reconciled(canonical, List.of(), false);
        }
        String previousText = Files.readString(target, StandardCharsets.UTF_8);
        if (isFrozen(previousText)) {
            // The whole-file freeze: DEC-018 in the per-file form DEC-021 § 6 fixes. The text is
            // returned unchanged, so the caller's write is byte-identical — the freeze is not a round
            // trip through the generator. The check sits BEFORE force mode on purpose: `--force` means
            // "every member in this file belongs to the generator", `enabled:false` means the opposite,
            // and letting force win would rewrite exactly the files a developer marked as hand-maintained.
            // The escape hatch from the freeze is the freeze's own opt-out: set enabled:true, or delete
            // the header line.
            return new Reconciled(previousText, List.of(frozenLine(topLevelName)), true);
        }
        J.CompilationUnit previousCu = SourceReader.readSourceText(previousText);
        if (force) {
            return forceReplace(previousCu, previousText, topLevelName, canonical);
        }
        if (previousCu == null) {
            return new Reconciled(canonical,
                    List.of(unreadableLine(target, topLevelName)), false);
        }
        J.CompilationUnit canonicalCu = SourceReader.readSourceText(canonical);
        if (canonicalCu == null) {
            // The emitter's own output always parses; if it does not, that is a generator bug, and the
            // canonical text is what the caller writes either way.
            return new Reconciled(canonical, List.of(), false);
        }

        Map<String, String> canonicalMembers = membersByName(canonicalCu, topLevelName, canonical);
        Map<String, String> previousMembers = membersByName(previousCu, topLevelName, previousText);

        List<Preserved> userOwned = new ArrayList<>();
        List<String> divergences = new ArrayList<>();
        for (Map.Entry<String, String> member : previousMembers.entrySet()) {
            String canonicalMember = canonicalMembers.get(member.getKey());
            if (canonicalMember == null) {
                userOwned.add(new Preserved(groupName(member.getKey()), member.getValue()));
                continue;
            }
            if (!isSameMemberText(member.getValue(), canonicalMember)) {
                divergences.add(divergedLine(topLevelName, groupName(member.getKey())));
            }
        }

        if (userOwned.isEmpty()) {
            return new Reconciled(canonical, divergences, false);
        }
        return new Reconciled(insertBeforeFinalBrace(canonical, render(userOwned)), divergences, false);
    }

    /**
     * Force mode: emit the canonical text, and <b>report every member that goes with it</b>.
     *
     * <p>Returning the canonical text with no report would describe the code path rather than what
     * happened to the file, and the file is what the developer has. So the previous file is still
     * read, and every member present in it that the canonical text does not contain is reported as
     * {@code force_discarded_member}. The caller has already chosen to force; this does not
     * second-guess the choice, it just refuses to make it quietly.</p>
     */
    private static Reconciled forceReplace(J.CompilationUnit previousCu, String previousText,
                                           String topLevelName, String canonical) {
        List<String> discarded = new ArrayList<>();
        J.CompilationUnit canonicalCu = SourceReader.readSourceText(canonical);
        if (previousCu != null && canonicalCu != null) {
            Map<String, String> canonicalMembers = membersByName(canonicalCu, topLevelName, canonical);
            for (Map.Entry<String, String> member : membersByName(previousCu, topLevelName, previousText)
                    .entrySet()) {
                if (canonicalMembers.containsKey(member.getKey())) {
                    continue;
                }
                discarded.add("kind=force_discarded_member, location=" + topLevelName + "."
                        + groupName(member.getKey())
                        + ", cause=force mode replaced the file, and this member is not in the canonical text"
                        + ", current=the member that was in the file"
                        + ", canonical=absent"
                        + ", action=if this member was yours, copy it out before forcing again: a normal "
                        + "pass would have preserved it. Pass --force only when every member this file "
                        + "holds belongs to the generator");
            }
        }
        return new Reconciled(canonical, discarded, false);
    }

    /**
     * Whether the DEC-021 header in {@code text} sets {@code enabled:false}.
     *
     * <p>The header is the two-line {@code //} pair above the package declaration; the blob is the
     * second line, read with the pinned DEC-021 JSON5 subset ({@link GenerationConfig#json5()}). A
     * file with no header is an ordinary generated-or-hand-written file, not a frozen one, and a
     * header that fails to parse freezes nothing — the fail-safe direction, so a malformed blob can
     * never take a file under manual control by accident.</p>
     */
    public static boolean isFrozen(String text) {
        if (text == null) {
            return false;
        }
        String[] lines = text.split("\n", -1);
        int limit = Math.min(lines.length, HEADER_SCAN_LINES);
        for (int i = 0; i < limit; i++) {
            String line = lines[i].strip();
            if (!line.startsWith("//")) {
                continue;
            }
            int open = line.indexOf('{');
            if (open < 0) {
                continue;
            }
            String blob = line.substring(open).strip();
            JsonNode header;
            try {
                header = GenerationConfig.json5().readTree(blob);
            } catch (RuntimeException malformed) {
                return false;
            }
            if (header != null && header.isObject() && header.has("enabled")
                    && !header.get("enabled").asBoolean(true)) {
                return true;
            }
        }
        return false;
    }

    /** The DEC-022 line a frozen file produces: a freeze is honoured, not a problem. */
    private static String frozenLine(String topLevelName) {
        return "kind=file_frozen, location=" + topLevelName
                + ", cause=the DEC-021 header sets enabled:false, so the file is under manual control"
                + ", current=the file exactly as the developer left it"
                + ", canonical=not emitted: generation is off for this file"
                + ", action=no action; set enabled:true in the header (or delete the line) to hand the "
                + "file back to the generator";
    }

    /** The DEC-022 line an edited generator-owned member produces. */
    private static String divergedLine(String topLevelName, String memberName) {
        return "kind=generated_member_diverged, location=" + topLevelName + "." + memberName
                + ", cause=the member the generator owns was edited in the previous revision"
                + ", current=the edited body"
                + ", canonical=the emitted body"
                + ", action=the canonical body is emitted: move the edit into a method the generator "
                + "does not own, or delete the member to regenerate it";
    }

    /** The DEC-022 line an unreadable previous file produces. */
    private static String unreadableLine(Path target, String topLevelName) {
        return "kind=coop_previous_unreadable, location=" + topLevelName
                + ", cause=the file on disk at " + target
                + " could not be parsed, so no member could be recognised"
                + ", current=the file as it is"
                + ", canonical=the emitted text"
                + ", action=the canonical text is emitted; members a developer added could not be "
                + "preserved, so check the file for syntax errors and re-run";
    }

    /** The report name of a member key ({@code m:getId/0} becomes {@code getId}). */
    private static String groupName(String key) {
        String withoutKind = key.length() > 2 && key.charAt(1) == ':' ? key.substring(2) : key;
        int slash = withoutKind.indexOf('/');
        return slash < 0 ? withoutKind : withoutKind.substring(0, slash);
    }

    /**
     * A member's shape identity and its verbatim text, for the top-level type named
     * {@code topLevelName}.
     *
     * <p>Only <em>direct</em> members are considered: a nested type is a member of the generated type,
     * and its own members belong to it, not to the file's contract. A member whose span cannot be
     * located is skipped rather than given a re-printed body: the comparison is made on the
     * developer's own text, and a printed substitute would report a spurious edit for every member.</p>
     */
    private static Map<String, String> membersByName(J.CompilationUnit cu, String topLevelName, String text) {
        Map<String, String> members = new LinkedHashMap<>();
        J.ClassDeclaration type = topLevelType(cu, topLevelName);
        if (type == null) {
            return members;
        }
        for (Member member : directMembers(type)) {
            String verbatim = TreeQueries.memberText(topLevelName, member.kind(), member.name(),
                    member.parameterCount(), text);
            if (verbatim != null) {
                // First wins: two members of one name and arity are one identity here.
                members.putIfAbsent(member.key(), verbatim);
            }
        }
        return members;
    }

    /**
     * The direct members of a generated type, in declaration order, as this reconciliation sees them.
     *
     * <p>Namespaced by kind ({@code t:} type, {@code m:} method, {@code c:} constructor, {@code f:}
     * field) so a field and a method that share a name cannot collapse into one identity and let the
     * field's presence hide the method's absence. A constructor is a {@link J.MethodDeclaration} with
     * no return type — the LST has no separate constructor node — so it is recognised by
     * {@link J.MethodDeclaration#isConstructor()} and keyed by the class name. The generated classes
     * hold no enum constants and no records, so those shapes are not walked.</p>
     */
    private static List<Member> directMembers(J.ClassDeclaration type) {
        List<Member> members = new ArrayList<>();
        if (type.getBody() == null || type.getBody().getStatements() == null) {
            return members;
        }
        for (org.openrewrite.java.tree.Statement statement : type.getBody().getStatements()) {
            if (statement instanceof J.ClassDeclaration nested) {
                members.add(new Member("t:" + nested.getSimpleName(), "type", nested.getSimpleName(), 0));
                continue;
            }
            if (statement instanceof J.MethodDeclaration method) {
                int arity = TreeQueries.hasNoParameters(method) ? 0 : method.getParameters().size();
                String name = method.getSimpleName();
                members.add(method.isConstructor()
                        ? new Member("c:" + name + "/" + arity, "constructor", name, arity)
                        : new Member("m:" + name + "/" + arity, "method", name, arity));
                continue;
            }
            if (statement instanceof J.VariableDeclarations fields) {
                if (fields.getVariables() == null || fields.getVariables().isEmpty()) {
                    continue;
                }
                String name = fields.getVariables().get(0).getSimpleName();
                members.add(new Member("f:" + name, "field", name, 0));
            }
        }
        return members;
    }

    /** One direct member of a generated type: its identity, and what has to be looked up to slice it. */
    private record Member(String key, String kind, String name, int parameterCount) {
    }

    /** The top-level type named {@code topLevelName}, or {@code null}. */
    private static J.ClassDeclaration topLevelType(J.CompilationUnit cu, String topLevelName) {
        for (J.ClassDeclaration declaration : TreeQueries.topLevelTypes(cu)) {
            if (declaration.getSimpleName().equals(topLevelName)) {
                return declaration;
            }
        }
        return null;
    }

    /**
     * Whether two members of the same identity are the same member.
     *
     * <p>Line endings are normalised and surrounding whitespace trimmed: the writer's output is LF,
     * but a file checked out on Windows carries CRLF, and a difference in either is not an edit.
     * Anything past that is treated as an edit, which is the direction that reports rather than one
     * that silently keeps a stale body.</p>
     */
    private static boolean isSameMemberText(String previous, String canonical) {
        return normalizeMember(previous).equals(normalizeMember(canonical));
    }

    private static String normalizeMember(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n").strip();
    }

    /**
     * Renders preserved members as a block to be inserted inside the generated type body.
     *
     * <p>Each member is wrapped in exactly one blank line, so the shape is deterministic and a
     * re-emission over a file that already contains the block reproduces it byte for byte.</p>
     */
    private static String render(List<Preserved> preserved) {
        if (preserved.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Preserved member : preserved) {
            sb.append('\n').append(member.source()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Inserts a fragment just before the final closing brace of a generated compilation unit.
     *
     * <p>The emitters build their output as text ending in the top-level type's {@code }}. Appending
     * after that brace would put the preserved member outside the class, so the fragment goes before
     * the <em>last</em> brace — which is the top-level type's own, because a generated file has no
     * trailing content after it.</p>
     */
    private static String insertBeforeFinalBrace(String source, String fragment) {
        if (fragment.isEmpty()) {
            return source;
        }
        int index = source.lastIndexOf('}');
        if (index < 0) {
            return source + fragment;
        }
        return source.substring(0, index) + fragment + source.substring(index);
    }
}