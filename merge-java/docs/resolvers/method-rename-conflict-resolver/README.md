# MethodRenameConflictResolver

Resolves `METHOD_RENAME` conflicts — the same method was renamed *differently*
on each branch. It is the method-level twin of [`RenameConflictResolver`](../rename-conflict-resolver/README.md)
and argues the same way: a rename is a choice, not a fact, so this resolver
never applies one silently. It identifies the competing names through
`DeclarationScanner` — the same declaration view every other method-shaped
detector reads — offers both as fix paths, and marks the resolution **sticky**
so the reviewer's pick is recorded and replayed automatically on the next
base-branch update. Declared handling: **STICKY**.

[`MethodRenameConflictResolver`](../../../src/main/java/com/codebuddy/merge/MethodRenameConflictResolver.java) ·
[`MethodRenameConflictResolverTest`](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java)

## What it decides

1. Read the three sides through `DeclarationScanner.declarationsIn`, which
   survives comments, annotations and an opening brace on the next line.
2. A method counts as renamed only when **all** of these hold, and each is a
   way the shape could be something other than a rename:
   - the base side declares the method, and **neither branch does any more** —
     a side that still declares the base signature did not rename it, and a
     one-sided rename is an ordinary merge, not a conflict;
   - each branch declares **exactly one** method with the base parameter list
     under a different name — two candidates is an ambiguity, and an ambiguity
     is a human's;
   - the new names are not members the base already declared under the same
     signature — those were not created by this rename;
   - the two branches' new names **differ** — both sides renaming to the same
     name is agreement, not a conflict;
   - the file holds **at most one** such rename — two methods renamed
     differently on both sides is two decisions, and the shape stays in the
     structural residual rather than guessing which decision it is.
3. Otherwise answer `REVIEW` + `MERGE_SAFE`, keeping branch 1's text
   provisionally. The explanation names both competing signatures and the base
   signature. The resolution is `sticky` and `replayable`, so the recorded pick
   comes back as `DEFERRED` + `STICKY_REPLAY` on a later update.
4. The overload-vs-rename line is the parameter list: the same name under
   different parameter lists is `OVERLOAD_ADD`'s shape, and a candidate here
   must match the base list exactly, so the two cannot collide.

## The canonical sample

Base declares `computeTotal()`; ours renames it to `chargeTotal()`, theirs to
`invoiceTotal()`:

[../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java](../../../src/test/java/com/codebuddy/merge/ConflictFixtures.java#method-rename-sample)
```java
    //#region method-rename-sample
    static final String METHOD_RENAME_BASE = "void computeTotal() { }";
    static final String METHOD_RENAME_BRANCH1 = "void chargeTotal() { }";
    static final String METHOD_RENAME_BRANCH2 = "void invoiceTotal() { }";
    //#endregion
```

The resolver never picks a winner itself — it surfaces both names and marks the
decision as one that must be replayed later:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#offers-competing-names)
```java
    //#region offers-competing-names
    @Test
    @DisplayName("never renames silently, but offers the competing method names")
    void offersCompetingNames() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.METHOD_RENAME);
        ConflictResolution resolution = resolver.resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.REVIEW, resolution.getKind(),
            "a rename is a preference, so a reviewer confirms it");
        assertTrue(resolution.isSticky(),
            "a rename decision must be replayable on the next update");
        assertTrue(resolution.isReplayable());
        assertTrue(resolution.getExplanation().contains("chargeTotal"),
            "branch 1's name must be named: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("invoiceTotal"),
            "branch 2's name must be named: " + resolution.getExplanation());
        assertTrue(resolution.getExplanation().contains("computeTotal"),
            "the base name must be named: " + resolution.getExplanation());
    }
    //#endregion
```

## The sticky loop: decided once, replayed forever

The same machinery the variable rename ships with: a human picks a name, the
decision is recorded in the branch history, and the next update of the same
branch sees the same conflict and replays the recorded decision instead of
re-litigating it:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#replays-recorded-pick)
```java
    //#region replays-recorded-pick
    @Test
    @DisplayName("the reviewer's pick replays on the next base-branch update")
    void replaysRecordedPick() {
        Conflict conflict = ConflictFixtures.sample(ConflictType.METHOD_RENAME);

        // A human picks branch 1's name and agrees to remember it.
        ConflictResolution decision = ConflictResolution.builder()
            .filePath(conflict.getFilePath())
            .type(conflict.getType())
            .baseCode(conflict.getBaseCode())
            .branch1Code(conflict.getBranch1Code())
            .branch2Code(conflict.getBranch2Code())
            .resolvedCode(conflict.getBranch1Code())
            .resolutionStrategy(ConflictResolution.ResolutionStrategy.STICKY_REPLAY)
            .kind(ConflictResolution.ResolutionKind.DEFERRED)
            .explanation("Reviewer chose branch 1's name")
            .sticky(true)
            .branchName(BRANCH)
            .build();

        MergeConflictResolver withHistory = new MergeConflictResolver.Builder()
            .setBranchName(BRANCH)
            .setHistoryPath(tempDir.resolve(BRANCH))
            .setTypeContext(TestTypeContexts.jdk())
            .build();
        withHistory.recordDecision(conflict, decision);

        // A later update of the same branch sees the same conflict.
        ConflictResolution replayed = new MergeConflictResolver.Builder()
            .setBranchName(BRANCH)
            .setHistoryPath(tempDir.resolve(BRANCH))
            .setTypeContext(TestTypeContexts.jdk())
            .build()
            .resolve(conflict);

        assertEquals(ConflictResolution.ResolutionKind.DEFERRED, replayed.getKind(),
            "a recorded decision must be replayed, not re-litigated");
        assertEquals(ConflictResolution.ResolutionStrategy.STICKY_REPLAY,
            replayed.getResolutionStrategy());
        assertEquals(conflict.getFilePath(), replayed.getFilePath(),
            "the replayed decision must be re-anchored to the incoming file");
    }
    //#endregion
```

The reviewer is also always offered the option to make the choice permanent:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#offers-to-remember-decision)
```java
    //#region offers-to-remember-decision
    @Test
    @DisplayName("offers to remember the decision")
    void offersToRememberDecision() {
        List<FixPath> fixPaths = resolver.getFixPaths(ConflictFixtures.sample(ConflictType.METHOD_RENAME));

        assertTrue(fixPaths.stream().anyMatch(path -> path.getDescription().toLowerCase().contains("sticky")),
            "the reviewer must be able to make the choice permanent: " + fixPaths);
    }
    //#endregion
```

## When it declines

Both branches renaming to the *same* name is agreement, not a conflict:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#declines-when-names-agree)
```java
    //#region declines-when-names-agree
    @Test
    @DisplayName("declines when both branches rename to the same name")
    void declinesWhenNamesAgree() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "same rename",
            "void computeTotal() { }", "void chargeTotal() { }", "void chargeTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "an agreed rename is not a conflict");
    }
    //#endregion
```

A side holding two candidates for the rename is an ambiguity, and an ambiguity
is declined rather than guessed at:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#declines-ambiguous-shape)
```java
    //#region declines-ambiguous-shape
    @Test
    @DisplayName("declines when one side holds two candidates for the rename")
    void declinesAmbiguousShape() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "two candidates on one side",
            "void computeTotal() { }",
            "void chargeTotal() { }\nvoid invoiceTotal() { }",
            "void invoiceTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "an ambiguity is a human's decision, not a guess");
    }
    //#endregion
```

A one-sided rename is an ordinary merge — the changed side simply applies:

[../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java](../../../src/test/java/com/codebuddy/merge/MethodRenameConflictResolverTest.java#declines-one-sided-rename)
```java
    //#region declines-one-sided-rename
    @Test
    @DisplayName("declines when one side kept the base name")
    void declinesOneSidedRename() {
        Conflict conflict = new Conflict(ConflictType.METHOD_RENAME, ConflictFixtures.FILE,
            "one side kept the base name",
            "void computeTotal() { }", "void computeTotal() { }", "void invoiceTotal() { }");

        assertEquals(ConflictResolution.ResolutionKind.MANUAL, resolver.resolve(conflict).getKind(),
            "a one-sided rename is an ordinary merge, not a conflict to arbitrate");
    }
    //#endregion
```

## What it emits

- **Kind/strategy**: `REVIEW` + `MERGE_SAFE`, sticky and replayable; `DEFERRED`
  + `STICKY_REPLAY` when a recorded decision is replayed; the MANUAL fallback
  when it declines.
- **Resolved code**: branch 1's text, kept provisionally until the reviewer
  picks a name — a rename must be applied consistently across the codebase,
  which is beyond a single hunk.
- **Fix paths**: "Adopt one method name for both branches" (rename to branch
  1's signature everywhere / branch 2's / keep the base method) and "Make the
  rename decision sticky" (remember the choice for this method, removing the
  same conflict from every future update on this branch).

## See also

- [`../README.md`](../README.md) — the resolver index and the include rules
- [`../rename-conflict-resolver/README.md`](../rename-conflict-resolver/README.md)
  — the variable-level twin this resolver mirrors
- [`../../../ADDING_A_RESOLVER.md`](../../../ADDING_A_RESOLVER.md) — adding a resolver of your own