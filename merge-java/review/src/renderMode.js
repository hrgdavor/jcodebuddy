/**
 * Editor renderer selection for the review page — this page's copy of jsxed's
 * `src/editor/renderMode.js`, with this page's own storage key.
 *
 * The canvas renderer is the default (`@acode.app/canvas-view`); the CodeMirror DOM view stays
 * available as the compatibility fallback and as an explicit opt-out, exactly as in jsxed.
 *
 * Priority: URL (`?editor=canvas|dom`, also `?render=`) > localStorage > default canvas.
 *
 * Kept free of DOM and of CodeMirror on purpose: the rules about *which* renderer to use are
 * testable without either, the way `save.js` and `launcher.js` keep their contracts testable.
 * The only difference from jsxed's module is the storage key — `jsxed.editor.render` there,
 * `merge-review.editor.render` here, so the two tools do not overwrite each other's choice —
 * and the absence of jsxed's `appStorageKey` wrapper, which belongs to that app's multi-project
 * storage scheme and has no counterpart on a page that reviews exactly one run.
 */

export const EDITOR_RENDER_STORAGE_KEY = 'merge-review.editor.render'
export const EDITOR_RENDER_CANVAS = 'canvas'
export const EDITOR_RENDER_DOM = 'dom'
export const DEFAULT_EDITOR_RENDER = EDITOR_RENDER_CANVAS

/**
 * The value a caller gave, in the two words this module knows, or `null` when it is not one of
 * them. jsxed's spellings are accepted so a URL that worked in one tool works in the other:
 * `dom-editor` and `legacy` mean the DOM view, `gpu` means the canvas.
 *
 * @param {unknown} value
 */
export function normalizeEditorRenderMode(value) {
  const mode = String(value || '').toLowerCase()
  if (mode === EDITOR_RENDER_DOM || mode === 'dom-editor' || mode === 'legacy') return EDITOR_RENDER_DOM
  if (mode === EDITOR_RENDER_CANVAS || mode === 'gpu') return EDITOR_RENDER_CANVAS
  return null
}

/**
 * The renderer this page should use, by the priority above.
 *
 * @param {{ search?: string|URLSearchParams, storage?: Storage|null, fallback?: 'canvas'|'dom' }} [options]
 * @returns {'canvas'|'dom'}
 */
export function resolveEditorRenderMode({
  search = globalThis.location?.search || '',
  storage = undefined,
  fallback = DEFAULT_EDITOR_RENDER,
} = {}) {
  const params =
    typeof search === 'string' ? new URLSearchParams(search) : /** @type {URLSearchParams} */ (search)
  const query =
    (params && typeof params.get === 'function' ? params.get('editor') : null) ||
    (params && typeof params.get === 'function' ? params.get('render') : null)
  const fromQuery = normalizeEditorRenderMode(query)
  if (fromQuery) return fromQuery
  try {
    const store = storage === undefined ? globalThis.localStorage : storage
    const fromStorage = normalizeEditorRenderMode(store?.getItem?.(EDITOR_RENDER_STORAGE_KEY))
    if (fromStorage) return fromStorage
  } catch {
    // private mode/storage denial: keep the default
  }
  return normalizeEditorRenderMode(fallback) || DEFAULT_EDITOR_RENDER
}

/**
 * Persist the reviewer's choice so the next visit keeps it.
 *
 * @param {'canvas'|'dom'} mode
 * @returns {boolean} whether the value was one of the two and could be stored
 */
export function saveEditorRenderMode(mode, storage = undefined) {
  try {
    const store = storage === undefined ? globalThis.localStorage : storage
    const normalized = normalizeEditorRenderMode(mode)
    if (normalized) store?.setItem?.(EDITOR_RENDER_STORAGE_KEY, normalized)
    return Boolean(normalized)
  } catch {
    return false
  }
}