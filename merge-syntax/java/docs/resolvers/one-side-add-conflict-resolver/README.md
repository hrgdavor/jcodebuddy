# OneSideAddConflictResolver

Handles `ONE_SIDE_ADD` conflicts — one branch inserted **complete content** at the spot the other
left alone: an empty side, or a side whose whole content the other carries. The union is the
inserting side verbatim, and it is **applied without asking when the base evidence rules out the
resurrection reading** — with no base evidence at all, the same proven insertion stays a one-click
suggestion, because the proof covers the lines, not their history.

Registered in
[`ConflictResolvers.defaultResolvers()`](../../../src/main/java/com/codebuddy/merge/ConflictResolvers.java);
declared handling `AUTO`, and its declared maximum evidence is `STRUCTURE` (see the
[resolver reference](../README.md) for what that means and why it matters).

**The compiler-free twin.** The same shape at file level is answered by the merge-syntax
engine itself, without a compiler and without Java: `ONE_SIDED_INSERTION` in
[`merge-syntax/docs/RESOLVER_INVENTORY.md`](../../../../docs/RESOLVER_INVENTORY.md)
(one branch token- and shape-identical to base, the other inserting exactly one complete
declaration). The three-way fixture
[`fixtures/one-side-method-insert`](../../../src/test/resources/fixtures/one-side-method-insert)
— ours identical to base, theirs inserting `canPong` — is that engine's anchor:
`merge-syntax/src/java-anchor.js` must return `AUTO / ONE_SIDED_INSERTION` on it, so the two
engines are cross-checked on the same inputs. This resolver stays the review app's mechanism
for the conflict **block**; the engine answers the whole file.

## The canonical sample

The ask of 2026-12-28, synthesized in miniature from a real mid-merge repository's shape (no
proprietary code is carried): the HEAD side of the block **empty** — that
branch changed no structure here — and DEV inserted **one complete method** (`canPong`) at
the same point, before `canPing()`. "A method was simply added, nothing fancy, and ours did not
change any structure." The corpus case `one-side-method-insert` pins it end to end:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#one-side-add-sample)
```java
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
```

## What it decides

**The gate is line arithmetic.** Strip the lines the two sides share — a longest common **prefix**
and a longest common **suffix** — and exactly one remainder may survive: the insertion. The other
side added nothing here; an empty side, or a side whose whole content the inserting side carries.
With a base region, the inserting side must keep every base line, or the block is not a pure
insertion.

**On top of the arithmetic, a parse-only structural reading — no compiler, no classpath.** The
insertion must be **complete content**: whole members in a class-body wrap, or whole statements in a
method-body wrap. Three guards stand between a fragment and the union:

- **an erroneous node is a parse failure in disguise.** OpenRewrite recovers from syntax errors and
  hands back a tree whose broken part is a `J.Erroneous` node, so a dangling `@Override` "parses" as
  one recovered statement. One erroneous node anywhere declines the shape — the corpus case
  `override-vs-method-insert` measured exactly that: a dangling annotation unioned
  before a newly added method reattaches to it.
- **the inserted lines' own braces must balance.** The wrapper's closing braces complete a fragment
  that opens a block without closing it — a signature without its body parses as an empty-bodied
  method inside the wrapper and would be accepted as content. Balance first, parse second; naive
  character counting, so a brace inside a string literal declines, and declining is the safe
  direction.
- **a comment-only insertion is not content.** Zero members and zero statements in both wraps:
  there is nothing here for this type to claim, and the block stays where a human can see it.

**The union is the inserting side verbatim** — the insertion with the shared context it already
carries, exactly as the branch that added it wrote it.

[../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java#offers-the-inserting-side-verbatim)
```java
    //#region offers-the-inserting-side-verbatim
    @Test
    @DisplayName("offers the inserting side verbatim, as a REVIEW answer when no base evidence exists")
    void offersTheInsertingSideVerbatim() {
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, BRANCH1, BRANCH2);

        assertTrue(shape.isPresent(), "an empty side against one complete method is the shape");
        assertEquals(List.of("\t\tpublic boolean canPong() {",
            "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);", "\t\t}", ""), shape.get().inserted(),
            "the insertion is the block's whole content past the shared context (here: none)");
        assertEquals(BRANCH2, shape.get().union(),
            "the union is the inserting side verbatim: " + shape.get().union());

        ConflictResolution resolution = resolver.resolve(
            ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "with no base evidence the proven insertion is offered for confirmation, never applied "
                + "on its own — the proof is of the lines, not of their history: "
                + resolution.getExplanation());
        assertEquals(ConflictResolution.ResolutionStrategy.KEEP_BOTH,
            resolution.getResolutionStrategy());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel(),
            "the proof is a parse-only structural reading, so the answer rests on structure");
        assertEquals(BRANCH2, resolution.getResolvedCode(),
            "the inserting side travels verbatim: " + resolution.getResolvedCode());
        assertTrue(resolution.getExplanation().contains("canPong"),
            "the explanation names the insertion: " + resolution.getExplanation());
    }

    @Test
    @DisplayName("shares the context correctly: a method inserted before a shared one still inserts alone")
    void stripsTheSharedContextFromBothEnds() {
        // The insertion sits BETWEEN shared lines: prefix strips the shared head, suffix the
        // shared tail, and exactly one side's remainder survives.
        String shared = "\t\tpublic boolean canPing() {\n\t\t\treturn roles.has(RIGHT_PING_ORDINAL);\n\t\t}\n";
        Optional<OneSideAddConflictResolver.OneSideAdd> shape = OneSideAddConflictResolver.of(
            BASE, shared, "\t\tpublic boolean canPong() {\n\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);\n\t\t}\n\n" + shared);
        assertTrue(shape.isPresent(),
            "the insertion between shared context is still one insertion");
        assertEquals(List.of("\t\tpublic boolean canPong() {",
            "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);", "\t\t}", ""), shape.get().inserted(),
            "only the inserted method survives the strip, not the shared tail");
        assertTrue(shape.get().union().startsWith("\t\tpublic boolean canPong()"),
            "the union carries the inserting side verbatim, context included: " + shape.get().union());
    }
    //#endregion
```

## The base evidence: applied, or suggested

The one ambiguity left is **resurrection in its other clothes**: the empty side reading as "the
other branch removed content this side kept". Taking the inserting side verbatim would then keep
what a branch chose to drop. The base file settles that without a compiler — git's index (the
stage-1 entry mid-merge) and the block's own base section both answer "did this line already
exist". The run stamps the base file's lines onto every conflict (`Conflict.withBaseEvidence`), and
the resolver tiers on what it finds:

- an "inserted" line the base file already carried is a removal in insertion's clothes — the shape
  **declines**, wherever the evidence is available;
- with base evidence — the block's base section or the base file's lines — and no resurrected line,
  the insertion is **`AUTO` and applied**;
- with **no** base evidence at all, the same proven insertion stays a **`REVIEW` suggestion**: the
  proof is of the lines, not of their history, and a reviewer confirms the block.

[../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java#the-base-evidence-tier)
```java
    //#region the-base-evidence-tier
    @Test
    @DisplayName("applies the insertion when the base evidence shows it did not exist before")
    void appliesTheInsertionWhenBaseEvidenceShowsItIsNew() {
        // The structural proof covers the lines; the base file — git's index stage-1 entry
        // mid-merge — covers their history. The inserted method is not in the base file, so the
        // empty side really is "changed nothing here" and the insertion adds rather than resurrects.
        Conflict conflict = ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "",
                "public class SampleService {",
                "",
                "\t\tpublic boolean canPing() {",
                "\t\t\treturn roles.has(RIGHT_PING_ORDINAL);",
                "\t\t}",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.AUTO, resolution.getKind(),
            "the base evidence rules out the resurrection reading, so the insertion is applied: "
                + resolution.getExplanation());
        assertEquals(AnalysisLevel.STRUCTURE, resolution.getAnalysisLevel());
        assertEquals(BRANCH2, resolution.getResolvedCode());
    }

    @Test
    @DisplayName("declines when the base file already carried the inserted line - the empty side removed it")
    void declinesWhenTheBaseFileAlreadyCarriedTheLine() {
        // The empty side reading as "the other branch removed content this side kept": the base
        // file carried the inserted method, so taking the inserting side verbatim would keep what a
        // branch chose to drop. Disjoint lines cannot see this; the base file can.
        Conflict conflict = ConflictFixtures.sample(ConflictType.ONE_SIDE_ADD)
            .withBaseEvidence(List.of(
                "package com.example.demo;",
                "public class SampleService {",
                "\t\tpublic boolean canPong() {",
                "\t\t\treturn roles.has(RIGHT_PONG_ORDINAL);",
                "\t\t}",
                "}"));

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the union would keep what a branch removed, so a human decides: "
                + resolution.getExplanation());
    }
    //#endregion
```

## What it refuses

It declines whenever the shape is not one complete insertion: both sides with a remainder of their
own (that is `STATEMENT_ADD`'s shape, or the residual's), an insertion that is not complete content
(a fragment, an erroneous node, unbalanced braces, a comment), a base region the inserting side does
not keep whole, or — when base evidence exists — an "inserted" line the base file already carried.
Declining routes to the manual fallback, so an unusual shape is a human's decision rather than a
guess.

[../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java#declines-fragments)
```java
    //#region declines-fragments
    @Test
    @DisplayName("refuses fragments — a lone annotation is not complete inserted content")
    void refusesFragmentLines() {
        // The lesson override-vs-method-insert measured: a dangling @Override is a
        // declaration's part, not content; unioning it reattaches it to whatever follows.
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, "", "\t\t@Override\n");
        assertTrue(shape.isEmpty(),
            "an annotation is not complete content in a class body nor a statement in a method body");

        ConflictResolution resolution = resolver.resolve(new Conflict(ConflictType.ONE_SIDE_ADD,
            "SampleService.java", "fragment", "", "", "\t\t@Override\n"));
        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "the shape declines rather than reattaching the annotation");
    }

    @Test
    @DisplayName("refuses two insertions — that is STATEMENT_ADD's or the residual's shape, not this one")
    void refusesTwoInsertions() {
        Optional<OneSideAddConflictResolver.OneSideAdd> shape =
            OneSideAddConflictResolver.of(BASE, "\t\tlog.info(\"one\");\n", "\t\tlog.info(\"two\");\n");
        assertTrue(shape.isEmpty(),
            "two non-empty remainders are not one insertion");
    }
    //#endregion
```

## Detection: the gap this fills

The block the one-sided-insertion merge left behind — an empty side against one inserted method — was the
worst kind of leftover: `STATEMENT_ADD` declined it (an empty side is not two sibling additions),
`MEMBER_ADD` requires a base, and the residual's own gate declined it ("both sides must have changed
something" — the empty side changed nothing), so it landed **unclassified**: no answer, no
explanation, markers left on disk. This type names the shape, and the residual vetoes itself on a
recognized `ONE_SIDE_ADD` region instead of restating it as `MANUAL` and vetoing the answer that
settles it. The hook asks only when nothing else recognised the block: a block with an empty side
cannot be two sibling additions, and a block with two non-empty remainders is not one-sided, so the
two gates cannot both name it.

[../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/OneSideAddConflictResolverTest.java#detection-names-the-shape)
```java
    //#region detection-names-the-shape
    @Test
    @DisplayName("detection names the one-sided insertion instead of leaving the block unclassified")
    void detectionNamesTheShape() {
        // The block the one-sided-insertion merge left behind: an empty side against one inserted method.
        // Before this type existed the residual's own gate declined it ("both sides must have
        // changed something") and it landed unclassified — no answer, no explanation.
        List<Conflict> conflicts = new ConflictDetectionService().detect(ConflictFixtures.FILE,
            BASE, BRANCH1, BRANCH2);

        assertEquals(1, conflicts.size(), "one conflict, and not the residual beside it: " + conflicts);
        assertEquals(ConflictType.ONE_SIDE_ADD, conflicts.get(0).getType(),
            "the shape is named, not left unclassified: " + conflicts);
        assertTrue(conflicts.get(0).getDescription().contains("canPong"),
            "the description names the insertion: " + conflicts.get(0).getDescription());
    }
    //#endregion
```

## Where it stops

- **Type-level interaction is never claimed.** The inserted method may reference a type or constant
  the other branch changed elsewhere in the file. Proving that apart needs a compiler, and this
  shape is decided without one; the honest claim is structural completeness plus the base evidence
  covering the history the lines cannot show.
- **Resurrection is covered only as far as the evidence reaches.** With no base evidence, nothing
  is applied: the no-evidence tier is the same proven insertion as a suggestion — the tool does not
  guess a block's history it cannot read.
- **Fragments are never unioned.** An annotation, a signature, a brace, a keyword or a comment line
  is not complete content, and the shape declines wherever one appears.
- **Two insertions are not one.** A block with a remainder on both sides belongs to `STATEMENT_ADD`
  or the residual, and this shape declines it rather than guessing which side inserted "more".