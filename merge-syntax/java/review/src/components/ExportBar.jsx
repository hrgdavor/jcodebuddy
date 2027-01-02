import { signal, $C } from '@jsx6/signal'
// build.js aliases this import to `.generated/report.js` (or the --generated-dir copy); the note
// in src/index.jsx and src/store.js explains the jsxed stub. `repoRoot` travels to the export
// payload (plan step 4.13, deliverable 2); `report.files` feeds the sweep's resolved tally and its
// one-click apply.
import { report, repoRoot } from 'review-report-data'
import { acceptAllResolved, buildDecisions, fileNameFor, mergeAccepted } from '../decisions.js'
import { moveChangesPayload, moveDecisionsPayload } from '../moves.js'
import { applyDecisions, isServed, saveDecisions } from '../save.js'
import { $accepted, $moveDecisions, $rejected } from '../store.js'

/**
 * Deliver the payload by whichever transport this document has (plan step 4.13, deliverable 3): a POST when
 * the page is served, the browser download when it is a `file://` document. The rule and its reasons live in
 * `save.js`, which is testable without a DOM; this is only the call site, and it reports what happened because
 * a reviewer whose decisions reached nothing must be told rather than left believing they were recorded.
 */
async function deliverDecisions(payload, $outcome) {
  const result = await saveDecisions(payload, { fileName: fileNameFor(payload.branchName) })
  $outcome(result.detail)
  return result
}

/**
 * The export half of the action display (plan step 4.3).
 *
 * A reviewer's accepted decisions stay in the page until they are exported: that is the whole reason this page
 * needs no host, and the reason an accepted decision cannot change a branch by itself. `DecisionRecorder` is what
 * turns the file this produces into stored decisions that the next merge replays.
 */
export function ExportBar(props) {
  const { branchName } = props
  // Static, and that is correct: what already has an answer does not change while the page is open.
  const resolvable = acceptAllResolved(report.files ?? []).length
  // Computeds: the tally, the buttons' enabled state and the delivery outcome all move while the
  // page is open, and jsx6 subscribes signals only (see the note in Actions).
  const $acceptedCount = $C(() => $accepted().length)
  const $nothingAccepted = $C(() => $accepted().length === 0)
  // Where the payload goes, and what happened to it. A served page posts it; a `file://` page downloads it,
  // because there is nothing to post to — and either way the reviewer is told which happened.
  const $outcome = signal('')
  const served = isServed()
  // The payload both writes read: the same document the download carries, built fresh at click time
  // so it reflects every accept and refusal made since the page opened.
  const payloadNow = () => buildDecisions({
    branchName,
    accepted: $accepted(),
    rejected: $rejected(),
    repoPath: repoRoot,
    // The moves view's decisions ride the same document: one export, one trip to the recorder.
    // Read at click time like the rest, so it reflects every toggle made since the page opened.
    moveDecisions: moveDecisionsPayload(report.mergePrep?.preparations ?? [], $moveDecisions()),
    // The per-member record of the incoming changes: one row per declaration (ambiguous names carry
    // one per candidate) with both sides' member text and the effective decision. This is what
    // outlives the merge page - after it a human or an agent reads the rows by meaning, per member,
    // and decides whether to port by hand or through an agent.
    moveChanges: moveChangesPayload(report.mergePrep, $moveDecisions()),
  })
  return (
    // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a prop
    // and puts it on its own root; `?? true` keeps an unconditional use visible.
    <div class="exportbar" x-if={props['x-if'] ?? true}>
      {/* Two numbers that are NOT one set (2026-12-28, the "21 of 18" report): the accepted tally is
          every decision the page holds — hand accepts of suggestions and blocks INCLUDED, which are
          not "resolved" in the report's sense — while `resolvable` is only what the sweep would add,
          AUTO resolutions alone (decisions.js, isBulkAcceptable). "21 accepted OF 18 already
          resolved" read as a contradiction (21 > 18, subset implied); a middot states the two facts
          beside each other, and the hint says how the sweep relates to what hand accepts already did. */}
      <span title="accepted: every decision the page holds, including ones you made by hand. already resolved: AUTO resolutions only — what &quot;Apply all resolved&quot; sweeps in; the sweep never replaces a decision you made by hand.">
        <b>{$acceptedCount}</b> decision(s) accepted
        <span x-if={resolvable}> · {resolvable} already resolved</span>
      </span>
      <button onclick={() => $accepted(mergeAccepted($accepted(), acceptAllResolved(report.files ?? [])))}>
        Apply all resolved ({resolvable})
      </button>
      <button
        onclick={() => {
          $outcome('')
          void deliverDecisions(payloadNow(), $outcome)
        }}
        disabled={$nothingAccepted}
      >
        <span x-if={served}>Send decisions</span>
        <span x-if={!served}>Download decisions.json</span>
      </button>
      <button
        x-if={served}
        onclick={() => {
          $outcome('')
          void applyDecisions(payloadNow()).then((result) => $outcome(result.detail))
        }}
        disabled={$nothingAccepted}
        title="write the accepted blocks into the repository files (the server runs MergeFileTool --apply per file)"
      >
        Apply to files
      </button>
      <button onclick={() => $accepted([])} disabled={$nothingAccepted}>
        Clear
      </button>
      <span class="note" x-if={served}>
        the server records them with DecisionRecorder; Apply to files writes the accepted blocks
        into the repository — blocks nobody decided keep their markers, and confirmed
        prepared-patch move decisions are written at their destinations
      </span>
      <span class="note" x-if={!served}>
        then: bun run merge-syntax/java/scripts/merge-report/review-file.js &lt;your file&gt; --apply-decisions
        &lt;the downloaded json&gt; --branch {branchName || '<branch>'} — this page stays standalone: no host, no
        server, nothing to start
      </span>
      {/* The outcome line is a stable node the signal shows or hides, with its text bound to the
          same signal: jsxed plan 41 keeps signals out of the DOM-construction path, so the export
          result patches one node instead of replacing it. */}
      <span class="export-outcome" x-if={$outcome}>{$outcome}</span>
    </div>
  )
}
