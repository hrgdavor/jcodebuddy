# ConditionChangeConflictResolver

Describes `CONDITION_CHANGE` conflicts — the same `if` condition changed
*differently* on each branch: a term added on one side and a different term
added on the other, or a term removed where the other side kept or changed it.
It is note 6 of the merge-java quality plan, and it delivers recognition and a
precise description — never an automatic answer. A condition decides *when*
code runs, so the union of two refinements is a judgement about intent rather
than a function of the two inputs, and the resolver therefore declines every
resolution and routes to the manual fallback, carrying the term-level
description to the reviewer. Declared handling: **MANUAL**.

[`ConditionChangeConflictResolver`](../../../src/main/java/com/codebuddy/merge/ConditionChangeConflictResolver.java) ·
[`ConditionChangeConflictResolverTest`](../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java)

## What it decides

1. Read the `if` conditions of the three sides through
   `ConditionChangeConflictResolver.conditionsIn`, a scanner that skips
   comments, string and character literals and text blocks — an `if` spelled
   inside a literal is not code.
2. A condition counts as changed on both branches only when **all** of these
   hold, and each is a way the shape could be something other than "the same
   condition, changed twice":
   - the same count of `if` conditions on all three sides — a condition added
     or removed is a structural change to the body, not a condition change;
   - each side's condition shares at least one term with the base's — the
     pairing is by position, and a side sharing no term is describing a
     *different* condition (the branches edited different `if`s), so that pair
     is skipped rather than described wrongly;
   - the two sides differ after normalization — both sides making the same
     change is agreement, not a conflict;
   - neither side kept the base condition — a one-sided change is an ordinary
     merge, as every other detector treats a one-sided change.
3. Terms are the stretches between top-level `&&` and `||` operators: the unit
   a reviewer adds or removes a guard by. The description names, per side, the
   terms it added to and removed from the base condition.
4. The `()` sub-case is **not** adjudicated: note 6's paren wrap is formatting,
   semantically neutral, and `normalizeCondition` strips redundant outer
   parentheses before comparing, so a wrap-only difference compares equal and
   no conflict fires — normalized, not decided.

## The canonical sample

Base guards the charge with two terms; ours adds an expiry guard, theirs a
refund guard:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#condition-change-sample)
```java
    //#region condition-change-sample
    static final String CONDITION_CHANGE_BASE = "if (amount > 0 && amount < LIMIT) { charge(); }";
    static final String CONDITION_CHANGE_BRANCH1 = "if (amount > 0 && amount < LIMIT && !expired) { charge(); }";
    static final String CONDITION_CHANGE_BRANCH2 = "if (amount > 0 && amount < LIMIT && !refunded) { charge(); }";
    //#endregion
```

## Worked examples

The resolution is always the manual fallback — there is no composed answer for
two different refinements — but the fix paths carry the precise description, so
the reviewer sees which terms moved on which side before choosing:

[../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java#describes-what-each-side-changed)
```java
    //#region describes-what-each-side-changed
    @Test
    @DisplayName("declines every resolution but names the terms each side moved")
    void describesWhatEachSideChanged() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.CONDITION_CHANGE);
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolution.getKind(),
            "a condition change is substitutive, so no automatic answer exists");

        String offered = resolution.getAlternativePaths().stream()
            .map(path -> path.getJustification())
            .reduce("", (left, right) -> left + " " + right);
        assertTrue(offered.contains("!expired"),
            "branch 1's added term must be named: " + offered);
        assertTrue(offered.contains("!refunded"),
            "branch 2's added term must be named: " + offered);
        assertTrue(offered.contains("amount > 0 && amount < LIMIT"),
            "the base condition must be named: " + offered);
    }
    //#endregion
```

A one-sided change is not this resolver's shape at all — the changed side
simply applies:

[../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java#one-sided-condition-change-is-ordinary-merge)
```java
    //#region one-sided-condition-change-is-ordinary-merge
    @Test
    @DisplayName("a one-sided condition change is an ordinary merge, not a shape")
    void oneSidedConditionChangeIsOrdinaryMerge() {
        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(BASE, BRANCH1, BASE);

        assertTrue(changes.isEmpty(),
            "only one side changed the condition, so the changed side simply applies: " + changes);
    }
    //#endregion
```

The paren wrap, normalized away before comparison — both sides wrapped the
base condition, nested differently, and no shape exists:

[../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java#paren-wrap-is-normalized-away)
```java
    //#region paren-wrap-is-normalized-away
    @Test
    @DisplayName("a condition wrapped in extra parentheses is formatting, not a change")
    void parenWrapIsNormalizedAway() {
        // Note 6's () sub-case: both sides wrapped the base condition, nested differently.
        // The normalization strips redundant outer parentheses before comparing, so the
        // two sides read as the same condition and no conflict shape exists.
        String wrappedOnce = "if ((amount > 0 && amount < LIMIT)) { charge(); }";
        String wrappedTwice = "if (((amount > 0 && amount < LIMIT))) { charge(); }";

        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(BASE, wrappedOnce, wrappedTwice);

        assertTrue(changes.isEmpty(),
            "a paren wrap is semantically neutral and never fires: " + changes);
    }
    //#endregion
```

A removal is described with the addition it met on the other side:

[../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/ConditionChangeConflictResolverTest.java#term-removal-is-described)
```java
    //#region term-removal-is-described
    @Test
    @DisplayName("a removed term is described with the addition it met on the other side")
    void termRemovalIsDescribed() {
        String base = "if (retries > 0 && verbose) { log(); }";
        String branch1 = "if (retries > 0) { log(); }";
        String branch2 = "if (retries > 0 && verbose && urgent) { log(); }";

        List<ConditionChangeConflictResolver.ConditionChange> changes =
            ConditionChangeConflictResolver.changedConditions(base, branch1, branch2);

        assertEquals(1, changes.size(), "the condition was changed differently on both sides: " + changes);
        ConditionChangeConflictResolver.ConditionChange change = changes.get(0);
        assertEquals(List.of("verbose"), change.removedByBranch1(),
            "branch 1 removed the term, and the description must say so");
        assertEquals(List.of(), change.addedByBranch1());
        assertEquals(List.of("urgent"), change.addedByBranch2());
    }
    //#endregion
```

## When it declines

The resolver declines *every* resolution — that is its design, not a fallback:
`CONDITION_CHANGE` is substitutive by nature, and the inherited boundary
(`DESIGN_NEVER_AUTO_RESOLVED.md`) excludes exactly this kind of conflict from
automation. What the resolver does instead is make the description precise.

The shape question itself declines the shapes that are not condition changes:
a condition added or removed (structural), a one-sided change (ordinary merge),
both sides agreeing (including the `()` wrap), and pairs whose terms do not
overlap (different conditions edited on different branches).

## What it emits

- **Kind/strategy**: always `MANUAL` — the fallback from `doResolve` returning
  `null`, never a resolution the tool applies.
- **Description**: `if condition changed differently on both branches: base
  '<condition>' — branch 1 added/removed term(s) [...] — branch 2 ...`, naming
  the base condition and the terms each side moved.
- **Fix paths**: "Keep one branch's condition" (apply branch 1's / branch 2's
  condition, with the term description as justification), "Hand-merge the two
  conditions" (a merged condition is a judgement about intent, so the tool
  proposes none), and the standard manual escape hatch.

## See also

- [`../README.md`](../README.md) — the resolver index and the include rules
- [`../method-body-change-conflict-resolver/README.md`](../method-body-change-conflict-resolver/README.md)
  — the sibling body-level shape: disjoint statement additions combine for
  `REVIEW`, while this resolver's substitutive shape never does
- [`../../../ADDING_A_RESOLVER.md`](../../../ADDING_A_RESOLVER.md) — adding a resolver of your own