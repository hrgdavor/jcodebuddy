/**
 * The review page's shared state, collected out of the composition root (src/index.jsx) into one
 * module: the signals and the plain-Map UI state every view component reads or writes. This is
 * the C-07 seam of jsxed's component-coupling notes (plan 45): the selection the detail view's
 * editor set, the jump dropdown and the summary's file list all act on is a small shared store,
 * not a parent-owned field routed through every level.
 *
 * The report payload is read directly rather than injected: the page obtains it as a static
 * import (build.js aliases the specifier, jsxed resolves the same name through a node_modules
 * stub - the note in src/index.jsx), so every module of the bundle has it at evaluation time.
 * The signals below are therefore created at module level, in the order the page always created
 * them, and the mount order is unchanged: all state exists before src/index.jsx mounts <App />.
 */
import { signal } from '@jsx6/signal'
// build.js aliases this import to `.generated/report.js` (or the --generated-dir copy). jsxed's
// per-file transform carries no alias, so edit-review.js materializes the same name as a
// node_modules stub re-exporting that generated file: one source, both resolvers.
import { report } from 'review-report-data'
import { decisionKey, rejectionFor } from './decisions.js'
import { parseRoute } from './routing.js'
import { jumpEntries } from './sourcePanes.js'
import { DEFAULT_LAYOUT } from './views.js'

/** True only for the generated docs examples; a normal merge-java report never sets it. */
export const exampleMode = report.exampleMode === true

/**
 * The decisions a reviewer has accepted so far (plan step 4.3).
 *
 * They are collected here and exported as one file rather than posted anywhere: this page is opened from
 * `file://`, which cannot write, and the maintainer's answer on 2026-10-03 was to keep that separation — the page
 * exports, `DecisionRecorder` records, and the next merge replays the decisions like any other sticky choice.
 */
export const $accepted = signal([])

/**
 * The suggestions a reviewer has refused (plan step 4.16).
 *
 * A refusal is recorded rather than left as "not accepted", because the two are different facts: "not accepted
 * yet" is a page state, while "I read this and it is wrong" is a judgement the next merge must not ask for
 * again. Step 4.17 is what acts on it; recording it starts here.
 */
export const $rejected = signal([])

/**
 * The moves decisions the reviewer makes on the moves view: a plain map from `moveKey(entry)` to
 * the fields they touched (`confirmed`, `destination`). Untouched entries are ABSENT from the map
 * - moves.js's `effectiveDecision` falls back to the per-entry defaults, so the export records
 * the page's belief without fabricating clicks that never happened, and "reset to defaults" is
 * clearing this signal.
 */
export const $moveDecisions = signal({})

/** Write one field of one entry's move decision. A signal publishes on a new reference, so the map is copied. */
export const setMoveDecision = (key, field, value) => {
  $moveDecisions({ ...$moveDecisions(), [key]: { ...($moveDecisions()[key] ?? {}), [field]: value } })
}

/**
 * The per-card UI state a reviewer builds while the page is open: the code in each editor, the
 * fix-path choice, a refusal's reason, a side's collapse, the line viewer's cursor, the block
 * confirm box.
 *
 * <p>It is a PLAIN Map keyed by card, and the interactive parts of a card update the DOM
 * imperatively from their handlers — not through a signal binding. Measured on 2026-12-24: a
 * signal read inside a subtree the renderer may rebuild leaks one subscription per rebuild
 * (the framework does not dispose the old binding), and a write then iterates a listener set
 * that grows as it goes — the click that hangs the page. A plain Map survives any rebuild, and
 * an imperative update touches exactly the nodes the handler captured, so nothing subscribes
 * what a rebuild can multiply.
 */
const cardUi = new Map()

/** The field of one card's state, or `fallback` when the card has not touched it yet. */
export const uiOf = (key, field, fallback) => {
  const value = cardUi.get(key)?.[field]
  return value === undefined ? fallback : value
}

/** Write one field of one card's state (plain Map: no publisher, no subscribers). */
export const setUi = (key, field, value) => {
  cardUi.set(key, { ...(cardUi.get(key) ?? {}), [field]: value })
}

/**
 * The jump dropdown's open state (the ask of 2026-12-28: the detail view's change picker should be
 * nicer than a plain select): at most ONE menu open, closed by picking an entry, by a click
 * outside it, or by Escape. Plain module state and imperative DOM moves, for the cardUi reason —
 * the top bar is rebuilt with the open file, and a signal read here would rebuild it on every
 * selection. The document listeners are installed ONCE and read `jumpDropEl`: a rebuild replaces
 * the element, and the next open simply points at the new one.
 */
let jumpDropEl = null

export const closeJumpDrop = () => {
  const el = jumpDropEl
  jumpDropEl = null
  if (!el) return
  el.classList.remove('open')
  const btn = el.querySelector('.jump-btn')
  if (btn) btn.setAttribute('aria-expanded', 'false')
}

export const toggleJumpDrop = (el) => {
  if (!el) return
  if (jumpDropEl === el) {
    closeJumpDrop()
    return
  }
  closeJumpDrop()
  jumpDropEl = el
  el.classList.add('open')
  const btn = el.querySelector('.jump-btn')
  if (btn) btn.setAttribute('aria-expanded', 'true')
}

document.addEventListener('click', (event) => {
  if (jumpDropEl && !jumpDropEl.contains(event.target)) closeJumpDrop()
})
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') closeJumpDrop()
})

/**
 * The widgets a decision's handlers repaint imperatively, keyed by the decision key: the refusal
 * note, which lives in Actions (components/CardActions.jsx) while the result pane's change
 * handler (in EditorSet, components/EditorSets.jsx) needs to clear it when the reviewer edits
 * fresh code over a stale refusal.
 *
 * <p>Plain Map and imperative updates, for the reason spelled out at `cardUi` above: a card can
 * be rebuilt, and a widget this Map holds is the one its handlers captured — nothing subscribes
 * what a rebuild can multiply. The result pane is the decision's only code widget now (the
 * textarea went with the detail rebuild), so there is no cross-widget code sync left to keep —
 * the pane records the block's text into the card state, and the card state prefills it.</p>
 */
export const codeSync = new Map()

/** Clear one decision's refusal note, wherever it is: the state and the node that shows it. */
export const clearBlocked = (key) => {
  setUi(key, 'blocked', '')
  const el = codeSync.get(key)?.blockedEl
  if (el && el.style.display !== 'none') {
    el.textContent = ''
    el.style.display = 'none'
  }
}

/**
 * The layout every card's panes are arranged in: one selector in the detail view's top bar
 * instead of one per card. A plain module variable, not a signal, for the reason at `cardUi` —
 * and the select's handler repaints the mounted `.panes-body` containers directly, so switching
 * between pane layouts moves boxes without re-creating a single editor. Cards built after the
 * switch read the variable at construction.
 *
 * <p>The fourth layout, `diff`, is the one switch that DOES re-create the card: it replaces the
 * panes with the file's changes strip, so the editors unmount — and coming back re-mounts them.
 * That boundary is what {@link layoutGen} counts.</p>
 */
export let detailLayout = DEFAULT_LAYOUT

/**
 * The one writer of `detailLayout`: an ES module import binding is read-only, so the top bar's
 * layout picker (DetailBar's applyLayout) moves the variable through this setter. Readers import
 * `detailLayout` and see the latest value (the export is a live binding).
 */
export const setDetailLayout = (value) => {
  detailLayout = value
}

/**
 * Bumped only when the layout crosses the pane↔diff boundary: the detail section's one
 * subscription to the layout. Pane-to-pane switches do not bump it — their boxes are repainted
 * in place — so the editors survive them exactly as the detail rebuild promised.
 */
export const layoutGen = signal(0)

/**
 * Which file is open. Module-level for the same reason as the card state: the selection drives a
 * computed child that rebuilds the whole file section, and a selection made during a rebuild must
 * not write a signal belonging to the previous generation.
 */

/**
 * The route this document opened with: the view, file and change named in the query, or null for
 * each when absent or unrecognised. A file:// document has no usable query, so all three are null
 * and the page falls back to its defaults. Read once at load; later navigation is driven by the URL
 * through the routing wiring in `App` (pushState on navigate, popstate to go back).
 */
export const initialRoute = (() => {
  try {
    return parseRoute(window.location.search)
  } catch {
    return { view: null, file: null, change: null }
  }
})()

/** The file the detail view opens on: the route's `file` when it names a report file, else the first. */
export const initialFile = () => {
  const candidates = report.files ?? []
  const wanted = initialRoute.file
  if (wanted && candidates.some((file) => file.filePath === wanted)) {
    return wanted
  }
  return candidates[0]?.filePath ?? ''
}
/**
 * The example-mode back link's target: the gallery, hash-navigated to the open example's card so
 * the reader returns to the exact example they came from rather than the gallery top. The anchor
 * is the file's `docsAnchor` (the gallery card id, supplied by the live report); the gallery
 * reveals that card's language tab and scrolls to it. A file without an anchor falls back to the
 * gallery top, so a report that predates the field still links somewhere sane.
 */
export const docsBackHref = (filePath) => {
  const base = report.docsHref ?? '../index.html'
  const file = (report.files ?? []).find((candidate) => candidate.filePath === filePath)
  return file?.docsAnchor ? `${base}#${file.docsAnchor}` : base
}
export const $selected = signal(initialFile())

/**
 * The change the detail view's ONE editor set is showing (Task-5): a selection entry in the shape
 * `jumpEntries` lists (`{id, label, difficulty, kind, selKind, index}`), written by the jump
 * dropdown and by the strip's hunk clicks. Opening a file selects its first change; a file with
 * no changes selects nothing, and the set shows the full sources undimmed (or nothing, without
 * sources). App's `$section` subscribes it — a selection change rebuilds the section (the action
 * bar, the strip's highlight), while the editor set's hosts stay and their subscription repaints
 * the selection in place (codeEditor.updateCodeEditor — see EditorSet's docstring).
 */
export const firstSelectionFor = (filePath) => {
  const files = report.files ?? []
  const file = files.find((candidate) => candidate.filePath === filePath) ?? files[0] ?? null
  return file ? jumpEntries(file)[0] ?? null : null
}

/**
 * The change the detail view opens on for a file: the one the route named (`?change=<id>`), or the
 * file's first change when the route names nothing or names a change the file does not carry. This
 * is the load-time counterpart of `firstSelectionFor`, which opening a file later always uses.
 */
const initialChangeFor = (filePath) => {
  const files = report.files ?? []
  const file = files.find((candidate) => candidate.filePath === filePath) ?? files[0] ?? null
  if (!file) return null
  const entries = jumpEntries(file)
  if (initialRoute.change) {
    const match = entries.find((entry) => entry.id === initialRoute.change)
    if (match) return match
  }
  return entries[0] ?? null
}
export const $change = signal(initialChangeFor(initialFile()))

/** Record a refusal, replacing any earlier refusal of the same conflict. */
export function reject(filePath, resolution, conflict) {
  const entry = rejectionFor(filePath, resolution, conflict)
  const key = decisionKey(filePath, resolution, conflict)
  // Accepting and refusing are the same action on the same conflict, so refusing also retracts an acceptance:
  // a conflict cannot be both.
  $accepted($accepted().filter((existing) => decisionKey(existing.filePath, existing.resolution) !== key))
  $rejected([...$rejected().filter((existing) => `${existing.filePath}::${existing.signature}` !== key), entry])
}