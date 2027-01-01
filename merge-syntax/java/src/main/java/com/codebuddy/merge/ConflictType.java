// {@link com.codebuddy.merge.ConflictType} Enumerates conflict types and how each is handled.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

/**
 * The kinds of merge conflict this module understands.
 *
 * Each constant declares how much trust an automatic answer deserves. That
 * classification drives {@link ConflictResolution.ResolutionKind} and lets the
 * orchestrator report honestly how much of a merge it handled versus how much a
 * reviewer still has to look at.
 */
public enum ConflictType {

    /**
     * The sides differ and no detector claimed the block — the case that used to carry a {@code null} type.
     *
     * <p>Naming it is the maintainer's decision of 2026-10-09 (plan step 4.19), and the reason is what a null could not
     * do: it meant "unknown", "not asked" and "no tier reached it" at once, so nothing could select these blocks and no
     * report could print what they were. The block is still handed to a human ({@link Handling#MANUAL}) — naming it
     * promotes it into the classification, it does not make it resolvable — and the name says which tier was reached
     * last and declined, so a reader learns what is left rather than being told that nothing happened.</p>
     */
    UNCLASSIFIED_TEXT(Handling.MANUAL),

    /**
     * Both branches add imports. Additive, so the union is correct.
     * Auto-resolvable.
     */
    IMPORT_ADD(Handling.AUTO),

    /**
     * Both branches add comments or documentation. Additive.
     * Auto-resolvable.
     */
    COMMENT_ADD(Handling.AUTO),

    /**
     * Both branches add constants or enum members. Additive while the names are
     * distinct; a name collision escalates to review.
     */
    CONSTANT_ADD(Handling.AUTO),

    /**
     * Both branches change the body of the same method. Only deterministic,
     * non-overlapping edits can be combined automatically.
     */
    METHOD_BODY_CHANGE(Handling.REVIEW),

    /**
     * Both branches changed the same {@code if} condition in different ways — a term added on one
     * side and a different term added on the other, or a term removed where the other side kept or
     * changed it. A condition change decides <em>when</em> code runs, and the union of two
     * refinements is a judgement about intent rather than a function of the two inputs, so this is
     * always {@link Handling#MANUAL} under the inherited boundary
     * ({@code DESIGN_NEVER_AUTO_RESOLVED.md}): the conflict is named precisely — which terms moved,
     * on which side — and a human decides.
     *
     * <p>Distinct from note 6's {@code ()} sub-case: a condition wrapped in extra parentheses is
     * formatting, semantically neutral, and is normalized during comparison, so it never reaches
     * this type and never fires a conflict at all.
     */
    CONDITION_CHANGE(Handling.MANUAL),

    /**
     * One branch wrapped a block in {@code try}/{@code catch} while the other branch edited inside
     * the same block. The wrap changes what happens to an exception thrown inside, so the merged
     * answer is never mechanical: when the inner edit is disjoint from the wrap and the catch only
     * rethrows, the composition (the wrap with the inner change applied) is a function of its
     * inputs and is offered as {@link Handling#REVIEW} — a human confirming; overlapping edits, or
     * a catch that handles the exception, are a behaviour change and are described precisely and
     * handed to a human, never merged silently (the inherited boundary,
     * {@code DESIGN_NEVER_AUTO_RESOLVED.md}, and note 2 of the quality plan).
     */
    TRY_CATCH_WRAP(Handling.REVIEW),

    /**
     * The same declaration was renamed differently on each branch. A choice,
     * not a fact, so it needs a decision - and is worth remembering.
     */
    VARIABLE_RENAME(Handling.STICKY),

    /**
     * The same method was renamed differently on each branch. A choice, not a
     * fact, exactly as {@link #VARIABLE_RENAME} argues — and worth remembering
     * the same way: the reviewer's pick is recorded and replayed on later
     * base-branch updates.
     *
     * <p>Distinct from {@link #OVERLOAD_ADD}, which is two branches adding a
     * method with the <em>same</em> name under different parameter lists. A
     * rename keeps the parameter list and changes the name, on both sides, in
     * different directions; the overload-vs-rename line is the parameter list.
     */
    METHOD_RENAME(Handling.STICKY),

    /**
     * The declared type of the same declaration differs. Widening is safe;
     * anything else needs review.
     */
    TYPE_CHANGE(Handling.REVIEW),

    /**
     * The class was moved to a different package on each branch. A choice that
     * must stay consistent, so it is worth remembering.
     */
    PACKAGE_CHANGE(Handling.STICKY),

    /**
     * Both branches add a method with the same name. Distinct parameter lists
     * are overloads and coexist; identical ones collide.
     */
    OVERLOAD_ADD(Handling.AUTO),

    /**
     * Structural change such as adding or removing a whole member in
     * incompatible ways. Always reviewed by a human.
     */
    STRUCTURAL_CHANGE(Handling.MANUAL),

    /**
     * A change to a public contract that may break callers. Always reviewed by
     * a human.
     */
    API_INCOMPATIBILITY(Handling.MANUAL),

    /**
     * Both branches added a <em>distinct</em> member in the same place: a member the base did not
     * declare, which the other branch's addition does not collide with. Additive, so the union of the
     * two sides is the answer.
     *
     * <p>Distinct from {@link #OVERLOAD_ADD}, which is two branches adding a method with the
     * <em>same</em> name — there the parameter lists are the question and identical ones collide.
     * Here nothing collides, so the union is safe, and the only thing that could go wrong is
     * resurrecting a member one branch deliberately removed. That is why the detector requires a base
     * side: without one, "both branches added it" cannot be told from "one branch added it and the
     * other deleted it".
     *
     * <p>The members recognised today are those
     * {@link DeclarationScanner#memberSignatures(String)} sees — methods, by name and parameter list.
     * Two branches adding distinct <em>fields</em> in the same place is still the structural
     * residual's business, and stays a human's.
     */
    MEMBER_ADD(Handling.AUTO),

    /**
     * Both branches added a <em>distinct parameter</em> to the same method signature: ours inserted one
     * parameter before a shared one, theirs inserted a different parameter after it, and the union of
     * the two additions is the answer (the ask of 2026-12-28, the {@code DispatchModule.contribute} merge).
     *
     * <p>Additive like {@link #MEMBER_ADD}, but the region is a parameter list rather than a member
     * declaration, and the two additions interact through <em>order</em>: parameter order is part of
     * the signature, and every call site passes arguments positionally. So the shape question is
     * stricter — each side must be the base parameter list plus its own insertion (pure insertion, no
     * removal or rewrite), and the inserted parameter names must not collide with each other or with
     * the base's. The ordering the union renders is the one each side's own text carries; when both
     * sides insert at the same position the order is ours-then-theirs, deterministically, and the
     * call-site merge uses the same rule so signature and arguments stay aligned.
     *
     * <p><b>The base may be inferred.</b> A default-style merge carries no base section, and this is
     * the shape most often met there: the lines both sides kept ARE the base's parameter list, and
     * each side's remainder is its insertion. The inference is sound for exactly the pure-insertion
     * shape this type requires; what it cannot tell — "theirs added it" from "ours deleted it" — is
     * why the answer is offered as a {@link Handling#REVIEW} suggestion with each side's addition
     * shown, never applied on its own.
     *
     * <p>Distinct from {@link #OVERLOAD_ADD} (two branches adding whole methods under the same name)
     * and from {@link #API_INCOMPATIBILITY} (a contract change that may break callers): here the
     * contract grew on both sides, the callers are found by name without a classpath
     * ({@link ParamAddCallSites}), and their arguments are merged the same way the signature is.
     */
    PARAM_ADD(Handling.REVIEW),

    /**
     * Both branches added <em>different statements</em> at the same spot — sibling lines each branch
     * inserted where the other inserted its own. The shape a reviewer met on 2026-12-28 in
     * {@code DispatchModule.handlerTable}: {@code conf.add("alpha", policyA)} against
     * {@code conf.add("beta", policyC)} — "99.9% resolvable by
     * choosing order, and most of the time order is not important".
     *
     * <p>The gate is line arithmetic plus a parse-only structural reading: the two sides are a
     * shared prefix plus each side's remainder, the two remainders are non-empty and disjoint, and —
     * when the base is known — every base line is kept by both sides, so nothing was removed or
     * rewritten. On top of that, <b>without a compiler</b> (OpenRewrite's parser, no classpath):
     * every added line must be exactly one complete statement (a fragment — an annotation, a
     * signature, a brace, a keyword, a comment — declines; the corpus case
     * {@code override-vs-method-insert} pinned what unioning fragments does), the two
     * sides must introduce no shared name and neither side may read a name the other introduces
     * (which is what would make the union's order observable), a shared call name AND a shared
     * string literal declines — {@code DESIGN_NEVER_AUTO_RESOLVED.md} § 5.2's
     * {@code conf.add("k", a)} against {@code conf.add("k", b)} — and the union itself stays
     * safe: a top-level return on branch 1 strands branch 2's remainder (unreachable, declined),
     * and the same assignment target on both sides is one assignment in two versions (declined).
     * The union the resolver offers is {@link SideUnion}'s construction: the prefix once, then
     * branch 1's remainder, then branch 2's.
     *
     * <p><b>Why {@link Handling#AUTO}.</b> The one thing disjoint lines cannot prove is
     * resurrection — both branches removing different lines, the union re-adding both — and the
     * base file settles that without a compiler: git's index (the stage-1 entry mid-merge) and the
     * merge style's base section answer "did this line already exist". With base evidence — the
     * block's base section or the base file's lines — and no resurrected line, the union is applied.
     * With <b>no</b> base evidence at all the same proven union stays a {@link Handling#REVIEW}
     * suggestion: the proof is of the lines, not of their history. Receiver order — the same call on
     * the same receiver in both — is the shape's accepted assumption: the ask's own "most of the
     * time order is not important". What the reading still cannot prove is type-level interaction
     * (an overload picked by argument types, a receiver whose method behaves differently per
     * argument); that would need a compiler, and this shape is decided without one.
     *
     * <p>Distinct from {@link #MEMBER_ADD} (declared members, whose non-collision a structural scan
     * can prove) and from {@link #PARAM_ADD} (a parameter list, where order is part of the signature
     * and call sites are merged with it): here the region is ordinary statements, and the honest
     * answer is the union the parse-only reading proves independent and the base evidence proves not
     * a resurrection.
     *
     * <p>The division with {@link #METHOD_BODY_CHANGE} is the base side: that detector's gate
     * requires a non-empty base statement set, so a default-style block — no base section, the case
     * the ask came from — never reaches it, and this type names the shape there. With a base it owns
     * the shape already, and this type's detection defers to it rather than competing for the region.
     */
    STATEMENT_ADD(Handling.AUTO),

    /**
     * One branch added an <em>entry to a call's argument list</em> (the anchor line's closing
     * {@code );} becomes {@code ,} and argument lines follow, the last carrying the call's new
     * close) while the other branch inserted <em>complete sibling statements</em> after that same
     * call. The two edits live at different granularities of one statement — inside its argument
     * list versus around it — so the line merge cuts one hunk mid-statement and every line-level
     * reading collides them, while the composition is forced: the argument-list edit applied, the
     * statements after the call's close. Measured on 2027-01-01 in a real merge, with the
     * identifiers left out of this file: one branch inserted two statements after a map-building
     * call, the other added one entry inside the same call. The replication fixture
     * ({@code ArgAddStatementInsertConflictResolverTest}) carries the shape under neutral names.
     *
     * <p>Changes inside a method body are many categories, not one: this is its own because the
     * collision is a granularity collision, and no additive type above covers it —
     * {@link #STATEMENT_ADD} needs two sibling statements (here one side's lines are argument
     * fragments), {@link #METHOD_BODY_CHANGE} needs a base statement set both sides preserve (here
     * one side rewrites the anchor line), {@link #PARAM_ADD} is a signature. Folding it into any of
     * them would bunch unrelated categories together to save a constant.
     *
      * <p><b>Why {@link Handling#AUTO}.</b> The proof is the same bar an IDE merge tool accepts for
      * this shape: the anchor's tail change is punctuation-only (the call's close moves to the last
      * argument line), the inserted statements parse as complete statements, neither side introduces
      * a name or a call-and-key pair the other reads, and no statement strands another. The tier
      * then follows the module's verification gate and never the resolver's confidence: a
      * composition the gate passes is applied, and one the gate can only skip — a mid-statement
      * fragment, whose delimiter balance is inherited from lines the region does not contain — is
      * offered for confirmation as the same proven answer. The reviewer still sees it on the page
      * and can refuse it; the resolution carries the IDE-merge credit
      * ({@link ConflictResolution#CREDIT_IDE_MERGE}) because it is the shape the IDE merge solves
      * when the line merge cannot.
     */
    ARG_ADD_STATEMENT_INSERT(Handling.AUTO),

    /**
     * One branch <em>rewrote one statement line in place</em> — the same target call with the same
     * argument text, a different receiver path in front of it — while the other branch kept that
     * line and inserted <em>complete sibling statements</em> after it, before a shared tail line.
     * The two edits touch the same statement at different positions: inside its receiver expression
     * versus around it. The line merge cuts one hunk over both, every line-level reading collides
     * them, and the composition is forced: the edited line, the inserted statements, the shared tail
     * taken once. Measured on 2027-01-01 in a real merge, with the identifiers left out of this
     * file: one branch re-pointed a manager call at a different module chain, the other added one
     * statement after the same call. The replication fixture
     * ({@code StatementEditSiblingInsertConflictResolverTest}) carries the shape under neutral
     * names.
     *
     * <p>Changes inside a method body are many categories, not one: this is its own because the
     * collision is a position collision on one statement, and no additive type above covers it —
     * {@link #STATEMENT_ADD} needs both sides to be pure additions (here one side rewrote),
     * {@link #ARG_ADD_STATEMENT_INSERT} needs the edit to move a call's close into new argument
     * lines (here the edited line keeps its close), {@link #METHOD_BODY_CHANGE}'s gate rules
     * rewrites out by contract. Folding it into any of them would bunch unrelated categories
     * together to save a constant.
     *
     * <p><b>Why {@link Handling#AUTO}.</b> The proof is the same bar an IDE merge tool accepts for
     * this shape: the two versions of the line share the target call and its argument text (the
     * edit is the receiver path), both parse as exactly one complete statement, the inserted lines
     * are complete statements that neither register a call-and-key pair the edited line registers
     * nor introduce a name it reads, and nothing strands after a top-level return. The tier then
     * follows the module's verification gate and never the resolver's confidence, exactly as
     * {@link #ARG_ADD_STATEMENT_INSERT} does; the resolution carries the IDE-merge credit
     * ({@link ConflictResolution#CREDIT_IDE_MERGE}) because it is the shape the IDE merge solves
     * when the line merge cannot.
     */
    STATEMENT_EDIT_SIBLING_INSERT(Handling.AUTO),

    /**
     * One branch inserted complete content at the spot the other left alone: the block's two sides
     * are shared context plus a single insertion — an empty side, or a side whose whole content the
     * other carries — so the union is the inserting side verbatim. The shape the one-sided-insertion merge
     * measured on 2026-12-28: the HEAD side of the block empty, DEV inserting one complete method
     * ({@code canPong}) before {@code canPing()}; git's line merge has no notion of
     * members, so the insertion fuses with whatever the other branch touched nearby and the
     * region is marked even though one side contributed nothing to it.
     *
     * <p>The gate is structural, <b>without a compiler</b>: strip the lines the two sides share
     * (prefix and suffix) and exactly one side's remainder must survive — the insertion — and that
     * remainder must parse as complete content: whole members in a class body, or whole statements
     * in a method body (a fragment declines). With a base region, the inserting side must keep
     * every base line, or the block is not a pure insertion.
     *
     * <p><b>Why {@link Handling#AUTO}.</b> The one ambiguity left is resurrection in its other
     * clothes: the empty side reading as "the other branch removed content this side kept" rather
     * than "the other branch changed nothing here". The base file settles it without a compiler —
     * an inserted line the base file already carried is that ambiguity, and declines. With base
     * evidence and no carried line, the insertion is applied; with no base evidence at all the
     * same proven insertion stays a {@link Handling#REVIEW} suggestion: the proof is of the
     * lines, not of their history.
     *
     * <p>Distinct from {@link #MEMBER_ADD} (both branches adding distinct members, which requires a
     * base side) and from {@link #STATEMENT_ADD} (both branches adding different statements): here
     * only one branch inserted anything, and the answer is its side verbatim.
     */
    ONE_SIDE_ADD(Handling.AUTO),

    /**
     * The merge base already carried this content and one branch <em>removed it here</em> while the
     * other kept it: a removal-vs-keep collision. The block's own sides read as
     * {@link #ONE_SIDE_ADD}'s posture (one empty side, one full side) and detection - which never
     * sees the base file - names it that way; the base file is what proves the removal, and only
     * the run that probes the repository holds it, so {@code MergeFileTool} reclassifies such
     * blocks once the base evidence is stamped. A branch that removes content often <em>moves</em>
     * it to another file, in which case keeping the kept side duplicates the logic in two places:
     * that caution is part of what the reviewer is told, not a composition the tool offers.
     * Measured on 2027-01-01 in a real merge with the identifiers left out of this file: one
     * branch relocated a group of methods to another class, the other kept them in place, and the
     * line merge cut the group as an "insertion" the removing branch had never seen.
     *
     * <p><b>Why {@link Handling#MANUAL}.</b> Either reading loses something a branch wrote: taking
     * the kept side resurrects what the removing branch dropped, or duplicates it if the removal
     * was a move; taking the removal discards the kept side's copy. No composition proves which
     * the branches intended, so the answer is both readings as fix paths with the base evidence
     * stated, no recommended one-click, and the ported tier never offers a suggestion for this
     * type. Folding it into {@link #ONE_SIDE_ADD} would bunch an addition and a removal into one
     * category, the opposite of the rule every type above follows.
     *
     * <p>Following the move across files is an <b>open improvement recorded on 2027-01-01 and
     * deliberately not implemented</b>: removed members are likely only moved, but following them
     * needs a cross-file script checking the destination for changes and applying them per method,
     * without any old state before the move. Until then such blocks remain conflicts this module
     * does not know how to solve.
     */
    DELETE_VS_KEEP(Handling.MANUAL);

    /**
     * How much automation a conflict type permits.
     */
    public enum Handling {
        /** Safe to apply without asking. */
        AUTO,
        /** Can be resolved, but a reviewer should confirm. */
        REVIEW,
        /** Resolvable, but the answer is a preference worth recording. */
        STICKY,
        /** Must be handed to a human. */
        MANUAL
    }

    private final Handling handling;

    ConflictType(Handling handling) {
        this.handling = handling;
    }

    /**
     * The automation level this conflict type permits.
     */
    public Handling handling() {
        return handling;
    }

    /**
     * True when a resolution of this type may be applied without asking.
     */
    public boolean isAutoResolvable() {
        return handling == Handling.AUTO;
    }

    /**
     * True when the answer is a preference that should be recorded and replayed
     * on later updates of the same branch.
     */
    public boolean isStickyByDefault() {
        return handling == Handling.STICKY;
    }

    /**
     * True when a human must make the call.
     */
    public boolean requiresHumanDecision() {
        return handling == Handling.MANUAL;
    }
}
