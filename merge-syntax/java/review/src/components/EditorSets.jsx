import { insert } from '@jsx6/jsx6'
import { subscribe } from '@jsx6/signal'
import { blocksOf } from '../blocks.js'
import { decisionKey, proposedCodeFor } from '../decisions.js'
import {
  getBlockCode,
  lineAtClientYOf,
  mountCodeEditor,
  updateCodeEditor,
} from '../codeEditor.js'
import {
  changeAtLine,
  jumpEntries,
  keyStep,
  selectionModelFor,
  tagIndex,
  wheelStep,
} from '../sourcePanes.js'
import { setClass } from '../views.js'
import { $change, $selected, clearBlocked, detailLayout, setUi, uiOf } from '../store.js'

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
export function attachSectionSlot(el, $section) {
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
 * `detailLayout` (store.js) is read here at creation only; the boundary crossing moves an existing
 * set's display by hand in applyLayout, the same imperative pass that repaints the pane boxes.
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
export function EditorSet(props) {
  const { file } = props
  // The labels are a FILE fact (conflicted vs clean-merged), never a selection fact — the
  // frame's shape does not depend on what is selected.
  const hasConflicts = blocksOf(file).length > 0 || (file.leftoverBlocks ?? []).length > 0
  const oursLabel = hasConflicts ? 'ours (branch 1)' : 'ours (HEAD)'
  const resultLabel = hasConflicts ? 'result' : 'merged result'
  const theirsLabel = hasConflicts ? 'theirs (branch 2)' : 'theirs'
  return (
    // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a prop
    // and puts it on its own root; `?? true` keeps an unconditional use visible.
    <div class="panes editor-set" id="editor-set" x-if={props['x-if'] ?? true} oncreate={hideEditorSetIfDiff}>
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
export function SelectionEditorSet(props) {
  const { file, entry } = props
  const materials = editorMaterials(file, entry)
  const model = materials.model
  // Not `null`: jsx6 constructs function components, and a constructor answering null yields an
  // empty object that renders as "[object Object]" text (see ParamAddPanel's note).
  if (!model.panes.length) return []
  return (
    <div class="panes editor-set" id="editor-set" x-if={props['x-if'] ?? true} oncreate={hideEditorSetIfDiff}>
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
            <div class="note" x-if={pane.doc === ''}>(no text recorded for this side)</div>
          </div>
        ))}
      </div>
    </div>
  )
}
