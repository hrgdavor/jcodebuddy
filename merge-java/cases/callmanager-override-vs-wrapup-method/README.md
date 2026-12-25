# callmanager-override-vs-wrapup-method

A both-sides-inserted block at a member boundary: one side inserts a lone `@Override`, the other
side inserts a whole method at the same point. Pure-text resolution has nothing to splice — neither
side is a modification of the other, and the base carries neither — but the shape is **provable**:
the two changes touch different lines, so both can be kept, and the ordering is not a guess. This
is the case that made the provable subset of `STRUCTURAL_CHANGE` auto-apply, with the reviewer's
refuse kept.

## Where it came from

`nexios-server`, merge `TASK-10087-missed-calls-widget-save-selectted-widget-and-display-pending-calls-only`
into `DEV`, 2026-12-24: `src/main/java/com/hrg/ucc/server/core/CallManagerImpl.java`, lines 890-905.
The fixture reproduces the conflict block verbatim in a minimal parseable file; the surrounding
methods are stubs, because the block is the case.

The real repository's index (the ground truth a reading must not replace):

| stage          | what it holds at this point                                                  |
| -------------- | ---------------------------------------------------------------------------- |
| 1 (base)       | `checkMissed` with **no** `@Override`, and no `reloadWrapupSettings`         |
| 2 (ours/HEAD)  | `@Override` above `checkMissed`, and no `reloadWrapupSettings`               |
| 3 (theirs/DEV) | the new `reloadWrapupSettings` method, and `checkMissed` without `@Override` |

The history settles the direction, because a reading of the hunk alone cannot: the merge-base
`3b03cda` carries no annotation, commit `baba8891d` ("working version", on the HEAD branch only)
**added** `@Override` above `checkMissed`, and the DEV branch added the method at the same point.
An earlier reading of the same hunk said "our side removed the annotation"; the stages and the
commit above are what the record says, and the case pins the sides verbatim (`expected.json`,
`sides`) so the next reader compares readings against the fixture instead of against a verdict
name.

## What the tool concludes

- **type** `STRUCTURAL_CHANGE`, **shape** `UNKNOWN`, **state** `RESOLVED` — the member set differs
  and no shape is provable from a blank base, but the provable subset applies.
- **resolution** `AUTO` / `KEEP_BOTH`, **verification** `PASSED`, **analysis level** `STRUCTURE` —
  the union is applied because it discards nothing: the method first, then the annotation directly
  above the declaration that follows the block, so `@Override` stays attached to `checkMissed`.
  A branch-order union would have put the annotation before `reloadWrapupSettings` — compiles,
  wrong — which is why the ordering rule lives in the resolver, not in the union helper.
- **explanation** in plain words: both branches changed the same spot, the changes do not overlap,
  which side inserted the annotation, which side inserted the member, and that the answer can be
  reviewed or refused on the page. Auto-applied does not mean unreviewable.
- **fix paths** still offered, with `Keep the union of members` recommended and carrying the
  ordered union as its code, so the page prefills the editor with the answer it applies.

Every shape that is **not** provable still refuses and goes to a human: both sides inserting
members, an annotation beside a statement, both sides annotation-only, or a side that drops a base
line. Those refusals are pinned by `StructuralChangeConflictResolverTest`.

## Running it

From `merge-java`, either lane runs the same pipeline:

```
mvn -o -pl merge-java test -Dtest=MergeCaseCorpusTest
java -cp … com.codebuddy.merge.MergeCaseTool
```

The report lands in `merge-java/review/build/cases/callmanager-override-vs-wrapup-method/report.json`
— derived, gitignored, the artifact the review page renders and any later documentation renders.
The test asserts the facts in `expected.json` against that report, so a verdict drift fails here
with the drift named instead of surfacing as a surprise on the page.

## Adding a case

One folder per shape: `conflicted.java` (the block verbatim, in a minimal file), `expected.json`
(the facts the case must keep — summary counts, exit code, and per conflict type/shape/state/region/
sides plus resolution kind/strategy/verification/analysisLevel/resolvedCode and every fix path's
options and recommendation), and this README (what happened, what each side did, what the tool
concluded and why, what remains a human's decision). The schema is this case's `expected.json`.