/**
 * The page's view modes and the conflict layouts, as rules rather than as components.
 *
 * <p>The page has four views, switched by the top nav: <b>init</b> (the analysis launcher — shown
 * when there is no report to review, or whenever the reviewer opens it), <b>summary</b> (the run's
 * counts and the file list), <b>moves</b> (the move map's triage: which moved members the other
 * side touched, the assurance record that they must not return to the source class, and how each
 * lands at the destination — shown only when the report carries a preparation run), and <b>detail</b>
 * (the open file's conflicts). A `?file=<path>`
 * deep-link still lands in detail, which is the one view rule this page has always had; the rest
 * is new navigation over the same content.</p>
 *
 * <p>Each conflict card in detail carries three panes — ours (branch 1), the result, theirs
 * (branch 2) — and the reviewer switches how they are arranged with a selector: <b>columns</b>
 * (left ours, middle result, right theirs), <b>rows</b> (top ours, middle result, bottom theirs),
 * <b>grid</b> (ours and theirs side by side on top, the result full width below). The arrangement
 * is a CSS class on the panes container, so switching it moves nothing and re-creates nothing:
 * the editors stay mounted, only their boxes change shape.</p>
 *
 * <p>The fourth mode, <b>diff</b>, is not an arrangement of the panes but their replacement: the
 * card's body becomes the file's ChangesStrip (the hunks git merged) and the CodeMirror editors
 * are unmounted — which is the one layout switch that re-creates the card, so the editors go
 * away cleanly and come back mounted when a pane layout is chosen again. The user's words map
 * onto the selector's labels: hor = columns, ver = rows, grid = grid, diff = diff; the labels
 * the page has always shown are kept so the screenshots and the tests keep naming them.</p>
 *
 * <p>Kept out of the component because these are rules about state, and rules about state are
 * testable without a DOM — the shape `decisions.js`, `sides.js` and `lineViewer.js` already use.
 * The per-card layout choice lives in the page's plain-Map card state (see `cardUi` in
 * `index.jsx`); this module only normalizes values and names the classes.</p>
 */

/** The views the top nav switches between, in nav order. */
export const VIEWS = ['init', 'summary', 'moves', 'detail']

/** The layouts a conflict's panes can take, in selector order. `diff` replaces the panes with the strip. */
export const LAYOUTS = ['columns', 'rows', 'grid', 'diff']

/** The layout a conflict card opens with: the three panes side by side. */
export const DEFAULT_LAYOUT = 'columns'

/**
 * The value a caller gave, as one of {@link VIEWS}, or `null` when it is not one of them.
 *
 * @param {unknown} value
 */
export function normalizeView(value) {
  const view = String(value || '').toLowerCase()
  return VIEWS.includes(view) ? view : null
}

/**
 * The value a caller gave, as one of {@link LAYOUTS}, or `null` when it is not one of them.
 *
 * @param {unknown} value
 */
export function normalizeLayout(value) {
  const layout = String(value || '').toLowerCase()
  return LAYOUTS.includes(layout) ? layout : null
}

/**
 * Which view the page opens on.
 *
 * <p>A `?file=` deep-link that names a file in the report lands in detail — the rule the page has
 * had since the multi-file flow, kept. A report with no files has nothing to summarize and no
 * conflicts to show, so the launcher (init) is the only honest first view. A real report opens on
 * its summary, which is what a reviewer reads first: what the run decided and where the work is.
 *
 * @param {Array<{filePath?: string}>} files the report's files
 * @param {string|null} fileParam the `?file=` query value, as read from the location (may be null)
 * @returns {'init'|'summary'|'detail'}
 */
export function initialView(files = [], fileParam = null) {
  const list = files ?? []
  if (fileParam && list.some((file) => file?.filePath === fileParam)) return 'detail'
  return list.length ? 'summary' : 'init'
}

/**
 * The CSS class the panes container carries for one layout.
 *
 * <p>The container is always `panes-body`; the layout class is what the selector's CSS rules key
 * on (`layout-columns`, `layout-rows`, `layout-grid`). An unknown value falls back to the default
 * rather than producing a class no rule answers to.</p>
 *
 * <p>`diff` normalizes like the others and gets its class for symmetry: the component puts it on
 * the diff layout's body (beside `panes-diff`), so the layout is nameable from the DOM — but no
 * CSS rule keys on it, because the strip's scrolling body needs no grid.</p>
 *
 * @param {unknown} layout
 * @returns {string}
 */
export function panesClass(layout) {
  return `panes-body layout-${normalizeLayout(layout) ?? DEFAULT_LAYOUT}`
}

/**
 * The editor set's body class for its pane count: the layout's class, plus `two` when the set
 * carries TWO panes — a clean-merged file's ours | merged result, or a leftover's two sides. The
 * `two` class is what the CSS keys on to give two panes the layout's tracks as they are:
 * columns two equal columns, rows two equal rows, grid the two side by side in one row (the
 * third pane's row belongs to a three-pane set; a two-pane set in grid does not reserve it).
 *
 * @param {unknown} layout
 * @param {number} paneCount
 * @returns {string}
 */
export function setClass(layout, paneCount) {
  const base = panesClass(layout)
  return paneCount === 2 ? `${base} two` : base
}
