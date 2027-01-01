/**
 * The review page's URL routing rules, as pure functions — the shape `views.js`, `sides.js` and
 * `lineViewer.js` use: rules about state, testable without a DOM.
 *
 * The page's navigable state is three things: the view (init/summary/detail), the open file, and
 * the selected change within that file. Routing encodes them as query parameters so a state is
 * shareable and back/forward moves through it:
 *
 *   ?view=detail&file=src%2FW.java&change=<id>
 *
 * `file` keeps the parameter name the page has always used for its deep-link, so an older `?file=`
 * link still opens the file (and lands in detail, by `initialView`'s rule). `view` and `change` are
 * new. An unknown or absent value parses to `null` and the page falls back to its default, so a
 * hand-edited or truncated URL degrades instead of breaking.
 */
import { normalizeView } from './views.js'

/**
 * Read one route out of a query string.
 *
 * @param {string} [search] the location's search (may be '' or undefined)
 * @returns {{ view: string|null, file: string|null, change: string|null }}
 */
export function parseRoute(search) {
  let params
  try {
    params = new URLSearchParams(String(search ?? ''))
  } catch {
    params = new URLSearchParams()
  }
  const file = params.get('file')
  const change = params.get('change')
  return {
    view: normalizeView(params.get('view')),
    file: file && file.length ? file : null,
    change: change && change.length ? change : null,
  }
}

/**
 * Write a route to a query string, for `pushState`/`replaceState`.
 *
 * The parameters are emitted in a fixed order (view, file, change) so the same state always produces
 * the same string — which is what lets the page compare a candidate URL to the current one and skip
 * a redundant history entry. Empty values are omitted.
 *
 * @param {{ view?: string|null, file?: string|null, change?: string|null }} [route]
 * @returns {string} the search string with a leading '?', or '' when the route is empty
 */
export function serializeRoute({ view = null, file = null, change = null } = {}) {
  const params = new URLSearchParams()
  if (view) params.set('view', view)
  if (file) params.set('file', file)
  if (change) params.set('change', change)
  const query = params.toString()
  return query ? `?${query}` : ''
}