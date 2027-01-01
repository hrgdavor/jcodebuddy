// {@link com.codebuddy.merge.ConflictFixtures} Shared sample conflicts used by the tests.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * One place that defines a representative conflict for every
 * {@link ConflictType}, so resolver tests describe behaviour instead of
 * copy-pasting sample code.
 *
 * <p>Each sample is a realistic minimum: enough structure for the resolver's
 * parsing to engage, and shaped so that the two branches genuinely disagree.
 *
 * <h2>The samples are documentation fixtures too</h2>
 *
 * <p>Every sample lives in a named {@code //#region <type>-sample} block as
 * three constants - base, branch 1 (ours), branch 2 (theirs). The resolver
 * documentation under {@code docs/resolvers/} includes those regions verbatim
 * through the repository's example-injection markers
 * ({@code npm run inject:examples} from the repository root, backed by the
 * published {@code @hrg/inject-examples} package — the reference implementation
 * of section searching), and {@code npm run check:examples} fails when a
 * rendered example and the fixture here disagree. Editing a string below
 * therefore edits the documentation example with it; there is no second copy to
 * forget.
 */
final class ConflictFixtures {

    static final String FILE = "src/main/java/com/example/PaymentProcessor.java";

    //#region import-add-sample
    static final String IMPORT_ADD_BASE = "import java.util.List;";
    static final String IMPORT_ADD_BRANCH1 = "import java.util.List;\nimport java.math.BigDecimal;";
    static final String IMPORT_ADD_BRANCH2 = "import java.util.List;\nimport java.time.Instant;";
    //#endregion

    //#region comment-add-sample
    static final String COMMENT_ADD_BASE = "int total = 0;";
    static final String COMMENT_ADD_BRANCH1 = "// branch 1 explains the running total\nint total = 0;";
    static final String COMMENT_ADD_BRANCH2 = "// branch 2 records the currency\nint total = 0;";
    //#endregion

    //#region constant-add-sample
    static final String CONSTANT_ADD_BASE = "static final int MAX_RETRIES = 3;";
    static final String CONSTANT_ADD_BRANCH1 = "static final int MAX_RETRIES = 3;\nstatic final int TIMEOUT_MS = 500;";
    static final String CONSTANT_ADD_BRANCH2 = "static final int MAX_RETRIES = 3;\nstatic final int RETRY_DELAY_MS = 250;";
    //#endregion

    //#region method-body-change-sample
    static final String METHOD_BODY_CHANGE_BASE = "int total = 0;\nreturn total;";
    static final String METHOD_BODY_CHANGE_BRANCH1 = "int total = 0;\ntotal += 1;\nreturn total;";
    static final String METHOD_BODY_CHANGE_BRANCH2 = "int total = 0;\ntotal *= 2;\nreturn total;";
    //#endregion

    //#region condition-change-sample
    static final String CONDITION_CHANGE_BASE = "if (amount > 0 && amount < LIMIT) { charge(); }";
    static final String CONDITION_CHANGE_BRANCH1 = "if (amount > 0 && amount < LIMIT && !expired) { charge(); }";
    static final String CONDITION_CHANGE_BRANCH2 = "if (amount > 0 && amount < LIMIT && !refunded) { charge(); }";
    //#endregion

    //#region try-catch-wrap-sample
    static final String TRY_CATCH_WRAP_BASE = "int total = 0;\nreturn total;";
    static final String TRY_CATCH_WRAP_BRANCH1 = "try {\n    int total = 0;\n    return total;\n} catch (RuntimeException e) {\n    throw e;\n}";
    static final String TRY_CATCH_WRAP_BRANCH2 = "int total = 0;\ntotal += 1;\nreturn total;";
    //#endregion

    //#region variable-rename-sample
    static final String VARIABLE_RENAME_BASE = "int order = 1;";
    static final String VARIABLE_RENAME_BRANCH1 = "int purchase = 1;";
    static final String VARIABLE_RENAME_BRANCH2 = "int invoice = 1;";
    //#endregion

    //#region method-rename-sample
    static final String METHOD_RENAME_BASE = "void computeTotal() { }";
    static final String METHOD_RENAME_BRANCH1 = "void chargeTotal() { }";
    static final String METHOD_RENAME_BRANCH2 = "void invoiceTotal() { }";
    //#endregion

    //#region type-change-sample
    static final String TYPE_CHANGE_BASE = "int count = 0;";
    static final String TYPE_CHANGE_BRANCH1 = "long count = 0;";
    static final String TYPE_CHANGE_BRANCH2 = "double count = 0;";
    //#endregion

    //#region package-change-sample
    static final String PACKAGE_CHANGE_BASE = "package com.example.payments;";
    static final String PACKAGE_CHANGE_BRANCH1 = "package com.example.billing;";
    static final String PACKAGE_CHANGE_BRANCH2 = "package com.example.ledger;";
    //#endregion

    //#region overload-add-sample
    static final String OVERLOAD_ADD_BASE = "void process() { }";
    static final String OVERLOAD_ADD_BRANCH1 = "void process() { }\nvoid process(String id) { }";
    static final String OVERLOAD_ADD_BRANCH2 = "void process() { }\nvoid process(String id, boolean force) { }";
    //#endregion

    //#region structural-change-sample
    static final String STRUCTURAL_CHANGE_BASE = "void process() { audit(); }\nvoid audit() { }";
    static final String STRUCTURAL_CHANGE_BRANCH1 = "void process() { audit(); charge(); }\nvoid audit() { }";
    static final String STRUCTURAL_CHANGE_BRANCH2 = "void process() { audit(); refund(); }\nvoid audit() { }";
    //#endregion

    //#region api-incompatibility-sample
    static final String API_INCOMPATIBILITY_BASE = "public void process() throws IOException { }";
    static final String API_INCOMPATIBILITY_BRANCH1 = "public int process() { }";
    static final String API_INCOMPATIBILITY_BRANCH2 = "public long process() { }";
    //#endregion

    //#region member-add-sample
    static final String MEMBER_ADD_BASE = "void audit() { log.write(); }";
    static final String MEMBER_ADD_BRANCH1 = "void audit() { log.write(); }\nvoid charge() { ledger.debit(); }";
    static final String MEMBER_ADD_BRANCH2 = "void audit() { log.write(); }\nvoid refund() { ledger.credit(); }";
    //#endregion

    //#region param-add-sample
    // The ask of 2026-12-28's own block, default-style: no base section, one insertion before the
    // shared parameter on each side. The base fixture is the empty string — the shape's base is
    // inferred from the lines both sides kept, and an empty fixture says exactly that.
    static final String PARAM_ADD_BASE = "";
    static final String PARAM_ADD_BRANCH1 = "PolicyA policyA,\nPolicyB policyB){";
    static final String PARAM_ADD_BRANCH2 = "PolicyB policyB,\nPolicyC policyC){";
    //#endregion

    //#region statement-add-sample
    // The ask of 2026-12-28's own block, default-style: no base section, one statement line added on
    // each side at the same spot (DispatchModule's conf.add pair — "two different method calls in the
    // same place as siblings").
    static final String STATEMENT_ADD_BASE = "";
    static final String STATEMENT_ADD_BRANCH1 = "        conf.add(\"alpha\", policyA);";
    static final String STATEMENT_ADD_BRANCH2 = "        conf.add(\"beta\", policyC);";
    //#endregion

    //#region arg-add-statement-insert-sample
    // The granularity-collision shape, under neutral names: the anchor line is a map-building call's
    // last argument line, and the two sides diverge at different granularities of that one statement —
    // branch 1 appends complete statements after the call's close, branch 2 adds an entry inside the
    // call, moving the close onto its own new line. The line merge cuts one hunk mid-statement; the
    // composition is forced (entry lines inside, statements after).
    static final String ARG_ADD_STATEMENT_INSERT_BASE = "\t\t\"alpha\", data.alpha());";
    static final String ARG_ADD_STATEMENT_INSERT_BRANCH1 = ARG_ADD_STATEMENT_INSERT_BASE
        + "\n\t\tif (flag) out.put(\"extra\", data.extra());\n\t\treturn out;";
    static final String ARG_ADD_STATEMENT_INSERT_BRANCH2 = "\t\t\"alpha\", data.alpha(),\n\t\t\"beta\", data.beta());";
    //#endregion

    //#region statement-edit-sibling-insert-sample
    // The position-collision shape, under neutral names: the anchor line is one call statement, and
    // the two sides diverge at different positions of it — branch 1 rewrites the receiver chain in
    // place (same call, same argument text), branch 2 keeps the line and inserts one complete
    // statement after it, before the shared tail. The line merge cuts one hunk over both; the
    // composition is forced (edited line, insertions, tail once).
    static final String STATEMENT_EDIT_SIBLING_INSERT_BASE = "\t\tservice.update(task);\n\t}";
    static final String STATEMENT_EDIT_SIBLING_INSERT_BRANCH1 = "\t\tservice.audit().update(task);\n\t}";
    static final String STATEMENT_EDIT_SIBLING_INSERT_BRANCH2 = "\t\tservice.update(task);\n\t\twriteAudit(task);\n\t}";
    //#endregion

    //#region delete-vs-keep-sample
    // The removal-vs-keep shape, under neutral names: the merge base carried this member, one branch
    // removed it here (possibly moving it to another class) and the other kept it verbatim. The
    // block's sides read as ONE_SIDE_ADD's posture - one empty side, one full side - and detection,
    // which never sees the base file, names it that way; the base file is what proves the removal,
    // and only the run that probes the repository holds it, so the run retypes the block.
    static final String DELETE_VS_KEEP_BASE = "";
    static final String DELETE_VS_KEEP_BRANCH1 = "";
    static final String DELETE_VS_KEEP_BRANCH2 = "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}";
    //#endregion

    //#region one-side-add-sample
    // The shape of the 2026-12-28 one-sided-insertion merge, synthesized in miniature (no
    // proprietary code): the HEAD side of the block
    // is EMPTY — that branch changed no structure here — and DEV inserted one complete method at
    // the same point, before canPing() ("a method was simply added, nothing fancy"). The base
    // fixture is the empty string: the shape's base is the lines the two sides share, and an empty
    // fixture says exactly that.
    static final String ONE_SIDE_ADD_BASE = "";
    static final String ONE_SIDE_ADD_BRANCH1 = "";
    static final String ONE_SIDE_ADD_BRANCH2 = "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}\n";
    //#endregion

    private ConflictFixtures() {
    }

    /**
     * A representative conflict of the given type, anchored to {@link #FILE}.
     */
    static Conflict sample(ConflictType type) {
        return new Conflict(type, FILE, describe(type), baseCode(type),
            branch1Code(type), branch2Code(type));
    }

    /**
     * A short human description, used as the conflict's description.
     */
    static String describe(ConflictType type) {
        return switch (type) {
            case IMPORT_ADD -> "both branches added an import";
            case COMMENT_ADD -> "both branches added documentation";
            case CONSTANT_ADD -> "both branches added constants";
            case METHOD_BODY_CHANGE -> "both branches edited the same method";
            case CONDITION_CHANGE -> "both branches changed an if condition differently";
            case TRY_CATCH_WRAP -> "one branch wrapped the block in try/catch while the other changed inside it";
            case VARIABLE_RENAME -> "the same declaration was renamed differently";
            case METHOD_RENAME -> "the same method was renamed differently";
            case TYPE_CHANGE -> "the declared type differs between branches";
            case PACKAGE_CHANGE -> "the class was moved to a different package";
            case OVERLOAD_ADD -> "both branches added a method with the same name";
            case STRUCTURAL_CHANGE -> "both branches restructured the same member";
            case API_INCOMPATIBILITY -> "the public contract differs";
            case MEMBER_ADD -> "both branches added a distinct member";
            case PARAM_ADD -> "both branches added a parameter to the same signature";
            case STATEMENT_ADD -> "both branches added a different statement at the same spot";
            case ARG_ADD_STATEMENT_INSERT -> "one branch added argument entries while the other inserted statements after the same call";
            case STATEMENT_EDIT_SIBLING_INSERT -> "one branch rewrote a call's receiver chain while the other inserted statements after the same call";
            case ONE_SIDE_ADD -> "one branch inserted complete content at the spot the other left alone";
            case DELETE_VS_KEEP -> "the merge base carried this content and one branch removed it here while the other kept it";
            // Named by plan step 4.19's decision (2026-10-09): the case that used to carry a null type. It is what
            // remains when detection finds nothing, which is why it is described rather than detected.
            case UNCLASSIFIED_TEXT -> "the sides differ and no detector recognised the block";
        };
    }

    static String baseCode(ConflictType type) {
        return switch (type) {
            // No fixture base exists for the unclassified case, and the throw is the honest answer rather than an
            // empty string: it is not a DETECTED type (it is what is left when detection finds nothing), so a test that
            // asks for its base has asked the wrong question and should be told so.
            case UNCLASSIFIED_TEXT -> throw new IllegalArgumentException(
                "UNCLASSIFIED_TEXT is not a detected type: it is what remains when detection finds nothing, so it has "
                    + "no fixture base");
            case IMPORT_ADD -> IMPORT_ADD_BASE;
            case COMMENT_ADD -> COMMENT_ADD_BASE;
            case CONSTANT_ADD -> CONSTANT_ADD_BASE;
            case METHOD_BODY_CHANGE -> METHOD_BODY_CHANGE_BASE;
            case CONDITION_CHANGE -> CONDITION_CHANGE_BASE;
            case TRY_CATCH_WRAP -> TRY_CATCH_WRAP_BASE;
            case VARIABLE_RENAME -> VARIABLE_RENAME_BASE;
            case METHOD_RENAME -> METHOD_RENAME_BASE;
            case TYPE_CHANGE -> TYPE_CHANGE_BASE;
            case PACKAGE_CHANGE -> PACKAGE_CHANGE_BASE;
            case OVERLOAD_ADD -> OVERLOAD_ADD_BASE;
            case STRUCTURAL_CHANGE -> STRUCTURAL_CHANGE_BASE;
            case API_INCOMPATIBILITY -> API_INCOMPATIBILITY_BASE;
            case MEMBER_ADD -> MEMBER_ADD_BASE;
            case PARAM_ADD -> PARAM_ADD_BASE;
            case STATEMENT_ADD -> STATEMENT_ADD_BASE;
            case ARG_ADD_STATEMENT_INSERT -> ARG_ADD_STATEMENT_INSERT_BASE;
            case STATEMENT_EDIT_SIBLING_INSERT -> STATEMENT_EDIT_SIBLING_INSERT_BASE;
            case ONE_SIDE_ADD -> ONE_SIDE_ADD_BASE;
            case DELETE_VS_KEEP -> DELETE_VS_KEEP_BASE;
        };
    }

    static String branch1Code(ConflictType type) {
        return switch (type) {
            case UNCLASSIFIED_TEXT -> throw new IllegalArgumentException(
                "UNCLASSIFIED_TEXT is not a detected type: it is what remains when detection finds nothing, so it has "
                    + "no branch-1 fixture");
            case IMPORT_ADD -> IMPORT_ADD_BRANCH1;
            case COMMENT_ADD -> COMMENT_ADD_BRANCH1;
            case CONSTANT_ADD -> CONSTANT_ADD_BRANCH1;
            case METHOD_BODY_CHANGE -> METHOD_BODY_CHANGE_BRANCH1;
            case CONDITION_CHANGE -> CONDITION_CHANGE_BRANCH1;
            case TRY_CATCH_WRAP -> TRY_CATCH_WRAP_BRANCH1;
            case VARIABLE_RENAME -> VARIABLE_RENAME_BRANCH1;
            case METHOD_RENAME -> METHOD_RENAME_BRANCH1;
            case TYPE_CHANGE -> TYPE_CHANGE_BRANCH1;
            case PACKAGE_CHANGE -> PACKAGE_CHANGE_BRANCH1;
            case OVERLOAD_ADD -> OVERLOAD_ADD_BRANCH1;
            case STRUCTURAL_CHANGE -> STRUCTURAL_CHANGE_BRANCH1;
            case API_INCOMPATIBILITY -> API_INCOMPATIBILITY_BRANCH1;
            case MEMBER_ADD -> MEMBER_ADD_BRANCH1;
            case PARAM_ADD -> PARAM_ADD_BRANCH1;
            case STATEMENT_ADD -> STATEMENT_ADD_BRANCH1;
            case ARG_ADD_STATEMENT_INSERT -> ARG_ADD_STATEMENT_INSERT_BRANCH1;
            case STATEMENT_EDIT_SIBLING_INSERT -> STATEMENT_EDIT_SIBLING_INSERT_BRANCH1;
            case ONE_SIDE_ADD -> ONE_SIDE_ADD_BRANCH1;
            case DELETE_VS_KEEP -> DELETE_VS_KEEP_BRANCH1;
        };
    }

    static String branch2Code(ConflictType type) {
        return switch (type) {
            case UNCLASSIFIED_TEXT -> throw new IllegalArgumentException(
                "UNCLASSIFIED_TEXT is not a detected type: it is what remains when detection finds nothing, so it has "
                    + "no branch-2 fixture");
            case IMPORT_ADD -> IMPORT_ADD_BRANCH2;
            case COMMENT_ADD -> COMMENT_ADD_BRANCH2;
            case CONSTANT_ADD -> CONSTANT_ADD_BRANCH2;
            case METHOD_BODY_CHANGE -> METHOD_BODY_CHANGE_BRANCH2;
            case CONDITION_CHANGE -> CONDITION_CHANGE_BRANCH2;
            case TRY_CATCH_WRAP -> TRY_CATCH_WRAP_BRANCH2;
            case VARIABLE_RENAME -> VARIABLE_RENAME_BRANCH2;
            case METHOD_RENAME -> METHOD_RENAME_BRANCH2;
            case TYPE_CHANGE -> TYPE_CHANGE_BRANCH2;
            case PACKAGE_CHANGE -> PACKAGE_CHANGE_BRANCH2;
            case OVERLOAD_ADD -> OVERLOAD_ADD_BRANCH2;
            case STRUCTURAL_CHANGE -> STRUCTURAL_CHANGE_BRANCH2;
            case API_INCOMPATIBILITY -> API_INCOMPATIBILITY_BRANCH2;
            case MEMBER_ADD -> MEMBER_ADD_BRANCH2;
            case PARAM_ADD -> PARAM_ADD_BRANCH2;
            case STATEMENT_ADD -> STATEMENT_ADD_BRANCH2;
            case ARG_ADD_STATEMENT_INSERT -> ARG_ADD_STATEMENT_INSERT_BRANCH2;
            case STATEMENT_EDIT_SIBLING_INSERT -> STATEMENT_EDIT_SIBLING_INSERT_BRANCH2;
            case ONE_SIDE_ADD -> ONE_SIDE_ADD_BRANCH2;
            case DELETE_VS_KEEP -> DELETE_VS_KEEP_BRANCH2;
        };
    }
}
