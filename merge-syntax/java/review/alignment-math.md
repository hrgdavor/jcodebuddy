# The alignment math, archived (2026-12-26)

Archived on ask: "the freaky align math must be archived for maybe later use, or sometime it may
become useful, or at least for testing and verification by having different paths." This note is
the archive — the model, the two landing paths, the renderer's laziness the math exists to
defeat, the measurements behind it, and how to verify it again. The live rules stay in
`src/alignPanes.js`, `src/spacers.js` and `src/codeEditor.js`; this note is the reasoning and the
numbers, so a later change does not have to rediscover them.

## The display model this serves

Three editors — ours | result | theirs — show the same file from three documents that differ at
every change. The aim is IDEAL alignment: corresponding content on the same row in all three
panes, for most unchanged blocks if not all. When that holds, scroll sync is simple scrollTop:
one number, every pane, no per-pane arithmetic. Everything below exists to keep that one number
true on a canvas renderer that measures its content lazily.

## The two landing paths

A selection jump lands each pane once, via two paths that must agree:

- **Line path** (`codeEditor.jumpScrollLine`, the legacy rule and the DOM renderer's): a pane's
  own 1-based line space. Canvas writes `(line - 1 + spacerRowsBefore(map, line)) * lineHeight` —
  the spacer rows above the target counted, because the canvas view's write is in raw line
  heights. DOM resolves the position inside CodeMirror (`scrollIntoView`) and needs no arithmetic.
- **Row path** (`codeEditor.jumpScrollRow`, the alignment grid): 0-based rows of the SHARED grid.
  With spacers the change region occupies the same rows in every pane, so one row target serves
  all three and each pane writes `row * lineHeight` — the group's scrollTop lands identically. The
  row path is what a pure insertion needs: its empty side has no line at the region's top (the
  line is the anchor AFTER the block, a row below), which a per-pane line cannot express.

Both rules are the same three branches — STAY when the region is already fully visible where the
reviewer was, CENTER when it is shorter than the viewport, TOP-STICK otherwise — with the row
rule clamping at 0 where the line rule clamps at 1. `codeEditor.test.js` cross-checks them
branch-for-branch across a grid of inputs: the row rule shifted down by one must name the same top
as the line rule. That cross-check is the "verification by having different paths" the archive
was asked for: when the panes are ideally aligned the two paths are one answer, and a divergence
between them is a divergence in the alignment, caught headless.

The decision is made ONCE per jump and kept (`entry.jumpRow` / `entry.jumpTarget`): the prior
position is captured from the live view before it goes away (both the in-place path and the
re-creation path), so a correction pass re-lands the same target instead of re-deciding against a
prior that no longer exists.

## Why the math exists: canvas-view measures lazily

`@acode.app/canvas-view` counts a block widget's rows from the measured height of its DOM. A
spacer standing far above the first render window is never placed, so it counts as ZERO rows in
the height map until the idle measure pass (~30ms after the frame, stepping every 16ms) expands
it — and `keepAnchor` then moves `top` to hold whatever sat at the viewport top when the landing
write hit the stale map. Measured 2026-12-26 on the real report (row height 17.4px, viewport 537px,
hunk 5 ↔ the 890-905 card):

- The panes land identically (all three decide STAY at row 882, write 15347px).
- Ours then drifts +39 rows (16025px) — the 39 spacer rows above the anchor (17+11+11) counted
  once by the stale map's absence and again by the expansion; the merge panes drift +1 (their
  single far 1-row spacer). The left pane ends up showing the change region 39 rows below its
  top: the misaligned left side.
- After the expansion the height map is CORRECT (pixel of a line = its rows above × 17.4, spacers
  included) — only the write landed on the stale one.

## The three defenses, in order

1. **rAF correction** (`scheduleScrollCorrection`): re-applies the kept target next frame, for
   wrapped-line heights that turn out real after the write.
2. **Drift watcher** (`watchScrollDrift`, canvas only, jump rows only): answers each self-move of
   `top` the moment it fires — the drift and the re-land happen inside one task, so the
   misalignment is never PAINTED. Bounded (six re-lands, then it stands down); own writes are
   consumed by value (`wroteTop`) so a re-land's echo never answers itself. This is the fix for
   "small window when it is misaligned and then corrects itself" — the window between defense 1's
   world and defense 3 used to be painted (~30-150ms).
3. **Settle pass** (`scheduleScrollSettleCorrection`, canvas only, ~150ms): the backstop — once
   the measure passes have settled, re-apply the kept row on the correct map. A no-op where the
   landing held (the write matches and fires no event), which is why it is safe on every mount.

The DOM renderer gets none of 2 and 3: CodeMirror resolves positions inside itself and never
drifted.

## The stability layer: the map does not move when the selection moves (2026-12-26)

The three defenses above correct a landing the map moved under. The cheaper answer is for the map
not to move at all: a selection change is a marker change, and a jump between two changes that
share their documents must not re-create anything. Two rules keep the map selection-invariant:

- **Documents are stable per pane.** Every pane shows the same document across all selections —
  the left pane is branch 1's FILE, the rebuilt HEAD on a conflicted file (`sourcePanes.
  reconstructHead`), `sources.ours` on a clean one which IS HEAD, whether nothing, a block or a
  hunk is selected (`sourcePanes.selectionModelFor`). A document that moves under the selection
  (the left pane used to swap onto the rebuilt HEAD on a hunk selection, and later onto the
  reconstruction) trades its marked lines between selections and re-creates the editors on every
  jump — both halves of the 2026-12-26 stability report ("two line in left panel trade places",
  "should be just marker change causes dom render … to be slow"). HEAD-everywhere is also what
  makes the third report's placeholder real: branch 1's file LACKS the silent merges' spliced
  lines, so the walk pads that gap on the left pane with the empty placeholder block — tinted by
  whether the change is the selection — and the pad is the alignment, not a row the selection
  injects: the shared grid's row counts stay equal with and without a selection.
- **Hints are one construction.** Every selection branch keys the panes' gaps with
  `sourcePanes.changeGapHints` — the union order over the blocks' own ranges plus the change
  records' knowledge of every gap, with PER-CHANGE deltas. Separate constructions (union-only vs
  the records walk) give different hint lists over the same documents, hence different maps, so
  the in-place gate's `sameSpacerMap` escalates jumps that should repaint.

The escalation that remains is structural and honest: the block card's result pane is the editable
decision editor (its read-only facet and block mapper bind at state creation), so a block↔hunk
jump re-creates that ONE pane while ours/theirs repaint in place. Measured on the live file with
HEAD-everywhere: all three documents AND hint lists identical between 7/9 and 6/9; the model
rebuild costs 12–15ms (the HEAD splice plus the 'head' walk) and the alignment walk 5–6ms (HEAD
carries six gaps, the reconstruction had two); the remainder of the ~60–67ms handler is the result
pane's view build. Canvas trace of the same jump: every frame sample at the same top on all three
panes except a single 18px (one-row) sample on the REBUILT result pane, self-corrected by the
drift watcher inside ~6ms — the drift window used to be ~39 rows wide, painted for ~100ms.

## When this math can go

If every pane's document row count matched everywhere — ideal alignment without spacer rows —
landing would be the plain scrollTop the sync group already shares, and the row path, the
spacer-row arithmetic and all three defenses would be dead weight. Until then the spacers are the
alignment and the math is the bridge that lands the shared scrollTop on a canvas whose height map
lags its content. Retire it only with a replacement for BOTH jobs: putting the rows in the
documents (not decorations) and giving the canvas renderer an eager height oracle.

## How to verify

- Headless: `bun test` in `merge-syntax/java/review` — the sibling cross-check above, `jumpScrollLine` /
  `jumpScrollRow` branch tests, `alignPanes.test.js` (the walk, the tint map, anchor triples),
  `spacers.test.js` (widget heights and the row count), `codeEditor.test.js` (the prior capture
  on both paths, the mount guards).
- Live: the CDP probes in the repo-root `.tmp/` (chrome headless + `--remote-debugging-port`,
  click the `SampleManager` file row first): `probe-scroll2.js canvas|dom` traces per-frame
  scrollTop across a card→hunk-5 jump and screenshots each pane; `probe-jump.js canvas|dom`
  times the jump handler; `probe-align2.js` / `probe-spacermap.js` print the per-pane spacer maps
  and the row each pane puts a landmark at; `probe-block-tint.js` / `probe-marking-dom.js` check
  the tints. The trace is the regression test for the window: after the watcher, no sample shows
  the panes apart.
- Numbers worth remembering: row height 17.4px (the page pins `12px/1.45` on `.cm-scroller`;
  `lineHeightPxOf` reads it, the fallback 18 is only for no-DOM), viewport ≈537px ≈30 rows, the
  spacer map for hunk 5 on ours: 411:17, 417:11, 457:11, 852:12, 1156:1, 1542:1 — the first three
  (39 rows) are the ones that drifted.