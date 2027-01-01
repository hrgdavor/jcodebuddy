import { subscribe } from '@jsx6/signal'
import { blocksOf } from '../blocks.js'
import {
  CLEAN_NO_CHANGES_NOTE,
  CONFLICT_NO_CHANGES_NOTE,
  changesFor,
  hunkCardId,
  hunkLabel,
  hunkLines,
} from '../changes.js'
import { CLASS_LABELS, classCounts } from '../classes.js'
import { creditLabel, isActionable } from '../decisions.js'
import { entryClass } from '../jumpMenu.js'
import { changeSuffixes } from '../status.js'
import { hunkEntryFor, jumpEntries } from '../sourcePanes.js'
import {
  currentAlignment,
  currentDimming,
  currentRenderMode,
  setAlignment,
  setDimming,
  setRenderMode,
  setScrollLayout,
} from '../codeEditor.js'
import { DEFAULT_LAYOUT, LAYOUTS, normalizeLayout, setClass } from '../views.js'
import {
  $accepted,
  $change,
  $rejected,
  closeJumpDrop,
  detailLayout,
  exampleMode,
  layoutGen,
  setDetailLayout,
  toggleJumpDrop,
} from '../store.js'
import { CLASS_HINTS } from './classHints.js'
import { Actions, BlockActions, ParamAddPanel } from './CardActions.jsx'
import { attachSectionSlot, EditorSet, SelectionEditorSet } from './EditorSets.jsx'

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
      <div class="striptitle" x-if={Boolean(title)}>{title}</div>
      <div x-if={changes.length > 0}>
        {changes.map((change, index) => (
          <Hunk
            key={`${change.kind}-${index}`}
            change={change}
            filePath={file.filePath}
            index={index}
            onPick={onPick}
            selected={hunkCardId(file.filePath, index) === selectedId}
          />
        ))}
      </div>
      <div class="note" x-if={changes.length === 0}>{emptyNote}</div>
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
export function FileSection({ file }) {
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
      <div class="panes panes-diff layout-diff" id="diff-body" x-if={isDiff}>
          <ChangesStrip
            file={file}
            title={title}
            emptyNote={emptyNote}
            onPick={pickHunk}
            selectedId={entry?.id ?? null}
          />
      </div>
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
export function FileShell({ file, section }) {
  const sources = file?.sources
  const hasSources = Boolean(sources) && (typeof sources?.ours === 'string' || typeof sources?.theirs === 'string')
  return (
    <div class="file detail-stretch">
      {/* Both editor frames are stable nodes with the choice made by `x-if`: a sourced file keeps
          its fixed frame, the legacy shape rebuilds per selection (the docstring above). */}
      <EditorSet x-if={hasSources} file={file} />
      <SelectionEditorSet x-if={!hasSources} file={file} entry={$change()} />
      <div class="section-slot" oncreate={(el) => attachSectionSlot(el, section)} />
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
  // The three "nothing to say" answers are empty child lists, never `null`: jsx6 constructs
  // function components (`new tag(...)`), and a constructor answering null yields `this`, an
  // empty object the insert path stringifies as "[object Object]" text (ParamAddPanel's note).
  if (!entry) return []
  const filePath = file.filePath
  if (entry.selKind === 'block') {
    const block = blocksOf(file)[entry.index] ?? null
    if (!block) return []
    if (exampleMode) {
      return (
        <div class="actionbar" id="action-bar">
          {block.entries.map(({ resolution, conflict }) => (
            <>
              <div class="cardmeta">
                {resolution.type}
                {resolution.kind ? ` · ${resolution.kind}` : ''}
                {resolution.region ? ` · lines ${resolution.region.startLine}–${resolution.region.endLine}` : ''}
                {creditLabel(resolution.resolvedBy) ? ` · ${creditLabel(resolution.resolvedBy)}` : ''}
                {resolution.explanation ? ` — ${resolution.explanation}` : ''}
              </div>
              <div class="note" x-if={resolution.evidence?.length}>
                Evidence: {resolution.evidence.join('; ')}
              </div>
              <div class="note blocked" x-if={resolution.diagnostics?.length}>
                Diagnostics: {resolution.diagnostics.join('; ')}
              </div>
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
            <ul class="warnings" x-if={resolution.warnings?.length}>
              {resolution.warnings.map((warning) => (
                <li key={warning}>{warning}</li>
              ))}
            </ul>
            {/* What this answer also touches outside its own block - a renumbered role sequence
                saying it set the sibling COUNT and which ordinals moved - said on the card, so
                the blast radius of a decision is read where the decision is taken. The export
                carries the same effects with the accepted answer (decisions.js). */}
            <div class="note" x-if={resolution.effects?.length}>
              Also affects other blocks: {resolution.effects.map((effect) => effect.description).join(' · ')}
            </div>
            <Actions x-if={isActionable(resolution)} filePath={filePath} resolution={resolution} conflict={conflict} />
            <ParamAddPanel conflict={conflict} />
          </div>
        ))}
      </div>
    )
  }
  if (entry.selKind === 'leftover') {
    const leftover = (file.leftoverBlocks ?? [])[entry.index] ?? null
    if (!leftover) return []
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

export function DetailBar({ file }) {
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
    // detailLayout is store-owned: the import binding is read-only, so the write goes through
    // the store's setter (store.js).
    setDetailLayout(next)
    // The horizontal sync's grid exception reads the layout at scroll time: write it through so
    // the rule moves with the picker (codeEditor.setScrollLayout).
    setScrollLayout(next)
    if ((prev === 'diff') !== (next === 'diff')) {
      // Across the boundary the editor set HIDES — it is never deleted: the editors stay
      // mounted with their documents and scroll positions (FileShell's docstring, and the
      // ask of 2026-12-25 — a toggle must not re-create the views). The section re-evaluates
      // (the strip appears or goes, the action bar stays). Nothing unmounts, so no prune pass
      // runs here — the old deletion's cleanup went with the deletion.
      // Both editor frames exist as stable nodes and `x-if` hides the one that does not apply, so
      // the display pass moves EVERY mounted set: the hidden one stays hidden by its attribute,
      // the visible one carries the boundary's display.
      for (const el of document.querySelectorAll('.panes.editor-set')) {
        el.style.display = next === 'diff' ? 'none' : ''
      }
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
      <span
          class="jumpdrop"
          x-if={entries.length > 0}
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
    </span>
  )
}
