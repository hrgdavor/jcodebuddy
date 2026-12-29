# StatementAddConflictResolver

Handles `STATEMENT_ADD` conflicts — both branches added a **different statement** at the same spot:
two sibling lines, each branch's own, inserted at one place. The union of the two sides is the
answer, and it is **applied without asking when the base evidence rules out resurrection** — with no
base evidence at all, the same proven union stays a one-click suggestion, because the proof covers
the lines, not their history.

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `AUTO`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

## The canonical sample

The shape the ask of 2026-12-28 carried, verbatim from a real mid-merge repository
(sample-repo's `DispatchModule.handlerTable`): one statement line added on each branch at the same
spot, in a default-style block that carries no base section — "99.9% resolvable by choosing order,
and most of the time order is not important":

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#statement-add-sample)
```java
    //#region statement-add-sample
    // The ask of 2026-12-28's own block, default-style: no base section, one statement line added on
    // each side at the same spot (DispatchModule's conf.add pair — "two different method calls in the
    // same place as siblings").
    static final String STATEMENT_ADD_BASE = "";
    static final String STATEMENT_ADD_BRANCH1 = "        conf.add(\"alpha\", policyA);";
    static final String STATEMENT_ADD_BRANCH2 = "        conf.add(\"beta\", policyC);";
    //#endregion
```

## What it decides

**The gate is line arithmetic.** The two sides are read as a longest common **prefix** — shared
context, taken once — plus each side's **remainder**, and the two remainders must be non-empty and
disjoint: a line both sides added is not "two different additions". When the base is known, every
base line must survive on BOTH sides (counted), or one branch removed or rewrote it and the block is
a deletion conflict wearing an addition's clothes — the confusion `MEMBER_ADD`'s base requirement
exists to prevent.

**On top of the arithmetic, a parse-only structural reading — no compiler, no classpath.** OpenRewrite's
parser (the module's one parse-only access, `JavaParse`) reads each added line wrapped as a
method-body statement, and the shape requires:

- **exactly one complete statement per line.** A fragment — an annotation, a signature, a brace, a
  keyword, a comment — is not a sibling statement, and unioning fragments reattaches them to the
  wrong declaration. The corpus case `override-vs-method-insert` measured exactly that:
  a dangling `@Override` unioned before a newly added method would annotate it, and the member-aware
  composition that keeps the annotation with the member that follows is the right answer there.
- **independent names.** Neither side introduces a name the other introduces, and neither side's
  statement *reads* a name the other *introduces* — which is what would make the union's order
  observable. (`int timeout = ...;` against `log.info(... + timeout);` declines: unioned in either
  order, the pair behaves differently.) Receiver order — the same call on the same receiver in both —
  is the shape's accepted assumption: the ask's own "most of the time order is not important".
- **no shared key.** A shared call name AND a shared string literal across the two sides declines:
  `conf.add("k", a)` against `conf.add("k", b)` is `DESIGN_NEVER_AUTO_RESOLVED.md` § 5.2's exact
  case — disjoint lines registering one key twice, the second registration silently winning.
- **the union never emits unreachable code.** The union is one linear block: a top-level `return`
  branch 1 added makes branch 2's whole remainder unreachable. Declined — the measured case was the
  2026-12-28 generated Dagger blocks: two *versions* of one return statement, not two sibling
  returns, and those blocks left this type for the structural residual.
- **no shared assignment target.** The same identifier chain on both sides is one assignment in two
  versions — the union would run it twice and the second's arguments would silently win. Declined.
  (Whether two *different* chains name the same storage — `foo` vs `this.foo` — is a type-level
  question this shape does not answer, and is recorded as residual in the design doc.)

**The union keeps both, branch 1's first** — `SideUnion`'s construction: the prefix once, then
branch 1's remainder, then branch 2's.

[../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java#offers-the-union-of-two-sibling-adds)
```java
    //#region offers-the-union-of-two-sibling-adds
    @Test
    @DisplayName("offers the union of the two additions, branch 1's first, as a REVIEW answer")
    void offersTheUnionOfTwoSiblingAdds() {
        Optional<StatementAddConflictResolver.StatementAdd> shape =
            StatementAddConflictResolver.of(BASE, BRANCH1, BRANCH2);

        assertTrue(shape.isPresent(), "two disjoint single-line additions are the shape");
        assertEquals(List.of(BRANCH1), shape.get().added1());
        assertEquals(List.of(BRANCH2), shape.get().added2());
        assertEquals(BRANCH1 + "\n" + BRANCH2, shape.get().union());

        ConflictResolution resolution = resolver.resolve(
            ConflictFixtures.sample(ConflictType.STATEMENT_ADD));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "with no base evidence the proven union is offered for confirmation, never applied on "
                + "its own — the proof is of the lines, not of their history: "
                + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH,
            resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading — one statement per line, independent "
                + "names, no shared call-and-key — so the answer rests on structure, not on text");
        assertEquals(BRANCH1 + "\n" + BRANCH2, resolution.getResolvedCode());
        assertTrue(SideUnion.keeps(resolution.getResolvedCode(), BRANCH1),
            "branch 1's addition survives: " + resolution.getResolvedCode());
        assertTrue(SideUnion.keeps(resolution.getResolvedCode(), BRANCH2),
            "branch 2's addition survives: " + resolution.getResolvedCode());
        assertTrue(resolution.getExplanation().contains("alpha")
                && resolution.getExplanation().contains("beta"),
            "the explanation names both additions: " + resolution.getExplanation());

        List<FixPath> options = resolution.getAlternativePaths();
        assertEquals(2, options.size(), "the union plus the manual escape hatch: " + options);
        assertEquals("Keep both", options.get(0).getRecommended(),
            "the union is the recommended path: " + options.get(0));
    }
    //#endregion
```

## The base evidence: applied, or suggested

The one thing disjoint lines cannot prove is **resurrection**: when both branches removed different
lines, the union would re-add both. The base file settles that without a compiler — git's index (the
stage-1 entry mid-merge, read by `RepositoryProbe`) and the merge style's own base section both
answer "did this line already exist". The run stamps the base file's lines onto every conflict
(`Conflict.withBaseEvidence`), and the resolver tiers on what it finds:

- an "added" line the base file already carried is a deletion's clothes — the shape **declines**,
  wherever the evidence is available;
- with base evidence — the block's base section or the base file's lines — and no resurrected line,
  the union is **`AUTO` and applied**;
- with **no** base evidence at all, the same proven union stays a **`REVIEW` suggestion**: the
  proof is of the lines, not of their history, and a reviewer confirms the pair and its order.

[../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java#the-base-evidence-tiers)
```java
    //#region the-base-evidence-tiers
    @Test
    @DisplayName("applies the union when the base evidence shows neither addition existed before")
    void appliesTheUnionWhenBaseEvidenceShowsNoResurrection() {
        // The structural proof covers the lines; the base file — git's index stage-1 entry mid-merge,
        // or the merge style's base section — covers their history. Neither "added" line is in the
        // base file, so the union adds rather than resurrects, and the answer is applied.
        Conflict conflict = ConflictFixtures.sample(ConflictType.STATEMENT_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "",
                "public class OrderService {",
                "    void register() {",
                "        conf.add(\"status\", statusManager);",
                "    }",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            "the base evidence rules out resurrection, so the proven union is applied: "
                + resolution.getExplanation());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading: " + resolution.getExplanation());
        assertEquals(BRANCH1 + "\n" + BRANCH2, resolution.getResolvedCode());
    }

    @Test
    @DisplayName("declines when the base file already carried an 'added' line - a resurrection, not an addition")
    void declinesWhenTheBaseFileAlreadyCarriedTheLine() {
        // One branch removed the line and the other re-added it (or both removed different lines):
        // the union would re-add what a branch chose to drop. Disjoint lines cannot see this; the
        // base file can, without a compiler.
        Conflict conflict = ConflictFixtures.sample(ConflictType.STATEMENT_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "public class OrderService {",
                "    void register() {",
                "        conf.add(\"alpha\", policyA);",
                "    }",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the union would resurrect a removed line, so a human decides: "
                + resolution.getExplanation());
    }
    //#endregion
```

## What it refuses

It declines whenever the shape is not two disjoint, independent additions: an empty side, one side
adding nothing past the shared prefix, a line both sides added, a removed base line, a union
`SideUnion` refuses, a union that does not keep every line of both sides, a line that is not one
complete statement, names that cross between the sides, a shared call-and-key pair, a top-level
return on branch 1, a shared assignment target, or — when base evidence exists — an "addition" the
base file already carried. Declining routes to the manual fallback, so an unusual shape is a human's
decision rather than a guess.

[../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java#refuses-fragments)
```java
    //#region refuses-fragments
    @Test
    @DisplayName("refuses fragments — a lone annotation is not a sibling statement (the corpus case)")
    void refusesFragmentLines() {
        // override-vs-method-insert verbatim: branch 1 inserted a dangling @Override,
        // branch 2 inserted a whole method at the same point. A line union would strand the
        // annotation in front of the method and annotate it; the member-aware composition keeps
        // the annotation with the member that follows, and that is the answer there — so the
        // shape declines and the structural path answers.
        Optional<StatementAddConflictResolver.StatementAdd> shape = StatementAddConflictResolver.of(
            "",
            "\t@Override",
            "\tprivate void refreshSettings(CallRecord call) {\n\t\tlog();\n\t}\n");
        assertTrue(shape.isEmpty(),
            "an annotation line and a method signature are fragments, not statements");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.STATEMENT_ADD,
            "SampleManager.java", "fragment", "",
            "\t@Override",
            "\tprivate void refreshSettings(CallRecord call) {\n\t\tlog();\n\t}\n"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than reattaching the annotation");
    }
    //#endregion
```

## Detection: the gap this fills, and the shape it defers to

With a base, `METHOD_BODY_CHANGE` usually names this shape first — its gate requires a non-empty
base statement set — and its resolver composes disjoint body edits for `REVIEW` too. This resolver's
detection asks only when nothing else recognised the block, because two additive answers for one
region would compete. The base-unknown block — no base section, the case the ask came from — never
reaches the method-body detector, and `STATEMENT_ADD` names it there; the structural residual then
vetoes itself on the recognized region instead of restating it as `MANUAL` and vetoing the answer
that settles it.

[../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/StatementAddConflictResolverTest.java#detection-names-the-shape)
```java
    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the sibling-add shape instead of the structural residual (base unknown)")
    void detectionNamesTheShapeWithoutBase() {
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            BASE, BRANCH1, BRANCH2);

        assertEquals(1, conflicts.size(), "one conflict, and not the residual beside it: " + conflicts);
        assertEquals(ConflictType.STATEMENT_ADD, conflicts.get(0).getType(),
            "the residual would be MANUAL and veto the suggestion that answers this block");
        assertTrue(conflicts.get(0).getDescription().contains("conf.add"),
            "the description names the lines: " + conflicts.get(0).getDescription());
    }

    @Test
    @DisplayName("with a known base the method-body detector owns the shape - STATEMENT_ADD is the base-unknown answer")
    void detectionDefersToTheMethodBodyDetectorWhenBaseIsKnown() {
        // The division of labour, stated because it is easy to misread as a gap: METHOD_BODY_CHANGE's
        // gate requires a non-empty base statement set, so a default-style block (no base section —
        // the DispatchModule merge that made the ask) never reaches it, and STATEMENT_ADD is what names
        // the shape there. With a base, the method-body detector already owns disjoint body edits
        // and its resolver composes them for REVIEW — two additive answers for one region would
        // compete, so STATEMENT_ADD's hook asks only when nothing else recognised the block.
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            "        conf.add(\"status\", statusManager);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"alpha\", policyA);",
            "        conf.add(\"status\", statusManager);\n        conf.add(\"beta\", policyC);");

        assertTrue(conflicts.stream().anyMatch(c -> c.getType() == ConflictType.METHOD_BODY_CHANGE),
            "the method-body detector names the base-known shape: " + conflicts);
        assertFalse(conflicts.stream().anyMatch(c -> c.getType() == ConflictType.STATEMENT_ADD),
            "and STATEMENT_ADD defers to it rather than competing: " + conflicts);
    }
    //#endregion
```

## Where it stops

- **Type-level interaction is never claimed.** Two statements can touch one resolved type without
  sharing a simple name — an overload picked by argument types, a receiver whose method behaves
  differently per argument. Proving that apart needs a compiler, and this shape is decided without
  one; the honest claim is structural independence plus the base evidence covering the history the
  lines cannot show.
- **Receiver order is the accepted assumption.** The same call on the same receiver in both sides is
  not declined; "most of the time order is not important" is the ask's own measured judgement, and
  the union renders branch 1's first deterministically.
- **Fragments are never unioned.** An annotation, a signature, a brace, a keyword or a comment line
  is not a sibling statement, and the shape declines wherever one appears.
- **A removal is never an addition.** When the base is known, a base line missing from either side
  sends the block to the structural residual, which is where deletions belong; when base evidence
  exists, an "addition" the base already carried declines the same way.
- **Without base evidence, nothing is applied.** The no-evidence tier is the same proven union as a
  suggestion — the tool does not guess a block's history it cannot read.