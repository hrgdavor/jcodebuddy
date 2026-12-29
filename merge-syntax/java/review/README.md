# merge-syntax/java review page

The Phase 13 review display: a **jsx6** page that renders the report `MergeReportWriter` writes, so a
reviewer sees *what was decided and why* — the strategy, the verification outcome, the branches' own code
beside the result, the fix paths not taken, and the sticky decisions replayed — instead of a count.

It replaced the vanilla `scripts/merge-report/render.js` (deleted 2026-10-03). The reason is a rule rather
than a preference: DEC-027's 2026-10-01 amendment sends a page with **per-item review workflows** to
`jsx6`, and keeps vanilla for a page whose whole job is to render and hide a few blocks. This page is the
former, so it is `jsx6`, and it lives here — a package of its own — because a `jsx6` page is *built* and
therefore may declare a build dependency, while the root `scripts/` subtree stays dependency-free for the
vanilla renderers (AGENTS.md § 1).

## What it does

- **Three views, four layouts, ONE editor set** (2026-12-24, revised the same day): a top nav
  switches views — `init` (the launcher), `summary` (the run's counts, the file list whose rows carry
  each file's status and the decisions taken on it, and the export bar), `detail` (the open file).
  The detail view carries no header chrome: one slim top bar — nav, file label, the layout icon
  picker, renderer, dimming and align toggles, jump dropdown — then **ONE editor set** stretching across
  all the remaining viewport, then one slim action bar for the selected change. (The collapsible "merged
  silently by git around the blocks — N hunks" strip that used to sit above the panes is gone —
  the `diff` layout is the strip's home; hunks are picked from the jump dropdown.)
- The editor set is **selection-driven**: the jump dropdown (or a hunk click) picks the current
  change — a conflict/leftover block, or a hunk of a clean-merged file — and the panes show the
  **full source** with everything outside the selected change's region dimmed and the region itself
  bright and tinted; the result pane splices the selected block's resolution. The frame is THREE
  panes for EVERY change type — the arrangement never changes with the change: a hunk or a
  leftover carries the merge document in result and theirs alike (a clean-merged file's theirs IS
  the merge result). EVERY pane keeps its document across selections (the ask of 2026-12-26, the
  stability report): the ours pane is branch 1's FILE — the rebuilt HEAD on a conflicted file
  (`sourcePanes.reconstructHead`), `sources.ours` on a clean one which IS HEAD — in the unselected,
  block, leftover AND hunk views alike, so the lines a change marks never trade places with the
  selection. A document that MOVED under the selection (the old swap onto HEAD on a hunk, the
  later move onto the reconstruction) traded its marked lines between selections and re-created
  the editors on every jump. Where the silent merge spliced lines into the working file, branch
  1's file LACKS them: the alignment walk pads that gap with the empty placeholder block, tinted
  by whether the change is the current selection — the ask of 2026-12-26, the third report ("that
  area ... should have been empty placeholder and it should not affect alignment at all") — and
  the shared rows stay shared. Switching selection re-decorates and scrolls each pane to its
  own selected region IN ITS OWN DOCUMENT'S COORDINATES — a marker-only move over documents that
  did not change repaints IN PLACE (no view goes away; the selection branches share ONE gap-key
  construction, `sourcePanes.changeGapHints`, so the spacer map does not move either), and only a
  genuine shape change — the block card's editable decision editor, a document the selection
  splices — escalates to a re-creation. The dropdown entry carries "· accepted" / "· rejected"
  once a decision is taken. Layouts: `columns`
  (ours | result | theirs), `rows` (the same three stacked), `grid` (ours/theirs on top, result
  full-width below) and `diff` (the change strip as the body) — one icon button group in the top
  bar, one button per layout, the active one highlighted. The set
  stretches to the viewport under the fixed top bar and the panes are exactly equal-sized (one grid
  track each, `1fr` over a 180px floor). A scroll-sync group (loop-guarded, working in both
  renderers) keeps the panes at the same scrollTop while the user scrolls, and the SAME group
  aligns the horizontal axis too (asked 2026-12-25 — the reviewer compares the same column of
  code across the panes: `syncScrollLeft`, same shape, same loop-guard, same echo windows) —
  with one exception: in `grid` the result pane rides vertically only
  (`horizontalSyncAllowed`), its box being its own full-width track there. The group is scoped to
  the SELECTION and orphaned panes (a previous selection's, host already out of the document) sit
  it out, so re-selecting a change cannot let a stale pane's scroll drag the live ones to the
  bottom. (Measured 2026-12-25: columns — ours at 120px rides all three; grid — ours at 200px
  rides theirs while result stays put; back to columns — result rides again; vertical sync
  unchanged throughout.) A selection jump first lands each pane on its OWN selected region — two sides of
  different length cannot share one scrollTop and still show the change — and a brief settling
  window stops the jump's own scroll echo from pulling them back together before the user takes
  over. A second window does the same for the sync's own echoes: a pane the group just wrote to
  is an ECHO TARGET for a few hundred milliseconds (`SYNC_ECHO_WINDOW_MS` in `src/scrollSync.js`)
  because CodeMirror's measure pass corrects `scrollTop` right after any scroll — it pins the
  anchor line when the lazily-measured heights of the newly visible lines differ from its
  estimates — and propagating those corrections cascaded every pane's correction into the next
  (the group converged on whichever pane corrected last: a 3000px write landing the panes at
  2589, a wheel movement cancelled outright — the "scroll does not work on dom render mode" of
  2026-12-24). With both windows the group rides USER scrolls only; the rule is
  `syncContributionAllowed`, tested headless, and the window lengths are verified by real-time
  CDP probe. The canvas renderer adds one LATE correction (`scheduleScrollSettleCorrection`):
  canvas-view counts a block widget's rows lazily — a spacer standing far above the first render
  window counts as ZERO rows until the idle measure pass expands it, and `keepAnchor` then moves
  `top` to hold whatever sat at the viewport top when the landing write hit the stale map, so the
  panes land identically and drift apart afterwards (the misaligned left side of 2026-12-26: a
  card-to-hunk-5 jump left ours 39 spacer rows past the merge panes, the change region below its
  fold). The row target is kept once decided, so re-applying it once those passes settle (~150ms,
  canvas only) lands the same row on the correct map; where the landing held, the write matches
  the position and fires no event — a no-op on every jump that was already fine. Between the
  drift and that pass a window used to be PAINTED (2026-12-26, second jump report), so a drift
  watcher (`watchScrollDrift`) answers each self-move of `top` the moment it fires. The align
  math itself — the two landing paths, the grid contract, the measurements, the probes that
  verify them — is archived in `alignment-math.md`.
- **Two line-count rules, one document (2026-12-28, DispatchModule.java).** The offset walk
  (`sourcePanes.textLineCount` / `codeLineCount`) counts the lines a block occupies in each pane's
  document, and side text and code text reach the document by different routes, so they count
  differently. Side text is the marker parser's join of the side's lines with `"\n"`, so a trailing
  newline stands FOR a blank last line — `"a\nb\n"` is three lines of `sources.ours`, and counting
  it as two put every later block one line early and let the selected block's splice eat the blank
  line above the one it meant to replace. Code text is spliced, and both splices
  (`mergedResultDoc` and the block selection) normalise the fragment's ending first, so its
  trailing empty segment is the terminator, never a line. The same report exposed the merged
  document's other two leaks: a SUGGESTION resolution keeps its text in `suggestion.code` with an
  EMPTY `resolvedCode` by design — splicing that empty string read as a deletion and dropped the
  block's lines — and a MANUAL resolution's `resolvedCode` is the engine's
  `<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>` marker, the ABSENCE of an answer, which got
  spliced verbatim into the result pane as if the merge had produced it. Both now keep the ours
  side in the merged document (`mergedBlockCodes`), and an unanswered block's selection result
  pane keeps the ours side too — at a spot nothing resolved, the result is branch 1 until a
  reviewer resolves it.
- **Line alignment (2026-12-25)** — the top bar's `align` toggle, ON by default, session-only:
  the panes drift apart line by line because the three documents differ at every change block —
  the same logical line sits at a different row in each pane the moment a block above it costs
  lines on one side, and the scroll group's shared scrollTop then shows them unaligned. With the
  toggle on, `src/alignPanes.js` walks the panes' documents together — a line-based LCS with the
  common prefix/suffix trimmed, the LAST pane (theirs) the anchor, a gap's rows padding to the
  longest side — and `src/spacers.js` puts the difference back as CodeMirror **block-widget
  spacer rows**: blank rows between lines, never document text, so line numbering, undo history
  and `doc.toString()` do not move, and the gutter shows nothing opposite a spacer row (a spacer
  is not a line). The widget is inert (`ignoreEvent` — no cursor lands in a fake line), its height
  is exactly `count × lineHeight` in both `toDOM` and `estimatedHeight`, and the lineHeight is the
  host's computed `12px/1.45` box read per mount (`codeEditor.lineHeightPxOf`) — the same box both
  renderers lay text out at, so the panes cannot drift row by row. Both renderers show it: the
  DOM view renders the widget between lines, canvas-view's BlockLayer places the same widget DOM
  over the canvas and counts its rows from the measured height. The set is provided DIRECTLY to
  `EditorView.decorations` — never through a field: the facet's doc reserves vertical-layout
  influence for directly-provided sets ("the ones provided as functions … must not introduce
  block widgets"). The old field approach did measure as contributing height (`Facet.from` is a
  compute provider whose value resolves before the function filter) — but it was never the
  documented channel, and the invisible hunk 7 of 2026-12-25 was never the height at all: the
  row→pixel arithmetic read `view.lineHeight`, a property CodeMirror's view does not have, so
  scroll writes computed against an 18 fallback while rows render at 17.4px and deep jumps landed
  past the render margin (`codeEditor.rowHeightOf` reads the rendered box — the fix). The set is
  therefore fixed per mount: the map re-anchors on every re-creation (a selection whose map moved
  escalates to one, every toggle, a file switch); edits do NOT map through it (positions stay
  stale against the edited document until the next re-creation — a narrow window: the panes are
  read-only except in the block selection's result pane, and any document change escalates the
  next repaint); and a selection change repaints the tints on the live view by mutating the
  shared tint map the widgets read plus patching the rendered DOM (`retintSpacerDom`) — no
  effect, no re-creation. The blank block beside a marked single-line region carries the region's
  tint (alignPanes.emptyRegionTints — 2026-12-26: for a participant line the block carries the
  same tint the line KEEPS, and the block says the blank space stands in for the other side), and
  the change records' own knowledge of where an insertion sits re-keys the gap beside the pane's
  own change lines (sourcePanes' per-pane `hints` → alignmentSpacers), so the block never lands
  below the line it precedes (the mis-placed blank block of 2026-12-26). An EMPTY range — a side
  that carries no lines of the change, only the other side inserts — marks no LINE there: its
  anchor line stays ordinary source, dimmed like the context around it (the ask of 2026-12-26,
  second report: the anchor "is just an anchor and not an actual participant in the change"),
  while the blank block beside it carries the change's colour so the gap stays discernible as
  part of the change (the ask of 2026-12-26, third report: an uncoloured block read as plain
  padding) — and while its change IS the selection, the block carries the selection's tint, the
  same blue the merge panes' inserted lines carry, exactly like a participant line does (the ask
  of 2026-12-26, fourth report: the block stayed the plain change tint when its change was
  selected). Flipping the toggle re-creates the set through the same registry pass
  as the dimming toggle — scroll preserved — and off restores the natural layout exactly (the
  spacers are decorations; removing them moves nothing else). The rules are pure and tested headless
  (`src_build/alignPanes.test.js`, `src_build/spacers.test.js`, the toggle's contract in
  `src_build/codeEditor.test.js`); the wiring is `src/codeEditor.js` + `src/index.jsx`. Known
  limit: inside a gap the sides' extra lines stack rather than sub-align — the gap IS the change
  region, where which line corresponds to which is the reviewer's judgement.
- The panes show the **full source**: `sources.ours` / `sources.theirs` from the report (the whole
  file with every block replaced by that side's text) and, for the result, the whole file with the
  selected block's replacement spliced in — every selection shows the same documents (the
  stability ask of 2026-12-26), and on a conflicted file the ours pane is branch 1's file:
  `sourcePanes.reconstructHead` rebuilds HEAD from the records and every view shows it, so the
  merge's spliced lines are absent there and the alignment walk's placeholder stands in their
  place; lines
  outside the SELECTED change are **dimmed** via
  CodeMirror decorations — the DOM view fades them to 0.35 opacity with a subtle tint on the region,
  the canvas renderer draws dimmed lines in a muted colour because canvas-view's theme carries colour
   but not opacity. The dimmed complement EXCLUDES every change in the file
   (`sourcePanes.dimRanges`'s `keep` argument — the all-changes ranges): dimming fades the noise
   AROUND the changes, and the changes themselves stay visible under their tint — including the
   OTHER changes while one is selected. The dimming is a TOGGLE in the top bar, ON by default:
   flipping it drops the dimming and tints EVERY change in the file instead (`cm-change-focus`,
   amber), while the selection's lines carry `cm-block-focus` ALONE — a stronger blue both
   renderers read off one variable (`--cm-block-tint`): every change stays visible and the
   dropdown's change stands out. The selection's ranges are SUBTRACTED out of the change tints
   (`subtractRanges` in `src/codeEditor.js`) so no line carries two decoration classes: the DOM
   view renders each decoration as its OWN span and would nest them (the compound CSS stays as
   its safety net), but the canvas view merges a line's classes in `RangeSet.spans` order — the
   ranges' start order, not the array order — where overlapping tints let the amber win and the
   active hunk drew like every other one (measured 2026-12-25, pixel-scanned in both renderers).
   The editors are re-created through the same registry pass the renderer switch uses
   (`paneDecorations` in `src/codeEditor.js` is the rule; the per-pane-document all-changes
   ranges are `sourcePanes.allChangesRanges` — each pane's own coordinate space, hunks anchored
   when their range is empty — all tested headless). A report without `sources` (the sample
   build) falls back to side-text-only panes with no dimming. A re-creation preserves each pane's
   SCROLL: `remountAll` reads the line at the top of the viewport before the view goes away
   (`topVisibleLineOf` in `src/codeEditor.js` — the portable scroll state; a px offset lands on a
   different line once the fresh view re-measures its wrapped lines) and the new mount lands it,
   so a toggle does not move the view — verified by real-time CDP probe in both toggle directions
   and at the top of the document. The editors are **CodeMirror 6**
  (Java highlighting, line numbers, NO word wrap — long lines scroll sideways, the ask of
   2026-12-25, which also makes the line-space scroll metrics exact: one line, one height; sides
  read-only, result editable and wired to the decisions flow's code state) with the renderer setup
  jsxed uses: an optional GPU canvas renderer (`@acode.app/canvas-view`) resolved URL
  `?editor=canvas|dom` → localStorage `merge-review.editor.render` → default canvas, falling back
   silently to the DOM editor when WebGL2 is absent or the canvas fails — and the canvas package
   registers a GLOBAL CodeMirror base theme on first import (`.cm-scroller { overflow: hidden }`),
   which would arrive at every DOM editor built afterwards and kill its scrolling silently
   (`scrollRectIntoView` skips a box it does not consider a scroller — measured 2026-12-25: the
   selection jump and the wheel both died after any renderer switch — canvas-view bumped to
   0.0.19 on 2026-12-25 and the behaviour survived the bump, the override re-verified live); the
   page CSS undoes the
   theme on the DOM editors only, at a specificity above the theme's single-class selector
   (`.cm-editor:not(.cv-editor) .cm-scroller` in `index.html`). The canvas view's scrollbar is
   drawn as an indicator ONLY — no thumb drag exists in the package (0.0.18 ≡ 0.0.19 in scroll
   code, measured by diffing the dists 2026-12-25; a mouse drag on a strip fell through to its
   MouseSelection — dragging the vertical strip moved scrollLeft by 88px instead of scrolling) —
   so the page adds the drag: capture-phase pointerdown on the pane host claims the edge strips,
   suppresses the package's own handling, and maps the pointer 1:1 onto the thumb via
   `scrollbarThumbTravel` (canvas-view's own thumb geometry), writing the scroller's defined
   property the way the group's sync does (measured: +100px drag → +7820px scroll, symmetric back,
   group rides). The DOM view keeps its native scrollbar. The rules live in
   `src/views.js`, `src/renderMode.js`, `src/sourcePanes.js` and `src/scrollSync.js`, the mount in
  `src/codeEditor.js`, all tested headless. The scroll implementation on top of canvas-view is
  written up for sharing in [`doc/canvas-view-scrolling.md`](doc/canvas-view-scrolling.md), its
  code snippets injected from the real source by `@hrg/inject-examples` (root `inject:examples` /
  `check:examples`).
- **The change classes (2026-12-26)** — every change in the report belongs to exactly one of three
  classes (`src/classes.js`; the rules are pure and tested headless in `src_build/classes.test.js`):
  `trivial` — git merged it silently (a `changes` record); `tool` — our tooling answered it (every
  conflict of the block carries an answer: an automatic resolution, or a suggestion the tool worked
  out and offers); `conflict` — a person must decide (an unanswered conflict, or a leftover block,
  which is a conflict on disk full stop). The class is a fact about the data, not about the
  selection, and the page shows it in two places with ONE vocabulary: the **file list's count
  badges** — "N trivial", "N tool-resolved", "N still conflict", green / purple / red, each badge's
  tooltip naming what the class means — and the merge view's **gutter scroll marker**: a coloured
  icon beside the line numbers on EVERY line of every change region, in BOTH renderers (the day's
  sixth report: the region's tint is rather thin, so the per-line icons make the region
  noticeable). The ask of 2026-12-26's
  second report moved the marker off the lines ("the underline was too aggressive and noisy") onto
  a gutter column (`codeEditor.classMarkGutter`: a CM6 `gutter` placed BEFORE `lineNumbers()` in
  the extension order — the same side canvas-view draws its marker columns on). The glyphs are
  PANE-AWARE (the day's third report: the arrows are the RESULT editor's; the sides depict plus
  minus for the simple insertion or deletion — `classes.js`'s MARK_GLYPHS_BY_PANE via `markGlyph`):
  the result pane keeps the arrows and dots — it is the document the merge produced, and its arrows
  point the way the lines TRAVEL (the day's fifth report): a green ← marks where lines came in from
  THEIRS (the theirs pane sits right of the result, so lines flowing in travel left — a theirs-side
  simple insert, or a rewritten region whose result lines differ from ours') and a blue → where
  lines OURS carried are gone from the merge (the arrow points right, away from the left pane they
  came from) — while the two
  sides carry +/− instead, and ONLY where the pane's own document carries the change's lines: the
  empty range (`allChangesRanges` tags it `anchor`) means that side did not contribute, so it
  carries no icon there and the blank block stays discernible through its tint alone (the day's
  fourth report). The result pane keeps its → at a deletion's anchor — there the arrow is the
  merge's own story, lines left the result. The dots are class facts and stay ● in every pane:
  purple on a tool-resolved block, red on a still-conflict one. Both renderers read ONE marker: the
  DOM view appends the marker's `toDOM` span and the page's CSS paints the glyph (`--mark-*`
  variables); the canvas view asks the marker's `toCanvas` first (a dot shape or text, drawn from
  `classes.js`'s MARK_COLORS — the side glyphs are ASCII so the canvas glyph atlas rasterises
  them) — the hexes are one palette held in two places. The marks ride the
  pane's change ranges' `mark` field (`sourcePanes` tags every range: a hunk's acting side via
  `hunkMark` — the record is a diff of the OURS document against the MERGE result, so the side
  carrying the lines tells who acted — a block its class), and a selection move rebuilds them in
  place through the same one-transaction effect shape the tints use (`setClassMarks` +
  `classMarkField`). The auto-merge guard's verdict
  (`AutoMergeGuard`, Java side) rides the same list: the summary's "auto-merge guard" chip and a
  red per-file badge ("guard: N", the first violation named in its tooltip) appear when
  `summary.autoMergeGuardViolations` / `file.autoMergeGuard.violations` are non-zero — a tooling
  failure the reviewer must see before trusting a file's unconflicted parts.
- The **jump dropdown** lists every change in the open file — for a conflicted file its conflict and
  leftover blocks plus the silent-merge hunks git merged around them, for a clean-merged file its
  hunks — labelled with the line range, the type, whether the run resolved it easily (AUTO/REVIEW)
  or a human is needed (MANUAL/leftover), and "· accepted" / "· rejected" once a decision is taken;
  every title LEADS WITH ITS ORDINAL — `3/9` — its place in the list as displayed
  (`sourcePanes.jumpEntries`'s `numbered`, counted after the file-order sort): the reviewer knows
  where in the process they are, and the number is what they cite when reporting a problem with
  one change (the ask of 2026-12-26, jump-list report). Since 2026-12-28 it is a **custom menu, not
  a plain `<select>`** (the ask: "nicer and show each change its badge like summary has"): the
  button shows the current change, a per-class counter head (`classCounts`) sits above the list,
  and every row carries its change's class badge — trivial / tool-resolved / still conflict, the
  same vocabulary and colours as the summary rows and the gutter marker (`jumpMenu.entryClass`:
  a block's class is its block's, a leftover is a conflict, a hunk is trivial by definition). The
  menu closes on pick, on an outside click, or on Escape; its active row follows the selection
  imperatively so the top bar never rebuilds on a jump.
   picking one switches the editor set to that change and lands each pane on it where it can be
   read (`codeEditor.jumpScrollLine`): already fully visible in the current viewport → the group's
   scroll does not move and the highlight just lands — the check reads the PRIOR set's top line,
   captured at mount while the old view is still in the registry (jsx6 builds the new subtree
   before removing the old); shorter than the viewport → centered instead of stuck to its top;
   taller than the viewport → top-stick, the old behaviour. (Measured 2026-12-25 in a 150-line
   viewport: the first jump centered at 46% of the viewport, a second change already on screen
   moved the group by one line-top snap only, a far one centered again at 46%.) The list is in
   FILE order, not kind order: a block between two hunks lists between
   them (reported 2026-12-25 — the block sat first in the box while its lines sat mid-file, and
   the reviewer reads the code top to bottom). In the `diff` layout the strip's hunks are
   clickable selectors too — and so is the
   source itself: a click inside a pane's change range selects that change
   (`sourcePanes.changeAtLine` maps the clicked line to the change it lies in, `tagIndex`
   resolves its position in the file's block/hunk list — the same keys the dropdown's entries are
    built from); a drag past 5px — a text selection — does not select. Alt+scroll steps the
    same selection (`sourcePanes.wheelStep`): ONE discrete wheel event is one change — down for
    the next, up for the previous — because the reviewer's mouse steps discretely, and the
    accumulated-threshold rule this replaced sat just above a notch, so every step took two
    clicks (measured 2026-12-25); smooth-scroller bursts are deliberately not optimized for. The
    gesture owns the wheel while Alt is held (no native scroll); without Alt the panes keep
    scrolling natively, selection untouched. The wheel listener runs in CAPTURE and stops the
    event at the host: canvas-view's surface binds its own wheel handler that maps the delta onto
    scrollTop without checking defaultPrevented, and in bubble order it moved the hovered pane
    before the step ran, so the landing's stay check read the moved position as the prior one and
    kept it (measured 2026-12-26: Alt-step 3/9 to 4/9 moved only the editor under the mouse).
- **The git-changes awareness layer** (2026-12-24): the report lists EVERY file the merge touched,
  not only the conflicted ones. Clean files git resolved alone carry `changes` — their line diff vs
  HEAD, line endings normalised — and whole sources too (ours = HEAD, theirs = the merge's result).
  A CONFLICTED file's `changes` walks TWO documents: `MergeReviewTool` computes it as the diff of
  HEAD against `sources.ours` (the merge result outside the blocks, no marker noise), so a record's
  ours-side coordinates and lines belong to HEAD while its theirs-side ones belong to the
  ours-side reconstruction — and the result/theirs panes show `sources.theirs`, which differs from
  `sources.ours` at every block by exactly that side's delta. HEAD's text is NOT in the report
  (`sources.base` is null), so the page rebuilds it: `sourcePanes.reconstructHead` reverse-splices
  every record back onto `sources.ours`, descending by theirs coordinate (verified against the
  real report: the 5-tab `Agent agent = conversation.getAgent();` line deleted at HEAD-417 lands
  on the record's own ours coordinate). A conflicted file's ours pane is that rebuilt HEAD in
  EVERY view, so a hunk's position in it reads off the record's OURS coordinates — the same walk
  the unselected view marks, the lines a change marks never trading places with the selection (the
  stability ask of 2026-12-26) — and an insertion's empty ours range anchors there while the walk's
  placeholder carries the tint; result/theirs — the merge
  document — at theirs coordinates mapped through the block deltas before the hunk: the same
  deleted line can be bright in one pane and absent from another, and the panes' line numbers and
  scrolltops differ by the silent merges' drift, which each pane's own scroll accounts for. The
  block deltas model the side TEXTS, not the whole documents: a side text ending in a newline
  splices one extra blank line into its document (measured 2026-12-25 — branch2's text ends in
  `\n`, branch1's does not, so `sources.theirs` carries one line more than `sources.ours` at the
  890–905 block and the modeled mapping sat every line after it one early: hunk 7 lit the
  unchanged `setInstanceId` line instead of the added `refreshSettings(call);`).
  `sourcePanes.snapRangeToLines` closes the gap — the record carries its own lines
  (`theirsLines`), so the modeled theirs range is searched for them verbatim within a window of
  lines and snapped to where they actually sit; nothing found, the modeled range stands. The
  summary file list is therefore the awareness list: `conflicted — N block(s)` (git could not
  resolve alone) against `clean — git merged alone, N change(s)`. Above the list sit two **view
  filters** (`src/filters.js`, the ask of 2026-12-28: "filter view to see/unsee generated and
  trivial so I can focus on conflicts"): **hide generated** drops the report's generated rows —
  they are rebuilt after the merge, not merged — and **hide trivial** drops the files whose every
  change git merged silently, with no block and no leftover (a file carrying a tool-resolved block
  stays visible: the accept is still the reviewer's work). Compare-only files are exempt from both
  toggles — they are review by design. Both toggles are off by default, remembered across visits
  in localStorage (`merge-review.summary.filters`), and a toggle flips the rows' visibility
  imperatively — no row is ever re-created by one. In detail the silent-merge hunks
  live in the jump dropdown and in the `diff` layout's strip; the editor set keeps its three-pane
  frame for them too — a clean-merged file's panes are ours-HEAD | merged result | theirs with the
  selected hunk bright, unchanged. Known scope limit: branch 2's raw file is not in the report
  either — the theirs pane carries the merge document's theirs side, not branch 2's original file.
  The rules live in `src/changes.js` and `src/status.js`, the reconstruction and the coordinate
  mapping in `src/sourcePanes.js`, all tested without a DOM.
- The older side viewer (BASE / BRANCH 1 / BRANCH 2 / RESOLVED chips, the "current line" line viewer,
  per-line composition rows) is no longer rendered anywhere in the detail view: the modules
  (`src/sides.js`, `src/lineViewer.js`) stay tested, but nothing renders them.
- The action bar under the editor set carries ONE muted line for the selected change — type ·
  resolution kind · conflict state (`open`, `settled by a stronger claim`, `partially settled`) ·
  verification · lines — plus the resolver's one-sentence explanation, the warnings list, and the
  fix-path options as buttons (A3 — an option prefills the result editor with the code choosing it
  applies: "Apply branch 1" is branch 1's text, "Keep the union of members" is the deduplicated
  union). A path with no recommendation says so in the bar instead of leaving silence that reads as
  agreement.
- The engine's **manual marker never prefills the editor and Accept refuses any code still carrying
  it** (U2 — it used to prefill, so pressing Accept exported the 46-char marker as the resolution).
- A block with **no base side** (git's default merge style records none) says how to get one:
  re-merge with `git config merge.conflictStyle zdiff3` so the markers carry the base, then re-run
  the tool for the per-line view (A4).
- Renders the report's `leftoverBlocks` — blocks the tool left marked that no detector classified —
  as cards of their own, under "blocks the tool could not classify". They carry no conflict entry, so
  a page reading only the conflicts list showed such a file as clean while its markers were on disk
  (observed 2026-12-24 on a real merge). The summary bar's "unclassified" chip now carries exactly
  this count; review, manual, suggestion and unapplied-replay counts have their own chips. Each card also
  renders the block's **sides** with the same viewer as a classified conflict (2026-12-24): a leftover
  is what the reviewer resolves by hand in the editor, and the sides are what each branch did to
  those lines — before this the card named the outcome and nothing else.
- The interactive parts of a card — collapse toggle, line viewer cursor, accept guard, confirm box —
  keep their state in a **plain Map keyed by card** and update the DOM **imperatively** from the
  handler (2026-12-24). A signal read inside a subtree the renderer may rebuild leaks one subscription
  per rebuild — the framework does not dispose the old binding — and a write then iterates a listener
  set that grows as it goes: the toggle click that hung the page was that loop. The Map survives any
  rebuild, and an imperative update touches exactly the nodes the handler captured. Only leaf bindings
  driven by the accepted-decisions and selected-file signals stay reactive.
- **Starts the review itself when it is served** (2026-12-24): a launcher panel — the folder to review
  and a classpath file, either one enough, because a lock is written into the module it classifies and its
  own directory is the folder the review runs against — one **Start analysis** button sits between the
  header and the export bar.
  The button posts to the server, which runs the folder-level review tool (`MergeReviewTool`: the
  conflicted set from the repository's own index, read through JGit as a library) and rebuilds the page
  with the fresh combined report; the page reloads onto it. A `file://` page has no server to ask, so the
  panel is part of the served enhancement only (`save.js`'s rule) and the standalone document is
  untouched. The payload rule lives in `src/launcher.js`, tested without a DOM; the server's side of the
  endpoint answers 400 for a folder that is not there or not a repository, 409 while an analysis runs,
  and 500 when the tool wrote no report — whatever its exit code said. The classpath field takes the
  shapes a real classpath comes in: paths, and Maven coordinates `group:artifact:version` located in the
  local `~/.m2/repository` — so a `classpath-lock.txt` can be pointed at as-is (2026-12-24: a reviewer
  pasted a lock of coordinates and the path-only reader refused the whole file on the first colon). An
  entry that does not exist on this machine is a **reported skip** — the status line names it and the
  place that was looked in — never a refusal of the whole review: a committed lock carries platform-native
  jars (netty's macos/epoll/kqueue natives) that cannot exist everywhere. In-project dependencies leave the
  lock as project-root-relative references, `<module>/target/classes`, so the lock never depends on a
  sibling module having been installed. A module overrides that from its POM —
  `jcodebuddy.classpath-lock.siblings=coordinate` in its or an inherited POM's `<properties>` — and
  in-project dependencies then leave the lock as coordinates like every other dependency; both shapes
  read unchanged. On top of the file the review adds each conflicted file's own module build output —
  `target/classes`, plus `target/test-classes` for test files — because the lock names a module's
  dependencies and leaves its own output to its runner; without it, a fragment referencing the module's
  own types resolves to nothing and escalates instead of deciding.
- Emits **one self-contained HTML file**. Two reasons, and the second was found by measurement: the page
  opens from `file://` (double-click) and inside the JetBrains JCEF webview, and an ES module loaded with
  `<script type="module" src=…>` is **CORS-blocked on `file://`** (null origin), which renders a blank page
  that looks perfectly fine on disk. So the bundle is inlined, and the map reference is stripped with it.
- Says where its data came from. The header prints the report's path, and the badge reads `sample data`
  when the build had no real report to inline — a screenshot can never be mistaken for a run's evidence.

## Run it on one file

This is the flow when a merge is stuck on a specific file, and it is the one to reach for first.
**No webview, no server, no host is involved** — the page is a single self-contained HTML file that opens from
`file://`, which is what keeps this usable on a machine where nothing else is running. (The maintainer's rule, and now a rule in AGENTS.md § 2: the webview is not a requirement for many tools.)

```sh
# 1. Analyse the file and build the page. This is a DRY RUN: the file is not touched.
bun run merge-syntax/java/scripts/merge-report/review-file.js src/main/java/com/example/OrderService.java \
    --branch feature-payments \
    --classpath-from target/classpath.txt        # optional, and worth it - see below

# 2. Open the file:// path it printed. Review each block, accept what you can (or press
#    "Apply all resolved"), then press "Download decisions.json".

# 3. Record AND APPLY what you accepted, with the same tool that analysed the file:
bun run merge-syntax/java/scripts/merge-report/review-file.js src/main/java/com/example/OrderService.java \
    --branch feature-payments \
    --apply-decisions ~/Downloads/decisions-feature-payments.json
```

Then look at the file. What the engine and your decisions covered is written; **every block nobody decided keeps
its conflict markers**, so the parts this engine will not guess are left for you to finish in your editor. That
separation is deliberate: the page is where you decide, the file is where you finish, and neither pretends to do
the other's job.

**The classpath is what makes a conflict about your own types resolvable.** Write it out once:

```sh
mvn -q dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
```

and pass `--classpath-from target/classpath.txt`. Without it the resolver sees only the JVM classpath: JDK
types still resolve, your project's own types escalate with a warning saying so, and you will see more blocks
left for you than there needed to be. `--classpath <entries>` takes the entries directly (separated the way the
platform separates them) if you already have them in a variable.

### The controls

| Control                          | What it does                                                                                  |
| -------------------------------- | --------------------------------------------------------------------------------------------- |
| **Accept** (per change)          | Records your decision for *that* conflict: the fix path you picked and the code in the box.   |
| **Apply all resolved**           | Accepts every conflict that already has an answer, leaving the refused and human cases alone. |
| **Download decisions.json**      | The export `--apply-decisions` is pointed at. The one write a `file://` page can do.          |
| **Apply to files** (served only) | Posts the same document to the server, which runs `MergeFileTool --decisions … --apply` per decided file and writes the accepted blocks into the repository; the bar shows one outcome line per file. Blocks nobody decided keep their markers. Decided **generated** and **compare-only** files are skipped and named — see [folder sets](#folder-sets-merge-configjson-and-what-each-handling-does). |
| **Clear**                        | Empties the accepted list, for when you want to start the pass over.                          |

Accepting twice for one conflict **replaces** rather than doubles, and "Apply all resolved" never overwrites a
decision you made by hand for the same conflict — the hand-made one is the more specific statement.

### What the engine will not apply, and why

Two rules decide whether an accepted decision reaches your file, and both were established by running the flow
on a real mid-merge repository rather than by reading code:

1. **A block with more than one conflict is never applied by the tool, however many you decide.** One block can
   carry several conflicts at once — the `import-add-both` sample produces a block holding both a `COMMENT_ADD`
   and a `STRUCTURAL_CHANGE` — and the tool refuses to compose them into one answer, because composing them is a
   judgement about the whole block rather than about either conflict. Decide all of them in the page and the
   report will say so; that block is still yours to finish in the editor. This is why the page shows you each
   conflict, and why a block that stays unresolved after accepting everything is not a bug in your decision.
2. **A whole-block answer is what an editor writes; a fragment may not be enough.** When a resolution is applied
   automatically (or replayed as a single-conflict recorded decision) its code replaces the block, so a one-line
   fragment of a thirteen-line block is refused rather than half-written. Use the textarea: take a whole side, or
   write the block you want.

The reliable way to tell which case you are in: run the flow, then read the per-block line the tool prints.
`LEFT_MANUAL` with "at least one is manual" means a conflict in that block still has no answer; a block that
keeps its markers after you accepted everything is rule 1.
### Report schema v2: explicit conflict bindings

Report `schemaVersion: 2` adds `conflictIndex` and `conflictSignature` to every resolution.
`conflictIndex` points into the report's `conflicts` array; `conflictSignature` must equal that
conflict's `signature`. `blocksOf` and the decision export consult both fields and never pair by
position. This is required when tiered resolution leaves more conflicts than resolutions: the
settled conflict was never asked and has no resolution of its own.

Accepting a decision from a schema-v1 report is disabled and the page shows why: without the
binding fields a positional pair is a guess, and a guessed pair can attach an answer to the wrong
conflict. Regenerate the report with the current writer. The run summary also reports
`suggestionResolutions`, `unappliedReplays`, `attentionFiles` and the exact `leftoverBlocks` count;
the summary bar shows those counts separately.

### Reading it per block

The page groups by **conflict block**, not by conflict, and each group says what it still needs: how many
conflicts are in it, how many are decided, and one sentence about what is missing. A block that carries more
than one conflict is marked and says so explicitly, because the tool will not compose several conflicts of one
block into a single answer — accepting all of them there is still not an answer, and the block is finished in
your editor.

That reading depends on one fact from the report: a conflict's `region` is its **block's** place in the file.
Inside `MergeFileTool` the detector works on the block's slices, so the regions it produces are block-relative —
the first version of this page reported "lines 1–1" for a block at lines 9–21, and two conflicts of one block
were indistinguishable. The tool now stamps the block's own region on the conflicts it reports, which is what
groups them, and a test in `MergeFileToolTest` holds it.

### A parameter both branches added: the union, and the call sites

A `PARAM_ADD` conflict — both branches inserting parameters into the same signature — is resolvable: the
tool renders the union (each side's insertion at its own position, ours first where both anchor at the
same one) as a suggestion like any other answer. Beside it the action row carries the shape's own facts
(`paramAddView` in `src/classes.js`): the enclosing method's name, whether the base parameter list was
inferred from the lines both sides kept (a default-style block carries no base section; the resolution
says so in its warnings), what each side added — and a table of every **call site** of the changed
method with its merged arguments. The call sites are found by name, project-internal, without a
classpath, in both sides' trees; each side's argument additions are assumed correct and merged the way
the signature is merged, and an inserted argument that names none of the new parameters is a rewrite —
the table says review by hand rather than guessing. This is phase one, the list: nothing is patched
yet; the combined signature+call-site patching UI is the next pass. A method the fragment could not
name, and a scan that found no callers, are each shown as their own honest note.
### What is written where

The decisions are recorded into the branch's history (`.jcodebuddy/merge-history/<branch>/decisions/`), which
is what makes the next update replay them instead of asking again. Recording and applying happen in one run,
because a reviewer who picked an answer wants it used.
## Try it on a temporary test folder

To look at the page without touching your own repository — and to rebuild that environment every time you change
the UI — one command builds a disposable mid-merge git repository from a test fixture, analyses it, and builds the
page from the result:

```sh
bun run merge-syntax/java/scripts/merge-report/test-env.js                        # the default fixture
bun run merge-syntax/java/scripts/merge-report/test-env.js --list                 # what can be simulated
bun run merge-syntax/java/scripts/merge-report/test-env.js import-add-remove-same # another fixture
bun run merge-syntax/java/scripts/merge-report/test-env.js ../my-cases/my-case    # your own fixture
```

You get a real repository at `.tmp/merge-review/test-env-<fixture>`, left mid-merge (git shows
`UU PaymentProcessor.java`), with **no recorded decisions** — a clean place to try things. It explains itself: its
own `README.md` names the three commits and shows the conflict as git sees it, and `expected/` holds each side's
diff, which is what to compare the page against. A fixture is a directory of three complete versions of one file —
`src/test/resources/fixtures/<case>/{base,ours,theirs}/*.txt` — and a path works as well as a name;
`merge-syntax/java/scripts/git-sample/README.md` is the reference for making one. The command finishes by printing the
`file://` URL to open, the report it used, and the two commands below.

### Rebuilding after a change

| What you changed                                                                              | What to run |
| --------------------------------------------------------------------------------------------- | ----------- |
| `src/index.jsx` (the page), `src/decisions.js` (the export format), `index.html` (the styles) | the page only, keeping the repository and the report: `cd merge-syntax/java/review && bun run src_build/build.js --report <report>` |
| anything about the environment itself — decisions you recorded, edits, a half-finished merge  | the whole thing again: `bun run merge-syntax/java/scripts/merge-report/test-env.js <fixture>` — `--force` replaces the folder outright |

Both are safe to repeat, and neither touches your own repository or the committed tree. What is *not* safe is
trusting a page that is still open from an earlier run: each run regenerates the report for the file it analysed,
so reload the page and check the report path it prints in its header.

### Before you judge what you see there

The two shipped fixtures produce a block carrying **several** conflicts, and the tool refuses to compose several
conflicts into one block answer — `LEFT_MANUAL` there is correct rather than a bug (see "What the engine will not
apply" above). So this environment is for the **page**: the per-resolution cards, the three sides, the fix paths,
the accept controls and the export. The apply half is exercised by `MergeFileToolTest` in the module's own test
suite, which builds its payload the way this page does and asserts the file changes.
## Read-only example mode (generated merge-syntax docs)

`merge-syntax` reuses this real app for its generated example pages: each card's
**Open live UI** button opens `docs/site/live/index.html?file=<example>` and lands on
the three-pane detail view for that example. This is an explicitly separate mode, not
a merge-java report: the generated report sets `exampleMode: true`, and the app:

- opens the detail view directly and omits the normal init/summary navigation;
- shows the example's type, kind, strategy, explanation, evidence and diagnostics;
- does not render Accept, Reject, block actions or the export bar.

The report inputs are the merge-syntax example catalog's base/ours/theirs text, and
its outcome fields come from `resolveMerge`; no merge-java conflict or verification is
claimed. The builder's `--generated-dir`, `--source-label` and `--repo-label` options
let the docs build run with isolated generated data and stable, checkout-independent
labels. Normal review builds (no `exampleMode`) are unchanged.

## Use it

```sh
bun install                                     # once: esbuild only (the jsx6 libs are aliased, never installed)

# a real report, from the merge engine's own API:
bun run ../scripts/merge-report/sample-report.js

cd merge-syntax/java/review
bun run src_build/build.js --report ../../.tmp/merge-review/merge-report.json
bun run src_build/screenshot.js --height 3000   # headless Chrome + a pixel measurement
```

`build.js` defaults to `<merge-java>/.jcodebuddy/metadata/merge-report.json` (where a real run writes it)
and falls back to the committed `sample-report.json`; naming a report that does not exist is **misuse and
exits 2** rather than silently rendering the sample. `screenshot.js` fails when the page is blank, which is
how the `file://` CORS failure above was caught rather than shipped.

## Where the jsx6 checkout comes from

`<repo>/.jsx6` — cloned from <https://github.com/hrgdavor/jsx6> and updated on demand
(`git -C ../../.jsx6 pull --ff-only`); `JCODEBUDDY_JSX6_DIR` overrides it (AGENTS.md § 2). It is gitignored,
and `src_build/esbDef.js` **aliases** `@jsx6/*` to its `libs/*/index.js` instead of installing anything: a
consumer outside the jsx6 workspace cannot `file:`-link packages that depend on each other with
`workspace:*`, and aliasing gives what the rule asks for — no `node_modules` for the stack, always the
source `git pull` last put there.

## Actions: a decision, exported and recorded

Since step 4.3 each resolution also offers a decision: pick a fix path (or keep the result), edit the code to
accept, and **Accept**. Accepted decisions are listed in the export bar at the top, and
`Download decisions.json` hands them to the browser as a file.

The standalone page does not write them anywhere, and that is the design rather than a gap: it is opened from
`file://`, which cannot write, so the maintainer chose a separation on 2026-10-03 — the page **exports**, a
command **records**, and the next merge **replays**. It also keeps the page free of a host and of any dependency
beyond the stack itself. The SERVED page is the enhancement, and since 2026-12-27 it does both ends: its
server records (the decisions POST, with `--branch`/`--history`) and **applies** — the "Apply to files"
button posts the same document to `/api/apply`, which runs one `MergeFileTool --decisions … --apply`
per decided file, the very command the standalone flow prints. The exported format stays the contract,
so a `file://` page and any other host keep working untouched.

```sh
# from the repository root, with the branch directory (NOT its parent - see below):
java -cp <merge-java classpath> com.codebuddy.merge.DecisionRecorder \
    --decisions ~/Downloads/decisions-feature-payments.json \
    --history .jcodebuddy/merge-history/feature-payments \
    --branch feature-payments
```

`DecisionRecorder` records each decision as a sticky replay — the same thing "remember this choice" means
everywhere else in the module — so the next update answers that conflict with it instead of re-litigating it.
It **verifies the signature** the page displayed against the one it computes from the payload's own sides, and
refuses a mismatch: the failure it prevents is a decision landing on the wrong conflict.

**The one thing to get right:** `--history` is the **branch's** directory, the same path
`MergeConflictResolver` is given, because decisions live in `<historyRoot>/decisions/`. Passing its parent
writes successfully and is never replayed, so the command prints the absolute directory it used.

Recording *into* a served page is here (the decisions POST above, with `--branch`/`--history`), and so is
applying (the "Apply to files" button, 2026-12-27). The exported format is the contract, so a webview host —
or the `file://` page — could drive the same commands later without changing it.

## Folder sets: `merge-config.json`, and what each handling does

Output under a directory like `src/generated/` is regenerated from its inputs after the merge, so a conflict
marker inside it is noise: resolving it by hand wastes the review, and the generator overwrites the result
anyway. The repository declares such directories — and any other folder that deserves different treatment —
in **`merge-config.json` at its root** (the ask of 2026-12-28, second report: "a config that declares folder
sets … that can be handled in different ways"):

```json
{
  "generated": {
    "handling": "rebuild",
    "prefixes": ["src/generated"],
    "regenerate": "mvnd -f modules_parent/pom.xml compile -Pgenerate-code"
  },
  "docs": {
    "handling": "compare-only",
    "prefixes": ["doc/"]
  }
}
```

Top-level keys are set names. A set declares a **handling** (`rebuild` or `compare-only`), the **prefixes**
that mark a file into it (path-prefix matching, never a glob dialect; one prefix belongs to one set — the
config refuses a claim twice), and — for a rebuild set — the **command** that regenerates it. The file is
optional: no config, no sets, and the ad-hoc `--generated <dir>` flag (repeatable, on `MergeReviewTool` and
`serve.js`) still works, joining the config's rebuild prefixes. There is no default in either direction:
nothing is declared until it is named.

What the handlings do:

- **`rebuild`** — generated output, regenerated after the merge rather than merged. The report's per-file
  `generated` key is `true`, the summary counts `generatedFiles`, the page's row carries a blue
  `generated · N block(s) — rebuild after the merge` badge INSTEAD of the change-class badges, the summary
  gains a `generated` chip and a rebuild list naming the marked paths, and the blocks leave the
  needs-a-human tally. **Apply to files skips** decided files of the set — nothing is written — and the
  outcome names them plus the config's regenerate command.
- **`compare-only`** — files that stay visible for review and are never merged or applied (docs, lock files
  updated by hand). The report's per-file `compareOnly` key is `true`, the summary counts `compareOnlyFiles`,
  the row carries an amber `compare-only · N block(s) — review, not merged` badge, and Apply to files skips
  them too: `compare-only - skipped; it stays for review, update it by hand`.

The Java facts never change under either handling — conflicts, resolutions, the guard, the exit code are
exactly what they would be without a config; only the marking and the tallies differ.

**Regeneration is a separate, guarded step** — `MergeRegenerateTool` runs a rebuild set's command AFTER the
other conflicts are resolved, never during the merge:

```sh
java -cp <merge-java classpath> com.codebuddy.merge.MergeRegenerateTool --repo <repo> [--set <name>]
```

It refuses while any conflicted path OUTSIDE the declared sets is unresolved (the repository's own index is
the question, and regenerating over an open merge would bake one side's inputs into the output); then it runs
each rebuild set's command in the repository root and reports the files **added, changed and removed** by the
repository's one content hash (WyHash64 over CRLF-normalised bytes — a run that only renormalised endings is
not a change). A command that fails is reported as a failure WITH the diff it left. `--set` regenerates one
named set; a set without a command, or a config without a rebuild set, refuses by name.

**Generator drift stays visible.** The summary's `generated differ` chip counts the generated files whose two
whole sides differ — latest generated (ours) against incoming (theirs) — the signal that the generator
drifted, the inputs diverged, or someone hand-edited generated output; each such file opens in the detail
view to the same side-by-side comparison any conflict gets.

## Structure scripts: a file's structure as a configured reader

Some conflicts are not text problems but structure problems: `SampleService.java`'s role list is a
list of `staticRole( N, "name")` pairs with a `COUNT` that must equal the largest ordinal plus one, so
a merge that renumbered both sides' tails is answerable by reading the pairs — no Java toolchain, no
classpath, just the file's own shape. The repository declares such readers in `merge-config.json`'s
reserved **`scripts`** section (the ask of 2026-12-28, after the one-sided-insertion merge):

```json
{
  "scripts": {
    "roles": {
      "file": "src/main/java/com/example/sample/SampleService.java",
      "run": "scripts/role-structure.mjs"
    }
  }
}
```

A script is **Bun JavaScript** — simple parsing, no types, no dependencies — run from the repository
root with ONE JSON document on stdin and ONE JSON object on stdout:

```jsonc
// stdin: the conflict's facts plus the whole working file, markers included
{ "filePath": "...", "conflictType": "...", "description": "...",
  "region": {"startLine": 267, "endLine": 318},        // 1-based inclusive, or null
  "base": "...", "ours": "...", "theirs": "...",
  "fileText": "...", "repoRoot": "D:/wrk/sync/git/sample-repo" }

// stdout: a proposal — or nothing to say
{ "resolvedCode": "...", "explanation": "..." }   // a proposal, one more fix path
{ "skip": true }                                  // the reviewer decides this block
```

What the proposal IS, exactly as every `ConflictProposer` answer is: **one more fix path** on an
escalated (MANUAL/REVIEW) conflict and one suggestion on the channel — verified as if automatic and
labelled with the verdict (`provenance: "proposer"`, level `TEXT_LOCAL`, confidence `PLAUSIBLE`),
never an automatic resolution. The page renders it like any other offer: the fix path "Use the
proposed answer", the code prefilled in the result editor, accepting still the reviewer's act.
A script that fails — Bun missing, a timeout, a non-zero exit, stdout that is not JSON — is reported
as a failure beside the escalation, never as silence and never as a decision.

The rules: `file` is an exact repository-relative path or a folder prefix ending in `/` (path-prefix
matching, never a glob dialect — the folder sets' rule); the FIRST matching declaration answers a
file, so an overlap is the config's to fix; a script that cannot read the block it was asked about
answers `skip` rather than proposing text it does not understand. Note what the resolver already
does on its own: a conflict an automatic resolver answered as a SUGGESTION is never put to the
script — the proposer serves escalations only — so a block the tooling thinks it answered keeps its
own answer, and a reviewer who disagrees rejects it in the normal way.

## Optional agent advice in the served page

`src_build/serve.js` can expose `POST /api/agent` for the explicit "Ask agent to propose" and "Verify current
code with agent" controls on a conflict card. It forwards one conflict request to an OpenAI-compatible Chat
Completions endpoint configured only on the server:

```sh
MERGE_AGENT_BASE_URL=http://localhost:11434/v1 \
MERGE_AGENT_MODEL=qwen2.5-coder:14b \
bun run src_build/serve.js --report <report.json>
```

`MERGE_AGENT_API_KEY` is optional; `OPENAI_BASE_URL`, `OPENAI_MODEL` and `OPENAI_API_KEY` are accepted as
fallbacks. `MERGE_AGENT_ENDPOINT` may give the full `/chat/completions` URL instead. See
[`../docs/LLM_PROPOSER.md`](../docs/LLM_PROPOSER.md) for the response contract, data-disclosure boundary and why
the answer is only advice: loading it into the result editor still requires the reviewer's normal **Accept**.
The page opened from `file://` has no agent controls. Server/client tests are
`src_build/agentEndpoint.test.js` and `src_build/agent.test.js`.

Choose **single shot** or **multi-turn** per conflict card. Single shot sends all three versions once. Multi-turn
keeps the initial user/assistant pair and adds a follow-up field; follow-ups pass the whole conversation back,
and **Reset conversation** starts fresh. Both modes use the same context budget: by default 120,000 tokens with
3,000 reserved for output, checked with a conservative three-characters-per-token estimate before the upstream
call. Set `MERGE_AGENT_CONTEXT_TOKENS` for a larger local model and optionally
`MERGE_AGENT_OUTPUT_RESERVE_TOKENS`; an oversized request returns `413` with the estimate and budget.
The context floor is 120,000 tokens; a lower configured value is raised to that minimum.
