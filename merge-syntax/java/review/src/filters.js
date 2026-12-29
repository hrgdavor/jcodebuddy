/**
 * The summary file list's filters — which files the reviewer sees, and which are hidden (the ask
 * of 2026-12-28: "filter view to see/unsee generated and trivial so I can focus on conflicts").
 *
 * <p>Two independent toggles, both off by default, both remembered across visits through
 * localStorage under {@link FILTERS_STORAGE_KEY} (the pattern `renderMode.js` uses — a choice
 * that means the same thing on every visit of this page, so it is the page's own storage, not
 * configuration):</p>
 *
 * <ul>
 *   <li><b>hide generated</b> — files the report marks {@code generated} (a `merge-config.json`
 *   rebuild set's prefix). They are rebuilt after the merge, not merged; their rows say so and
 *   Apply to files skips them, so hiding them removes noise without removing work.</li>
 *   <li><b>hide trivial</b> — files that carry nothing a human must decide: every change is a
 *   {@link CLASS_TRIVIAL} one git merged silently, and there is no block and no leftover
 *   (`changeClasses`'s `tool` and `conflict` counts are both zero). A file with a tool-resolved
 *   block stays VISIBLE even when trivial: the answer is the tooling's until the reviewer
 *   accepts it, which is work the list exists to show.</li>
 * </ul>
 *
 * <p>The toggles compose: a generated file that is also trivial is hidden by either filter
 * alone. Compare-only files are answerable to neither toggle — they are review-by-design and
 * stay visible until someone adds a toggle for them.</p>
 *
 * <p>Kept out of the component because these are rules about data, tested without a DOM — the
 * shape `classes.js`, `status.js` and `changes.js` use. The page reads them in the summary's
 * file list, where each row's visibility is flipped imperatively from the toggle handlers (the
 * `cardUi` reason: a subtree the renderer may rebuild must not subscribe signals).</p>
 */
import { changeClasses, isCompareOnlyFile, isGeneratedFile } from './classes.js'

/** The localStorage key the reviewer's filter choices are remembered under. */
export const FILTERS_STORAGE_KEY = 'merge-review.summary.filters'

/** The filters a first visit starts with: everything shown, nothing hidden. */
export const DEFAULT_FILTERS = { hideGenerated: false, hideTrivial: false }

/**
 * Whether a file carries nothing a human must decide: only silently-merged changes (or nothing
 * at all), no block needing an answer, no leftover. Read through `changeClasses` so the filter
 * and the file list's class badges are one vocabulary — a file whose badges say "N trivial"
 * and nothing else is exactly what this hides.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {boolean}
 */
export function isTrivialFile(file) {
  const counts = changeClasses(file)
  return counts.tool === 0 && counts.conflict === 0
}

/**
 * Whether one filter hides one file: the generated toggle hides `generated` rows, the trivial
 * toggle hides rows with nothing to decide. An absent filter key reads as its default (shown).
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @param {{hideGenerated?: boolean, hideTrivial?: boolean}} [filters]
 * @returns {boolean}
 */
export function fileHidden(file, filters) {
  // Compare-only is exempt from BOTH toggles: those files exist to be reviewed by hand, and a
  // view filter that hid them would hide the very work the list is for.
  if (isCompareOnlyFile(file)) return false
  const f = { ...DEFAULT_FILTERS, ...(filters ?? {}) }
  if (f.hideGenerated && isGeneratedFile(file)) return true
  if (f.hideTrivial && isTrivialFile(file)) return true
  return false
}

/**
 * The files the filters leave visible, in report order.
 *
 * @param {Array<object>} files the report's `files` rows
 * @param {{hideGenerated?: boolean, hideTrivial?: boolean}} [filters]
 * @returns {Array<object>}
 */
export function filterFiles(files, filters) {
  return (files ?? []).filter((file) => !fileHidden(file, filters))
}

/**
 * How many files each toggle would hide ON ITS OWN, for the toggle labels' counts — a toggle's
 * count is what hiding it removes, not what the two together remove, so the counts are computed
 * per filter rather than from the composed result. Compare-only files are exempt from both
 * (fileHidden), so they are never counted: a label's number is what flipping it really hides.
 *
 * @param {Array<object>} files the report's `files` rows
 * @returns {{generated: number, trivial: number}}
 */
export function filterTotals(files) {
  const list = files ?? []
  let generated = 0
  let trivial = 0
  for (const file of list) {
    if (isCompareOnlyFile(file)) continue
    if (isGeneratedFile(file)) generated++
    if (isTrivialFile(file)) trivial++
  }
  return { generated, trivial }
}

/**
 * The filters a caller gave, normalised: anything missing or not a boolean reads as its default.
 *
 * @param {unknown} value
 * @returns {{hideGenerated: boolean, hideTrivial: boolean}}
 */
export function normalizeFilters(value) {
  const src = value && typeof value === 'object' ? value : {}
  return {
    hideGenerated: src.hideGenerated === true,
    hideTrivial: src.hideTrivial === true,
  }
}

/**
 * The filters to start with: the stored pair when it is readable JSON, the defaults otherwise —
 * a private-mode storage denial or a corrupt value keeps the page honest (everything shown)
 * rather than failing the view.
 *
 * @param {Storage|null} [storage] injectable for tests; defaults to `globalThis.localStorage`
 * @returns {{hideGenerated: boolean, hideTrivial: boolean}}
 */
export function loadFilters(storage = undefined) {
  try {
    const store = storage === undefined ? globalThis.localStorage : storage
    const raw = store?.getItem?.(FILTERS_STORAGE_KEY)
    if (!raw) return { ...DEFAULT_FILTERS }
    return normalizeFilters(JSON.parse(raw))
  } catch {
    return { ...DEFAULT_FILTERS }
  }
}

/**
 * Persist the reviewer's choices so the next visit — and the reload after a served run's
 * analysis — keeps them. A storage that cannot be written is not an error: the filters still
 * work for this visit.
 *
 * @param {{hideGenerated?: boolean, hideTrivial?: boolean}} filters
 * @param {Storage|null} [storage] injectable for tests; defaults to `globalThis.localStorage`
 * @returns {boolean} whether the value was stored
 */
export function saveFilters(filters, storage = undefined) {
  try {
    const store = storage === undefined ? globalThis.localStorage : storage
    store?.setItem?.(FILTERS_STORAGE_KEY, JSON.stringify(normalizeFilters(filters)))
    return true
  } catch {
    return false
  }
}
