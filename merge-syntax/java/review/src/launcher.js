/**
 * The review launcher's contract: what a review request needs before it may leave the page.
 *
 * <p>Kept out of the component because it is a rule about the payload rather than about rendering, and a
 * rule about a payload is testable without a DOM — the same reason {@link save.js} exists. One of the two
 * is required: the folder, or a classpath file — a lock is written into the module it classifies, so the
 * file alone names the folder and the server reviews its directory. An empty field of either kind is
 * absent from the payload rather than an empty string the server would have to interpret.
 */

/**
 * The payload a review request carries, or the reason it cannot be sent.
 *
 * @param folder       the repository folder to review, as typed; optional when a classpath file is given
 * @param classpathFile a file of classpath entries, as typed; optional
 * @returns {{folder: string, classpathFile?: string}}
 * @throws {Error} when both are missing, in the words the status line should show
 */
export function analyzePayload(folder, classpathFile) {
  const trimmedFolder = String(folder ?? '').trim()
  const trimmedClasspath = String(classpathFile ?? '').trim()
  if (!trimmedFolder && !trimmedClasspath) {
    throw new Error("give the folder to review, or a classpath file: the folder defaults to the file's directory")
  }
  return trimmedClasspath
    ? { folder: trimmedFolder, classpathFile: trimmedClasspath }
    : { folder: trimmedFolder }
}

/**
 * The review targets a page URL may carry: `?folder=…` and `?classpathFile=…`, both trimmed. An
 * editing set that opens the launcher on a named repository passes them through its `previewQuery`,
 * so the inputs start filled and only the Start analysis button is left to press. Absent or blank
 * parameters are `null` — the launcher stays empty and waits. Pure like the rest of this file: a
 * rule about the payload's inputs rather than about rendering.
 *
 * @param {string} [search] the location's search (may be '' or undefined)
 * @returns {{ folder: string|null, classpathFile: string|null }}
 */
export function launcherPrefill(search) {
  let params
  try {
    params = new URLSearchParams(String(search ?? ''))
  } catch {
    params = new URLSearchParams()
  }
  const folder = String(params.get('folder') ?? '').trim()
  const classpathFile = String(params.get('classpathFile') ?? '').trim()
  return { folder: folder || null, classpathFile: classpathFile || null }
}

/**
 * Where a served page goes once the analysis succeeded: the report, not the launcher. The editing
 * set that opens the launcher can carry `view=init` in its URL (and the prefill with it); a plain
 * reload of that URL lands back on the launcher and the fresh report is never seen — the click
 * looks like it did nothing. The query goes: the page's own routing re-derives the view from the
 * report it just received (summary when there are files, init when there are none).
 *
 * @param {{ pathname?: string }} [location] the page's location (defaults to a bare root)
 * @returns {string} the path to navigate to, without query or hash
 */
export function postAnalysisHref(location) {
  const pathname = typeof location?.pathname === 'string' ? location.pathname : ''
  return pathname.startsWith('/') ? pathname : '/'
}
