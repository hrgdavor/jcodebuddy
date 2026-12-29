# Pre-applying incoming OpenRewrite refactors before a merge

**Plan, 2026-12-28. Status: FOR REVIEW — the workflow after the merge attempt is deliberately
undecided (Q3, Q4 below); nothing here is scheduled in [`unified-plan.md`](unified-plan.md) until the
maintainer answers the open questions.**

## The problem this solves

A branch that carries an OpenRewrite refactor — a mechanical transformation across many files — merges
badly into a feature branch that touched the same code. The conflicts that result are
*refactor-vs-local-change*: one side rewrote the shape of the code, the other side changed its content,
and git compares the two shapes line by line. The review surface fills with noise: most conflicted blocks
are not semantic disagreements, they are "the refactor moved this" colliding with "the feature edited
that".

OpenRewrite refactors are deterministic: the same recipe over the same inputs produces the same output.
That means the refactor can be **applied to the feature side first** — and then the merge compares
*post-refactor code against post-refactor code*, and the conflicts that remain are real semantic
differences. This plan documents the workflow the maintainer described on 2026-12-28:

1. The merge is attempted and brings conflicts (git says so; or the review report shows a conflict
   pattern characteristic of a refactor — many files, mechanical changes).
2. **The user cancels the merge** (`git merge --abort`). The tool never aborts a merge on its own.
3. **Our tool makes an additional branch where only the refactor is done first** — a refactor-only
   branch off the feature branch tip, the recipe(s) applied, committed as a single named commit.
4. **The merge is then attempted** (on that branch, or after the refactor lands — topology is Q3).
5. **The flow after that is decided** — review, decision replay and history are Q4 and Q6.

## What "the refactor" is, mechanically (Q1 — open)

The tool must know WHAT to apply. Three candidate sources of truth, in the order this plan would try
them:

- **(a) Re-run the recipe.** The refactor is declared — a recipe FQN plus options (a `rewrite.yml`, or
  a section of the repository's `merge-config.json`, Q2) — and the tool runs it over the feature
  branch with the OpenRewrite machinery already on `merge-java`'s classpath (`rewrite-core`,
  `rewrite-java-25`, `rewrite-maven`, 8.90.4). This is OpenRewrite's whole premise: a refactor that
  cannot be re-run is not a refactor, it is a change history. **Preferred.**
- **(b) Replay a recorded journal.** The incoming branch carries a record of what the recipe changed
  (per-file WyHash before/after, or the recipe's own results document). The tool applies the same
  transformation to the feature side without re-running the recipe. Needed only when the recipe is not
  re-runnable — its inputs moved, its environment is gone. The journal's hashes follow the repository's
  one content hash (AGENTS.md § 0.1: WyHash64, CRLF-normalised).
- **(c) Cherry-pick the refactor commit.** Rejected as the primary path: the cherry-pick itself can
  conflict, which is the same problem one level down, now with no recipe semantics to lean on.

## Branch topology (Q3 — open)

The shape this plan assumes, with the one genuinely open choice marked:

```
feature ──A──B──────────────┐  (merge attempted here, conflicts)
                            │
        git merge --abort   │  (user cancels; the tool refuses to run mid-merge)
                            │
feature ──A──B──R           │  R = the refactor-only commit, on a branch
                   \        │   e.g. refactor/<recipe-name>, off B
                    merge?  │  ← Q3: which merge happens next, and where
```

- **Option 1 — merge incoming INTO the refactor branch.** The feature branch stays untouched until the
  review passes; the refactor branch carries R plus the merge, and lands on the feature branch (or is
  merged from) only when the review concludes. Cleanest separation, one more branch to keep.
- **Option 2 — land R on the feature branch first, then merge incoming.** Fewer branches; the refactor
  is part of feature history before it is reviewed, which is fine for a mechanical commit but makes
  "undo the refactor" a revert rather than a branch drop.

**If applying the refactor itself conflicts** (feature edits collide with the transformation): the tool
stops, names the files, and leaves the refactor branch as it is for manual work. It never auto-resolves
the refactor — a refactor the tool could not apply cleanly is exactly the case a person must see (Q6
proposes this as settled; say otherwise).

## The flow after the merge attempt (Q4 — open, the part left undecided)

The review surface does not change: `MergeReviewTool` runs on the new state and the report is what the
reviewer reads. What DOES change, and needs a decision:

- **Decision replay goes stale.** Recorded decisions are keyed by `ConflictSignature` — WyHash64 over
  the normalised code on both sides. Pre-applying the refactor changes both sides' code, so the old
  signatures no longer match and the sticky replays in `.jcodebuddy/merge-history/<branch>/decisions/`
  miss; the loader already reports stale decisions rather than mis-replaying them. Options:
  - **(i) Accept re-deciding.** Honest, zero machinery; wasteful when the refactor is orthogonal to
    the decisions (most refactors are).
  - **(ii) Carry a signature mapping.** When the tool applies the refactor, it records
    pre-refactor signature → post-refactor signature for every conflict block the transformation
    touched (it can compute both sides before and after); replay follows the mapping when the direct
    signature misses. More machinery, but the review keeps its memory across the refactor.
- **MergeConfig sets interact predictably:** generated files are rebuilt after the merge regardless
  (a refactor that touched `src/generated` is overwritten by regeneration — which is the point);
  compare-only files are never merged, so a refactor landing in them is applied or hand-decided like
  any other change there.
- **History shape.** The refactor commit R is mechanical and single-purpose; the merge commit that
  follows names both parents. The review tool's HEAD-vs-ours diff (`MergeReviewTool.lineChanges`)
  keeps working over either topology.

## Where the code would live (for the steps below, not now)

- A new tool in `merge-java` — working name `MergeRefactorPreapplyTool` — following the module's
  existing rules: **JGit as a library for every branch and commit operation** (the module never shells
  out to git), OpenRewrite for the recipe run (already on the classpath), the module's reporting split
  (Java writes facts, the page renders — DEC-027/029).
- **Guards, in the module's style:** refuse mid-merge (`MERGE_HEAD` present — the user aborts first,
  the plan says so); refuse a dirty worktree; a `--dry-run` that prints the refactor's file-level diff
  (WyHash before/after per file) without committing; the refactor commit's message names the recipe(s)
  and options applied.
- **Recipe declaration** (Q2): `rewrite.yml` at the repository root is OpenRewrite's own convention;
  a `merge-config.json` section keeps every merge-related declaration in one file. The plan leans
  toward the config file for discovery and `rewrite.yml` for the recipe definitions themselves.
- **Codegen interplay:** when a tool writes code outside a recipe run, the repository's rule is
  splicing into text (`SourceSplicer`, AGENTS.md § 2), never reprinting a tree. A recipe run IS
  OpenRewrite's own machinery and is exempt from that choice — but any manual patch the refactor
  branch needs afterwards is not.

## Open questions for the review

| #    | Question                                                                                       | This plan's lean                                                         |
| ---- | ---------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| Q1   | Source of truth for the refactor: re-run the recipe, replay a journal, or cherry-pick?         | (a) re-run, (b) as fallback when not re-runnable                         |
| Q2   | Where recipes are declared: `rewrite.yml`, a `merge-config.json` section, or both?             | config file for discovery, `rewrite.yml` for definitions                 |
| Q3   | Topology after R: merge incoming into the refactor branch, or land R first?                    | refactor branch (option 1) — feature stays clean until review passes     |
| Q4   | Decision replay across the signature change: accept re-deciding, or carry a signature mapping? | mapping (ii) — the review keeping its memory is the point of the history |
| Q5   | Scope: Java recipes only, or config/Markdown recipes too?                                      | Java only first (`rewrite-java-25` is what exists)                       |
| Q6   | The refactor application itself conflicts: hard stop naming the files?                         | yes — settled unless the review says otherwise                           |
| Q7   | Page involvement: none (CLI-only flow), or a report suggestion when the conflict pattern looks like a refactor? | none until the flow is proven on a real merge           |

## Step sketch (gated; opens only after this review)

- **P0 — this review.** Q1–Q7 answered; the plan either moves into [`unified-plan.md`](unified-plan.md)
  as steps or is amended.
- **P1 — survey.** What recipe-run machinery exists beyond the classpath (devrig, `jcodebuddy-core`,
  the `rewrite-migration/` record); what a re-runnability check costs; the journal format if (b) is
  needed. Read-only.
- **P2 — tool skeleton + guards.** `MergeRefactorPreapplyTool`: refuse mid-merge/dirty, `--dry-run`
  diff, JGit branch + single refactor commit, recipe declaration read (Q2's answer).
- **P3 — topology + replay.** Q3's branch flow end to end; Q4's answer implemented (mapping records
  written at refactor time, replay following them — or the re-decide path documented).
- **P4 — real-repo dry run.** On a reference project (or the next merge that brings a refactor): the full
  flow, measured — conflicts before vs after pre-application, decisions replayed vs re-decided.
- **P5 — docs.** README section, CHANGELOG, and the review page only if Q7 ever says yes.

## What this plan deliberately does NOT do

- It does not touch the merge automatically: the user notices, the user aborts, the user invokes.
- It does not resolve refactor conflicts itself (Q6).
- It does not change `MergeReviewTool`'s facts — the review surface stays what it is; only the state
  it reviews moves.
- It is not scheduled: no step id exists in [`unified-plan.md`](unified-plan.md) until P0 concludes.