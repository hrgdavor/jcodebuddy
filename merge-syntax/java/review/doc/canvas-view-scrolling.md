# Scrolling on top of canvas-view

The merge review page (`merge-syntax/java/review`) shows a conflict in three CodeMirror panes — ours,
the result, theirs — under two renderers: CodeMirror's DOM view and `@acode.app/canvas-view`,
the GPU canvas renderer. Both scroll, but they scroll differently, and the page needs three
things on top of whatever the renderer gives it:

1. a scrollbar the **mouse can drag** (canvas-view draws one but never wired a drag);
2. **scroll sync across the panes** — vertical and horizontal — with one layout exception;
3. scroll state that survives the page's remounts (renderer switches, selection jumps).

This document explains how each piece was built on top of canvas-view, with every code snippet
injected from the real source by [`@hrg/inject-examples`](https://www.npmjs.com/package/@hrg/inject-examples)
— a marker line names the file and section, and the tool replaces the block below it with the
current source, so the snippets cannot drift from the code. Run `bun run inject:examples` from
the repository root to refresh them, `bun run check:examples` to verify.

## What canvas-view does with scrolling

canvas-view does not borrow CodeMirror's DOM scrolling; it owns it:

- A **scroll controller** drives the position: touch drag with a slop and an axis lock,
  Android-style fling physics, a flywheel for interrupted flings, and the wheel at
  `passive: false`. The scroller element is `overflow: hidden`, and an `undoNativeScroll`
  listener zeroes any native `scrollTop`/`scrollLeft` the browser writes.
- The scroller carries **defined `scrollTop`/`scrollLeft` properties** that map onto the
  controller, clamped by `maxScrollTop`/`maxScrollLeft`. Writing the property is *the* way to
  move a canvas view — every scroll write in this page goes through it, which is what lets the
  drag and the group sync share one mechanism.
- The package registers a **global CodeMirror base theme** on first import
  (`.cm-scroller { overflow: hidden; contain: strict }`). That would arrive at every DOM editor
  built afterwards and kill its scrolling silently; the page CSS undoes it on the DOM editors
  only (`.cm-editor:not(.cv-editor) .cm-scroller`).
- The scrollbar it draws is **an indicator only**. The thumbs are 4px rects painted into the
  canvas (`vSize = max(24, height² / scrollHeightPx)`, `vY = top / maxScrollTop · (height − vSize)`;
  the horizontal strip sizes against the room plus the scroll range). There is **no thumb
  hit-test and no drag anywhere in the package** — verified by diffing the 0.0.18 and 0.0.19
  dists (2026-12-25): the scroll code is byte-identical between them, the 65 changed lines are
  syntax-run mapping and the magnifier's edge bend. Mouse input is explicitly excluded from the
  touch controller (`onDown` returns on `pointerType == "mouse"`), and a mouse `pointerdown` on
  the surface falls through to the package's `MouseSelection` — a text drag. Measured side
  effect of that: dragging the vertical strip moved `scrollLeft` by 88px and left `scrollTop`
  untouched.

So the page adds the drag itself, and keeps the group sync working through the defined
properties.

## 1. The draggable scrollbar strips

The drag lives on the **pane host** — the element around the view — not on the scroller, and
it listens in the **capture phase**: a capture listener on the host fires before the scrollDOM's
own target-phase listeners, so the page can claim the event before canvas-view ever sees it.
Claiming means `preventDefault` + `stopPropagation` (the package's mouse path must not start a
selection drag on the strip) plus pointer capture on the host, so the drag survives the pointer
leaving the pane.

The hit area is an 8px strip along the right edge (vertical) or the bottom edge (horizontal) —
the edges where canvas-view paints its 4px thumbs. A drag then maps 1:1 onto the drawn thumb:
the pointer's pixel distance times the scroll range, divided by the thumb's travel — the same
geometry the package itself uses to size and place the thumb, mirrored here so the content moves
exactly under the pointer:

[../src/codeEditor.js#scrollbarThumbTravel](../src/codeEditor.js#scrollbarThumbTravel)

```javascript
export function scrollbarThumbTravel(boxPx, contentPx, maxScroll) {
  if (!(maxScroll > 0) || !(boxPx > 0) || !(contentPx > 0)) return 0
  const size = Math.max(24, (boxPx * boxPx) / contentPx)
  return Math.max(1, boxPx - size)
}
```

The whole drag, as attached:

[../src/codeEditor.js#attachScrollbarDrag](../src/codeEditor.js#attachScrollbarDrag)

```javascript
function attachScrollbarDrag(entry) {
  const view = entry.view
  const el = scrollElementOf(view)
  const host = entry.parent
  if (!view || !el || !host || typeof host.addEventListener !== 'function') return
  let drag = null
  const onDown = (e) => {
    if (e.pointerType !== 'mouse' || e.button !== 0 || drag) return
    const rect = el.getBoundingClientRect()
    if (typeof rect?.width !== 'number') return
    const x = e.clientX - rect.left
    const y = e.clientY - rect.top
    const vertical = x >= rect.width - SCROLLBAR_STRIP_PX
    const horizontal = !vertical && y >= rect.height - SCROLLBAR_STRIP_PX
    if (!vertical && !horizontal) return
    const maxTop = Number(view.maxScrollTop) || 0
    const maxLeft = Number(view.maxScrollLeft) || 0
    if (vertical && maxTop <= 0) return
    if (!vertical && maxLeft <= 0) return
    // The strip belongs to the drag now: canvas-view's pointer handling on the scrollDOM must
    // never see it (its mouse path would start a text-selection drag on the strip).
    e.preventDefault()
    e.stopPropagation()
    const room = Math.max(1, rect.width - (Number(view.contentLeft) || 0))
    drag = {
      pointerId: e.pointerId,
      vertical,
      startX: e.clientX,
      startY: e.clientY,
      startTop: Number(el.scrollTop) || 0,
      startLeft: Number(el.scrollLeft) || 0,
      maxTop,
      maxLeft,
      travelV: scrollbarThumbTravel(rect.height, Number(view.scrollHeightPx) || 0, maxTop),
      travelH: scrollbarThumbTravel(room, room + maxLeft, maxLeft),
    }
    try {
      host.setPointerCapture(e.pointerId)
    } catch {
      // Capture is an enhancement: without it the drag simply ends when the pointer leaves.
    }
  }
  const onMove = (e) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    e.preventDefault()
    if (drag.vertical) {
      const dy = e.clientY - drag.startY
      el.scrollTop = drag.startTop + (drag.travelV > 0 ? (dy * drag.maxTop) / drag.travelV : 0)
    } else {
      const dx = e.clientX - drag.startX
      el.scrollLeft = drag.startLeft + (drag.travelH > 0 ? (dx * drag.maxLeft) / drag.travelH : 0)
    }
  }
  const onUp = (e) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    try {
      host.releasePointerCapture(e.pointerId)
    } catch {
      // Already released, or the pointer went away: the drag record is what matters.
    }
    drag = null
  }
  host.addEventListener('pointerdown', onDown, true)
  host.addEventListener('pointermove', onMove, true)
  host.addEventListener('pointerup', onUp, true)
  host.addEventListener('pointercancel', onUp, true)
  entry.scrollbarDrag = { host, onDown, onMove, onUp }
}
```

Three details make it ride the existing machinery unchanged:

- The writes go through the scroller's **defined `scrollTop`/`scrollLeft`** — the same write
  the group sync makes — so canvas-view's controller picks the move up natively and fires the
  scroll event the group listens to.
- The drag is attached **only in the canvas branch** of the mount; the DOM view keeps its
  native scrollbar, and nothing attaches for it.
- It is detached on renderer switch, remount and unmount, together with the sync listener.

## 2. Scroll sync across the panes — both axes

Each pane's scroller carries one scroll listener that writes the group's other positions
(`attachScrollSync` in `codeEditor.js`, registered per scroll group scoped to the selection).
The vertical axis was there first; the horizontal axis (asked 2026-12-25 — the reviewer compares
the same column of code across the panes) is the same shape on `scrollLeft`:

[../src/scrollSync.js#syncScrollLeft](../src/scrollSync.js#syncScrollLeft)

```javascript
export function syncScrollLeft(sourceView, views) {
  if (syncing) return false
  const source = scrollElementOf(sourceView)
  if (!source) return false
  const left = source.scrollLeft
  let moved = false
  syncing = true
  try {
    for (const view of views ?? []) {
      if (view === sourceView) continue
      const el = scrollElementOf(view)
      if (!el || el.scrollLeft === left) continue
      el.scrollLeft = left
      moved = true
    }
  } finally {
    syncing = false
  }
  return moved
}
```

One exception: in the **grid** layout the result pane sits full-width on its own track, so it
rides vertically only — it neither follows a sideways scroll nor drives one. The rule is pure
and asserted headless:

[../src/scrollSync.js#horizontalSyncAllowed](../src/scrollSync.js#horizontalSyncAllowed)

```javascript
export function horizontalSyncAllowed(entry, layout) {
  if (!entry) return false
  return !(layout === 'grid' && entry.paneKey === 'result')
}
```

And the group listener that wires both axes — including the two windows that keep the group
riding *user* scrolls only (a selection jump's settling write and the sync's own echo writes
are excluded, see `syncContributionAllowed`):

[../src/codeEditor.js#attachScrollSync](../src/codeEditor.js#attachScrollSync)

```javascript
function attachScrollSync(entry) {
  // A fresh view carries no pending write echo: whatever the previous view's scroll pass left
  // in wroteTop is a position of a view that no longer exists — a stale match could consume
  // the new view's first event by mistake.
  entry.wroteTop = null
  const el = scrollElementOf(entry.view)
  if (!el || !entry.scrollGroup) return
  entry.onScroll = () => {
    if (!entry.view) return
    // An ORPHANED pane — one whose host has left the document (a previous selection's, awaiting
    // the next rebuild's prune) — must not drive the sync. Its detached canvas still fires scroll
    // events (its ResizeObserver measuring a zero-height box, its controller settling), and a
    // detached canvas reports a garbage scrollTop (maxScrollTop grows without bound as height
    // goes to 0). Syncing that garbage drags every LIVE pane to its own maxScrollTop — the
    // observed "selecting a change sends the editor to the bottom" (2026-12-24, real report: the
    // group carried the prior selection's three panes plus the new two, and a detached canvas's
    // 180000px scrollTop pinned all of them to the bottom). The prune drops these eventually, but
    // only on the NEXT mount, so the guard has to live here.
    if (!entry.parent?.isConnected) return
    // What keeps the group riding USER scrolls is CAUSAL, not temporal. The echo of a position
    // the page wrote to THIS pane — the jump's landing or the sync's write to it as a target —
    // is consumed BY VALUE (wroteTop, recorded at the write): it never drives the group,
    // whenever its event arrives. The 2026-12-25 report is what the old time-window got wrong:
    // settleUntil blocked EVERY scroll event of the pane for a full second after a jump, so a
    // reviewer who started scrolling the moment the landing settled got no sync until the
    // hidden timer expired. Two short windows remain, for what a value cannot name:
    // (1) settleUntil — the scrollIntoView landing, whose final position CodeMirror resolves
    // itself and may correct on the measure pass; (2) echoUntil — the measure corrections that
    // ride a write (EditorView.measure pins the anchor line when lazily-measured heights
    // correct, shifting scrollTop by the difference; propagating them was the 2026-12-24
    // cascade — a 3000 write landing the panes at 2589, a wheel cancelled outright) and the
    // echo targets of a sync write. Both are short and self-expiring.
    if (scrollEventIsWriteEcho(entry, el.scrollTop)) {
      entry.wroteTop = null
      return
    }
    if (!syncContributionAllowed(entry)) return
    const group = scrollGroups.get(entry.scrollGroup)
    if (!group) return
    const members = [...group]
    if (syncScrollTop(entry.view, members.map((member) => member.view))) {
      const top = el.scrollTop
      const echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
      for (const member of members) {
        if (member.view !== entry.view) {
          member.echoUntil = echoUntil
          // The value the sync just wrote to this target: its echo event is consumed by value
          // too, so the target rides user scrolls the moment the correction window expires.
          if (Number.isFinite(top)) member.wroteTop = top
        }
      }
    }
    // The horizontal axis (asked 2026-12-25): the same user scroll drives the group's sideways
    // positions too — a pane compares the same column of code across the others — with the grid
    // exception (scrollSync.horizontalSyncAllowed): in grid the result pane keeps vertical-only
    // scrolling, so it neither rides a sideways scroll nor drives one. The echo window marks
    // only the horizontal targets: a sideways write says nothing about the vertical positions.
    if (horizontalSyncAllowed(entry, scrollLayout)) {
      const targets = members.filter((member) => member !== entry && horizontalSyncAllowed(member, scrollLayout))
      if (syncScrollLeft(entry.view, targets.map((member) => member.view))) {
        const echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
        for (const member of targets) member.echoUntil = echoUntil
      }
    }
  }
  el.addEventListener('scroll', entry.onScroll)
}
```

The loop safety is the same on both axes: the source is skipped by identity, a position that
already matches is left alone (the echo of a write), and a shared re-entrance flag makes a
sync-inside-a-sync a no-op, so a scroller whose setter provokes another scroll cannot start a
feedback loop.

## 3. Verification

Both pieces were verified with real browser input over CDP (headless Chrome, real mouse
events, 2026-12-25):

- **Drag**: a +100px drag on the vertical strip moved `scrollTop` 6080 → 13900 (the thumb's
  1:1 ratio), all three panes moved together; a +100px drag on the horizontal strip moved
  `scrollLeft` 0 → 431; dragging back −100px returned `scrollTop` to exactly 6080; the wheel
  kept working afterwards.
- **Before the drag existed**, the same drags did nothing to their axis (vertical strip:
  `scrollTop` unchanged, `scrollLeft` +88px — the `MouseSelection` side effect above).
- **Sync**: columns — ours at `scrollLeft=120` rides all three; grid — ours at 200 rides
  theirs while the result stays put; back to columns — the result rides again; the vertical
  sync unchanged throughout.

## Keeping this document honest

Every snippet above is a marker line — a link whose label names the same path as its
destination, optionally with a `#section` fragment naming a function in the file:

````markdown
[../src/scrollSync.js#syncScrollTop](../src/scrollSync.js#syncScrollTop)

```javascript
```
````

`@hrg/inject-examples` replaces the fenced block with the current source of that section;
`--check` fails when a block differs from its file, so the snippets cannot rot. The repository
root wires both directions:

```bash
bun run inject:examples   # refresh every fenced block from its source
bun run check:examples    # CI gate: exit 1 when any block is stale
```