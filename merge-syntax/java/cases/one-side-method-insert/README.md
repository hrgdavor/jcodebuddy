# one-side-method-insert

Synthesized in the shape of the 2026-12-28 one-sided-insertion merge — it carries no proprietary
code: the HEAD side of the block is
**empty** — that branch changed no structure here — and DEV inserted **one complete method**
(`canPong`) at the same point, before `canPing()`. "A method was simply added, nothing
fancy, and ours did not change any structure."

## How simple git breaks on it

Git's line merge has no notion of members: an insertion at a point the other branch also touched
fuses with that touch into one marked region, even though one side contributed nothing to it. A
line-based tool sees "the sides differ here" and stops. This module's own residual used to stop
too — "both sides must have changed something" (HEAD changed nothing) — and the block landed
**unclassified**: no answer, no explanation, markers left on disk.

## How the tooling solves it, and why

`ONE_SIDE_ADD` reads the block structurally, without a compiler: strip the lines the two sides
share, exactly one remainder may survive (the insertion), and that remainder must parse as
complete content — a whole member in a class body or whole statements in a method body. A fragment
declines, and so does anything the parser recovered (`J.Erroneous` nodes are parse failures in
disguise). The answer is the inserting side verbatim.

The one ambiguity left is **resurrection in its other clothes**: the empty side reading as "the
other branch removed content this side kept". `base.java` is the merge base's version without the
method — staged by the case repository as the index's stage-1 entry, the base evidence a real
mid-merge repository carries. It shows the inserted lines never existed, so nothing was removed
and nothing resurrected: the union is **applied** (`AUTO`/`KEEP_BOTH`/`STRUCTURE`), not suggested.
Without that evidence the same proven union stays a suggestion — the proof is of the lines, not
of their history.

## Files

- `conflicted.java` — the block in a minimal file with synthesized identifiers (lines 11–17 are
  the marked region, including the trailing tab line).
- `base.java` — the merge base's version: no method at that spot. Staged as stage-1.
- `expected.json` — the facts this case must keep, including the `narrative` every case carries:
  how git breaks on it, how the tooling solves it, and why the answer is safe.