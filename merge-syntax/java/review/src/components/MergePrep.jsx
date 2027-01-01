import { runMergePrep } from '../save.js'

/**
 * The repository-level recovery control in the top bar: one click runs the mechanical flow for a
 * merge that turned out to be move-caused - undo the merge in progress, run the preparation pass
 * over the repository's move map, and say what was prepared and what the trees contradicted.
 *
 * <p>Served-only, like the analysis and apply controls: a `file://` page has no server to ask, and
 * the refusal names the command that still works. The button posts the ref being merged in when
 * typed; blank lets the server read the merge in progress, because after an undo git no longer
 * remembers it. The repository itself is the server's to resolve - the folder its last analysis
 * ran on, then `--repo` - because the report carries repository-relative paths and the page's own
 * build root is not the repository under review. Nothing here applies anything: the wrapper writes
 * the manifest, and accepting the prepared removals stays the human decision on the page the next
 * review shows.</p>
 *
 * <p>State is imperative, for the subscription-leak reason the agent controls carry: one instance
 * lives in the top bar for the life of the document, and its status line is repainted by hand.</p>
 */
export function MergePrep() {
  const refs = { busy: false, button: null, input: null, status: null }
  const paint = () => {
    if (refs.button) refs.button.disabled = refs.busy
  }
  const setStatus = (text, tone = '') => {
    if (!refs.status) return
    refs.status.textContent = text
    refs.status.dataset.tone = tone
  }
  const run = async () => {
    if (refs.busy) return
    refs.busy = true
    paint()
    setStatus('preparing moves…', 'busy')
    let result
    try {
      // No folder from the page: the report carries repository-RELATIVE paths and the page's own
      // build root is not the repository under review (the apply endpoint's recorded scar), so the
      // server resolves it - the folder its last analysis ran on, then --repo - and the payload may
      // name one for API callers.
      result = await runMergePrep({
        theirs: (refs.input?.value ?? '').trim(),
      })
    } finally {
      refs.busy = false
      paint()
    }
    setStatus(summarize(result), result.ok ? 'done' : 'error')
  }
  return (
    <span class="prepwrap">
      <input
        type="text"
        class="prepin"
        placeholder="theirs ref (blank: the merge in progress)"
        oncreate={(el) => {
          refs.input = el
        }}
      />
      <button type="button" onclick={run} oncreate={(el) => { refs.button = el }}>
        undo + prepare moves
      </button>
      <span
        class="prepstatus"
        oncreate={(el) => {
          refs.status = el
        }}
      />
    </span>
  )
}

/**
 * The wrapper answers with one line per prepared entry, which is far too much for a top-bar line:
 * the bar shows the run's head plus how many entries the trees contradicted, and the server
 * console keeps the full per-entry output. A failure shows what the server said, verbatim.
 */
function summarize(result) {
  if (!result.ok) return result.detail
  const lines = result.detail.split('\n').map((line) => line.trimEnd()).filter((line) => line.trim())
  const entries = lines.filter((line) => line.startsWith('  '))
  const notPrepared = entries.filter((line) => !line.includes('PREPARED'))
  return entries.length
    ? `${lines[0]} · ${notPrepared.length} of ${entries.length} entries not prepared`
    : (lines[0] ?? 'nothing happened')
}