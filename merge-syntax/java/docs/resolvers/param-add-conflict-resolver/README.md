# ParamAddConflictResolver

Handles `PARAM_ADD` conflicts — both branches inserted parameters into the **same method signature**, so
the union of the two sides is the answer: each insertion kept at its own position, and the enclosing
method's call sites found by name (project-internal, without a classpath) and listed beside the
suggestion with their merged arguments.

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `REVIEW`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

## The canonical sample

The shape the ask of 2026-12-28 carried, verbatim from a real mid-merge repository
(sample-repo's `DispatchModule.contribute`): one parameter added **before** the shared one on one
branch, one **after** it on the other, in a default-style block that carries no base section:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#param-add-sample)
```java
    //#region param-add-sample
    // The ask of 2026-12-28's own block, default-style: no base section, one insertion before the
    // shared parameter on each side. The base fixture is the empty string — the shape's base is
    // inferred from the lines both sides kept, and an empty fixture says exactly that.
    static final String PARAM_ADD_BASE = "";
    static final String PARAM_ADD_BRANCH1 = "PolicyA policyA,\nPolicyB policyB){";
    static final String PARAM_ADD_BRANCH2 = "PolicyB policyB,\nPolicyC policyC){";
    //#endregion
```

## What it decides

**The base is inferred when it is absent.** A default-style merge (`<<<<<<< HEAD` / `=======` /
`>>>>>>>`) carries no base section, and for a pure insertion the lines both sides kept ARE the base:
the longest common subsequence of the two sides' entries. The resolution carries a warning saying
the base was inferred — a visible degradation, never silence. When the block does carry a base
(a `diff3` hunk's section, even an empty one), the shape is compared three-way and the base must be
a subsequence of both sides — a pure insertion keeps every base entry in order.

**The union puts each insertion back at its own position.** Ours first where both sides anchor at
the same one — a deterministic order, not an ambiguity to refuse, and the call-site merge uses the
same rule so signature and arguments stay aligned. The entries' own source lines are kept; the
commas between them are rebuilt, the closer (`){` and friends) goes back on the last line, and the
fragment's own trailing shape — the newline, sometimes the next line's indent — is preserved, so
the block that replaces the conflict does not run into whatever follows the markers.

The whole question — detection and resolution ask it through
[`ParamAddConflictResolver.paramAdd`](../../../src/main/java/com/codebuddy/merge/ParamAddConflictResolver.java),
so they cannot disagree about what was recognised — is decided from **names and text**, never from
resolved types: the fragment is parsed (parse-only OpenRewrite, one entry per line, each line
confirmed as exactly one declared parameter) and the entries are matched by name plus collapsed
type text. That is why the level is `STRUCTURE` and why the shape answers without a classpath.

[../../../src/test/java/com/codebuddy/merge/ParamAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ParamAddConflictResolverTest.java#unions-each-insertion-at-its-own-position)
```java
    //#region unions-each-insertion-at-its-own-position
    @Test
    @DisplayName("the DispatchModule shape: both insertions kept, each at its own position, base inferred")
    void theRealShapeUnionsWithEachInsertionAtItsOwnPosition() {
        Optional<ParamAddConflictResolver.ParamAdd> shape =
            ParamAddConflictResolver.paramAdd("", REAL_OURS, REAL_THEIRS, false);

        assertTrue(shape.isPresent(), "the block is the shape: " + shape);
        ParamAddConflictResolver.ParamAdd facts = shape.get();
        assertTrue(facts.baseInferred(), "a default-style block carries no base section");
        assertEquals(List.of("PolicyB policyB"), facts.baseParams(),
            "the lines both sides kept are the base");
        assertEquals(List.of("PolicyA policyA"), facts.oursAdded());
        assertEquals(List.of("PolicyC policyC"), facts.theirsAdded());
        assertEquals(List.of("policyA", "policyB", "policyC"),
            facts.markerNames(), "the union of both sides' names");

        // The union is the sides' own lines with the commas rebuilt: the shared entry gains the
        // comma theirs wrote, the closer goes back on the last line, the indent is the sides' own.
        assertEquals("""
                PolicyA policyA,
                PolicyB policyB,
                PolicyC policyC){
                """, facts.unionCode());
    }
    //#endregion
```

## What it refuses

A repeated parameter name does not compile, whatever its type — so a collision between the two
additions, or either addition with the base's, is a refusal and the block stays a human's. So is
anything that is not two pure insertions: a removal (structural, not additive), a rewrite of a
shared parameter, one side adding nothing, a block that is not a parameter list, and a line
carrying two parameters — the entry-per-line reading the union renders would be a guess.

[../../../src/test/java/com/codebuddy/merge/ParamAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ParamAddConflictResolverTest.java#refuses-name-collisions)
```java
    //#region refuses-name-collisions
    @Test
    @DisplayName("a parameter name added by both sides, or already in the base, refuses")
    void collidingNamesRefuse() {
        // Both sides add a parameter named "baz".
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Bar bar){", "Baz baz,\nBar bar){", "Baz baz,\nBar bar){", true).isEmpty(),
            "the same name on both sides does not compile in the union");
        // Ours adds a parameter the base already declares.
        assertTrue(ParamAddConflictResolver.paramAdd(
            "Bar bar){", "Bar bar,\nBar bar){", "Quux quux,\nBar bar){", true).isEmpty(),
            "a name the base declares is not a fresh insertion");
    }
    //#endregion
```

## Detection: the shape suppresses the misreadings it causes

The parameter lines of a big signature are exactly what other detectors misread: a
`TYPE_CHANGE` detector reads `PolicyC policyC,` as a declared type,
and the structural residual sees "both sides replaced this region". When the `PARAM_ADD` shape is
present, `ConflictDetectionService` emits `PARAM_ADD` for the region **only** — the other detectors
do not run on it — and the structural residual vetoes itself on recognized regions. One shape, one
conflict, one answer.

## The call sites: found by name, listed, not patched

Beside the union suggestion, a review-tool enrichment pass
([`MergeReviewTool.enrichParamAddCallSites`](../../../src/main/java/com/codebuddy/merge/MergeReviewTool.java))
names the enclosing method — parsed from the ours-side source, matched **per side**, because the
source carries one side's names and not the union's — and finds every caller of it in the HEAD and
MERGE_HEAD trees ([`ParamAddCallSites`](../../../src/main/java/com/codebuddy/merge/ParamAddCallSites.java):
by name, a textual declaration filter that keeps declarations and strings out, balanced-paren
argument extraction, an LST invocation-count confirmation). Each call's arguments are merged by the
signature's own rule — the common arguments with each side's additions at their own positions,
ours first at a shared anchor — and both sides' additions are assumed correct: no type is checked,
no value is invented.

An inserted argument is an addition of this change only when its text **contains one of the new
parameter names** — whole or as part of a longer identifier, because generated code names an
argument after its parameter (`policyAProvider` for an `policyA` parameter, a Dagger
convention from the real merge that asked for this); an argument containing none is a rewrite or
an unrelated edit wearing an addition's clothes, and the whole difference goes to review by hand
rather than a guess. A plain two-sided merge carries no note; a one-sided addition does, because
the unchanged side's call never passed the new parameter and now relies on the other side's.

[../../../src/test/java/com/codebuddy/merge/ParamAddCallSitesTest.java](../../../src/test/java/com/codebuddy/merge/ParamAddCallSitesTest.java#merges-arguments-the-signature-ways-merges)
```java
    //#region merges-arguments-the-signature-ways-merges
    @Test
    @DisplayName("both sides added arguments: the union takes both, ours first at a shared anchor")
    void bothSidesAddedArgumentsMergeInOrder() {
        ParamAddCallSites.ArgMerge merge = ParamAddCallSites.mergeArgs(
            List.of("\"a\"", "\"x\"", "\"b\""),   // ours: base a, b with x added before b
            List.of("\"a\"", "\"b\"", "\"y\""),   // theirs: base a, b with y added after b
            List.of("x", "y"));

        assertEquals("\"a\", \"x\", \"b\", \"y\"", merge.union(),
            "the common arguments with each side's addition at its own position");
        assertNull(merge.note(), "both sides adding is the plain case, and carries no note");
    }
    //#endregion
```

[../../../src/test/java/com/codebuddy/merge/ParamAddCallSitesTest.java](../../../src/test/java/com/codebuddy/merge/ParamAddCallSitesTest.java#the-declaration-filter-keeps-declarations-out)
```java
    //#region the-declaration-filter-keeps-declarations-out
    @Test
    @DisplayName("the declaration filter: calls are calls, declaration heads are not")
    void declarationFilter() {
        // Qualified call.
        assertTrue(isCall("svc.handle(\"a\");"), "qualified call");
        // Statement call.
        assertTrue(isCall("return handle(\"a\");"), "return call");
        assertTrue(isCall("handle(\"a\");"), "statement call");
        // Declaration heads.
        org.junit.jupiter.api.Assertions.assertFalse(isCall("public void handle(String a) {"),
            "void declaration");
        org.junit.jupiter.api.Assertions.assertFalse(isCall("Set<Pair<String, Foo>> handle(String a) {"),
            "generic declaration");
        org.junit.jupiter.api.Assertions.assertFalse(isCall("Foo handle(String a) {"),
            "type declaration");
    }
    //#endregion
```

**Phase one is the list.** The call sites ride on the conflict as report facts (`method`,
`paramAdd`, `callSites`) and the review page shows them beside the suggestion — nothing is patched
yet; the combined signature+call-site patching UI is the next pass. A method the fragment could
not name, and a scan that found no callers, are each shown as their own honest note.

## Where it stops

- **Resolved types are never consulted.** The shape is names and text at `STRUCTURE`; whether the
  inserted parameter's type is compatible with the call sites' arguments is not this resolver's
  question, and the page says so by showing the arguments rather than judging them.
- **A base that cannot be inferred is not guessed.** With no base section AND no lines both sides
  kept, there is no base — the shape declines rather than inventing one.
- **The call-site scan is by name.** A caller reached only through reflection or a generated
  dispatcher the scan cannot read by name is not listed; the list is project-internal structure as
  found in the two trees, never a compilation claim.