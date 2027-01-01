import { analyzePayload, launcherPrefill, postAnalysisHref } from '../launcher.js'
import { startReview } from '../save.js'

/**
 * Start a review from the served page (2026-12-24): the folder to review and, optionally, a classpath
 * file, behind one button. The analysis itself is the server's — {@link startReview} posts, the server
 * runs the folder-level review tool and rebuilds the page with its combined report, and the reload
 * shows the fresh review. A `file://` page has no server to ask, so the launcher is part of the served
 * enhancement only (save.js) and never of the standalone page's contract.
 *
 * <p>Imperative like the rest of the interactive parts: the inputs are uncontrolled, the status line is
 * written by the handler, and nothing here subscribes a signal.</p>
 */
export function Launcher(props) {
  const refs = { folder: null, classpath: null, button: null, status: null }
  // A URL may name the review targets (?folder=…, ?classpathFile=… — an editing set's previewQuery
  // carries them). Read once, at mount: the page's own routing rewrites the URL afterwards and
  // never carries these back. A blank or absent parameter leaves the input empty and waiting.
  const prefill = launcherPrefill(typeof location === 'undefined' ? '' : location.search)
  const setStatus = (text, tone) => {
    if (!refs.status) return
    refs.status.textContent = text
    refs.status.dataset.tone = tone ?? ''
  }
  const start = async () => {
    let payload
    try {
      payload = analyzePayload(refs.folder?.value, refs.classpath?.value)
    } catch (failure) {
      setStatus(failure.message, 'error')
      return
    }
    setStatus(`analyzing ${payload.folder || payload.classpathFile} — this takes a few seconds`, 'busy')
    if (refs.button) refs.button.disabled = true
    const result = await startReview(payload)
    if (refs.button) refs.button.disabled = false
    if (result.ok) {
      setStatus('review finished — opening the fresh report', 'done')
      // Not a reload: the URL this page was opened on can carry `view=init` (the user-mode set's
      // previewQuery), and reloading it would land back on the launcher. Navigate to the bare path
      // instead; the page's routing opens the report the server just rebuilt.
      location.replace(postAnalysisHref(location))
      return
    }
    setStatus(result.detail, 'error')
  }
  return (
    // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a prop
    // and puts it on its own root; `?? true` keeps an unconditional use visible.
    <div class="launcher" x-if={props['x-if'] ?? true}>
      <label>
        folder to review
        <input
          type="text"
          placeholder="the repository mid-merge, e.g. D:/wrk/sync/git/sample-repo — optional when a classpath file is given"
          oncreate={(el) => {
            refs.folder = el
            if (prefill.folder) el.value = prefill.folder
          }}
        />
      </label>
      <label>
        classpath file (optional)
        <input
          type="text"
          placeholder="one entry per line: a path, or a Maven coordinate group:artifact:version"
          oncreate={(el) => {
            refs.classpath = el
            if (prefill.classpathFile) el.value = prefill.classpathFile
          }}
        />
      </label>
      <button
        type="button"
        onclick={start}
        oncreate={(el) => {
          refs.button = el
        }}
      >
        Start analysis
      </button>
      <div
        class="launcher-status"
        oncreate={(el) => {
          refs.status = el
        }}
      />
    </div>
  )
}
