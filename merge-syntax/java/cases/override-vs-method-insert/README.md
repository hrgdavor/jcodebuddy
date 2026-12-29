# override-vs-method-insert

A both-sides-inserted block at a member boundary: one side inserts a lone `@Override`, the other
side inserts a whole method at the same point. Pure-text resolution has nothing to splice — neither
side is a modification of the other, and the base carries neither — but the shape is **provable**:
the two changes touch different lines, so both can be kept, and the ordering is not a guess. This
is the case that made the provable subset of `STRUCTURAL_CHANGE` auto-apply, with the reviewer's
refuse kept.

## Where it came from

Synthesized in the shape of a real mid-merge repository (no proprietary code is carried): one side
inserted a lone `@Override` above a declaration, the other side inserted a whole method at the same
point. The fixture reproduces the block in a minimal parseable file; the surrounding
methods are stubs, because the block is the case.

The index stages (the ground truth a reading must not replace):

| stage          | what it holds at this point                                                  |
| -------------- | ---------------------------------------------------------------------------- |
| 1 (base)       | `checkPending` with **no** `@Override`, and no `refreshSettings`             |
| 2 (ours/HEAD)  | `@Override` above `checkPending`, and no `refreshSettings`                   |
| 3 (theirs/DEV) | the new `refreshSettings` method, and `checkPending` without `@Override`     |

The history settles the direction, because a reading of the hunk alone cannot: the merge-base
carries no annotation, the HEAD branch **added** `@Override` above `checkPending`, and the DEV
branch added the method at the same point. An earlier reading of the same hunk said "our side
removed the annotation"; the stages are what the record says, and the case pins the sides
verbatim (`expected.json`, `sides`) so the next reader compares readings against the fixture
instead of against a verdict name.

## What the tool concludes

- **type** `STRUCTURAL_CHANGE`, **shape** `UNKNOWN`, **state** `RESOLVED` — the member set differs
  and no shape is provable from a blank base, but the provable subset applies.
- **resolution** `AUTO` / `KEEP_BOTH`, **verification** `PASSED`, **analysis level** `STRUCTURE` —
  the union is applied because it discards nothing: the method first, then the annotation directly
  above the declaration that follows the block, so `@Override` stays attached to `checkPending`.
  A branch-order union would have put the annotation before `refreshSettings` — compiles,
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
mvn -o -pl merge-syntax/java test -Dtest=MergeCaseCorpusTest
java -cp … com.codebuddy.merge.MergeCaseTool
```

The report lands in `merge-syntax/java/review/build/cases/override-vs-method-insert/report.json`
— derived, gitignored, the artifact the review page renders and any later documentation renders.
The test asserts the facts in `expected.json` against that report, so a verdict drift fails here
with the drift named instead of surfacing as a surprise on the page.

## Adding a case

One folder per shape: `conflicted.java` (the block verbatim, in a minimal file), `expected.json`
(the facts the case must keep — summary counts, exit code, and per conflict type/shape/state/region/
sides plus resolution kind/strategy/verification/analysisLevel/resolvedCode and every fix path's
options and recommendation), and this README (what happened, what each side did, what the tool
concluded and why, what remains a human's decision). The schema is this case's `expected.json`.