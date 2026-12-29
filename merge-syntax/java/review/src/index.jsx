import { insert } from '@jsx6/jsx6'
import { signal, subscribe, $C } from '@jsx6/signal'
// build.js aliases this import to `.generated/report.js` (or the --generated-dir copy).
import { report, reportSource, isSample, repoRoot } from 'review-report-data'
import {
  acceptAllResolved,
  acceptAllResolvedEntries,
  acceptBlock,
  blockClaim,
  buildDecisions,
  decisionKey,
  fileNameFor,
  fixPathOptions,
  codeForOption,
  hasProposedAnswer,
  isActionable,
  MANUAL_MARKER,
  mergeAccepted,
  proposedCodeFor,
  proposalProvenanceFor,
  rejectionFor,
  suggestionOf,
} from './decisions.js'
import { blocksOf } from './blocks.js'
import {
  CLEAN_NO_CHANGES_NOTE,
  CONFLICT_NO_CHANGES_NOTE,
  changesFor,
  hunkCardId,
  hunkLabel,
  hunkLines,
} from './changes.js'
import { changeSuffixes, decisionTallies, fileBadge, fileStatus, runStatus } from './status.js'
import {
  CLASS_LABELS,
  classCounts,
  displayTally,
  isCompareOnlyFile,
  isGeneratedFile,
  paramAddView,
  sidesDiffer,
} from './classes.js'
import { fileHidden, filterTotals, loadFilters, saveFilters } from './filters.js'
import { entryClass } from './jumpMenu.js'
import { applyDecisions, isServed, saveDecisions, startReview } from './save.js'
import {
  askAgent,
  buildAgentPayload,
  buildFollowUpPayload,
  formatAgentAnswer,
  formatAgentTranscript,
} from './agent.js'
import { analyzePayload } from './launcher.js'
import { changeAtLine, hunkEntryFor, jumpEntries, keyStep, selectionModelFor, tagIndex, wheelStep } from './sourcePanes.js'
import { DEFAULT_LAYOUT, initialView, LAYOUTS, normalizeLayout, setClass } from './views.js'
import {
  currentAlignment,
  currentDimming,
  currentRenderMode,
  getBlockCode,
  lineAtClientYOf,
  mountCodeEditor,
  setAlignment,
  setBlockCode,
  setDimming,
  setRenderMode,
  setScrollLayout,
  updateCodeEditor,
} from './codeEditor.js'

/** True only for the generated docs examples; a normal merge-java report never sets it. */
const exampleMode = report.exampleMode === true
if (typeof document !== 'undefined' && exampleMode && report.reportTitle) {
  document.title = report.reportTitle
}

/**
 * The merge-java resolution review page (plan step 4.2), as a jsx6 app.
 *
 * It is a reader of the model `MergeReportWriter` writes: it parses no Java and decides nothing. Since step 4.3
 * it also collects what a reviewer *accepts* — but only as an export, because a `file://` page cannot write:
 * `DecisionRecorder` records the exported decisions, and the next merge replays them. Every value the page shows
 * comes from
 * `merge-report.json`, so a reviewer sees what was decided and why rather than a count.
 *
 * Two deliberate behaviours worth keeping:
 *  - **the data's origin is on the page** — the source path, and a `sample` badge when the build had
 *    no real report to inline, so a screenshot can never be mistaken for a run's evidence;
 *  - **a missing field is said out loud** — a pane whose side carries no text says so beside it, and
 *    a report without whole-file sources renders the sides' own text rather than dimming against a
 *    file that is not there.
 */

const percent = (part, whole) => (whole === 0 ? 0 : Math.round((part / whole) * 100))

/**
 * The decisions a reviewer has accepted so far (plan step 4.3).
 *
 * They are collected here and exported as one file rather than posted anywhere: this page is opened from
 * `file://`, which cannot write, and the maintainer's answer on 2026-10-03 was to keep that separation — the page
 * exports, `DecisionRecorder` records, and the next merge replays the decisions like any other sticky choice.
 */
const $accepted = signal([])

/**
 * The suggestions a reviewer has refused (plan step 4.16).
 *
 * A refusal is recorded rather than left as "not accepted", because the two are different facts: "not accepted
 * yet" is a page state, while "I read this and it is wrong" is a judgement the next merge must not ask for
 * again. Step 4.17 is what acts on it; recording it starts here.
 */
const $rejected = signal([])

/**
 * The per-card UI state a reviewer builds while the page is open: the code in each editor, the
 * fix-path choice, a refusal's reason, a side's collapse, the line viewer's cursor, the block
 * confirm box.
 *
 * <p>It is a PLAIN Map keyed by card, and the interactive parts of a card update the DOM
 * imperatively from their handlers — not through a signal binding. Measured on 2026-12-24: a
 * signal read inside a subtree the renderer may rebuild leaks one subscription per rebuild
 * (the framework does not dispose the old binding), and a write then iterates a listener set
 * that grows as it goes — the click that hangs the page. A plain Map survives any rebuild, and
 * an imperative update touches exactly the nodes the handler captured, so nothing subscribes
 * what a rebuild can multiply.
 */
const cardUi = new Map()

/** The field of one card's state, or `fallback` when the card has not touched it yet. */
const uiOf = (key, field, fallback) => {
  const value = cardUi.get(key)?.[field]
  return value === undefined ? fallback : value
}

/** Write one field of one card's state (plain Map: no publisher, no subscribers). */
const setUi = (key, field, value) => {
  cardUi.set(key, { ...(cardUi.get(key) ?? {}), [field]: value })
}

/**
 * The jump dropdown's open state (the ask of 2026-12-28: the detail view's change picker should be
 * nicer than a plain select): at most ONE menu open, closed by picking an entry, by a click
 * outside it, or by Escape. Plain module state and imperative DOM moves, for the cardUi reason —
 * the top bar is rebuilt with the open file, and a signal read here would rebuild it on every
 * selection. The document listeners are installed ONCE and read `jumpDropEl`: a rebuild replaces
 * the element, and the next open simply points at the new one.
 */
let jumpDropEl = null

const closeJumpDrop = () => {
  const el = jumpDropEl
  jumpDropEl = null
  if (!el) return
  el.classList.remove('open')
  const btn = el.querySelector('.jump-btn')
  if (btn) btn.setAttribute('aria-expanded', 'false')
}

const toggleJumpDrop = (el) => {
  if (!el) return
  if (jumpDropEl === el) {
    closeJumpDrop()
    return
  }
  closeJumpDrop()
  jumpDropEl = el
  el.classList.add('open')
  const btn = el.querySelector('.jump-btn')
  if (btn) btn.setAttribute('aria-expanded', 'true')
}

document.addEventListener('click', (event) => {
  if (jumpDropEl && !jumpDropEl.contains(event.target)) closeJumpDrop()
})
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') closeJumpDrop()
})

/**
 * The widgets a decision's handlers repaint imperatively, keyed by the decision key: the refusal
 * note, which lives in Actions while the result pane's change handler (in EditorSet) needs to
 * clear it when the reviewer edits fresh code over a stale refusal.
 *
 * <p>Plain Map and imperative updates, for the reason spelled out at `cardUi` above: a card can
 * be rebuilt, and a widget this Map holds is the one its handlers captured — nothing subscribes
 * what a rebuild can multiply. The result pane is the decision's only code widget now (the
 * textarea went with the detail rebuild), so there is no cross-widget code sync left to keep —
 * the pane records the block's text into the card state, and the card state prefills it.</p>
 */
const codeSync = new Map()

/** Clear one decision's refusal note, wherever it is: the state and the node that shows it. */
const clearBlocked = (key) => {
  setUi(key, 'blocked', '')
  const el = codeSync.get(key)?.blockedEl
  if (el && el.style.display !== 'none') {
    el.textContent = ''
    el.style.display = 'none'
  }
}

/**
 * The layout every card's panes are arranged in: one selector in the detail view's top bar
 * instead of one per card. A plain module variable, not a signal, for the reason at `cardUi` —
 * and the select's handler repaints the mounted `.panes-body` containers directly, so switching
 * between pane layouts moves boxes without re-creating a single editor. Cards built after the
 * switch read the variable at construction.
 *
 * <p>The fourth layout, `diff`, is the one switch that DOES re-create the card: it replaces the
 * panes with the file's changes strip, so the editors unmount — and coming back re-mounts them.
 * That boundary is what {@link layoutGen} counts.</p>
 */
let detailLayout = DEFAULT_LAYOUT

/**
 * Bumped only when the layout crosses the pane↔diff boundary: the detail section's one
 * subscription to the layout. Pane-to-pane switches do not bump it — their boxes are repainted
 * in place — so the editors survive them exactly as the detail rebuild promised.
 */
const layoutGen = signal(0)

/**
 * Which file is open. Module-level for the same reason as the card state: the selection drives a
 * computed child that rebuilds the whole file section, and a selection made during a rebuild must
 * not write a signal belonging to the previous generation. A `?file=<path>` query deep-links into
 * the run; an unknown or absent path falls back to the first file.
 */
/** The `?file=` deep-link parameter, or null when this document has no usable query. */
const fileParamFromLocation = () => {
  try {
    return new URLSearchParams(window.location.search).get('file')
  } catch {
    // A file:// document has no usable query; the first file is the answer there.
    return null
  }
}
const initialFile = () => {
  const candidates = report.files ?? []
  const wanted = fileParamFromLocation()
  if (wanted && candidates.some((file) => file.filePath === wanted)) {
    return wanted
  }
  return candidates[0]?.filePath ?? ''
}
/**
 * The example-mode back link's target: the gallery, hash-navigated to the open example's card so
 * the reader returns to the exact example they came from rather than the gallery top. The anchor
 * is the file's `docsAnchor` (the gallery card id, supplied by the live report); the gallery
 * reveals that card's language tab and scrolls to it. A file without an anchor falls back to the
 * gallery top, so a report that predates the field still links somewhere sane.
 */
const docsBackHref = (filePath) => {
  const base = report.docsHref ?? '../index.html'
  const file = (report.files ?? []).find((candidate) => candidate.filePath === filePath)
  return file?.docsAnchor ? `${base}#${file.docsAnchor}` : base
}
const $selected = signal(initialFile())

/**
 * The change the detail view's ONE editor set is showing (Task-5): a selection entry in the shape
 * `jumpEntries` lists (`{id, label, difficulty, kind, selKind, index}`), written by the jump
 * dropdown and by the strip's hunk clicks. Opening a file selects its first change; a file with
 * no changes selects nothing, and the set shows the full sources undimmed (or nothing, without
 * sources). App's `$section` subscribes it — a selection change rebuilds the section (the action
 * bar, the strip's highlight), while the editor set's hosts stay and their subscription repaints
 * the selection in place (codeEditor.updateCodeEditor — see EditorSet's docstring).
 */
const firstSelectionFor = (filePath) => {
  const files = report.files ?? []
  const file = files.find((candidate) => candidate.filePath === filePath) ?? files[0] ?? null
  return file ? jumpEntries(file)[0] ?? null : null
}
const $change = signal(firstSelectionFor(initialFile()))

/** Record a refusal, replacing any earlier refusal of the same conflict. */
function reject(filePath, resolution, conflict) {
  const entry = rejectionFor(filePath, resolution, conflict)
  const key = decisionKey(filePath, resolution, conflict)
  // Accepting and refusing are the same action on the same conflict, so refusing also retracts an acceptance:
  // a conflict cannot be both.
  $accepted($accepted().filter((existing) => decisionKey(existing.filePath, existing.resolution) !== key))
  $rejected([...$rejected().filter((existing) => `${existing.filePath}::${existing.signature}` !== key), entry])
}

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
 * Explicit, served-only agent controls for one conflict. The button posts the three sides and
 * resolution metadata to the review server, which owns the optional OpenAI-compatible
 * endpoint. The answer is rendered as plain text advice; loading its proposed code into the
 * result editor is a separate click and accepting it is still the ordinary human decision.
 *
 * State lives in `cardUi` by `stateKey` so a rebuild preserves an answer, and every DOM write
 * is imperative for the subscription-leak reason explained at `cardUi`.
 */
function AgentActions({ stateKey, filePath, resolution, conflict, codeOf }) {
  const refs = {
    busy: false,
    status: null,
    answer: null,
    load: null,
    propose: null,
    verify: null,
    strategy: null,
    followUpBox: null,
    followUpInput: null,
    followUpButton: null,
    conversation: null,
  }
  const strategyOf = () => refs.strategy?.value
    ?? uiOf(stateKey, 'agentStrategy', 'single-shot')
  const paintStatus = () => {
    if (!refs.status) return
    refs.status.textContent = uiOf(stateKey, 'agentStatus', '')
    refs.status.dataset.tone = uiOf(stateKey, 'agentTone', '')
  }
  const paintAnswer = () => {
    const answer = uiOf(stateKey, 'agentAnswer', null)
    if (refs.answer) refs.answer.textContent = answer ? formatAgentAnswer(answer) : ''
    if (refs.load) refs.load.disabled = !answer?.proposedCode
  }
  const paintConversation = () => {
    const conversation = uiOf(stateKey, 'agentConversation', [])
    if (refs.conversation) refs.conversation.textContent = formatAgentTranscript(conversation)
    const ready = strategyOf() === 'multi-turn' && conversation.length >= 2
    if (refs.followUpBox) refs.followUpBox.style.display = ready ? '' : 'none'
    if (refs.followUpButton) refs.followUpButton.disabled = !ready || refs.busy
  }
  const paint = () => {
    paintStatus()
    paintAnswer()
    paintConversation()
  }
  const setStatus = (text, tone = '') => {
    setUi(stateKey, 'agentStatus', text)
    setUi(stateKey, 'agentTone', tone)
    paintStatus()
  }
  const setButtonsBusy = (busy) => {
    refs.busy = busy
    if (refs.propose) refs.propose.disabled = busy
    if (refs.verify) refs.verify.disabled = busy
    if (refs.strategy) refs.strategy.disabled = busy
    paintConversation()
  }
  const request = async (mode) => {
    if (refs.busy) return
    const strategy = strategyOf()
    const currentCode = getBlockCode(stateKey) ?? codeOf()
    if (mode === 'verify' && (!currentCode.trim() || currentCode.includes(MANUAL_MARKER))) {
      setStatus('there is no proposed result to verify yet — ask the agent to propose first, '
        + 'or write the result in the editor.', 'error')
      return
    }
    setButtonsBusy(true)
    setStatus(mode === 'propose'
      ? 'asking the configured agent for a proposal…'
      : 'asking the configured agent to verify the current result…', 'busy')
    let result
    try {
      result = await askAgent(buildAgentPayload({
        mode,
        strategy,
        filePath,
        resolution,
        conflict,
        currentCode: mode === 'verify' ? currentCode : undefined,
      }))
    } finally {
      setButtonsBusy(false)
    }
    if (!result.ok) {
      setStatus(result.detail, 'error')
      return
    }
    setUi(stateKey, 'agentAnswer', result.answer)
    setUi(stateKey, 'agentConversation', result.conversation ?? [])
    setUi(stateKey, 'agentLoaded', false)
    const usage = result.context
      ? ` · estimated input ${result.context.estimatedInputTokens}/${result.context.inputBudgetTokens} tokens`
      : ''
    setStatus(`agent answer received${usage} — advisory only; nothing was changed or accepted.`, 'done')
    paint()
  }
  const followUp = async () => {
    if (refs.busy) return
    const conversation = uiOf(stateKey, 'agentConversation', [])
    if (!conversation.length) {
      setStatus('ask a multi-turn question first; there is no conversation to continue yet.', 'error')
      return
    }
    const question = (refs.followUpInput?.value ?? '').trim()
    if (!question) {
      setStatus('type a follow-up question first.', 'error')
      return
    }
    setButtonsBusy(true)
    setStatus('asking the configured agent a follow-up…', 'busy')
    let result
    try {
      result = await askAgent(buildFollowUpPayload(conversation, question))
    } finally {
      setButtonsBusy(false)
    }
    if (!result.ok) {
      setStatus(result.detail, 'error')
      return
    }
    setUi(stateKey, 'agentConversation', result.conversation ?? conversation)
    const previous = uiOf(stateKey, 'agentAnswer', null)
    if (previous && result.answer?.proposedCode) {
      setUi(stateKey, 'agentAnswer', { ...previous, proposedCode: result.answer.proposedCode })
    }
    if (refs.followUpInput) refs.followUpInput.value = ''
    const usage = result.context
      ? ` · estimated input ${result.context.estimatedInputTokens}/${result.context.inputBudgetTokens} tokens`
      : ''
    setStatus(`follow-up answer received${usage} — still advisory only; nothing was applied.`, 'done')
    paint()
  }
  const resetConversation = () => {
    setUi(stateKey, 'agentConversation', [])
    if (refs.followUpInput) refs.followUpInput.value = ''
    setStatus('multi-turn conversation cleared — the next request starts a new agent context.', 'done')
    paint()
  }
  const load = () => {
    const answer = uiOf(stateKey, 'agentAnswer', null)
    if (!answer?.proposedCode) {
      setStatus('there is no agent-proposed code to load yet.', 'error')
      return
    }
    setUi(stateKey, 'code', answer.proposedCode)
    setBlockCode(stateKey, answer.proposedCode)
    setUi(stateKey, 'agentLoaded', true)
    clearBlocked(stateKey)
    setStatus('agent proposal loaded into the result editor — review it, then press Accept '
      + 'only if you agree. Nothing was applied automatically.', 'done')
    paint()
  }
  return (
    <div class="agentactions">
      <div class="agentbuttons">
        <label class="agentstrategy">
          context
          <select
            onchange={(event) => {
              setUi(stateKey, 'agentStrategy', event.target.value)
              paintConversation()
            }}
            oncreate={(el) => {
              refs.strategy = el
              el.value = uiOf(stateKey, 'agentStrategy', 'single-shot')
            }}
          >
            <option value="single-shot">single shot</option>
            <option value="multi-turn">multi-turn</option>
          </select>
        </label>
        <button
          type="button"
          onclick={() => request('propose')}
          oncreate={(el) => {
            refs.propose = el
          }}
        >
          Ask agent to propose
        </button>
        <button
          type="button"
          onclick={() => request('verify')}
          oncreate={(el) => {
            refs.verify = el
          }}
        >
          Verify current code with agent
        </button>
        <button
          type="button"
          onclick={load}
          oncreate={(el) => {
            refs.load = el
            paintAnswer()
          }}
        >
          Load agent proposal into result
        </button>
      </div>
      <div
        class="agentfollowup"
        style="display:none"
        oncreate={(el) => {
          refs.followUpBox = el
          paintConversation()
        }}
      >
        <input
          type="text"
          placeholder="Ask a follow-up about this conflict…"
          oncreate={(el) => {
            refs.followUpInput = el
          }}
        />
        <button
          type="button"
          onclick={followUp}
          oncreate={(el) => {
            refs.followUpButton = el
            paintConversation()
          }}
        >
          Follow up
        </button>
        <button type="button" onclick={resetConversation}>Reset conversation</button>
      </div>
      <div
        class="note agentconversation"
        oncreate={(el) => {
          refs.conversation = el
          paintConversation()
        }}
      />
      <div
        class="note agentstatus"
        oncreate={(el) => {
          refs.status = el
          paintStatus()
        }}
      />
      <div
        class="note agentanswer"
        oncreate={(el) => {
          refs.answer = el
          paintAnswer()
        }}
      />
      <div class="note agenthint">
        Optional OpenAI-compatible agent: sends base, branch 1, branch 2 and the current result
        to the endpoint configured on the review server. Single shot is simplest; multi-turn keeps
        the conversation for follow-ups. Oversized input is refused against the server's context
        budget. It is advice only — merge-java does not verify or accept it automatically.
      </div>
    </div>
  )
}

/**
 * What a reviewer does with one resolution: pick a fix path (or keep the result), and accept the
 * code — which now lives in the result PANE, the whole file with the block spliced over it, so
 * what is accepted is the block's CURRENT text read out of that document. Nothing here is applied
 * to the repository — an accepted decision is data until `DecisionRecorder` records it, which is
 * what keeps the page unable to change a branch on its own.
 *
 * <p>The detail rebuild reduced this to the action row: the fix-path select (whose options still
 * prefill the result editor — a decision should not be a transcription), Accept/Reject, and ONE
 * muted line carrying the type/state/verification meta and the resolution's explanation. The
 * textarea, the suggestion badge row and the labels went with the chrome; the refusal note stays,
 * because a refused accept must be said out loud (U2, 2026-12-24).</p>
 */
function Actions({ filePath, resolution, conflict }) {
  const options = fixPathOptions(resolution)
  const suggestion = suggestionOf(resolution)
  // Prefilled from the PROPOSED result, which is the suggestion when there is one. Reading `resolvedCode` alone
  // was a real defect once step 4.15 moved the answers onto the channel: that field is deliberately empty on a
  // suggestion, so a reviewer was shown an empty editor and told to write code the tool had already worked out.
  const prefill = proposedCodeFor(resolution)
  // The computed answer, when the tool offered one. It IS the solution the reviewer is being shown:
  // the first and default option, named with its provenance — not an anonymous "keep the resolved
  // result", and not buried behind the structural paths. The structural paths beside it discard one
  // side or rename public surface, so they are labelled as the worse options they are (DEC-027: the
  // page owns the wording), and a proposal-carrying path is labelled with the provenance the
  // channel gives the code it carries, so two computed answers are never conflated.
  const hasProposal = hasProposedAnswer(resolution)
  if (!conflict) {
    return (
      <div class="cardactions">
        <span class="blocked">
          this resolution has no verified conflict binding. Regenerate the report to decide it.
        </span>
      </div>
    )
  }
  // The card's identity in the shared UI-state Map: the same key the decision is recorded under —
  // and the key the result pane is mounted with — so a rebuild reads back exactly what its
  // predecessor held, and getBlockCode reads the pane this card's buttons act on.
  const stateKey = decisionKey(filePath, resolution, conflict)
  // The default choice follows the option list: the computed answer when there is one (it is the
  // first option), the editor's text when there is none. State and DOM must agree, or the accept
  // explains a choice the reviewer never made.
  const choiceOf = () => uiOf(stateKey, 'choice', hasProposal ? 'proposed' : 'keep')
  const codeOf = () => uiOf(stateKey, 'code', prefill)
  // U2: why an accept was refused, said on the card instead of silently doing nothing. The refusal
  // exists because the engine's manual marker used to prefill the editor, so a reviewer who pressed
  // Accept exported "<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>" as the resolution (2026-12-24).
  const blockedOf = () => uiOf(stateKey, 'blocked', '')
  // The refusal note's element: shown and filled imperatively, never through a binding — see the
  // note on cardUi above for why a signal read inside a rebuildable subtree is a subscription leak.
  const $blockedEl = { el: null }
  const paintBlocked = (el) => {
    const reason = blockedOf()
    el.textContent = reason
    el.style.display = reason ? '' : 'none'
  }

  const accept = () => {
    // The result pane is the editor: the block's current text in its whole-file document is the
    // code being accepted. The card state holds the same text (the pane's change handler records
    // it), and the prefill is the fallback when no pane mounted (a headless render, or a pane the
    // report could not give a block range to).
    const code = getBlockCode(stateKey) ?? codeOf()
    if (code.includes(MANUAL_MARKER)) {
      setUi(stateKey, 'blocked',
        'this code still carries the engine\'s manual marker — the tool refused to decide here. '
        + 'Write the resolution, or pick a fix-path option that prefills one.')
      if ($blockedEl.el) paintBlocked($blockedEl.el)
      return
    }
    clearBlocked(stateKey)
    const chosen = choiceOf()
    const agentLoaded = uiOf(stateKey, 'agentLoaded', false)
    const chosenExplanation = chosen === 'keep'
      ? 'reviewer accepted the resolved result'
      : chosen === 'proposed'
        // The computed answer by name, so the recorded decision says WHO computed it — the resolver
        // or the repository's structure script — rather than hiding behind "the resolved result".
        ? `reviewer accepted the proposed answer (${suggestion?.provenance ?? 'the tool'})`
        : `reviewer chose ${chosen}`
    const entry = {

      filePath,

      resolution,

      conflict,
      resolvedCode: code,
      // A decision the reviewer made by hand, so decidedNow as every other hand path sets it (the
      // block action, decisions.js:412): without the field decisionFor defaults it to false and the
      // export records a PERSON's accept as a sweep — "the sweep was not a decision anybody made"
      // — and fileStatus's tallies count it under `swept` instead of `accepted` (2026-12-28: the
      // security-2025 payload carried three reviewer accepts with decidedNow=false).
      decidedNow: true,
      explanation: agentLoaded
        ? `${chosenExplanation}; reviewer had loaded an agent proposal (advisory only)`
        : chosenExplanation,
    }
    // Replacing by key rather than appending: a reviewer who changes their mind about one conflict must not end
    // up recording two decisions for it.
    const key = decisionKey(filePath, resolution, conflict)
    const others = $accepted().filter((existing) => decisionKey(existing.filePath, existing.resolution) !== key)
    $accepted([...others, entry])
  }
  // jsx6 reactivity binds SIGNALS, not plain functions: observe() subscribes only objects carrying
  // `subscribeSymbol`, and a bare arrow is a static value — rendered as its own source text, or
  // applied once and never again (found 2026-12-24: the file list ignored clicks because its class
  // was computed once at mount). Every dynamic site below is therefore a `$C` computed: derived,
  // lazily evaluated, and subscribed by the DOM binding that displays it.
  const $acceptedFlag = $C(() =>
    $accepted().some(
      (existing) => decisionKey(existing.filePath, existing.resolution) === decisionKey(filePath, resolution, conflict),
    ),
  )
  const $acceptedBadge = $C(() =>
    ($acceptedFlag() ? <span class="badge">accepted — export to apply</span> : null),
  )
  const region = resolution.region
  return (
    <div class="cardactions">
      {options.length || hasProposal ? (
        <select
          onchange={(event) => {
            const value = event.target.value
            setUi(stateKey, 'choice', value)
            clearBlocked(stateKey)
            // EVERY choice moves the editor (2026-12-28 report: "changing selected resolutions
            // below changes nothing" — a choice whose code came back empty dispatched nothing, so
            // the screen kept the previous path's code while the select said otherwise). Three
            // carriers, one dispatch each: the proposed option and `keep the resolved result` both
            // carry the computed answer (the prefill) — keep restores it after the reviewer edited
            // or took another path, which is what this handler always promised; a fix path carries
            // its own code — or none, and then the editor empties to the honest "write the code"
            // state an unanswered block prefills to (decisions.js, codeForOption's ''), which IS
            // the change the choice asks for, not a no-op.
            const suggested = value === 'proposed' || value === 'keep'
              ? prefill
              : codeForOption(resolution, value)
            setUi(stateKey, 'code', suggested)
            setBlockCode(stateKey, suggested)
          }}
        >
          {hasProposal ? (
            <option value="proposed">
              Accept the proposed answer (recommended)
              {suggestion?.provenance ? ` — ${suggestion.provenance}` : ''}
              {suggestion?.verification ? ` · ${suggestion.verification}` : ''}
              {' · prefilled in the result editor'}
            </option>
          ) : null}
          <option value="keep">keep the resolved result</option>
          {options.map(({ option, fixPath }) => {
            const recommended = fixPath.recommended === option
            const provenance = proposalProvenanceFor(resolution, fixPath)
            // With a computed answer on the card, the structural paths that discard one side or
            // rename public surface are the worse options beside it, and saying so is the point:
            // an undifferentiated list reads as five equals and buries the solution.
            const worse = hasProposal && !recommended && !fixPath.suggestedCode
            return (
              <option value={option}>
                {worse ? 'worse — ' : ''}
                {option}
                {recommended ? ' (recommended)' : ''}
                {provenance ? ` · from the ${provenance}` : ''}
                {' — '}{fixPath.description}
              </option>
            )
          })}
        </select>
      ) : null}
      <button onclick={accept}>Accept</button>
      {suggestion ? (
        // An explicit refusal, recorded rather than merely "not accepted": a suggestion that comes back after
        // being rejected is the channel making the tool worse, and the recorder suppresses it per
        // (signature, provenance) on the next run (SUGGESTIONS.md § 5 rule 4).
        <button class="reject" onclick={() => reject(filePath, resolution, conflict)}>
          Reject
        </button>
      ) : null}
      {isServed() ? (
        <AgentActions
          stateKey={stateKey}
          filePath={filePath}
          resolution={resolution}
          conflict={conflict}
          codeOf={codeOf}
        />
      ) : null}
      {$acceptedBadge}
      <div
        class="note blocked"
        oncreate={(el) => {
          $blockedEl.el = el
          codeSync.set(stateKey, { ...codeSync.get(stateKey), blockedEl: el })
          paintBlocked(el)
        }}
      />
      {/* The ONE muted line: the type/state/verification meta and the resolution's explanation —
          the user asked for a real plain sentence here, and for nothing else beside it. */}
      <div class="cardmeta">
        {resolution.type}
        {resolution.kind ? ` · ${resolution.kind}` : ''}
        {conflict?.state && conflict.state !== 'OPEN'
          ? ` · ${STATE[conflict.state] ?? conflict.state}`
          : ''}
        {resolution.verification ? ` · verified: ${resolution.verification}` : ''}
        {region ? ` · lines ${region.startLine}–${region.endLine}` : ''}
        {resolution.explanation ? ` — ${resolution.explanation}` : ''}
      </div>
    </div>
  )
}

/**
 * The PARAM_ADD panel beside one conflict's answer (the ask of 2026-12-28): a parameter both
 * branches added to the same signature is resolvable — the union suggestion the machinery above
 * already carries is the answer — and what the reviewer needs beside it is the shape's own facts:
 * which parameter each side added, whether the base parameter list was inferred from the lines
 * both sides kept, and every call site of the changed method with its merged arguments. The call
 * sites are found by name, project-internal, without a classpath, and listed here — not patched;
 * the combined signature+call-site patching UI is the next pass.
 */
function ParamAddPanel({ conflict }) {
  const view = paramAddView(conflict)
  if (!view) return null
  return (
    <div class="paramadd">
      <div class="cardmeta">
        parameter addition
        {view.methodName ? ` — ${view.methodName}` : ''}
        {view.baseInferred ? ' · base inferred from the lines both sides kept' : ''}
      </div>
      <div class="note">
        branch 1 added: {view.oursAdded.join('; ') || '(nothing)'}; branch 2 added:{' '}
        {view.theirsAdded.join('; ') || '(nothing)'}
      </div>
      {view.methodName === null ? (
        <div class="note">
          the enclosing method could not be named from the fragment, so its call sites were not scanned
        </div>
      ) : null}
      {view.methodName !== null && view.callSites.length === 0 ? (
        <div class="note">no call sites of {view.methodName} found by name in the repository</div>
      ) : null}
      {view.callSites.length ? (
        <table class="callsites">
          <thead>
            <tr>
              <th>call site</th>
              <th>branch 1 args</th>
              <th>branch 2 args</th>
              <th>union args</th>
              <th>note</th>
            </tr>
          </thead>
          <tbody>
            {view.callSites.map((site, index) => (
              <tr key={index}>
                <td class="site">{site.file}{site.line === null ? '' : `:${site.line}`}</td>
                <td>{site.ours ?? '—'}</td>
                <td>{site.theirs ?? '—'}</td>
                <td>{site.union ?? '—'}</td>
                <td class="note">{site.note ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : null}
    </div>
  )
}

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
function Launcher() {
  const refs = { folder: null, classpath: null, button: null, status: null }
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
      setStatus('review finished — reloading the page with the fresh report', 'done')
      location.reload()
      return
    }
    setStatus(result.detail, 'error')
  }
  return (
    <div class="launcher">
      <label>
        folder to review
        <input
          type="text"
          placeholder="the repository mid-merge, e.g. D:/wrk/sync/git/sample-repo — optional when a classpath file is given"
          oncreate={(el) => {
            refs.folder = el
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

function Chip({ label, value, tone, hint }) {
  return (
    <div class="chip" title={hint ?? null}>
      <span class="k">{label}</span>
      <span class="v" style={tone ? `color:${tone}` : null}>
        {value}
      </span>
    </div>
  )
}

function Summary({ summary, files = [] }) {
  const generated = files.filter(isGeneratedFile)
  const generatedCount = generated.length || (summary.generatedFiles ?? 0)
  const compareOnly = files.filter(isCompareOnlyFile)
  // The generator-drift signal (the ask of 2026-12-28, second report): generated files whose
  // latest-generated (ours) and incoming (theirs) sides differ — the count sits beside the
  // generated chip so drift is visible at a glance, and each file opens to the comparison.
  const generatedDiffer = generated.filter(sidesDiffer).length
  const tally = generatedCount > 0 || compareOnly.length > 0 ? displayTally(files) : null
  const conflicts = tally ? tally.conflicts : (summary.conflicts ?? 0)
  const auto = tally ? tally.auto : (summary.autoResolutions ?? 0)
  const review = tally ? tally.review : (summary.reviewResolutions ?? 0)
  const manual = tally ? tally.manual : (summary.manualResolutions ?? 0)
  const suggestions = tally ? tally.suggestions : (summary.suggestionResolutions ?? 0)
  return (
    <div>
      <h2>Summary</h2>
      <div class="chips">
        <Chip label="files" value={summary.files ?? 0} />
        <Chip label="clean" value={summary.cleanFiles ?? 0} />
        <Chip label="conflicts" value={conflicts} />
        {generatedCount ? (
          <>
            <Chip
              label="generated"
              value={generatedCount}
              tone="var(--class-generated)"
              hint="rebuild after the merge instead of merging — their blocks leave the tallies and Apply to files skips them; the file list badges them and the filter bar hides them"
            />
            {generatedDiffer ? (
              <Chip
                label="generated differ"
                value={generatedDiffer}
                tone="var(--manual)"
                hint="generated files whose latest-generated (ours) and incoming (theirs) sides differ — check the generator"
              />
            ) : null}
          </>
        ) : null}
        {compareOnly.length ? (
          <Chip
            label="compare-only"
            value={compareOnly.length}
            tone="var(--class-compare)"
            hint="declared compare-only: visible for review, never merged or applied — updated by hand"
          />
        ) : null}
        <Chip label="auto" value={auto} tone="var(--auto)" />
        <Chip label="review" value={review} tone="var(--review)" />
        <Chip label="manual" value={manual} tone="var(--manual)" />
        <Chip label="suggestions" value={suggestions} tone="var(--review)" />
        <Chip label="unapplied replays" value={summary.unappliedReplays ?? 0} tone="var(--manual)" />
        <Chip label="unclassified" value={summary.leftoverBlocks ?? 0} tone="var(--manual)" />
        <Chip label="replayed" value={summary.replayedDecisions ?? 0} />
        {/* The auto-merge guard's batch tally (AutoMergeGuard): lines of git's own auto-merge the
            tooling failed to keep verbatim. Zero is the normal state — the chip says so; a positive
            count is a tooling failure the reviewer must see before trusting the run. */}
        <Chip
          label="auto-merge guard"
          value={summary.autoMergeGuardViolations ?? 0}
          tone={(summary.autoMergeGuardViolations ?? 0) > 0 ? 'var(--manual)' : undefined}
        />
        <Chip label="dry run" value={String(summary.dryRun ?? false)} />
        <Chip label="fully resolved" value={String(summary.fullyResolved ?? false)} />
      </div>
      <div class="note">
        {percent(auto, conflicts)}% of conflicts were resolved without asking;{' '}
        {percent(review + manual + suggestions + (summary.unappliedReplays ?? 0), conflicts)}% need a
        human.
      </div>
      {/* No wall of paths here (the ask of 2026-12-28: "this list of files in summary is
          pointless"): the GENERATED chip carries the count and the policy in its hint, every
          generated row wears the generated badge, and the filter bar hides them — the list the
          summary used to print named files the reviewer never acts on here (Apply to files
          skips them; the rebuild happens outside the tool). */}
      {(summary.autoMergeGuardViolations ?? 0) > 0 ? (
        <div class="note" style="color: var(--manual)">
          The auto-merge guard found {summary.autoMergeGuardViolations} line(s) where the tooling changed
          what git merged on its own — the files below carry the verdicts; do not trust those files'
          unconflicted parts until a person looks.
        </div>
      ) : null}
    </div>
  )
}

/**
 * What became of a conflict in the resolution pass, in the page's words (U4, plan step 4.20).
 *
 * <p>The state was in the report and never on the page: a conflict another claim settled reads
 * `RESOLVED` with no resolution of its own, and without the chip a reviewer sees the conflict card
 * and has no way to know it was already taken care of. The wording is the page's (DEC-027); the
 * report carries the enum name.
 */
const STATE = {
  OPEN: 'open',
  RESOLVED: 'settled by a stronger claim',
  PARTIAL: 'partially settled — the remainder is open'
}




/**
 * The block's own actions (plan step 4.13, deliverable 1): **apply resolved** for what is already settled, and
 * **accept the whole block** in one action.
 *
 * <p>The second is one click to open the set and a second to apply it, and the set is shown in between — the
 * count, and each conflict's basis. That is what makes a bulk action that takes *suggestions* acceptable:
 * `SUGGESTIONS.md` § 5 forbids sweeping them because nobody was shown that code, and here the reviewer is shown
 * exactly what will be accepted before it is accepted. Refusing to show, or applying on the first click, would
 * both be the silent bulk-accept that rule exists to prevent.</p>
 *
 * <p>When the block cannot be taken the reason is shown instead of a button that would refuse: which conflict
 * has no answer, in the words of the refusal `acceptBlock` throws.</p>
 */
function BlockActions({ block, filePath, stateKey }) {
  // The confirm box lives in the shared UI-state Map, for the reason in Side.
  const confirmingOf = () => uiOf(stateKey, 'confirming', false)
  const claim = blockClaim(block, filePath)
  const ready = claim.blocked.length === 0 && block.entries.length > 0
  const resolvedOnly = acceptAllResolvedEntries(block.entries, filePath)
  // The box is rendered once and shown/hidden imperatively: its content never changes, and a
  // binding that read the Map would subscribe it to a signal whose writes rebuild subtrees.
  const refs = { confirm: null }
  const paintConfirm = (el) => {
    el.style.display = confirmingOf() ? '' : 'none'
  }
  const toggleConfirm = () => {
    setUi(stateKey, 'confirming', !confirmingOf())
    if (refs.confirm) paintConfirm(refs.confirm)
  }

  const applyResolved = () => {
    $accepted(mergeAccepted($accepted(), resolvedOnly))
  }
  const acceptAll = () => {
    $accepted(mergeAccepted($accepted(), acceptBlock(block, filePath)))
    setUi(stateKey, 'confirming', false)
    if (refs.confirm) paintConfirm(refs.confirm)
  }

  return (
    <div class="blockactions">
      {resolvedOnly.length ? (
        <button type="button" onclick={applyResolved}>
          Apply resolved ({resolvedOnly.length})
        </button>
      ) : null}
      {ready ? (
        <button type="button" class="acceptblock" onclick={toggleConfirm}>
          {block.entries.length === 1 ? 'Accept this block' : `Accept this block (${block.entries.length} conflicts)`}
        </button>
      ) : (
        <span class="blocked">
          cannot be accepted in one action: {claim.blocked.join('; ')}
        </span>
      )}
      <div
        class="confirm"
        oncreate={(el) => {
          refs.confirm = el
          paintConfirm(el)
        }}
      >
          <div class="confirmhead">
            Accepting all {block.entries.length} conflict(s) in this block. What will be written:
          </div>
          <ul>
            {block.entries.map(({ resolution }) => (
              <li>
                <span class="confirmtype">{resolution.kind ?? '?'}</span>{' '}
                {suggestionOf(resolution)
                  ? `a suggestion from ${suggestionOf(resolution).provenance} (${suggestionOf(resolution).verification})`
                  : 'the answer the tool worked out'}
              </li>
            ))}
          </ul>
          <div class="confirmbuttons">
            <button type="button" class="confirmyes" onclick={acceptAll}>
              Accept all {block.entries.length}
            </button>
            <button type="button" onclick={() => {
              setUi(stateKey, 'confirming', false)
              if (refs.confirm) paintConfirm(refs.confirm)
            }}>Cancel</button>
          </div>
        </div>
    </div>
  )
}

/**
 * One hunk of what git merged: its header (the kind and the line ranges on each side, from
 * `hunkLabel`) and its lines — the ours side marked −, the theirs side marked +, monospace, no
 * context dimming (the strip is about the changes, not about a file's surroundings; the rules
 * that shape it live in `changes.js`, tested without a DOM).
 *
 * <p>The hunk is also a SELECTOR: with an `onPick` it is clickable, and clicking it selects the
 * change in the detail view's one editor set (Task-5) — the selected hunk carries the `selected`
 * class so the strip shows what the panes are currently dimming around. Without `onPick` (never
 * on this page today) it is a plain display block.</p>
 */
function Hunk({ change, filePath, index, onPick = null, selected = false }) {
  const clickable = Boolean(onPick)
  return (
    <div
      class={`hunk${clickable ? ' clickable' : ''}${selected ? ' selected' : ''}`}
      id={hunkCardId(filePath, index)}
      tabindex="-1"
      onclick={clickable ? () => onPick(index) : null}
    >
      <div class="hunkhead">{hunkLabel(change)}</div>
      <div class="hunklines">
        {hunkLines(change).map((line, lineIndex) => (
          <div class={`hunkline ${line.marker === '−' ? 'del' : 'add'}`} key={lineIndex}>
            <span class="hunkmarker">{line.marker}</span>
            <span class="hunktext">{line.text}</span>
          </div>
        ))}
      </div>
    </div>
  )
}

/**
 * The strip of what git merged silently — the hunks themselves, without a title of its own: the
 * callers place the title (the collapsed `<details>` summary in a pane layout, the strip's head
 * in the diff layout), because the same hunks appear in both shapes. With an `onPick` each hunk
 * selects its change in the editor set; `selectedId` marks the one the set is showing. A file
 * with no changes says so in a muted note — the absence is a fact the reviewer came here for,
 * not an empty box.
 */
function ChangesStrip({ file, title = null, emptyNote, onPick = null, selectedId = null }) {
  const changes = changesFor(file)
  return (
    <div class="changestrip">
      {title ? <div class="striptitle">{title}</div> : null}
      {changes.length ? (
        changes.map((change, index) => (
          <Hunk
            key={`${change.kind}-${index}`}
            change={change}
            filePath={file.filePath}
            index={index}
            onPick={onPick}
            selected={hunkCardId(file.filePath, index) === selectedId}
          />
        ))
      ) : (
        <div class="note">{emptyNote}</div>
      )}
    </div>
  )
}

/**
 * The detail view's selection-driven half: the diff layout's strip and the action bar for the
 * selected change (Task-5). THIS is the subtree `$change` rebuilds — the strip's highlight
 * moves and the action bar swaps to the new change's decisions. The editor set is NOT in here:
 * it is the fixed frame {@link FileShell} mounts once per file and updates in place
 * ({@link EditorSet}'s subscription), because rebuilding three full-file views to move a
 * highlight is what the reviewer saw as the 1000ms clear-then-show (the ask of 2026-12-25).
 *
 * <p>The per-card editor sets are gone — the user's words: "single editor set that streches
 * acrross all avaialble space that is not header ... must show full source and dim parts that
 * are not current selected change." Hunks are picked from the jump dropdown; the collapsed
 * strip that used to sit above the panes is gone (Task-8) — the diff layout is the strip's
 * home, there it IS the body (expanded, hunks still selecting), the editor set steps aside and
 * the action bar stays: the selection's decisions do not depend on which layout is showing.</p>
 */
function FileSection({ file }) {
  const isDiff = detailLayout === 'diff'
  const entry = $change()
  const hasConflicts = blocksOf(file).length > 0 || (file.leftoverBlocks ?? []).length > 0
  const title = hasConflicts ? 'merged silently by git around the blocks' : 'changes git merged alone (vs HEAD)'
  const emptyNote = hasConflicts ? CONFLICT_NO_CHANGES_NOTE : CLEAN_NO_CHANGES_NOTE
  const pickHunk = (index) => {
    const hunk = hunkEntryFor(file, index)
    // The already-selected hunk selects nothing: one selection, one rebuild (see pickJump).
    if (!hunk || $change()?.id === hunk.id) return
    $change(hunk)
  }
  // ONE root element, never a fragment: this component's return value is what `$section` computes
  // to, and jsx6's observable-child path (nodeFromObservable) only survives a computed whose value
  // is a single node — an array value is copied element-for-element into the insert list, and a
  // null or a nested array in it reaches `insertBefore` raw (the crash of 2026-12-25). The wrapper
  // is `display: contents` (styles.css `.filesection`): the strip and the action bar keep
  // participating in the `.file` column's flex layout as if the wrapper were not there.
  return (
    <div class="filesection">
      {isDiff ? (
        <div class="panes panes-diff layout-diff" id="diff-body">
          <ChangesStrip
            file={file}
            title={title}
            emptyNote={emptyNote}
            onPick={pickHunk}
            selectedId={entry?.id ?? null}
          />
        </div>
      ) : null}
      <ChangeActionBar file={file} entry={entry} />
    </div>
  )
}

/**
 * The open file's persistent shell: the `.file` column holding the editor set and the
 * selection-driven section below it. Computed over `$selected` and the layout boundary ONLY —
 * never `$change` — so a selection change swaps the section's subtree (its own binding, inside
 * this shell) and leaves the editor hosts standing: the frame the in-place repaint needs.
 *
 * <p>A file WITH sources always shows three panes whatever the selection
 * (sourcePanes.selectionModelFor's contract — "the frame never changes shape, only the layout
 * selector rearranges it"), so {@link EditorSet} is a fixed frame: three STATIC hosts — not a
 * loop, there is no variable-sized list here — mounted once per file and updated in place. A
 * file WITHOUT sources is the legacy report shape: there the model's pane count depends on the
 * selection itself (a hunk or no selection shows nothing, the strip carries it; a block shows
 * the sides' own text), so the frame cannot be fixed and {@link SelectionEditorSet} rebuilds
 * per selection, the old way.</p>
 */
function FileShell({ file, section }) {
  const sources = file?.sources
  const hasSources = Boolean(sources) && (typeof sources?.ours === 'string' || typeof sources?.theirs === 'string')
  return (
    <div class="file detail-stretch">
      {hasSources ? <EditorSet file={file} /> : <SelectionEditorSet file={file} entry={$change()} />}
      <div class="section-slot" oncreate={(el) => attachSectionSlot(el, section)} />
    </div>
  )
}

/**
 * The section's DOM binding is created OUTSIDE the evaluation that builds the shell, and that is
 * the whole reason it is not a `{section}` child here. `$filePane` computes the shell over
 * `$selected` ONLY; a signal child rendered inside that evaluation runs its first read under the
 * active collector (jsx6's observable-child path observes immediately), which would make the whole
 * frame depend on the selection — the rebuild-per-jump this design exists to remove. The microtask
 * runs past the evaluation's collector, so the binding's first `$section()` read is untracked, and
 * the binding lives on the slot's subtree: released with it by disposeNode when the next file
 * switch removes the shell. `display: contents` (.section-slot) keeps the section's children in
 * the `.file` column's flex layout.
 *
 * @param {HTMLElement} el the slot
 * @param {Function} $section the section computed (strip + action bar for the selection)
 */
function attachSectionSlot(el, $section) {
  queueMicrotask(() => {
    if (!el.isConnected) return
    insert(el, $section)
  })
}

/**
 * The materials the editor set's editors mount with: the result pane's decision key (null unless
 * the selection is a block — the key whose code the block's splices carry) and the pane model
 * `selectionModelFor` computes for the selection. The render-time mount and the selection
 * subscription BOTH read this, so the two paths share one derivation and cannot drift.
 *
 * @param {object} file the report's file row
 * @param {object|null|undefined} entry the selection
 * @returns {{ resultSyncKey: string|null, model: { panes: object[], scrollLine: number|null, scrollRow: number|null, scrollRowHeight: number|null } }}
 */
function editorMaterials(file, entry) {
  const blocks = blocksOf(file)
  let code = ''
  let resultSyncKey = null
  if (entry?.selKind === 'block') {
    const block = blocks[entry.index]
    const first = block?.entries?.[0]
    if (first) {
      resultSyncKey = decisionKey(file.filePath, first.resolution, first.conflict)
      code = uiOf(resultSyncKey, 'code', proposedCodeFor(first.resolution))
    }
  }
  return { resultSyncKey, model: selectionModelFor({ file, entry, code }) }
}

/**
 * The scroll group of one file's editor set: all of its panes keep one scrollTop (scrollSync.js).
 * Scoped to the FILE — the set's panes are the file's three editors and they stay alive across
 * selection changes (the set updates them in place), so one group per file is the honest scope.
 * The old per-SELECTION group guarded Task-8's orphan-sync bug (the previous set's lingering
 * detached canvases firing garbage scroll events into a group the new set shared); the set no
 * longer lingers — a selection change repaints the live editors instead of re-creating them.
 */
const scrollGroupFor = (file) => `detail-set::${file.filePath}`

/**
 * The mount arguments for one pane of one file's editor set — the SAME object shape at mount and
 * at every in-place update (codeEditor.updateCodeEditor), so the two paths cannot drift: the
 * render-time call in EditorSet's oncreate and the selection subscription both build from this.
 *
 * @param {object} file the report's file row
 * @param {{ resultSyncKey: string|null, model: object }} materials editorMaterials for the selection
 * @param {object[]} panes the model's panes (the alignment peers)
 * @param {object} pane the pane this host is
 * @returns {object} mountCodeEditor's arguments, minus `parent`
 */
function paneEditorArgs(file, materials, panes, pane) {
  const paneIndex = panes.indexOf(pane)
  const editable = pane.key === 'result' && Boolean(materials.resultSyncKey)
  const scrollGroup = scrollGroupFor(file)
  return {
    doc: pane.doc,
    readOnly: !editable,
    dimming: pane.dim,
    // Every change in the file as decoration ranges in this pane's document, tagged with the
    // change's identity: the toggle's off-state set (and its on-state, over the dimmed
    // background), and click-to-focus below.
    changeHighlight: pane.changes ?? null,
    block: editable ? pane.block : null,
    syncKey: editable ? materials.resultSyncKey : null,
    scrollGroup,
    // Which pane and which file: the jump's "already visible, stay" check reads the prior
    // selection's set out of the registry by these two (codeEditor).
    paneKey: pane.key,
    fileKey: file.filePath,
    // Line alignment (the top bar's toggle): this pane's position in the set and the set's
    // documents — the LAST pane is the anchor the others align against (alignPanes.js).
    // codeEditor resolves the spacer map per mount and per update, from the live toggle and the
    // peers' live documents, so the toggle needs no re-render of this set to reach it.
    // `insertions` = the per-pane gap keys the change records know (sourcePanes' hints): where the
    // blank space standing in for the other side's content must sit, so the block never lands
    // below the line it precedes (alignPanes.alignmentSpacers' third argument).
    alignment: {
      group: scrollGroup,
      index: paneIndex,
      docs: panes.map((p) => p.doc),
      insertions: panes.map((p) => p.hints ?? null),
    },
    // The jump's ROW target (alignment on): the change region's first row in the shared grid —
    // the SAME row in every pane, so the group's scrollTop lands identically (codeEditor's
    // applyScrollToLine writes `row * lineHeight`). The per-pane LINE below stays the fallback
    // for alignment off / no region row.
    scrollRow: materials.model.scrollRow ?? null,
    scrollRowHeight: materials.model.scrollRowHeight ?? null,
    scrollToLine: pane.scrollLine ?? materials.model.scrollLine,
    onChange: editable ? (doc) => {
      // The pane shows the whole file; the decision is the block's text within it. Fresh code
      // clears a stale refusal, as the handlers do.
      const blockCode = pane.block ? getBlockCode(materials.resultSyncKey) : doc
      if (blockCode != null) {
        setUi(materials.resultSyncKey, 'code', blockCode)
        clearBlocked(materials.resultSyncKey)
      }
    } : null,
  }
}

/**
 * The host's three selection gestures, attached once per host: click-to-focus (a single click
 * inside a change's range selects that change — the same selection the dropdown makes),
 * Alt+wheel (ONE discrete wheel event is one step through the file's changes —
 * sourcePanes.wheelStep; the reviewer's mouse steps discretely, the page does not accumulate,
 * and the gesture owns the wheel while Alt is held) and its keyboard twin Ctrl+Up/Down
 * (sourcePanes.keyStep — ONE keydown is one step, and the gesture owns the keys while
 * Ctrl+Arrow is held: the listener runs in CAPTURE, so the event stops at the host and the
 * editor's key handling never sees it). Host-level so all work in BOTH renderers (the canvas
 * draws no .cm-line elements); a drag (text selection) and multi-clicks (word/line selection)
 * keep their own meaning. All read the selection at EVENT time — the handlers outlive any
 * single selection — and `file` is fixed for the host's life. The keyboard gesture reaches a
 * host only while focus lives inside it (the event's path through the tree), the same scoping
 * as hovering a pane for the wheel. BOTH gestures run in CAPTURE and stop the event at the
 * host: canvas-view's surface binds its own wheel handler (it maps the delta onto scrollTop
 * without checking defaultPrevented), and in bubble order it would move the hovered pane before
 * the gesture ran.
 *
 * @param {HTMLElement} el the pane host
 * @param {() => object|null} getHandle the host's current mountCodeEditor handle
 * @param {object} file the report's file row
 */
function attachHostGestures(el, getHandle, file) {
  // One step through the file's changes: the wheel and the keyboard both walk the SAME list and
  // write $change; a step past the ends of the list is no step.
  const stepChanges = (step) => {
    const list = jumpEntries(file)
    const current = list.findIndex((candidate) => candidate.id === $change()?.id)
    const target = current < 0 ? null : list[current + step]
    if (target) $change(target)
  }
  let downAt = null
  el.addEventListener('mousedown', (event) => {
    downAt = { x: event.clientX, y: event.clientY }
  })
  el.addEventListener('click', (event) => {
    const down = downAt
    downAt = null
    if (event.detail !== 1) return
    if (down && Math.hypot(event.clientX - down.x, event.clientY - down.y) > 5) return
    const line = lineAtClientYOf(getHandle()?.view, event.clientY)
    if (line == null) return
    // The pane's CURRENT document and change ranges: the set updates in place, so a
    // mount-time pane is stale after a selection moved.
    const current = el.__reviewPane
    if (!current) return
    const hit = changeAtLine({ doc: current.doc, changes: current.changes, line })
    if (!hit) return
    const index = tagIndex(file, hit)
    if (index < 0) return
    const target = jumpEntries(file).find(
      (candidate) => candidate.selKind === hit.selKind && candidate.index === index,
    )
    if (!target || $change()?.id === target.id) return
    $change(target)
  })
  el.addEventListener('wheel', (event) => {
    if (!event.altKey) return
    event.preventDefault()
    // CAPTURE + stop, the keyboard twin's shape (the ask of 2026-12-26): the gesture owns the
    // wheel before anything inner sees it. canvas-view's surface binds its OWN wheel listener
    // that maps the delta onto scrollTop WITHOUT checking defaultPrevented — in plain bubble
    // order it moved the hovered pane before this handler ran, and the landing's stay check
    // then read the moved position as the prior one and KEPT it: Alt-step 3/9 to 4/9 moved only
    // the editor under the mouse (the canvas renderer being the default). Stopping at the host
    // keeps the event off the inner handlers entirely; preventDefault owns the DOM's native
    // scroll. A wheel WITHOUT Alt is left alone — it scrolls the pane it hovers, as before.
    event.stopPropagation()
    const step = wheelStep(event.deltaY)
    if (!step) return
    stepChanges(step)
  }, { passive: false, capture: true })
  // Ctrl+Up/Down: the keyboard twin of Alt+wheel, ONE keydown one step. CAPTURE so the gesture
  // owns the keys while Ctrl+Arrow is held — the event stops at the host and CodeMirror's key
  // handling never sees it (it binds neither arrow on Windows/Linux; the capture also beats any
  // platform default). Focus lives in a pane for the event to reach here — the wheel's scoping.
  el.addEventListener('keydown', (event) => {
    const step = keyStep(event.key, event.ctrlKey)
    if (!step) return
    event.preventDefault()
    event.stopPropagation()
    stepChanges(step)
  }, true)
}

/** The editor set starts hidden in the diff layout and shows again when a pane layout returns:
 * the toggle HIDES the set, it never deletes it — the editors survive the layout switch with
 * their documents and scroll positions (the rule at FileShell's docstring). The plain variable
 * `detailLayout` is read here at creation only; the boundary crossing moves an existing set's
 * display by hand in applyLayout, the same imperative pass that repaints the pane boxes.
 *
 * @param {HTMLElement} el the editor set's root
 */
function hideEditorSetIfDiff(el) {
  if (detailLayout === 'diff') el.style.display = 'none'
}

/**
 * One static pane host's life: mount the editor for THIS pane around the CURRENT selection on
 * a microtask, then carry every later selection into the live editor in place.
 *
 * <p>The microtask is the point of the design, twice over. (1) UNTRACKED: oncreate runs inside
 * the `$filePane` evaluation, and reading `$change()` there would make that computed depend on
 * the selection — every jump would rebuild this whole frame through signal-driven rendering,
 * the very thing this set exists to avoid (signals render text and attribute values of stable
 * structure, never the editors' DOM). By the microtask the evaluation's collector is restored,
 * the read is untracked, and onOpen's `$selected`/`$change` writes (one synchronous block) have
 * settled, so the model read is also CURRENT — no mismatched first mount. (2) ONCE: the host is
 * created once per file (the frame is static JSX), so this runs once per file, and the
 * subscription below is the selection's only path in — the dropdown, the strip's clicks and
 * Alt+wheel and Ctrl+Up/Down all write `$change`, and the callback runs OUTSIDE any evaluation, driving the
 * editors imperatively.</p>
 *
 * <p>The update is a repaint, not a rebuild: codeEditor.updateCodeEditor replaces the
 * decoration ranges, repaints the spacer tints and lands the scroll on the live view. Only a
 * change the live state cannot carry — a new document (a block's splice against the merged
 * document), the read-only facet, or the block range — re-creates the view INSIDE the same
 * host. A FILE switch is not this set's business (`$selected` moved before `$change` did): the
 * frame is being rebuilt for the new file, and this subscription removes itself.</p>
 *
 * @param {HTMLElement} el the pane host
 * @param {object} file the report's file row
 * @param {'ours'|'result'|'theirs'} paneKey the pane this host is
 */
function mountEditorHost(el, file, paneKey) {
  queueMicrotask(() => {
    if (!el.isConnected) return
    const materials = editorMaterials(file, $change())
    const pane = materials.model.panes.find((candidate) => candidate.key === paneKey)
    if (!pane) return
    const handle = mountCodeEditor({
      parent: el,
      ...paneEditorArgs(file, materials, materials.model.panes, pane),
    })
    // The pane this host represents RIGHT NOW: kept fresh by the subscription below and read
    // by click-to-focus — the set updates in place, so a mount-time pane is stale after a
    // selection moves.
    el.__reviewPane = pane
    attachHostGestures(el, () => handle, file)
    const off = subscribe($change, () => {
      if (!el.isConnected || $selected() !== file.filePath) {
        off()
        return
      }
      const next = editorMaterials(file, $change())
      const nextPane = next.model.panes.find((candidate) => candidate.key === paneKey)
      if (!nextPane) return
      el.__reviewPane = nextPane
      updateCodeEditor(handle, paneEditorArgs(file, next, next.model.panes, nextPane))
    })
  })
}

/**
 * The detail view's ONE editor set for a file WITH sources: three FIXED pane hosts — ours,
 * result, theirs — mounted once per file and updated IN PLACE on every selection change (the
 * ask of 2026-12-25: moving the selection repaints the highlight, it does not rebuild the
 * editors — three full-file views torn down and rebuilt per jump is what the reviewer saw as
 * the 1000ms clear-then-show).
 *
 * <p>The frame is static JSX — NOT a loop: `selectionModelFor` always computes exactly three
 * panes for a sourced file whatever the selection (sourcePanes' contract — "the frame never
 * changes shape, only the layout selector rearranges it"), so there is no variable-sized list
 * here, and no signal renders this DOM: App's `$filePane` computes it over `$selected` only,
 * and the selection reaches the live editors through {@link mountEditorHost}'s subscription,
 * which drives codeEditor imperatively. The diff layout HIDES the set
 * ({@link hideEditorSetIfDiff} + applyLayout's display pass) — the editors stay mounted
 * across the boundary with their documents and scroll.</p>
 *
 * <p>The result pane is the decision's editor when the selection is a block: mounted with the
 * first resolution's decision key (the one whose code is spliced into the document), editable,
 * tracking its block range so Accept exports the block's CURRENT text. A multi-conflict block's
 * later resolutions keep their own fix-path selects and Accept (their proposed code) — the one
 * result document carries the block's first answer, which is also what "Accept this block"
 * writes back.</p>
 */
function EditorSet({ file }) {
  // The labels are a FILE fact (conflicted vs clean-merged), never a selection fact — the
  // frame's shape does not depend on what is selected.
  const hasConflicts = blocksOf(file).length > 0 || (file.leftoverBlocks ?? []).length > 0
  const oursLabel = hasConflicts ? 'ours (branch 1)' : 'ours (HEAD)'
  const resultLabel = hasConflicts ? 'result' : 'merged result'
  const theirsLabel = hasConflicts ? 'theirs (branch 2)' : 'theirs'
  return (
    <div class="panes editor-set" id="editor-set" oncreate={hideEditorSetIfDiff}>
      <div class={setClass(detailLayout, 3)}>
        <div class="pane pane-ours">
          <div class="pane-label">{oursLabel}</div>
          <div class="editor-host" oncreate={(el) => mountEditorHost(el, file, 'ours')} />
        </div>
        <div class="pane pane-result">
          <div class="pane-label">{resultLabel}</div>
          <div class="editor-host" oncreate={(el) => mountEditorHost(el, file, 'result')} />
        </div>
        <div class="pane pane-theirs">
          <div class="pane-label">{theirsLabel}</div>
          <div class="editor-host" oncreate={(el) => mountEditorHost(el, file, 'theirs')} />
        </div>
      </div>
    </div>
  )
}

/**
 * The LEGACY editor set, for a report file WITHOUT whole sources: the model's pane count depends
 * on the selection itself here (a hunk or no selection shows nothing — the strip carries it; a
 * block shows the sides' own text), so the frame cannot be fixed and this set rebuilds around
 * each selection, the old way. Modern reports all carry sources; this is the sample-report
 * shape, kept working, not optimized — a selection change on these files still re-creates the
 * panes (the pre-2026-12-25 behaviour). The diff layout hides it like the fixed set.
 */
function SelectionEditorSet({ file, entry }) {
  const materials = editorMaterials(file, entry)
  const model = materials.model
  if (!model.panes.length) return null
  return (
    <div class="panes editor-set" id="editor-set" oncreate={hideEditorSetIfDiff}>
      <div class={setClass(detailLayout, model.panes.length)}>
        {model.panes.map((pane) => (
          <div class={`pane pane-${pane.key}`} key={`${pane.key}::${entry?.id ?? 'none'}`}>
            <div class="pane-label">{pane.label}</div>
            <div
              class="editor-host"
              oncreate={(el) => {
                const handle = mountCodeEditor({
                  parent: el,
                  ...paneEditorArgs(file, materials, model.panes, pane),
                })
                el.__reviewPane = pane
                attachHostGestures(el, () => handle, file)
              }}
            />
            {pane.doc === '' ? <div class="note">(no text recorded for this side)</div> : null}
          </div>
        ))}
      </div>
    </div>
  )
}

/**
 * The ONE action bar for the selected change, slim, below the editor set (Task-5): the block's
 * own actions (apply resolved, accept this block with its confirm set), each resolution's fix-path
 * select / Accept / Reject with its ONE muted meta line and warnings; a leftover's unclassified
 * meta and its manual note; a hunk's header and the fact that git merged it without asking for a
 * decision here. The accepted/rejected state additionally rides on the jump dropdown's entries
 * (`changeSuffixes` in status.js), so the selection list carries the decisions too.
 */
function ChangeActionBar({ file, entry }) {
  if (!entry) return null
  const filePath = file.filePath
  if (entry.selKind === 'block') {
    const block = blocksOf(file)[entry.index] ?? null
    if (!block) return null
    if (exampleMode) {
      return (
        <div class="actionbar" id="action-bar">
          {block.entries.map(({ resolution, conflict }) => (
            <>
              <div class="cardmeta">
                {resolution.type}
                {resolution.kind ? ` · ${resolution.kind}` : ''}
                {resolution.region ? ` · lines ${resolution.region.startLine}–${resolution.region.endLine}` : ''}
                {resolution.explanation ? ` — ${resolution.explanation}` : ''}
              </div>
              {resolution.evidence?.length ? (
                <div class="note">Evidence: {resolution.evidence.join('; ')}</div>
              ) : null}
              {resolution.diagnostics?.length ? (
                <div class="note blocked">Diagnostics: {resolution.diagnostics.join('; ')}</div>
              ) : null}
              <ParamAddPanel conflict={conflict} />
            </>
          ))}
          <div class="note">
            Read-only generated docs example. Explore the panes, layouts and controls; accepting or exporting is disabled.
          </div>
        </div>
      )
    }
    return (
      <div class="actionbar" id="action-bar">
        <BlockActions block={block} filePath={filePath} stateKey={`${filePath}::${entry.index}::block`} />
        {block.entries.map(({ resolution, conflict }, i) => (
          <div class="actionrow" key={i}>
            {resolution.warnings?.length ? (
              <ul class="warnings">
                {resolution.warnings.map((warning) => (
                  <li key={warning}>{warning}</li>
                ))}
              </ul>
            ) : null}
            {resolution.effects?.length ? (
              // What this answer also touches outside its own block - a renumbered role sequence
              // saying it set the sibling COUNT and which ordinals moved - said on the card, so
              // the blast radius of a decision is read where the decision is taken. The export
              // carries the same effects with the accepted answer (decisions.js).
              <div class="note">
                Also affects other blocks: {resolution.effects.map((effect) => effect.description).join(' · ')}
              </div>
            ) : null}
            {isActionable(resolution) ? <Actions filePath={filePath} resolution={resolution} conflict={conflict} /> : null}
            <ParamAddPanel conflict={conflict} />
          </div>
        ))}
      </div>
    )
  }
  if (entry.selKind === 'leftover') {
    const leftover = (file.leftoverBlocks ?? [])[entry.index] ?? null
    if (!leftover) return null
    return (
      <div class="actionbar" id="action-bar">
        <div class="cardmeta">
          unclassified block · {leftover.outcome} · lines {leftover.startLine}–{leftover.endLine}
          {leftover.explanation ? ` — ${leftover.explanation}` : ''}
        </div>
        <div class="note">
          Its markers stay in the file: no resolver recognised this shape, so the page has no answer
          to offer — finish this block in your editor.
        </div>
      </div>
    )
  }
  const change = changesFor(file)[entry.index] ?? null
  const hasConflicts = blocksOf(file).length > 0 || (file.leftoverBlocks ?? []).length > 0
  return (
    <div class="actionbar" id="action-bar">
      <div class="cardmeta">{change ? hunkLabel(change) : 'change'}</div>
      <div class="note">
        {hasConflicts
          ? 'git merged this around the blocks — reviewing it needs no decision here'
          : 'git merged this alone — nothing to accept'}
      </div>
    </div>
  )
}


/**
 * The summary view's file list: every file of the run with its status and the decisions taken on
 * it so far — the accepted and rejected tallies from the `$accepted`/`$rejected` signals — and one
 * click into that file's detail.
 *
 * <p>The row's badge is the awareness fact the user asked for (`fileBadge`): a file git could
 * not resolve alone says `conflicted — N block(s)` and keeps the decision tallies beside it; a
 * file git merged alone says `clean — git merged alone, N change(s)` (or "no changes") — the
 * changes count IS its row, because a clean file has no decisions to tally.</p>
 *
 * <p>The rows are computeds because the tallies move while the page is open (an accept happens in
 * detail) and jsx6 subscribes signals only. Reading them once at mount would freeze the list at
 * its first values — the dead file list found on 2026-12-24. The detail rebuild moved this list
 * from the detail view to the summary: it is how a reviewer picks the file to work on, and picking
 * is a run-level act.</p>
 *
 * <p>Beside the status badges, the file's change classes (classes.js) ride as count badges — the
 * user's ask of 2026-12-26: which changes are trivial, which are still conflict, which our
 * tooling resolved, and how many of each the file carries. The merge view marks every change
 * region with a coloured gutter icon in the same three colours while scrolling, so the list's
 * badges and the panes' markers are one vocabulary.</p>
 *
 * <p>The list carries two view filters above it (the ask of 2026-12-28: "filter view to see/unsee
 * generated and trivial so I can focus on conflicts" — filters.js): <b>hide generated</b> drops
 * the report's generated rows, <b>hide trivial</b> drops the files git merged alone with nothing
 * a human must decide. Both are off by default, remembered across visits, and flip the rows'
 * visibility imperatively — the rows themselves are never re-created by a toggle.</p>
 */
/** What each class badge's tooltip says: the class in the reviewer's words. */
const CLASS_HINTS = {
  trivial: 'git merged these silently — trivial changes, no decision needed',
  tool: 'our tooling resolved or proposed these — the work is done, the decision is yours',
  conflict: 'still conflict — a person must decide these',
}

function SummaryFiles({ files, onOpen }) {
  // The two view filters (the ask of 2026-12-28: hide generated and trivial to focus on the
  // conflicts). Plain state, not signals, for the cardUi reason: the rows are rendered once and
  // a toggle flips their visibility IMPERATIVELY — a signal read inside this list would rebuild
  // every row (and re-create every row's `$counts` computed) on each toggle, which is exactly
  // the subscription-multiplying leak the Map pattern exists to prevent. The choices are
  // remembered across visits through localStorage (filters.js).
  const filters = loadFilters()
  const totals = filterTotals(files)
  const rowEls = []
  const filterRefs = { note: null }
  const applyFilters = () => {
    let shown = 0
    files.forEach((file, index) => {
      const el = rowEls[index]
      if (!el) return
      const visible = !fileHidden(file, filters)
      el.style.display = visible ? '' : 'none'
      if (visible) shown++
    })
    if (filterRefs.note) {
      filterRefs.note.textContent = `showing ${shown} of ${files.length}`
    }
  }
  const onFilterToggle = (field) => (event) => {
    filters[field] = event.target.checked === true
    saveFilters(filters)
    applyFilters()
  }
  return (
    <nav class="summaryfiles">
      <h2>Merge run</h2>
      <div class="summaryfilters">
        <label title="hide files the report marks generated — they are rebuilt after the merge, not merged">
          <input
            type="checkbox"
            checked={filters.hideGenerated}
            onchange={onFilterToggle('hideGenerated')}
          />
          hide generated ({totals.generated})
        </label>
        <label title="hide files git merged alone with nothing a human must decide — every change trivial, no block, no leftover">
          <input
            type="checkbox"
            checked={filters.hideTrivial}
            onchange={onFilterToggle('hideTrivial')}
          />
          hide trivial ({totals.trivial})
        </label>
        <span
          class="note"
          oncreate={(el) => {
            filterRefs.note = el
            // The first application runs after the mount pass, when every row's element exists.
            queueMicrotask(applyFilters)
          }}
        >
          showing {files.length} of {files.length}
        </span>
      </div>
      <ul>
        {files.map((file, index) => {
          const $counts = $C(() => {
            const status = fileStatus(file, $accepted())
            const tallies = decisionTallies(file, $accepted(), $rejected())
            const badge = fileBadge(file)
            // The file's change classes (classes.js) as count badges — the user's ask: "visually
            // in listings when looking at file list if it has and how many of those changes".
            // The same three colours the merge view's gutter scroll marker draws its icons in,
            // so one vocabulary spans both places; the tooltip says what each class means.
            const classBadges = classCounts(file).map(({ kind, count }) => (
              <span key={kind} class={`badge cls-${kind}`} title={CLASS_HINTS[kind]}>
                {count} {CLASS_LABELS[kind]}
              </span>
            ))
            // The auto-merge guard's verdict on this file (AutoMergeGuard, via the report): when the
            // tooling changed lines git merged on its own, the file says so HERE — a red badge with
            // the violation count and the first disagreement named, beside the class counts.
            const guard = file.autoMergeGuard
            const guardBadge =
              guard?.checked && (guard.violations ?? []).length > 0
                ? [
                    <span
                      key="guard"
                      class="badge cls-conflict"
                      title={`The tooling changed ${guard.violations.length} line(s) git merged on its own — the file's unconflicted parts cannot be trusted until a person looks. First: ${guard.violations[0].check} at git line ${guard.violations[0].gitLine}.`}
                    >
                      guard: {guard.violations.length}
                    </span>,
                  ]
                : []
            // A compare-only file's row says ONE thing (classes.js): visible for review, never
            // merged or applied — the decision tallies would be work nobody does on it, so the
            // row carries the compare-only badge instead.
            if (isCompareOnlyFile(file)) {
              const blocks = (file.conflicts ?? []).length
              return [
                <span
                  key="compare"
                  class="badge cls-compare"
                  title="compare-only — visible for review, never merged or applied; update it by hand"
                >
                  {blocks
                    ? `compare-only · ${blocks} block(s) — review, not merged`
                    : 'compare-only — review, not merged'}
                </span>,
                ...guardBadge,
              ]
            }
            // A generated file's row says ONE thing: it is rebuilt after the merge, not merged
            // (classes.js, the ask of 2026-12-28). The change-class badges and the decision
            // tallies would be work nobody does on it — Apply to files skips it and the summary
            // lists it for rebuild — so the row carries the generated badge instead.
            if (isGeneratedFile(file)) {
              const blocks = (file.conflicts ?? []).length
              return [
                <span
                  key="generated"
                  class="badge cls-generated"
                  title="generated output — rebuild it after the merge instead of merging; Apply to files skips it; the summary counts it in the generated chip"
                >
                  {blocks
                    ? `generated · ${blocks} block(s) — rebuild after the merge`
                    : 'generated — rebuild after the merge'}
                </span>,
                ...guardBadge,
              ]
            }
            if (badge.kind === 'clean') {
              return [<span class="badge">{badge.label}</span>, ...classBadges, ...guardBadge]
            }
            return [
              <span class="badge warn">{badge.label}</span>,
              ...(status.finishedHere
                ? [<span> · </span>, <b class="accepted">nothing open here</b>]
                : []),
              <span> · accepted </span>,
              <b class="accepted">{tallies.accepted}</b>,
              <span> · rejected </span>,
              <b class={tallies.rejected ? 'open' : 'none'}>{tallies.rejected}</b>,
              <span> · </span>,
              <b class={status.open ? 'open' : 'none'}>{status.open}</b>,
              <span> open</span>,
              ...classBadges,
              ...guardBadge,
            ]
          })
          return (
            <li oncreate={(el) => { rowEls[index] = el }}>
              <button type="button" class="filestate" onclick={() => onOpen(file.filePath)}>
                <span class="filename">{file.filePath}</span>
                <span class="filecounts">{$counts}</span>
              </button>
            </li>
          )
        })}
      </ul>
    </nav>
  )
}

/**
 * The detail view's top-bar controls: the open file's path as a small label, the ONE layout
 * picker every card's panes share, the renderer, dimming and line-alignment toggles, and the jump
 * dropdown that moves from change to change. Rebuilt with the open file (App's `$detailBar`), so the dropdown
 * always lists the file on screen; imperative like the rest of the page's controls — no signal is
 * read inside a subtree the renderer may rebuild. The two toggles write their own state through
 * `codeEditor.js` (which re-creates the editors through its registry) and label themselves
 * imperatively, so neither depends on the top bar rebuilding.
 *
 * <p>The layout picker is an icon button group (Task-8): one button per layout, one active at a
 * time, icons drawn to mirror what each layout does — three bars side by side, three bars
 * stacked, ours/theirs over a full-width result, and the two-pane diff with its minus/plus.
 * `detailLayout` stays a plain variable (a pane-to-pane switch must not rebuild the top bar),
 * so the buttons' active state moves by hand in {@link applyLayout}.</p>
 */
/**
 * The picker's icons, one per layout, as static SVG markup set through `oncreate`: stroke
 * `currentColor` so the active button's colour carries into the icon, 16px boxes that read at
 * the bar's height. Each mirrors its layout: columns = three vertical bars, rows = three
 * horizontal bars, grid = ours and theirs side by side over the full-width result, diff = the
 * two panes with a removed line on one side and an added one on the other.
 */
const LAYOUT_ICONS = {
  columns: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2.5" width="3.2" height="11" rx="0.8"/><rect x="6.4" y="2.5" width="3.2" height="11" rx="0.8"/><rect x="10.8" y="2.5" width="3.2" height="11" rx="0.8"/></svg>',
  rows: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2" width="12" height="3.2" rx="0.8"/><rect x="2" y="6.4" width="12" height="3.2" rx="0.8"/><rect x="2" y="10.8" width="12" height="3.2" rx="0.8"/></svg>',
  grid: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2" width="5.4" height="4.8" rx="0.8"/><rect x="8.6" y="2" width="5.4" height="4.8" rx="0.8"/><rect x="2" y="8.6" width="12" height="5.4" rx="0.8"/></svg>',
  diff: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"><rect x="1.8" y="2" width="5.4" height="12" rx="0.9"/><rect x="8.8" y="2" width="5.4" height="12" rx="0.9"/><path d="M3.4 6.2h2.2M10.2 6.2h2.2M11.3 5.1v2.2"/></svg>',
}

function DetailBar({ file }) {
  const entries = jumpEntries(file)
  // The decisions taken on the file's changes, as the dropdown's suffixes (Task-5): "· accepted"
  // / "· rejected" ride on the entry labels, so the selection list carries the decisions. Reading
  // the two signals here subscribes this computed: a decision re-renders the top bar, which is
  // exactly when the suffix must move.
  const suffixes = changeSuffixes(file, $accepted(), $rejected())
  const applyLayout = (value) => {
    const next = normalizeLayout(value) ?? DEFAULT_LAYOUT
    const prev = detailLayout
    if (prev === next) return
    detailLayout = next
    // The horizontal sync's grid exception reads the layout at scroll time: write it through so
    // the rule moves with the picker (codeEditor.setScrollLayout).
    setScrollLayout(next)
    if ((prev === 'diff') !== (next === 'diff')) {
      // Across the boundary the editor set HIDES — it is never deleted: the editors stay
      // mounted with their documents and scroll positions (FileShell's docstring, and the
      // ask of 2026-12-25 — a toggle must not re-create the views). The section re-evaluates
      // (the strip appears or goes, the action bar stays). Nothing unmounts, so no prune pass
      // runs here — the old deletion's cleanup went with the deletion.
      const editorSet = document.getElementById('editor-set')
      if (editorSet) editorSet.style.display = next === 'diff' ? 'none' : ''
      layoutGen(layoutGen() + 1)
    } else {
      // Pane-to-pane: repaint the mounted panes containers directly — the editors stay mounted,
      // only their boxes change shape — and cards built later read detailLayout at construction.
      // The class must carry the set's pane count exactly as the set's own render computes it
      // (`two` for a two-pane set): repainting with the bare layout class dropped `two`, leaving
      // a two-pane set on the three-pane tracks — a collapsed/empty track the reviewer read as a
      // missing editor (Task-8, bug 2).
      for (const el of document.querySelectorAll('.panes-body')) {
        el.className = setClass(next, el.querySelectorAll('.pane').length)
      }
    }
    // The buttons' own state is imperative like the rest of the bar: `detailLayout` is a plain
    // variable, so nothing re-renders the picker — the active class and aria-pressed move here.
    for (const btn of document.querySelectorAll('.layout-picker .layout-btn')) {
      const active = btn.dataset.layout === next
      btn.classList.toggle('active', active)
      btn.setAttribute('aria-pressed', active ? 'true' : 'false')
    }
  }
  // The dropdown is the selection's control now (Task-5): picking an entry selects that change —
  // the editor set re-decorates around it — instead of scrolling a card into view. Picking the
  // entry that is ALREADY selected changes nothing: a second rebuild for the same selection would
  // re-create the editors for no reason (and race the first rebuild's instantiate). The old plain
  // <select> is now a custom menu (the ask of 2026-12-28): the button shows the current change,
  // the popup's rows carry each entry's change-class badge — the summary's vocabulary — and a
  // per-class counter heads the list. Open/close and the two labels move imperatively (module-
  // level jumpDropEl, paintJumpCurrent): no signal is read at render time, for the orphaned-
  // subscription reason the old select's oncreate documented.
  const pickJump = (entry) => {
    closeJumpDrop()
    if ($change()?.id === entry.id) return
    $change(entry)
  }
  // Paint the button's label and the active row from the current selection. Called from a
  // microtask and a subscription callback — never while a computed evaluates — so the $change
  // read stays untracked.
  const paintJumpCurrent = (el) => {
    const id = $change()?.id
    const entry = entries.find((candidate) => candidate.id === id)
    const label = el.querySelector('.jump-current')
    if (label) label.textContent = entry ? entry.label : 'jump'
    for (const item of el.querySelectorAll('.jump-item')) {
      item.classList.toggle('active', item.dataset.id === id)
    }
  }
  const rendererLabel = () => `renderer: ${currentRenderMode() === 'canvas' ? 'canvas' : 'dom'}`
  const toggleRenderer = (event) => {
    setRenderMode(currentRenderMode() === 'canvas' ? 'dom' : 'canvas')
    if (event.currentTarget) event.currentTarget.textContent = rendererLabel()
  }
  // The dimming toggle (default on): setDimming re-creates every mounted editor with or without
  // the cm-dimmed ranges — the selection's cm-block-focus highlight stays either way — and the
  // button labels itself, like the renderer toggle.
  const dimmingLabel = () => `dimming: ${currentDimming() ? 'on' : 'off'}`
  const toggleDimming = (event) => {
    setDimming(!currentDimming())
    if (event.currentTarget) event.currentTarget.textContent = dimmingLabel()
  }
  // The line-alignment toggle (default on, session-only — the ask of 2026-12-25): setAlignment
  // re-creates every mounted editor with or without the spacer rows that put the panes' equivalent
  // lines at the same vertical position (alignPanes.js + spacers.js). Same imperative shape as the
  // two toggles above: the registry carries the switch, the button labels itself.
  const alignmentLabel = () => `align: ${currentAlignment() ? 'on' : 'off'}`
  const toggleAlignment = (event) => {
    setAlignment(!currentAlignment())
    if (event.currentTarget) event.currentTarget.textContent = alignmentLabel()
  }
  return (
    <span class="topbar-detail">
      <span class="topbar-file" title={file.filePath}>{file.filePath}</span>
      <span class="layout-picker" role="group" aria-label="editor layout">
        {LAYOUTS.map((name) => (
          <button
            type="button"
            class={`layout-btn${detailLayout === name ? ' active' : ''}`}
            data-layout={name}
            title={name}
            aria-pressed={detailLayout === name ? 'true' : 'false'}
            onclick={() => applyLayout(name)}
            oncreate={(el) => { el.innerHTML = LAYOUT_ICONS[name] }}
          />
        ))}
      </span>
      <button type="button" onclick={toggleRenderer}>{rendererLabel()}</button>
      <button type="button" onclick={toggleDimming}>{dimmingLabel()}</button>
      <button type="button" onclick={toggleAlignment}>{alignmentLabel()}</button>
      {entries.length ? (
        <span
          class="jumpdrop"
          oncreate={(el) => {
            // Same rule the old select followed: the menu mirrors the CURRENT selection, but the
            // top bar must not DEPEND on it — reading $change() while the $detailBar computed
            // evaluates would rebuild the whole bar on every selection and orphan this element.
            // The initial paint reads it in a microtask (untracked), later changes arrive through
            // a plain subscription whose callback runs outside any evaluation, and the
            // subscription removes itself once the element is gone: a top bar rebuild is the
            // only thing that detaches it.
            queueMicrotask(() => paintJumpCurrent(el))
            const off = subscribe($change, () => {
              if (!el.isConnected) { off(); return }
              paintJumpCurrent(el)
            })
          }}
        >
          <button
            type="button"
            class="jump-btn"
            aria-haspopup="true"
            aria-expanded="false"
            title="jump to change"
            onclick={(event) => toggleJumpDrop(event.currentTarget.parentElement)}
          >
            <span class="jump-current">jump</span>
            <span class="caret">▾</span>
          </button>
          <div class="jump-menu" role="menu">
            {/* The file's change classes as count badges — the summary's vocabulary, so the list a
                reviewer picks from says which changes need them, in the same colours the rows and
                the gutter marker use. classCounts filters zeros, so a file with no conflicts never
                shows a "0 still conflict" row. */}
            <div class="jump-counts">
              {classCounts(file).map(({ kind, count }) => (
                <span key={kind} class={`badge cls-${kind}`} title={CLASS_HINTS[kind]}>
                  {count} {CLASS_LABELS[kind]}
                </span>
              ))}
            </div>
            <ul>
              {/* No placeholder row: the menu always mirrors a selection — a file with no changes
                  renders no menu at all — so a "jump to change…" row would only pad the list with
                  a dead choice (the ask of 2026-12-26). */}
              {entries.map((entry) => {
                const cls = entryClass(file, entry)
                return (
                  <li key={entry.id}>
                    <button
                      type="button"
                      class="jump-item"
                      data-id={entry.id}
                      role="menuitem"
                      onclick={() => pickJump(entry)}
                    >
                      <span class="jump-item-label">
                        {entry.label}
                        {suffixes[entry.id] ? ` · ${suffixes[entry.id]}` : ''}
                      </span>
                      <span class={`badge cls-${cls}`} title={CLASS_HINTS[cls]}>
                        {CLASS_LABELS[cls]}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ul>
          </div>
        </span>
      ) : null}
    </span>
  )
}

function App() {
  const files = report.files ?? []
  // Nodes-only array, for the reason in SummaryFiles' $counts: no bare strings or nulls in a
  // computed's value. The run head lives in the summary now: it is a fact about the run, and the
  // run's facts belong with the run's view.
  const $runhead = $C(() => {
    const totals = runStatus(files, $accepted())
    return [
      <span>{files.length} file(s) · </span>,
      <b>{totals.decided}</b>,
      <span> decided by the tool · </span>,
      <b>{totals.accepted}</b>,
      <span> accepted by you</span>,
      ...(totals.acceptedInOneAction
        ? [<span> (</span>, <b>{totals.acceptedInOneAction}</b>, <span> in one action)</span>]
        : []),
      <span> · </span>,
      <b class={totals.open ? 'open' : 'none'}>{totals.open}</b>,
      <span> open</span>,
    ]
  })
  const $section = $C(() => {
    // The one subscription to the layout: the pane↔diff boundary re-evaluates the section (the
    // strip appears or goes, the action bar stays); pane-to-pane switches do not reach it.
    layoutGen()
    // And the one to the selection: a different change rebuilds the section — the strip's
    // highlight moves and the action bar swaps to the new change's decisions. The EDITOR SET is
    // deliberately NOT in here: it is the fixed frame `$filePane` mounts once per file and
    // updates in place (EditorSet's docstring) — rebuilding three full-file views to move a
    // highlight is the 1000ms clear-then-show the reviewer reported (2026-12-25).
    $change()
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <FileSection file={file} /> : null
  })
  // The open file's persistent shell: the editor frame plus a slot the section binds into on a
  // microtask (the section's own binding swaps on $change; the frame's hosts stand).
  // Computed over $selected ONLY — a legacy file WITHOUT sources also pulls $change in through
  // FileShell's legacy branch (there the frame cannot be fixed), but a sourced file's frame
  // never depends on the selection: no signal renders the editors' DOM, and no selection
  // change re-evaluates this computed. The layout boundary is NOT a dependency either — the
  // editor set hides across it (applyLayout's display pass), it is never deleted here.
  const $filePane = $C(() => {
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <FileShell file={file} section={$section} /> : null
  })
  // The detail view's top-bar controls rebuild with the open file, so the jump dropdown always
  // lists the file on screen. A computed created once here and subscribed once, for the reason at
  // $view below — App is rendered once and never rebuilt.
  const $detailBar = $C(() => {
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <DetailBar file={file} /> : null
  })

  /**
   * The view the top nav switches between: init (the launcher), summary (the run), detail (the
   * open file's conflicts). A signal because the nav's own highlight is a computed over it:
   * created once here, subscribed once, because App is rendered once and never rebuilt. The view
   * CONTAINERS are shown and hidden imperatively instead, so switching a view re-creates no
   * subtree and multiplies no subscription; a `?file=` deep-link opens on detail (`initialView`
   * in views.js), the rule the page has always had.
   */
  const $view = signal(exampleMode ? 'detail' : initialView(files, fileParamFromLocation()))
  const refs = { init: null, summary: null, detail: null, detailbar: null }
  const paintViews = () => {
    const view = $view()
    if (refs.init) refs.init.style.display = view === 'init' ? '' : 'none'
    if (refs.summary) refs.summary.style.display = view === 'summary' ? '' : 'none'
    if (refs.detail) refs.detail.style.display = view === 'detail' ? '' : 'none'
    // The top bar's detail controls belong to detail and to no other view.
    if (refs.detailbar) refs.detailbar.style.display = view === 'detail' ? '' : 'none'
  }
  const setView = (view) => {
    $view(view)
    paintViews()
  }
  const navButton = (view, label) => {
    const $class = $C(() => `navbtn${$view() === view ? ' current' : ''}`)
    return (
      <button type="button" class={$class} onclick={() => setView(view)}>
        {label}
      </button>
    )
  }
  return (
    <div class="approot">
      {/* One slim top bar: the view switch always, the detail controls only in detail. */}
      <nav class="topbar">
        {exampleMode ? (
          <a class="navbtn" href={docsBackHref(initialFile())}>← docs</a>
        ) : (
          <>
            {navButton('init', 'init')}
            {navButton('summary', 'summary')}
          </>
        )}
        {navButton('detail', 'detail')}
        <span
          class="topbar-detailwrap"
          oncreate={(el) => {
            refs.detailbar = el
            el.style.display = $view() === 'detail' ? '' : 'none'
          }}
        >
          {$detailBar}
        </span>
      </nav>
      <div
        class="view view-init"
        oncreate={(el) => {
          refs.init = el
          el.style.display = $view() === 'init' ? '' : 'none'
        }}
      >
        {isServed() ? (
          <Launcher />
        ) : (
          <div class="note">
            the analysis launcher needs the served page; this one is opened as a file, so it reviews the
            report inlined in it.
          </div>
        )}
      </div>
      <div
        class="view view-summary"
        oncreate={(el) => {
          refs.summary = el
          el.style.display = $view() === 'summary' ? '' : 'none'
        }}
      >
        <h1>
          {exampleMode ? (report.reportTitle ?? 'merge-syntax resolver examples') : 'merge-java resolution report'}{' '}
          {exampleMode ? (
            <span class="badge sample">generated example · read only</span>
          ) : isSample ? <span class="badge sample">sample data</span> : <span class="badge">live report</span>}
        </h1>
        <div class="source">
          schema v{report.schemaVersion} · from <code>{reportSource}</code>
        </div>
        {report.schemaVersion < 2 ? (
          <div class="note">
            this report predates explicit conflict-to-resolution bindings. Its conflicts are
            shown as recorded, but decisions cannot be accepted from it; re-run the merge
            analysis to produce a schema v2 report.
          </div>
        ) : null}
        <Summary summary={report.summary ?? {}} files={files} />
        {files.length ? (
          <div class="summarybody">
            <div class="runhead">{$runhead}</div>
            <SummaryFiles
              files={files}
              onOpen={(path) => {
                $selected(path)
                // The new file's first change is the selection: the editor set opens on it.
                $change(firstSelectionFor(path))
                setView('detail')
              }}
            />
            {/* The export bar belongs with the summary: decisions and export are a run-level act,
                and the detail view is for the work itself. */}
            {exampleMode ? null : <ExportBar branchName={files[0]?.branchName ?? ''} />}
          </div>
        ) : (
          <div class="note">No files in this report.</div>
        )}
      </div>
      <div
        class="view view-detail"
        oncreate={(el) => {
          refs.detail = el
          el.style.display = $view() === 'detail' ? '' : 'none'
        }}
      >
        {exampleMode ? (
          <div class="note" style="margin: 6px 2px 0">
            {report.reportTitle ?? 'merge-syntax resolver example'} · actual resolveMerge result,
            rendered by the review app in read-only example mode.
          </div>
        ) : null}
        {files.length ? (
          <div class="rundetail">
            {/* The open file is a computed child over $selected ONLY: selecting another file
                re-evaluates it and the frame is rebuilt around the new file's sources. A
                SELECTION change never reaches this computed — the section below the editor set
                binds to $change on its own slot (FileShell's attachSectionSlot), so the editors
                stand through every jump (FileShell's and EditorSet's docstrings). */}
            {$filePane}
          </div>
        ) : (
          <div class="note">No files in this report.</div>
        )}
      </div>
    </div>
  )
}

/**
 * The export half of the action display (plan step 4.3).
 *
 * A reviewer's accepted decisions stay in the page until they are exported: that is the whole reason this page
 * needs no host, and the reason an accepted decision cannot change a branch by itself. `DecisionRecorder` is what
 * turns the file this produces into stored decisions that the next merge replays.
 */
function ExportBar({ branchName }) {
  // Static, and that is correct: what already has an answer does not change while the page is open.
  const resolvable = acceptAllResolved(report.files ?? []).length
  // Computeds: the tally, the buttons' enabled state and the delivery outcome all move while the
  // page is open, and jsx6 subscribes signals only (see the note in Actions).
  const $acceptedCount = $C(() => $accepted().length)
  const $nothingAccepted = $C(() => $accepted().length === 0)
  const $outcomeNote = $C(() => ($outcome() ? <span class="export-outcome">{$outcome()}</span> : null))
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
  })
  return (
    <div class="exportbar">
      {/* Two numbers that are NOT one set (2026-12-28, the "21 of 18" report): the accepted tally is
          every decision the page holds — hand accepts of suggestions and blocks INCLUDED, which are
          not "resolved" in the report's sense — while `resolvable` is only what the sweep would add,
          AUTO resolutions alone (decisions.js, isBulkAcceptable). "21 accepted OF 18 already
          resolved" read as a contradiction (21 > 18, subset implied); a middot states the two facts
          beside each other, and the hint says how the sweep relates to what hand accepts already did. */}
      <span title="accepted: every decision the page holds, including ones you made by hand. already resolved: AUTO resolutions only — what &quot;Apply all resolved&quot; sweeps in; the sweep never replaces a decision you made by hand.">
        <b>{$acceptedCount}</b> decision(s) accepted
        {resolvable ? <> · {resolvable} already resolved</> : null}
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
        {served ? 'Send decisions' : 'Download decisions.json'}
      </button>
      {served ? (
        <button
          onclick={() => {
            $outcome('')
            void applyDecisions(payloadNow()).then((result) => $outcome(result.detail))
          }}
          disabled={$nothingAccepted}
          title="write the accepted blocks into the repository files (the server runs MergeFileTool --apply per file)"
        >
          Apply to files
        </button>
      ) : null}
      <button onclick={() => $accepted([])} disabled={$nothingAccepted}>
        Clear
      </button>
      {served ? (
        <span class="note">
          the server records them with DecisionRecorder; Apply to files writes the accepted blocks
          into the repository — blocks nobody decided keep their markers
        </span>
      ) : (
        <span class="note">
          then: bun run merge-syntax/java/scripts/merge-report/review-file.js &lt;your file&gt; --apply-decisions
          &lt;the downloaded json&gt; --branch {branchName || '<branch>'} — this page stays standalone: no host, no
          server, nothing to start
        </span>
      )}
      {$outcomeNote}
    </div>
  )
}

insert(document.getElementById('app'), <App />)
