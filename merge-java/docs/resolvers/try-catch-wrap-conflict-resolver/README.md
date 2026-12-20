# TryCatchWrapConflictResolver

Recognises and explains `TRY_CATCH_WRAP` conflicts — one branch wrapped a block
in `try`/`catch` while the other branch edited inside the same block. It is note
2 of the merge-java quality plan, and it stays inside the inherited boundary:
the wrap changes what happens to an exception thrown inside, so the merged
answer is never mechanical. A disjoint inner edit under a **rethrowing** catch
is composed — the wrap with the inner change applied — and offered as
`REVIEW`, because the composition is a function of its inputs rather than a
choice between intents. Overlapping edits, or a catch that **handles** the
exception, are a behaviour change: they are described precisely — what was
wrapped, what the catch does, what changed inside — and handed to a human,
never merged silently. Declared handling: **REVIEW**.

[`TryCatchWrapConflictResolver`](../../../src/main/java/com/codebuddy/merge/TryCatchWrapConflictResolver.java) ·
[`TryCatchWrapConflictResolverTest`](../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java)

## What it decides

1. Read the `try`/`catch` structure with a scanner that skips comments, string
   and character literals and text blocks — a `try` spelled inside a literal is
   not code. A side counts as wrapped only when it carries a `try` block
   followed by at least one `catch` clause; a `try`/`finally` with no catch
   preserves exception semantics and is not this shape.
2. Exactly one side wrapped, and the other side **changed inside** the block.
   A one-sided wrap is an ordinary merge — the wrapped side simply applies —
   and two wrapped sides is a different story that stays with the structural
   residual.
3. The composition gate is two questions, and both must hold for the tool to
   offer composed code:
    - **the wrap is pure** — the wrapping side changed nothing inside the block
      (statements compared trimmed, so its re-indent does not defeat the
      comparison). A side that also edited inside cannot be proven disjoint
      without resolved symbols, so such a shape is described, never composed;
    - **the catch only rethrows** — every catch body consists of `throw`
      statements. A catch that logs, returns a default or swallows changes what
      happens to errors that previously propagated, and that is a behaviour
      change the description must name.
4. Inside the gate, the ported resolve pass composes the two sides under
   `TRIM_WHITESPACES`, so the wrapping side's re-indent is not mistaken for a
   competing edit; a refused composition falls back to the same precise manual
   description. The shape question is
   `TryCatchWrapConflictResolver.tryCatchWrap` — the one question detection and
   resolution ask, so the two cannot disagree about what was recognised.

## The canonical sample

Base computes a total; ours wraps the computation in a rethrowing `try`/`catch`
(re-indenting it), theirs adds a statement inside the same block:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#try-catch-wrap-sample)
```java
    //#region try-catch-wrap-sample
    static final String TRY_CATCH_WRAP_BASE = "int total = 0;\nreturn total;";
    static final String TRY_CATCH_WRAP_BRANCH1 = "try {\n    int total = 0;\n    return total;\n} catch (RuntimeException e) {\n    throw e;\n}";
    static final String TRY_CATCH_WRAP_BRANCH2 = "int total = 0;\ntotal += 1;\nreturn total;";
    //#endregion
```

## Worked examples

The disjoint case is composed for review — the wrap survives, the inner edit
is applied inside it, and the explanation says what happened:

[../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java#composes-disjoint-wrap-with-inner-edit)
```java
    //#region composes-disjoint-wrap-with-inner-edit
    @Test
    @DisplayName("a disjoint inner edit under a rethrowing catch is composed for review")
    void composesDisjointWrapWithInnerEdit() {
        ConflictResolution resolution =
            resolver.resolve(ConflictFixtures.sample(ConflictType.TRY_CATCH_WRAP));

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "the composition is offered for confirmation, never applied on its own");
        String merged = resolution.getResolvedCode();
        assertTrue(merged.contains("try {"), "the wrap must survive: " + merged);
        assertTrue(merged.contains("catch (RuntimeException e)"), "the clause must survive: " + merged);
        assertTrue(merged.contains("throw e;"), "the rethrow must survive: " + merged);
        assertTrue(merged.contains("total += 1;"),
            "the inner edit must be applied inside the wrap: " + merged);
        assertTrue(resolution.getExplanation().contains("wrapped"),
            "the explanation must say what happened: " + resolution.getExplanation());
    }
    //#endregion
```

A side that edited inside the block is described, never composed — both sides'
inner edits are named:

[../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java#overlapping-inner-edits-are-described-not-composed)
```java
    //#region overlapping-inner-edits-are-described-not-composed
    @Test
    @DisplayName("a side that edited inside the block is described, never composed")
    void overlappingInnerEditsAreDescribedNotComposed() {
        // Branch 1 wrapped the block AND edited inside it; branch 2 edited the same statement
        // differently. The edits cannot be shown disjoint, so the answer describes them.
        String wrappedAndEdited = "try {\n    int total = 0;\n    return total + 1;\n"
            + "} catch (RuntimeException e) {\n    throw e;\n}";
        String otherEdited = "int total = 0;\nreturn total * 2;";
        Conflict conflict = new Conflict(ConflictType.TRY_CATCH_WRAP, ConflictFixtures.FILE,
            "both sides edited inside", BASE, wrappedAndEdited, otherEdited);

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "overlapping edits are a human's decision");
        String offered = offeredText(resolution);
        assertTrue(offered.contains("return total + 1;"),
            "the wrapping side's inner edit must be named: " + offered);
        assertTrue(offered.contains("return total * 2;"),
            "the other side's inner edit must be named: " + offered);
    }
    //#endregion
```

A catch that handles the exception is a behaviour change, and the description
says so out loud:

[../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java#handling-catch-is-a-behaviour-change)
```java
    //#region handling-catch-is-a-behaviour-change
    @Test
    @DisplayName("a catch that handles the exception is described as a behaviour change")
    void handlingCatchIsABehaviourChange() {
        String wrapHandling = "try {\n    int total = 0;\n    return total;\n"
            + "} catch (RuntimeException e) {\n    total = -1;\n}";
        Conflict conflict = new Conflict(ConflictType.TRY_CATCH_WRAP, ConflictFixtures.FILE,
            "wrap with a handling catch", BASE, wrapHandling, INNER_EDIT);

        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a handling catch changes which exceptions propagate; it is never merged silently");
        String offered = offeredText(resolution);
        assertTrue(offered.contains("total = -1;"),
            "the catch body must be named: " + offered);
        assertTrue(offered.contains("behaviour change"),
            "the behaviour change must be said out loud: " + offered);
    }
    //#endregion
```

A wrap on one side alone is an ordinary merge — the wrapped side simply
applies:

[../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/TryCatchWrapConflictResolverTest.java#one-sided-wrap-is-an-ordinary-merge)
```java
    //#region one-sided-wrap-is-an-ordinary-merge
    @Test
    @DisplayName("a wrap on one side alone is an ordinary merge, not a conflict")
    void oneSidedWrapIsAnOrdinaryMerge() {
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, WRAP_RETHROW, BASE).isEmpty(),
            "branch 1 wrapped and branch 2 changed nothing: the wrapped side simply applies");
        assertTrue(TryCatchWrapConflictResolver.tryCatchWrap(BASE, BASE, WRAP_RETHROW).isEmpty(),
            "the mirror case: branch 2 wrapped, branch 1 changed nothing");
    }
    //#endregion
```

## When it declines

The shape question declines what is not a wrap conflict: both sides wrapped (a
different story, and the structural residual's), a `try`/`finally` with no
catch, a one-sided wrap (ordinary merge), and a base block whose statements
cannot be paired. The resolver then declines to compose when the wrap is not
pure or the catch handles the exception — in both cases with the precise
description, never with composed code.

## What it emits

- **Kind/strategy**: `REVIEW`/`MERGE_SAFE` for the composed result — a human
  confirming, which is what the boundary permits — and `MANUAL` for every
  shape the gate refuses, carrying the description.
- **Description**: `branch N wrapped the base block (<statements>) in
  try/catch: <clauses> — the body rethrows what it catches / handles the
  exception: <body>. Branch M changed inside the block: added/removed [...]`,
  plus the behaviour-change sentence when a catch handles.
- **Fix paths**: "Keep the wrap with the inner change applied" (recommended
  when composable), "Keep one side wholesale" (the wrap / the inner edit), and
  the standard manual escape hatch — every path carrying the description.

## See also

- [`../README.md`](../README.md) — the resolver index and the include rules
- [`../method-body-change-conflict-resolver/README.md`](../method-body-change-conflict-resolver/README.md)
  — the sibling body-level shape: disjoint statement additions combine for
  `REVIEW`; this resolver's composition additionally guards the wrap's
  exception semantics
- [`../../../DESIGN_NEVER_AUTO_RESOLVED.md`](../../../DESIGN_NEVER_AUTO_RESOLVED.md)
  — the boundary this resolver inherits
- [`../../../ADDING_A_RESOLVER.md`](../../../ADDING_A_RESOLVER.md) — adding a resolver of your own