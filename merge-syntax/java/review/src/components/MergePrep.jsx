import { runMergePrep } from '../save.js'

/**
 * The repository-level recovery control in the top bar: one click runs the mechanical half of the
 * flow for a merge that turned out to be move-caused - the preparation pass over the repository's
 * move map - and says what was prepared and what the trees contradicted.
 *
 * <p>Two things this control does NOT do, by decision on 2027-01-01: it never undoes a merge (the
 * undo is the reviewer's step, `git merge --abort`; the wrapper refuses with a complaint when the
 * repository is not in the state that step leaves - no merge in progress, a clean tree), and it
 * never guesses the ref being merged in. After the undo nothing in the repository discovers that
 * ref, so when the field is blank the server answers with its question marker and this component
 * prompts for the ref (the base branch) and retries once with what the reviewer typed.</p>
 *
 * <p>Served-only, like the analysis and apply controls: a `file://` page has no server to ask, and
 * the refusal names the command that still works. The repository itself is the server's to resolve
 * - the folder its last analysis ran on, then `--repo` - because the report carries
 * repository-relative paths and the page's own build root is not the repository under review.
 * Nothing here applies anything: the wrapper writes the manifest, and accepting the prepared
 * removals stays the human decision on the page the next review shows.</p>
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
  const run = async (theirsOverride) => {
    if (refs.busy) return
    refs.busy = true
    paint()
    setStatus('preparing moves…', 'busy')
    // No folder from the page: the report carries repository-RELATIVE paths and the page's own
    // build root is not the repository under review (the apply endpoint's recorded scar), so the
    // server resolves it - the folder its last analysis ran on, then --repo - and the payload may
    // name one for API callers.
    const theirs = theirsOverride ?? (refs.input?.value ?? '').trim()
    let result
    try {
      result = await runMergePrep({ theirs })
    } finally {
      refs.busy = false
      paint()
    }
    // The server's question: nothing discovers the ref being merged in after the human's undo.
    // Ask for it, and retry once with what the reviewer typed; a blank answer gives up, showing
    // the question itself so the reviewer knows what is missing.
    if (!result.ok && result.needTheirs) {
      const asked = (window.prompt('the ref being merged in (base branch):') ?? '').trim()
      if (asked) {
        if (refs.input) refs.input.value = asked
        refs.busy = true
        paint()
        setStatus(`preparing moves with ${asked}…`, 'busy')
        try {
          result = await runMergePrep({ theirs: asked })
        } finally {
          refs.busy = false
          paint()
        }
      }
    }
    setStatus(summarize(result), result.ok ? 'done' : 'error')
  }
  return (
    <span class="prepwrap">
      <input
        type="text"
        class="prepin"
        placeholder="base branch (the ref being merged in)"
        oncreate={(el) => {
          refs.input = el
        }}
      />
      <button type="button" onclick={() => run()} oncreate={(el) => { refs.button = el }}>
        prepare moves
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
 * console keeps the full per-entry output. A failure shows what the server said, verbatim - the
 * state complaints (merge in progress, dirty tree) are for the reviewer to act on.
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