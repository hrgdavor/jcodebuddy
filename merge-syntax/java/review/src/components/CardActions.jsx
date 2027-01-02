import { $C } from '@jsx6/signal'
import { paramAddView } from '../classes.js'
import {
  acceptAllResolvedEntries,
  acceptBlock,
  blockClaim,
  codeForOption,
  creditLabel,
  decisionKey,
  fixPathOptions,
  hasProposedAnswer,
  MANUAL_MARKER,
  mergeAccepted,
  proposedCodeFor,
  proposalProvenanceFor,
  suggestionOf,
} from '../decisions.js'
import { getBlockCode, setBlockCode } from '../codeEditor.js'
import { isServed } from '../save.js'
import { $accepted, clearBlocked, codeSync, reject, setUi, uiOf } from '../store.js'
import { AgentActions } from './AgentActions.jsx'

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
export function Actions(props) {
  const { filePath, resolution, conflict } = props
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
      // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a
      // prop and puts it on its own root; `?? true` keeps an unconditional use visible.
      <div class="cardactions" x-if={props['x-if'] ?? true}>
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
  // The refusal note's element: shown and filled imperatively, never through a binding — the note
  // on cardUi in store.js explains why a signal read inside a rebuildable subtree is a
  // subscription leak.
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
  const region = resolution.region
  return (
    <div class="cardactions" x-if={props['x-if'] ?? true}>
      <select
        x-if={options.length > 0 || hasProposal}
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
        <option value="proposed" x-if={hasProposal}>
          Accept the proposed answer (recommended)
          {suggestion?.provenance ? ` — ${suggestion.provenance}` : ''}
          {suggestion?.verification ? ` · ${suggestion.verification}` : ''}
          {' · prefilled in the result editor'}
        </option>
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
      <button onclick={accept}>Accept</button>
      {/* An explicit refusal, recorded rather than merely "not accepted": a suggestion that comes
          back after being rejected is the channel making the tool worse, and the recorder
          suppresses it per (signature, provenance) on the next run (SUGGESTIONS.md § 5 rule 4). */}
      <button class="reject" x-if={Boolean(suggestion)} onclick={() => reject(filePath, resolution, conflict)}>
        Reject
      </button>
      <AgentActions
        x-if={isServed()}
        stateKey={stateKey}
        filePath={filePath}
        resolution={resolution}
        conflict={conflict}
        codeOf={codeOf}
      />
      {/* A stable node the flag shows or hides (x-if), never a signal returning JSX: jsxed plan 41
          treats a signal callback as a value channel, and an element returned from one replaces the
          node on every accept tick instead of patching this one. */}
      <span class="badge" x-if={$acceptedFlag}>accepted — export to apply</span>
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
        {creditLabel(resolution.resolvedBy) ? ` · ${creditLabel(resolution.resolvedBy)}` : ''}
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
export function ParamAddPanel({ conflict }) {
  const view = paramAddView(conflict)
  // jsx6 CONSTRUCTS a function component (`new tag(...)` — every function has a prototype), and a
  // constructor answering `null` yields `this`, an empty object the insert path then stringifies
  // as "[object Object]" text. An empty child list inserts nothing and says the same "no panel".
  if (!view) return []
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
      <div class="note" x-if={view.methodName === null}>
        the enclosing method could not be named from the fragment, so its call sites were not scanned
      </div>
      <div class="note" x-if={view.methodName !== null && view.callSites.length === 0}>
        no call sites of {view.methodName} found by name in the repository
      </div>
      <table class="callsites" x-if={view.callSites.length > 0}>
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
    </div>
  )
}

/**
 * The "what moved" panel beside one conflict's answer: the block-level facts of the move, in the
 * order the reviewer needs them - what moved and where to (scope), how much of it preparation
 * placed, the patch to apply at the destination when there is one, and the one trap: whatever the
 * other side changed inside this block that preparation left behind, which accepting alone would
 * lose. The resolver's explanation says the same thing in one sentence; this panel is where the
 * numbers and the patch live.
 *
 * <p>The report carries the facts ({@code conflict.moveBlockSummary} beside
 * {@code conflict.movePreparation}, written by MergeReportWriter when the kickoff stamped a
 * preparation); nothing here recomputes them, the same reader-of-facts posture DEC-027 gives the
 * rest of the page. A conflict no preparation explains has neither key and shows no panel.</p>
 */
export function MovePrepPanel({ conflict }) {
  const prep = conflict?.movePreparation
  const summary = conflict?.moveBlockSummary
  // Same empty-child-list rule as ParamAddPanel: a function component answering null stringifies
  // as "[object Object]" text, so "no panel" is an empty list, never null.
  if (!prep && !summary) return []
  const from = summary?.from ?? prep?.from
  const to = summary?.to ?? prep?.to
  const changed = (summary?.unprepared ?? []).filter((entry) => entry.theirChangeRanges > 0)
  return (
    <div class="prepmove">
      <div class="cardmeta">
        what moved
        {summary ? ` · ${summary.declared} member(s)` : prep?.name ? ` · ${prep.name}` : ''}
        {` · ${from} → ${to}`}
      </div>
      <div class="note" x-if={summary}>
        {summary.prepared} of {summary.declared} prepared
        {summary.withPatch
          ? ` · ${summary.withPatch} carry a patch to apply at the destination (below)`
          : ' · none of the prepared carry a patch'}
      </div>
      <div class="note blocked" x-if={changed.length}>
        the other side changed {changed.map((entry) => entry.name).join(', ')} inside this block and
        preparation left it behind - apply it at {to} by hand after accepting, or refuse
      </div>
      <pre class="prepmovepatch" x-if={prep?.patch}>{prep.patch}</pre>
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
export function BlockActions({ block, filePath, stateKey }) {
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
      <button type="button" x-if={resolvedOnly.length > 0} onclick={applyResolved}>
        Apply resolved ({resolvedOnly.length})
      </button>
      <button type="button" class="acceptblock" x-if={ready} onclick={toggleConfirm}>
        {block.entries.length === 1 ? 'Accept this block' : `Accept this block (${block.entries.length} conflicts)`}
      </button>
      <span class="blocked" x-if={!ready}>
        cannot be accepted in one action: {claim.blocked.join('; ')}
      </span>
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
