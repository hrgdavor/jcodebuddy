import { signal, $C } from '@jsx6/signal'
import { report } from 'review-report-data'
import {
  agentPromptFor,
  DESTINATIONS,
  DESTINATION_LABELS,
  destinationLabel,
  effectiveDecision,
  groups,
  hasIncoming,
  lineDiff,
  moveCounts,
  moveKey,
  movePairs,
  needsEyes,
  nothingToTranslate,
} from '../moves.js'
import { $moveDecisions, detailLayout, setMoveDecision } from '../store.js'
import { LAYOUTS } from '../views.js'
import { LAYOUT_ICONS, applyLayout } from '../layoutControls.js'
import {
  currentAlignment,
  currentDimming,
  currentRenderMode,
  setAlignment,
  setDimming,
  setRenderMode,
} from '../codeEditor.js'
import { MovesEditorSet } from './MovesEditorSet.jsx'
import { DiffPane } from './DiffPane.jsx'
import { DiffGallery } from './DiffGallery.jsx'

/** The list column's width: this page's storage key, its CSS variable, and the two floors - the
 *  list stays readable and the diff never collapses to nothing. */
const TREE_WIDTH_KEY = 'review.moves.treeWidth'
const TREE_WIDTH_VARIABLE = '--movetree-w'
const MIN_TREE_WIDTH = 200
const MIN_EDITOR_WIDTH = 360

/** The icons a row carries, and what each hint says: status, assurance, destination. */
const STATUS_ICONS = { PREPARED: '✓', AMBIGUOUS: '⚠', UNRESOLVABLE: '✗' }
const STATUS_HINTS = {
  PREPARED: 'prepared: the other side\'s change was placed at the destination',
  AMBIGUOUS: 'ambiguous: the name matches more than one declaration; nothing to translate unless '
    + 'a candidate carries the other side\'s change',
  UNRESOLVABLE: 'unresolvable: preparation could not place the other side\'s change',
}
const DEST_ICONS = { 'prepared-patch': '▤', hand: '✎', defer: '⏸' }

/**
 * Copy the agent prompt to the clipboard: the browser clipboard first, the textarea trick when it
 * is denied (an insecure origin or a refused permission), and the button's label says copied
 * either way so the reviewer knows the text left the page.
 */
function copyPrompt(text, done) {
  if (!text) return
  const fallback = () => {
    const area = document.createElement('textarea')
    area.value = text
    document.body.appendChild(area)
    area.select()
    try {
      document.execCommand('copy')
    } catch {
      // the clipboard is denied twice over: the text stays on the page for the reviewer to select
    }
    area.remove()
    done()
  }
  try {
    navigator.clipboard?.writeText(text).then(done, fallback)
  } catch {
    fallback()
  }
}

/**
 * The moves view: the move map's triage as a tree - destination classes as parents, the members
 * that landed there as children - with the selected member's three readings beside it as real
 * line diffs, each scoped to the member: what the other side changed inside it (merge base to
 * theirs), where it lands (the destination as ours carries it, with the prepared text diffed in
 * when preparation placed it), and what our side's move did to it (merge base to ours). The
 * diffs are converted to the move: both sides are the member's own text in its two copies, so the
 * change reads as what happens to the moved method and not as a whole file's noise. The collapse
 * option folds long unchanged runs to their edges with a count.
 *
 * <p>The facts are the report's `mergePrep` key and nothing else: each member's window in the
 * destination and the old home, the base's own copy of the member text, and the prepared text.
 * The rules - which members are unchanged, how the tree groups, what a decision defaults to, how
 * a diff is cut and folded - live in moves.js.</p>
 *
 * <p>The selection and the filters are local signals: this view is mounted once and hidden with
 * the others, so nothing outlives it, and the tree/pane rebuilds on a selection are one list and
 * three diff stacks - no editor lifecycle to leak.</p>
 */
export function MovesView() {
  const prep = report.mergePrep
  const entries = prep?.preparations ?? []
  // A deep link (?move=<key>, the moveKey spelling) opens on that member; without one the view
  // opens on the first member that needs attention: the question the moves view exists for is
  // "which of these were left alone and which need me", so that one is on screen when the tab
  // opens. Null when nothing needs attention.
  const linked = new URL(location.href).searchParams.get('move')
  const firstNeedingEyes = entries.find(needsEyes)
  const initialKey = entries.some((entry) => moveKey(entry) === linked) ? linked
    : firstNeedingEyes ? moveKey(firstNeedingEyes) : null
  const $selectedKey = signal(initialKey)
  // On by default: the triage shows the members with something to translate, and the quiet ones
  // - nothing to translate, including ambiguous names whose candidates were left alone - wait
  // behind this checkbox instead of competing for attention.
  const $hideIdle = signal(true)
  const $collapse = signal(true)
  const $diffOverrides = signal({})
  // The inventory gallery opens from the toolbar, or from a link (?diffrules): the rules are the
  // page's contract for how a change reads, so a link that shows them is a shareable answer.
  const $gallery = signal(new URL(location.href).searchParams.has('diffrules'))
  // The layout picker is shared with the detail bar and writes a plain store variable, so the
  // buttons bump this: the panes and the editor set re-gate on it and the set's hosts repaint.
  const $layoutGen = signal(0)
  const $copied = signal(false)
  // The toolbar's own generation: the renderer / dimming / align labels re-read the registry
  // through it, the same imperative shape the detail bar uses.
  const $toolGen = signal(0)
  // The per-change override on the ribbon: the key is the pane title plus the run's head line,
  // the value the reading the reviewer chose for this change alone; null drops the override.
  const setOverride = (key, next) => {
    const current = { ...$diffOverrides() }
    if (next == null) {
      delete current[key]
    } else {
      current[key] = next
    }
    $diffOverrides(current)
  }
  if (!entries.length) {
    return (
      <div class="movesview">
        <h1>moved methods</h1>
        <div class="note">
          no preparation run for this repository: the moves view reads the manifest MovePrepTool
          wrote to <code>.jcodebuddy/merge-prep.json</code> before kickoff, and this report carries
          no <code>mergePrep</code> key. Run the preparation, re-analyze, and the triage appears
          here.
        </div>
      </div>
    )
  }
  const counts = moveCounts(entries)
  const pairs = movePairs(entries)

  const $tree = $C(() => {
    const selected = $selectedKey()
    const hide = $hideIdle()
    return groups(entries).map((group) => {
      const rows = group.entries.filter((entry) => !(hide && nothingToTranslate(entry)))
      return (
        <div class="movegroup">
          <div class="movegrouphead">
            <code>{group.to}</code>
            <span class="note">
              {' '}{group.entries.length} member(s) · {group.idle} with nothing to translate ·{' '}
              <b>{group.attention}</b> need attention
            </span>
          </div>
          {rows.map((entry) => {
            const key = moveKey(entry)
            const decision = effectiveDecision(entry, $moveDecisions())
            return (
              <div
                class={`moverow${selected === key ? ' sel' : ''}`}
                onclick={() => $selectedKey(selected === key ? null : key)}
              >
                <span
                  class={`movestatus ${entry.status === 'PREPARED' ? 'ok' : 'bad'}`}
                  title={STATUS_HINTS[entry.status] ?? entry.status}
                >
                  {STATUS_ICONS[entry.status] ?? '?'}
                </span>
                <span class="movename">{entry.name ?? '(file entry)'}</span>
                <span
                  class="moveicons"
                  title={
                    `${decision.confirmed ? 'confirmed: must not return to the source class' : 'not confirmed yet'}`
                    + ` · destination: ${DESTINATION_LABELS[decision.destination]}`
                  }
                >
                  {decision.confirmed ? '☑' : '☐'} {DEST_ICONS[decision.destination] ?? '?'}
                </span>
              </div>
            )
          })}
        </div>
      )
    })
  })

  const $panes = $C(() => {
    const key = $selectedKey()
    const entry = key === null
      ? null
      : entries.find((candidate) => moveKey(candidate) === key) ?? null
    if (!entry) {
      return (
        <div class="note">
          pick a member in the tree: its three readings appear here as line diffs - what the other
          side changed inside the member, where it lands, and what our side's move did to it.
        </div>
      )
    }
    const decision = effectiveDecision(entry, $moveDecisions())
    const key2 = moveKey(entry)
    const collapse = $collapse()
    $layoutGen()
    const layout = detailLayout
    // The agent prompt: for an ambiguous name one per candidate declaration (each candidate's own
    // base and theirs text), for any other entry with incoming knowledge the member's own.
    const prompt = (entry.candidates?.length ?? 0) > 0
      ? null
      : agentPromptFor(prep, entry)
    // The member's own text in each copy it is read in: the destination window (ours), the old
    // home window (theirs), the base's copy, and the prepared text. Every diff below is between
    // two of these - the member against itself across the move - which is what converts the
    // diffs to what actually happens to the moved method.
    const baseLines = splitOf(entry.baseMember)
    const destLines = splitOf(prep.oursSources?.[entry.to])
    const srcLines = splitOf(prep.theirsSources?.[entry.from])
    const preparedLines = entry.preparedDest ? splitOf(entry.preparedDest) : null
    const destWin = windowOf(entry.destLine, entry.destLines, destLines?.length ?? 0)
    const srcWin = windowOf(entry.srcLine, entry.srcLines, srcLines?.length ?? 0)
    const oursMember = destWin && destLines
      ? destLines.slice(destWin[0], destWin[0] + destWin[1])
      : null
    const theirsMember = srcWin && srcLines
      ? srcLines.slice(srcWin[0], srcWin[0] + srcWin[1])
      : null
    const theirChangeOps = baseLines && theirsMember ? lineDiff(baseLines, theirsMember) : null
    const ourMoveOps = baseLines && oursMember ? lineDiff(baseLines, oursMember) : null
    const appliedOps = oursMember && preparedLines ? lineDiff(oursMember, preparedLines) : null
    const noBase = 'the merge base carries no copy of this member (or the entry was never placed)'
    const noTheirs = 'the other side does not carry the old home (it removed the member), '
      + 'or the file is not in the manifest'
    const noOurs = 'the destination file is not in the manifest sources, or the entry has no window'
    return (
      <div class="movesdetail">
        <div class="moveshead2">
          <span
            class={`movestatus ${entry.status === 'PREPARED' ? 'ok' : 'bad'}`}
            title={STATUS_HINTS[entry.status] ?? entry.status}
          >
            {STATUS_ICONS[entry.status] ?? '?'}
          </span>
          <code>{entry.name ?? '(file entry)'}</code>
          <span class="note">
            {' '}{entry.kind} · <code>{entry.from}</code> → <code>{entry.to}</code>
            {(entry.theirChangeRanges ?? 0) > 0
              ? ` · the other side changed ${entry.theirChangeRanges} range(s) inside it`
              : ' · the other side changed nothing inside it'}
            {entry.destLine != null
              ? ` · member window: ${entry.to} lines ${entry.destLine + 1}`
                + `-${entry.destLine + (entry.destLines ?? 0)}`
              : ''}
            {entry.srcLine != null
              ? `, ${entry.from} lines ${entry.srcLine + 1}`
                + `-${entry.srcLine + (entry.srcLines ?? 0)}`
              : ''}
          </span>
        </div>
        <div class="note" x-if={entry.reason}>{entry.status}: {entry.reason}</div>
        <div class="movesstrip">
          <label class="moveconfirm">
            <input
              type="checkbox"
              checked={decision.confirmed}
              onchange={(event) => setMoveDecision(key2, 'confirmed', event.target.checked)}
            />
            {' '}must not return to <code>{entry.from}</code>
          </label>
          <div class="movedest">
            {DESTINATIONS.filter((dest) =>
              dest === 'prepared-patch' ? Boolean(entry.patch)
                : dest === 'hand' ? hasIncoming(entry)
                  : true,
            ).map((dest) => (
              <label>
                <input
                  type="radio"
                  name={`dest-${key2}`}
                  checked={decision.destination === dest}
                  onchange={() => setMoveDecision(key2, 'destination', dest)}
                />
                {' '}{destinationLabel(dest, entry)}
              </label>
            ))}
          </div>
          <button
            type="button"
            class="movesprompt"
            x-if={prompt}
            title="copy a prompt an agent can work from: the member, its base and their text, and the instruction to port by meaning"
            onclick={() => copyPrompt(prompt, () => {
              $copied(true)
              setTimeout(() => $copied(false), 1600)
            })}
          >
            {$copied() ? 'copied' : 'copy agent prompt'}
          </button>
        </div>
        {(destWin && layout !== 'diff') ? null : (
          <div class="movediffs">
            {(entry.candidates?.length ?? 0) > 0 ? entry.candidates.map((candidate, index) => (
              <div class="movescandidate" key={index}>
                <div class="movescandidatehead">
                  <code>{candidate.display}</code>
                  <span class="note">
                    {(candidate.theirChangeRanges ?? 0) > 0
                      ? `the other side changed ${candidate.theirChangeRanges} range(s) inside it`
                      : 'the other side changed nothing inside it'}
                  </span>
                  <button
                    type="button"
                    class="movesprompt"
                    onclick={() => copyPrompt(agentPromptFor(prep, entry, candidate), () => {
                      $copied(true)
                      setTimeout(() => $copied(false), 1600)
                    })}
                  >
                    {$copied() ? 'copied' : 'copy agent prompt'}
                  </button>
                </div>
                {/* One pane per measured fact: the incoming change when there is one, the move's
                    product when the move changed it, and - when neither side touched it - one
                    sentence saying so instead of a screen of identical rows. */}
                {(candidate.theirChangeRanges ?? 0) > 0 ? (
                  <DiffPane
                    title="what the other side changed inside this declaration"
                    aLabel={`merge base, ${entry.from}`}
                    bLabel={`${entry.from}, theirs`}
                    ops={lineDiff(splitOf(candidate.baseMember), splitOf(candidate.theirsMember))}
                    collapse={collapse}
                    overrides={$diffOverrides} onOverride={setOverride}
                    note={!candidate.baseMember ? noBase
                      : !candidate.theirsMember ? noTheirs : null}
                  />
                ) : null}
                {(candidate.destChangeRanges ?? 0) > 0 ? (
                  <DiffPane
                    title="what our side's move did to this declaration"
                    aLabel={`merge base, ${entry.from}`}
                    bLabel={`${entry.to}, ours`}
                    ops={lineDiff(splitOf(candidate.baseMember), splitOf(candidate.destMember))}
                    collapse={collapse}
                    overrides={$diffOverrides} onOverride={setOverride}
                    note={!candidate.baseMember ? noBase
                      : !candidate.destMember
                        ? 'our side does not carry this declaration at the destination'
                        : null}
                  />
                ) : null}
                {(candidate.theirChangeRanges ?? 0) === 0
                  && (candidate.destChangeRanges ?? 0) === 0 ? (
                  <div class="note">
                    the other side changed nothing inside it, and our side carried it verbatim
                    {candidate.destLine != null
                      ? ` to ${entry.to} lines ${candidate.destLine + 1}-${candidate.destLine + (candidate.destLines ?? 0)}`
                      : ` to ${entry.to}`}
                    : there is nothing to port here - the confirmation and leaving the destination
                    alone are the whole decision.
                  </div>
                ) : null}
              </div>
            )) : (
            <DiffPane
              title="what the other side changed inside the member"
              aLabel={`merge base, ${entry.from}`}
              bLabel={`${entry.from}, theirs`}
              ops={theirChangeOps}
              collapse={collapse}
              overrides={$diffOverrides} onOverride={setOverride}
              note={!baseLines ? noBase : !theirsMember ? noTheirs : null}
            />
            )}
            {(entry.candidates?.length ?? 0) === 0 ? (<>
            {appliedOps ? (
              <DiffPane
                title="the other side's change placed at the destination"
                aLabel={`${entry.to}, ours`}
                bLabel={`${entry.to}, prepared`}
                ops={appliedOps}
                collapse={collapse}
                overrides={$diffOverrides} onOverride={setOverride}
              />
            ) : (
              <DiffPane
                title="where it lands: the member at its destination"
                aLabel={`${entry.to}, ours`}
                bLabel={null}
                ops={null}
                plain={oursMember}
                note={oursMember
                  ? 'preparation placed nothing for this member: port the change above by hand onto this text'
                  : noOurs}
              />
            )}
            <DiffPane
              title="what our side's move did to the member"
              aLabel={`merge base, ${entry.from}`}
              bLabel={`${entry.to}, ours`}
              ops={ourMoveOps}
              collapse={collapse}
              overrides={$diffOverrides} onOverride={setOverride}
              note={!baseLines ? noBase : !oursMember ? noOurs : null}
            />
            </>) : null}
          </div>
        )}
        {/* The commits on their side that changed it, newest first: a change arrived in steps reads
            as steps, and an empty list is itself the answer to "did they change it?". Each pane is
            the commit's own change: their branch before the commit on one side, their branch at the
            commit on the other - the labels say before and after, because `hash^` against `hash`
            reads as the same commit compared to itself. */}
        <div class="moveshistory">
          <div class="historyhead">
            their side's commits that changed it
            {(entry.theirsHistory ?? []).length
              ? ` · ${(entry.theirsHistory ?? []).length} commit(s) between the merge base and their branch`
              : ''}
          </div>
          {(entry.theirsHistory ?? []).length ? (entry.theirsHistory ?? []).map((commit) => (
            <div class="historycommit" key={commit.commit}>
              <div class="historycommithead">
                <code>{commit.commit.slice(0, 7)}</code>
                <span class="note">{commit.when} · {commit.subject}</span>
              </div>
              {(commit.changes ?? []).map((change, index) => (
                <DiffPane
                  key={index}
                  title={change.display ? `inside ${change.display}` : 'the member'}
                  aLabel={`their side before ${commit.commit.slice(0, 7)}`}
                  bLabel={`their side after ${commit.commit.slice(0, 7)}`}
                  ops={change.ops ?? null}
                  collapse={collapse}
                  overrides={$diffOverrides} onOverride={setOverride}
                  note={change.ops
                    ? null
                    : 'this commit\'s change to it is too large to diff per line'}
                />
              ))}
            </div>
          )) : (
            <div class="note">
              no commit on their side changed {entry.candidates?.length
                ? 'any declaration the name matches'
                : 'this member'} between the merge base and their branch
              {(entry.theirChangeRanges ?? 0) > 0
                ? ''
                : ' - the other side left it alone'}
            </div>
          )}
        </div>
      </div>
    )
  })

  // The editor set: the regular diff's three panes over the selected member, mounted per member
  // (the key) and only when the entry carries a window to focus - an entry without one falls back
  // to the diff stack above. A computed over the selection ONLY: a decision change must not
  // re-mount the editors.
  const $editorSlot = $C(() => {
    const key = $selectedKey()
    const entry = key === null
      ? null
      : entries.find((candidate) => moveKey(candidate) === key) ?? null
    if (!entry) {
      return null
    }
    // The layout picker can switch the view to the single diff column, which replaces the editor
    // set with the diff stack; the generation read makes this re-run on every switch, and the
    // picker inside the set bumps the same generation when it paints.
    $layoutGen()
    if (detailLayout === 'diff') {
      return null
    }
    const destLines = splitOf(prep.oursSources?.[entry.to])
    if (!windowOf(entry.destLine, entry.destLines, destLines?.length ?? 0)) {
      return null
    }
    return <MovesEditorSet key={key} entry={entry} prep={prep} />
  })

  const confirmAllPrepared = () => {
    const next = { ...$moveDecisions() }
    for (const entry of entries) {
      if (entry.status === 'PREPARED') {
        const key = moveKey(entry)
        next[key] = { ...next[key], confirmed: true }
      }
    }
    $moveDecisions(next)
  }
  // The list's width is the reviewer's: one drag handle between the list and the diff panes, its
  // width kept in this page's storage so the next visit opens with the split they left.
  const onSplitterDown = (event) => {
    event.preventDefault()
    const body = event.currentTarget.parentElement
    const move = (moveEvent) => {
      const rect = body.getBoundingClientRect()
      const width = Math.max(MIN_TREE_WIDTH, Math.min(
        moveEvent.clientX - rect.left, rect.width - MIN_EDITOR_WIDTH))
      body.style.setProperty(TREE_WIDTH_VARIABLE, `${Math.round(width)}px`)
    }
    const up = () => {
      document.removeEventListener('mousemove', move)
      document.removeEventListener('mouseup', up)
      try {
        globalThis.localStorage?.setItem(TREE_WIDTH_KEY,
          body.style.getPropertyValue(TREE_WIDTH_VARIABLE))
      } catch {
        // storage denied: the split stays for this visit only
      }
    }
    document.addEventListener('mousemove', move)
    document.addEventListener('mouseup', up)
  }
  return (
    <div class="movesview">
      <h1>
        moved methods{' '}
        <span class="badge">{counts.total} declared by the move map</span>
      </h1>
      <div class="cardmeta">
        {pairs.map((pair) => <span><code>{pair}</code>{' · '}</span>)}
      </div>
      <div class="cardmeta">
        {counts.byStatus.PREPARED ?? 0} prepared · {counts.byStatus.AMBIGUOUS ?? 0} ambiguous ·{' '}
        {counts.byStatus.UNRESOLVABLE ?? 0} unresolvable · <b>{counts.changed}</b> changed by the
        other side · {counts.withPatch} with a patch · <b>{counts.idle}</b> with nothing to
        translate
      </div>
      <div class="note">
        the block-level accept on the detail view removes every moved member from the source class
        in one action; these confirmations are the record of which ones you verified, and refusing
        one means hand-editing the source file. <code>hand</code> entries are listed for manual
        porting; <code>prepared-patch</code> entries are written at the destination by Apply to
        files.
      </div>
      <div class="movesactions">
        <button onclick={confirmAllPrepared}>confirm all prepared</button>
        <button onclick={() => $moveDecisions({})}>reset to defaults</button>
        <label class="moveconfirm">
          <input
            type="checkbox"
            checked={$hideIdle()}
            onchange={(event) => $hideIdle(event.target.checked)}
          />
          {' '}hide entries with nothing to translate
        </label>
        <label class="moveconfirm" title="fold long unchanged runs in the diffs to their edges, with a count">
          <input
            type="checkbox"
            checked={$collapse()}
            onchange={(event) => $collapse(event.target.checked)}
          />
          {' '}collapse unchanged lines
        </label>
      </div>
      <div
        class="movesbody"
        oncreate={(el) => {
          try {
            const stored = globalThis.localStorage?.getItem(TREE_WIDTH_KEY)
            if (stored) {
              el.style.setProperty(TREE_WIDTH_VARIABLE, stored)
            }
          } catch {
            // storage denied: the default width stands
          }
        }}
      >
        <div class="movestree">{$tree}</div>
        <div
          class="movesplitter"
          title="drag to change the list's width"
          onmousedown={onSplitterDown}
        />
        <div class="movesright">
          {/* The regular diff's own controls, above both readings: the layout picker the detail
              bar carries (columns / rows / grid / diff), and the three toggles over the mounted
              editors. They live here, not inside the editor set, because the set is not always
              mounted - an ambiguous or unresolvable entry has no window to focus, and its
              controls must not disappear with it. */}
          <div class="movesbartool">
            <span class="layout-picker" role="group" aria-label="editor layout">
              {LAYOUTS.map((name) => (
                <button
                  type="button"
                  class={`layout-btn${detailLayout === name ? ' active' : ''}`}
                  data-layout={name}
                  title={name}
                  aria-pressed={detailLayout === name ? 'true' : 'false'}
                  onclick={() => {
                    applyLayout(name)
                    $layoutGen($layoutGen() + 1)
                    $toolGen($toolGen() + 1)
                  }}
                  oncreate={(el) => { el.innerHTML = LAYOUT_ICONS[name] }}
                />
              ))}
            </span>
            <button
              onclick={() => {
                setRenderMode(currentRenderMode() === 'canvas' ? 'dom' : 'canvas')
                $toolGen($toolGen() + 1)
              }}
            >
              renderer: {$C(() => {
                $toolGen()
                return currentRenderMode()
              })}
            </button>
            <button
              onclick={() => {
                setDimming(!currentDimming())
                $toolGen($toolGen() + 1)
              }}
            >
              dimming: {$C(() => {
                $toolGen()
                return currentDimming() ? 'on' : 'off'
              })}
            </button>
            <button
              onclick={() => {
                setAlignment(!currentAlignment())
                $toolGen($toolGen() + 1)
              }}
            >
              align: {$C(() => {
                $toolGen()
                return currentAlignment() ? 'on' : 'off'
              })}
            </button>
            <button
              onclick={() => {
                $gallery(!$gallery())
                $toolGen($toolGen() + 1)
              }}
              title="the inventory of reading rules: each scenario, its default, and the two readings of it"
            >
              diff rules
            </button>
          </div>
          {$panes}{$editorSlot}
        </div>
      </div>
      {$gallery() ? <DiffGallery onClose={() => $gallery(false)} /> : null}
    </div>
  )
}

/** The source's lines, or null when the manifest carries no copy of that path. CRLF ends on \r:
 *  the rows must not carry it into the text column. */
function splitOf(text) {
  return text == null ? null : String(text).split(/\r?\n/)
}

/** The member's window clamped to the file, or null when the facts do not name it. */
function windowOf(start, count, total) {
  if (start == null || count == null || !total) {
    return null
  }
  const safeStart = Math.max(0, Math.min(start, total))
  const safeCount = Math.max(0, Math.min(count, total - safeStart))
  return [safeStart, safeCount]
}
