/**
 * How the page delivers its decisions: **POST when it is served, download when it is a file** (plan step
 * 4.13, deliverable 3).
 *
 * <p>The standalone document stays the primary artifact: opened from `file://` there is no server to talk to
 * and no way to write, so the page hands the payload to the browser as a download — the one write it can
 * perform. When the same page is served by `src_build/serve.js`, it POSTs the <em>identical</em> payload to
 * one endpoint instead, which is the enhancement and never the requirement (AGENTS.md § 2: a UI must be usable
 * standalone, and the webview — or here, the server — is never what makes the tool work).</p>
 *
 * <p>Kept out of the component because it is a rule about transport rather than about rendering, and a rule
 * about transport is testable without a DOM.</p>
 */

/** The one endpoint a served page posts to; `serve.js` owns the other side of it. */
export const DECISIONS_ENDPOINT = '/api/decisions'

/**
 * The endpoint a served page asks the server to start an analysis: the folder to review and, optionally,
 * a classpath file. `serve.js` owns the other side of it, and the standalone file has no other side — the
 * launcher that posts here is part of the served enhancement, never of the page's contract.
 */
export const ANALYZE_ENDPOINT = '/api/analyze'

/**
 * The endpoint a served page posts its accepted decisions to, to have them WRITTEN into the
 * repository: `serve.js` runs one `MergeFileTool --decisions … --apply` per decided file — the
 * same command the standalone flow prints. Served-only, like the analyze endpoint: a `file://`
 * page has no server to ask, and the download-plus-command flow is what it keeps.
 */
export const APPLY_ENDPOINT = '/api/apply'

/**
 * The endpoint a served page asks the server to run the move-preparation pass for the repository
 * under review: the wrapper undoes an in-progress merge, reads that repository's move map and runs
 * MovePreparer over the two refs. Served-only, like the analyze and apply endpoints: a `file://`
 * page has no server to ask, and the command it stands for is printed by the wrapper itself.
 */
export const MERGE_PREP_ENDPOINT = '/api/merge-prep'

/**
 * Whether this document is being served rather than opened from a file.
 *
 * <p>Asked of the protocol rather than of a flag the build would have to bake in: the same `review.js` is used
 * both ways, and a build-time constant would mean two builds and a way for them to differ.</p>
 */
export function isServed(location = globalThis.location) {
  return location?.protocol === 'http:' || location?.protocol === 'https:'
}

/** Hand the payload to the browser as a download. The one write a `file://` page can perform. */
export function downloadDecisions(payload, { document: doc, fileName, location } = {}) {
  const view = doc ?? globalThis.document
  const url = URL.createObjectURL(new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' }))
  const link = view.createElement('a')
  link.href = url
  // The caller's name wins, and the payload's is the fallback: the page knows the branch it is reviewing while
  // the payload is just data, and both are offered because either can be the one that is set.
  link.download = fileName ?? payload?.fileName ?? 'decisions.json'
  link.click()
  URL.revokeObjectURL(url)
}

/**
 * Deliver the payload by whichever transport this document has.
 *
 * <p>Returns a result rather than throwing: a served page whose POST failed must tell the reviewer, and the
 * reviewer must still be able to fall back to the download. Swallowing the failure would leave somebody
 * believing their decisions were recorded when nothing received them.</p>
 *
 * @returns {Promise<{transport: 'post'|'download', ok: boolean, detail: string}>}
 */
export async function saveDecisions(payload, {
  location = globalThis.location,
  fetchImpl = globalThis.fetch,
  document: doc,
  fileName,
} = {}) {
  if (!isServed(location)) {
    downloadDecisions({ ...payload, fileName }, { location, document: doc })
    return { transport: 'download', ok: true, detail: 'downloaded: the page is a file, so nothing could receive it' }
  }
  try {
    const response = await fetchImpl(DECISIONS_ENDPOINT, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const text = await response.text()
    return {
      transport: 'post',
      ok: response.ok,
      detail: response.ok ? text.trim() : `the server refused it (HTTP ${response.status}): ${text.trim()}`,
    }
  } catch (failure) {
    return {
      transport: 'post',
      ok: false,
      detail: `could not reach the server (${failure.message}); the download still works`,
    }
  }
}

/**
 * Ask the server to WRITE the accepted decisions into the repository, served-only: the server runs
 * one `MergeFileTool --decisions … --apply` per decided file and answers with a per-file outcome.
 * A `file://` page gets a refusal that names the command flow that still works — pretending to
 * apply would report writes that cannot happen.
 *
 * @param {object} payload the decisions document `buildDecisions` produces
 * @returns {Promise<{ok: boolean, detail: string}>} the per-file outcomes, one line each
 */
export async function applyDecisions(payload, {
  location = globalThis.location,
  fetchImpl = globalThis.fetch,
} = {}) {
  if (!isServed(location)) {
    return {
      ok: false,
      detail: 'the page is a file: download the decisions and run '
        + 'review-file.js --apply-decisions instead',
    }
  }
  try {
    const response = await fetchImpl(APPLY_ENDPOINT, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const text = await response.text()
    if (!response.ok) {
      return { ok: false, detail: `the server refused it (HTTP ${response.status}): ${text.trim()}` }
    }
    // The server answers {ok, results: [{filePath, ok, detail}]} — one line per file, the shape
    // the export bar shows. A non-JSON body (a proxy in between, say) is shown as-is.
    let parsed = null
    try {
      parsed = JSON.parse(text)
    } catch {
      parsed = null
    }
    if (!parsed || !Array.isArray(parsed.results)) {
      return { ok: response.ok, detail: text.trim() }
    }
    const detail = parsed.results
      .map((entry) => `${entry.filePath}: ${entry.detail}`)
      .join(' · ')
    // The rebuild list rides top-level: the decided files that are generated — skipped by the
    // server, never written — named once more beside the outcomes so the reviewer sees exactly
    // what to regenerate after the merge. And when the repository's config names the command that
    // does it, the outcome points at it: MergeRegenerateTool is the guarded way to run it.
    const rebuild = Array.isArray(parsed.rebuild) ? parsed.rebuild : []
    const suffix = rebuild.length ? ` — rebuild after the merge: ${rebuild.join(', ')}` : ''
    const regenerate = Array.isArray(parsed.regenerate) ? parsed.regenerate : []
    const hint = regenerate.length
      ? ` — regenerate after the merge: ${regenerate.map((entry) => `${entry.set}: ${entry.command}`).join(' · ')}`
      : ''
    return { ok: parsed.ok === true, detail: (detail || text.trim()) + suffix + hint }
  } catch (failure) {
    return { ok: false, detail: `could not reach the server (${failure.message})` }
  }
}

/**
 * Ask the server to start reviewing a folder, by the same transport rule as the decisions: POST when
 * served, and nothing at all when the page is a file — there is no server there to ask, and pretending
 * otherwise would report an analysis that cannot happen.
 *
 * @param {{folder: string, classpathFile?: string}} payload what to review
 * @returns {Promise<{ok: boolean, detail: string}>}
 */
export async function startReview(payload, {
  location = globalThis.location,
  fetchImpl = globalThis.fetch,
} = {}) {
  if (!isServed(location)) {
    return { ok: false, detail: 'the page is a file: there is no server to start an analysis on' }
  }
  try {
    const response = await fetchImpl(ANALYZE_ENDPOINT, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const text = await response.text()
    return {
      ok: response.ok,
      detail: response.ok ? text.trim() : `the server refused it (HTTP ${response.status}): ${text.trim()}`,
    }
  } catch (failure) {
    return { ok: false, detail: `could not reach the server (${failure.message})` }
  }
}

/**
 * Ask the server to run the move-preparation pass for a repository, by the same transport rule as
 * the analysis: POST when served, and a refusal naming the command when the page is a file. The
 * server answers `{ok, detail}` with the wrapper's own output, so the page shows exactly what the
 * terminal would have: what was prepared, what the trees contradicted, and the manifest's path.
 *
 * <p>A missing ref is not an error but a question: the server answers
 * `{ok: false, needTheirs: true, detail}` when nothing can discover the ref being merged in (after
 * the human's undo, nothing does), and this function passes the marker through so the caller can
 * ask for it and retry instead of showing a refusal the reviewer cannot act on.</p>
 *
 * @param {{folder?: string, theirs?: string}} payload the repository to prepare and the ref being
 *   merged in; blank `theirs` is how the server learns to ask
 * @returns {Promise<{ok: boolean, detail: string, needTheirs?: boolean}>}
 */
export async function runMergePrep(payload, {
  location = globalThis.location,
  fetchImpl = globalThis.fetch,
} = {}) {
  if (!isServed(location)) {
    return {
      ok: false,
      detail: 'the page is a file: run merge-prep.js from the command line instead '
        + '(bun run merge-syntax/java/scripts/merge-report/merge-prep.js <repoRoot> --theirs <ref>)',
    }
  }
  try {
    const response = await fetchImpl(MERGE_PREP_ENDPOINT, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const text = await response.text()
    let parsed = null
    try {
      parsed = JSON.parse(text)
    } catch {
      parsed = null
    }
    if (parsed && typeof parsed.ok === 'boolean') {
      // needTheirs is the server's question marker (no ref discoverable): it rides along so the
      // caller can ask the reviewer for the ref and retry instead of showing the refusal.
      return { ok: parsed.ok, detail: (parsed.detail ?? text).trim(), needTheirs: parsed.needTheirs === true }
    }
    return {
      ok: response.ok,
      detail: response.ok ? text.trim() : `the server refused it (HTTP ${response.status}): ${text.trim()}`,
    }
  } catch (failure) {
    return { ok: false, detail: `could not reach the server (${failure.message})` }
  }
}
