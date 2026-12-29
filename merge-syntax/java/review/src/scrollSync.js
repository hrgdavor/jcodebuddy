/**
 * Keeping one card's panes at the same scrollTop.
 *
 * <p>The reviewer reads three views of one decision — ours, result, theirs — and scrolling one
 * while the others stay put is how a line gets lost: the eye is on line 40 of ours and line 12 of
 * theirs. So the panes of one card move together. Which element scrolls differs by renderer, and
 * the difference is the whole reason this module exists: the DOM view's scroller is CodeMirror's
 * `.cm-scroller` with native overflow, while the canvas view's is ITS `.cm-scroller` — an
 * `overflow: hidden` div whose `scrollTop` is a defined property mapped onto the canvas
 * ScrollController (canvas-view defines the property on the element, and dispatches `scroll`
 * events on it while it scrolls). Both renderers therefore answer the same two things:
 * `view.scrollDOM` is the scrolling element, and `scrollDOM.scrollTop` both reads and writes the
 * position. One rule, both renderers.</p>
 *
 * <p>Pure and headless-testable: the "views" are any objects with a `scrollDOM`, fake or real,
 * and the fake objects in the test are plain `{ scrollDOM: { scrollTop } }` literals.</p>
 */

/**
 * The element that scrolls for one view, in either renderer: `view.scrollDOM` — CodeMirror's DOM
 * view and the canvas view's CanvasView both expose it (the canvas one carries the defined
 * scrollTop property). `null` when there is no view or no scroller.
 *
 * @param {object|null|undefined} view an EditorView or CanvasView
 * @returns {object|null}
 */
export function scrollElementOf(view) {
  const el = view?.scrollDOM
  return el && typeof el === 'object' ? el : null
}

/**
 * The re-entrance flag. A scroll listener that writes another scroller's scrollTop provokes that
 * scroller's own scroll event, which would call the sync again; the flag makes the echo a no-op
 * instead of a feedback loop. The value comparison in {@link syncScrollTop} is the second guard:
 * an echo that arrives after the flag is clear still finds the position already correct.
 */
let syncing = false

/**
 * Move every OTHER view's scroll position to the source view's scrollTop.
 *
 * <p>No-op when a position already matches (the echo case, and the case of a pane too short to
 * scroll), no-op while a sync is already running (the re-entrance case), and no-op when the source
 * has no scroller. The source itself is skipped by identity, so the caller may pass the whole
 * group including the source.</p>
 *
 * @param {object|null|undefined} sourceView the view whose scroll the others follow
 * @param {Array<object|null|undefined>} views the group's views (the source may be among them)
 * @returns {boolean} whether any position was written
 */
export function syncScrollTop(sourceView, views) {
  if (syncing) return false
  const source = scrollElementOf(sourceView)
  if (!source) return false
  const top = source.scrollTop
  let moved = false
  syncing = true
  try {
    for (const view of views ?? []) {
      if (view === sourceView) continue
      const el = scrollElementOf(view)
      if (!el || el.scrollTop === top) continue
      el.scrollTop = top
      moved = true
    }
  } finally {
    syncing = false
  }
  return moved
}

/**
 * The same move for the HORIZONTAL axis (asked 2026-12-25): the reviewer compares the same
 * column of code across the panes, so a sideways scroll on one belongs on all the others too —
 * except where {@link horizontalSyncAllowed} says a pane does not ride it. Same shape as
 * {@link syncScrollTop}: skip the source, skip a position that already matches (the echo), and
 * carry the re-entrance flag so an echo write cannot feed the sync again. The browser clamps a
 * write past a pane's own max scrollLeft — a narrower pane simply stops at its end.
 *
 * @param {object|null|undefined} sourceView the view whose scrollLeft the others follow
 * @param {Array<object|null|undefined>} views the group's views (the source may be among them)
 * @returns {boolean} whether any position was written
 */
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

/**
 * Whether one scroll event is the ECHO of a position the page wrote to this pane — the jump's
 * landing or the sync's write to it as a target — rather than a user scroll. The mount records
 * the value it wrote in `wroteTop` at the write; an event arriving AT that value (sub-pixel
 * drift included) is the write's own echo and is consumed — it must not drive the group.
 *
 * <p>Consumption is by VALUE, not by time, and that is the whole point: the old `settleUntil`
 * window blocked EVERY scroll event of the pane for a full second after a jump, so a reviewer
 * who started scrolling the moment the landing settled got no sync until the hidden timer
 * expired (reported 2026-12-25 — "freaky timer instead of proper handling"). A value match
 * names the echo whenever its event arrives; what a value cannot name — the measure
 * corrections that ride a write — stays the short window's job ({@link SYNC_ECHO_WINDOW_MS}).</p>
 *
 * @param {{ wroteTop?: number|null }|null|undefined} entry the mount
 * @param {number|null|undefined} top the scroll event's scrollTop
 * @returns {boolean}
 */
export function scrollEventIsWriteEcho(entry, top) {
  if (!entry || entry.wroteTop == null || !Number.isFinite(top)) return false
  return Math.abs(top - entry.wroteTop) < 1
}

/**
 * Whether a mount rides the group's HORIZONTAL scroll. All three editors align sideways in every
 * layout EXCEPT the grid, where the result pane keeps vertical-only scrolling (the ask of
 * 2026-12-25: in grid the result sits in its own track and a sideways ride would drag a pane
 * whose box does not share the others' columns). Pure, so the rule is assertable headless.
 *
 * @param {{ paneKey?: string|null }|null|undefined} entry the mount
 * @param {string|null|undefined} layout the page's current detail layout
 * @returns {boolean}
 */
export function horizontalSyncAllowed(entry, layout) {
  if (!entry) return false
  return !(layout === 'grid' && entry.paneKey === 'result')
}

/**
 * How long a pane stays an ECHO TARGET after the sync wrote its scroller: its scroll events —
 * and the scroll-position corrections that ride them — do not drive the group for this long.
 *
 * <p>CodeMirror's measure pass corrects `scrollDOM.scrollTop` right after a scroll
 * (`EditorView.measure` keeps the anchor line pinned when the lazily-measured heights of the
 * newly visible lines differ from the oracle's estimates — `scrollTop += diff`), and those
 * corrections fire scroll events like any user scroll. Propagating them through the sync layer
 * was a CASCADE: every pane's correction dragged the next pane's position, and the group
 * converged on whichever pane corrected last — a write of 3000 landing the three panes at 2589,
 * a wheel movement cancelled outright (observed 2026-12-24, real report, DOM renderer). The
 * window is short — the echo and the corrections land within a frame or two — so the next real
 * user scroll still syncs. The jump's own echo needs no window at all anymore: it is consumed BY
 * VALUE ({@link scrollEventIsWriteEcho} — the 2026-12-25 report was the old 1s `settleUntil`
 * swallowing a scroll that started as the landing settled).</p>
 */
export const SYNC_ECHO_WINDOW_MS = 250

/**
 * Whether one mount's scroll event may drive the group: not while its scrollIntoView landing is
 * still settling (`settleUntil` — the one landing whose final position a value cannot name), and
 * not while it is the ride of a write (`echoUntil`, see {@link SYNC_ECHO_WINDOW_MS}: a jump's
 * measure corrections, a sync's echo targets). A jump's own echo never reaches this gate —
 * {@link scrollEventIsWriteEcho} consumes it by value first. A mount with neither window open
 * may drive; a missing mount may not. Pure — the caller owns the DOM-side guards (detached
 * hosts).
 *
 * @param {{ settleUntil?: number, echoUntil?: number }|null|undefined} entry the mount
 * @param {number} [now] the clock, injectable for the test
 * @returns {boolean}
 */
export function syncContributionAllowed(entry, now = Date.now()) {
  if (!entry) return false
  return now >= (entry.settleUntil ?? 0) && now >= (entry.echoUntil ?? 0)
}
