#!/usr/bin/env bun
/**
 * The panes' shared scrollTop (`src/scrollSync.js`), headless with fake view objects: a "view"
 * here is any object with a `scrollDOM`, and a fake scroller is a plain `{ scrollTop }` — the
 * real ones (CodeMirror's DOM view, the canvas view's CanvasView) answer the same two things.
 *
 * The rules under test are the ones the page depends on: the OTHERS move to the source's
 * position; a position that already matches is left alone (the echo of a write, and a pane too
 * short to scroll); a sync running inside a sync is a no-op, so a scroller whose setter
 * provokes another scroll cannot start a feedback loop; and a pane only DRIVES the group when
 * the echo of a position the page wrote is consumed BY VALUE (wroteTop —
 * scrollEventIsWriteEcho) AND neither of its short windows is open — the measure corrections
 * riding a write, or an echo target of a sync write (propagating corrections cascaded every
 * pane's correction into the next — see SYNC_ECHO_WINDOW_MS).
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  horizontalSyncAllowed,
  scrollElementOf,
  scrollEventIsWriteEcho,
  syncContributionAllowed,
  syncScrollLeft,
  syncScrollTop,
  SYNC_ECHO_WINDOW_MS,
} from '../src/scrollSync.js'

/** A fake view: the module only ever reads `view.scrollDOM.scrollTop`. */
const fakeView = (top = 0) => ({ scrollDOM: { scrollTop: top } })

test('scrollElementOf reads view.scrollDOM and refuses anything else', () => {
  const el = { scrollTop: 0 }
  assert.equal(scrollElementOf({ scrollDOM: el }), el)
  assert.equal(scrollElementOf(null), null)
  assert.equal(scrollElementOf(undefined), null)
  assert.equal(scrollElementOf({}), null)
  assert.equal(scrollElementOf({ scrollDOM: 'not-an-element' }), null)
})

test('syncScrollTop moves every other view to the source position', () => {
  const source = fakeView(40)
  const a = fakeView(0)
  const b = fakeView(12)
  assert.equal(syncScrollTop(source, [source, a, b]), true)
  assert.equal(a.scrollDOM.scrollTop, 40)
  assert.equal(b.scrollDOM.scrollTop, 40)
  assert.equal(source.scrollDOM.scrollTop, 40, 'the source is skipped by identity, never rewritten')
  // The source among the views is fine — the group passes all of them.
  assert.equal(syncScrollTop(a, [source, a, b]), false, 'all three already at 40: nothing to move')
})

test('a position that already matches is a no-op — the echo of a write, and the short pane', () => {
  const source = fakeView(7)
  const same = fakeView(7)
  const short = fakeView(0) // a pane with no scroll range stays where it is until the source moves
  assert.equal(syncScrollTop(source, [source, same]), false, 'the echo case writes nothing')
  assert.equal(same.scrollDOM.scrollTop, 7)
  // Moving the source moves the other; here the SHORT pane is the source, and it pulls the other
  // down to where it is — which is what a pane too short to scroll does to the group's position.
  assert.equal(syncScrollTop(short, [source, short]), true)
  assert.equal(source.scrollDOM.scrollTop, 0, 'the short pane is the source: it pulls the other DOWN to 0')
  assert.equal(short.scrollDOM.scrollTop, 0)
})

test('a sync inside a sync is a no-op: the re-entrance flag holds the loop shut', () => {
  // The feedback case: writing a scroller's scrollTop provokes its scroll event, whose listener
  // calls the sync again. A setter that re-enters syncScrollTop must find the flag up and do
  // nothing — otherwise the two panes chase each other forever.
  const source = fakeView(10)
  let reentered = 0
  const chasing = {
    scrollDOM: {
      get scrollTop() {
        return this._top ?? 0
      },
      set scrollTop(v) {
        this._top = v
        // The echo: the scroller's own listener fires during the write.
        reentered += syncScrollTop(this_owner, [source, chasing])
      },
    },
  }
  const this_owner = chasing
  assert.equal(syncScrollTop(source, [source, chasing]), true)
  assert.equal(reentered, 0, 'the nested sync was refused by the flag')
  assert.equal(chasing.scrollDOM.scrollTop, 10)
  // And after the outer sync ends, the flag is clear again: a fresh sync works.
  source.scrollDOM.scrollTop = 20
  assert.equal(syncScrollTop(source, [source, chasing]), true, 'the flag cleared: a fresh sync moves the chase')
  assert.equal(chasing.scrollDOM.scrollTop, 20)
  assert.equal(syncScrollTop(source, [source, chasing]), false, 'and the next one is the echo: nothing to move')
})

test('a missing view or scroller is skipped, not a crash', () => {
  const source = fakeView(5)
  assert.equal(syncScrollTop(source, [null, undefined, {}, { scrollDOM: null }, source]), false)
  assert.equal(syncScrollTop(null, [source]), false, 'no source scroller: nothing to follow')
  assert.equal(syncScrollTop(source, null), false, 'no group: nothing to move')
})

test('syncContributionAllowed: only a mount with neither window open drives the group', () => {
  const now = 1000
  assert.equal(syncContributionAllowed({}, now), true, 'no windows: it drives')
  assert.equal(syncContributionAllowed(null), false, 'a missing mount never drives')
  assert.equal(syncContributionAllowed(undefined), false)
  // The scrollIntoView landing's settle window — the one landing whose final position a value
  // cannot name (CodeMirror resolves it itself); every other write consumes its echo by value.
  assert.equal(syncContributionAllowed({ settleUntil: now + 500 }, now), false, 'settling: it does not drive')
  assert.equal(syncContributionAllowed({ settleUntil: now + 500 }, now + 500), true, 'the window self-expires')
  // The sync echo window: a pane just written to is an echo target, corrections included.
  assert.equal(syncContributionAllowed({ echoUntil: now + SYNC_ECHO_WINDOW_MS }, now), false, 'echo target: it does not drive')
  assert.equal(
    syncContributionAllowed({ echoUntil: now + SYNC_ECHO_WINDOW_MS }, now + SYNC_ECHO_WINDOW_MS),
    true,
    'the echo window self-expires, so the next real user scroll still syncs',
  )
  assert.equal(
    syncContributionAllowed({ settleUntil: now + 100, echoUntil: now + 200 }, now + 150),
    false,
    'either window open is enough to hold the pane back',
  )
})

test('scrollEventIsWriteEcho: the write echo is consumed by VALUE, not by time', () => {
  // The 2026-12-25 fix: a jump's landing records the value it wrote (wroteTop); the echo event
  // at that value is the write's own — consumed whenever it arrives, no window. The old
  // settleUntil blocked EVERY scroll event of the pane for 1000ms, swallowing a scroll that
  // started as the landing settled ("freaky timer instead of proper handling").
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 27475 }, 27475), true)
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 27475 }, 27475.4), true, 'sub-pixel drift is the same write')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 27475 }, 27474.6), true, 'and drift the other way')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 27475 }, 27476), false, 'a pixel past the drift: a user scroll')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 27475 }, 27482), false, 'a different position drives the group')
  assert.equal(scrollEventIsWriteEcho({}, 27475), false, 'no recorded write: nothing to consume')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: null }, 27475), false, 'a consumed echo leaves nothing to match')
  assert.equal(scrollEventIsWriteEcho(null, 27475), false, 'a missing mount is never an echo')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 100 }, undefined), false, 'no position: no echo')
  assert.equal(scrollEventIsWriteEcho({ wroteTop: 100 }, Number.NaN), false)
})

/** A fake view carrying BOTH axes: the horizontal sync (asked 2026-12-25) rides scrollLeft. */
const fakeAxisView = (top = 0, left = 0) => ({ scrollDOM: { scrollTop: top, scrollLeft: left } })

test('syncScrollLeft moves every other view to the source scrollLeft', () => {
  // The reviewer compares the same column of code across the panes: a sideways scroll on one
  // belongs on all the others — the same shape as the vertical sync, axis and all.
  const source = fakeAxisView(40, 120)
  const a = fakeAxisView(0, 0)
  const b = fakeAxisView(12, 30)
  assert.equal(syncScrollLeft(source, [source, a, b]), true)
  assert.equal(a.scrollDOM.scrollLeft, 120)
  assert.equal(b.scrollDOM.scrollLeft, 120)
  assert.equal(source.scrollDOM.scrollLeft, 120, 'the source is skipped by identity, never rewritten')
  assert.equal(a.scrollDOM.scrollTop, 0, 'the horizontal sync never touches the vertical axis')
  assert.equal(syncScrollLeft(a, [source, a, b]), false, 'all three already at 120: nothing to move')
})

test('syncScrollLeft carries the same guards: echo no-op, shared flag, missing views', () => {
  const source = fakeAxisView(0, 7)
  const same = fakeAxisView(0, 7)
  assert.equal(syncScrollLeft(source, [source, same]), false, 'the echo case writes nothing')
  // The re-entrance flag is SHARED with the vertical sync: a horizontal write inside a vertical
  // sync (or vice versa) finds the flag up and does nothing — one loop shut, both axes.
  let reentered = 0
  const chasing = {
    scrollDOM: {
      scrollTop: 0,
      get scrollLeft() {
        return this._left ?? 0
      },
      set scrollLeft(v) {
        this._left = v
        // The echo: the scroller's own listener fires during the write, with IT as the source —
        // a real source, so the flag (not a missing scroller) is what must refuse the nested call.
        reentered += syncScrollLeft(chasing, [source, chasing])
      },
    },
  }
  assert.equal(syncScrollLeft(source, [source, chasing]), true)
  assert.equal(reentered, 0, 'the nested sync was refused by the shared flag')
  assert.equal(chasing.scrollDOM.scrollLeft, 7)
  assert.equal(syncScrollLeft(source, [null, undefined, {}, { scrollDOM: null }, source]), false)
  assert.equal(syncScrollLeft(null, [source]), false, 'no source scroller: nothing to follow')
  assert.equal(syncScrollLeft(source, null), false, 'no group: nothing to move')
})

test('horizontalSyncAllowed: every pane rides the sideways scroll except result in grid', () => {
  // The ask of 2026-12-25: align horizontal scroll for all three editors — except the result in
  // grid view, which keeps vertical-only scrolling (its box is its own full-width track there).
  assert.equal(horizontalSyncAllowed({ paneKey: 'ours' }, 'grid'), true)
  assert.equal(horizontalSyncAllowed({ paneKey: 'theirs' }, 'grid'), true)
  assert.equal(horizontalSyncAllowed({ paneKey: 'result' }, 'grid'), false, 'grid: result rides vertically only')
  assert.equal(horizontalSyncAllowed({ paneKey: 'result' }, 'columns'), true)
  assert.equal(horizontalSyncAllowed({ paneKey: 'result' }, 'rows'), true)
  assert.equal(horizontalSyncAllowed({ paneKey: 'result' }, 'diff'), true)
  assert.equal(horizontalSyncAllowed({ paneKey: 'ours' }, 'columns'), true)
  assert.equal(horizontalSyncAllowed(null, 'grid'), false, 'a missing mount never rides')
  assert.equal(horizontalSyncAllowed(undefined, null), false)
})
