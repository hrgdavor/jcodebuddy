import { setClass } from '../views.js'
import { detailLayout } from '../store.js'
import { mountCodeEditor } from '../codeEditor.js'
import { movesPaneModel } from '../movesPanes.js'

/**
 * The moves view's editor set: the regular diff's three panes (ours | result | theirs) over the
 * selected member, mounted through the same codeEditor machinery the detail view uses - dimming
 * outside the member's window, the member-scoped diffs as change ranges with gutter marks, scroll
 * sync and line alignment across the set - plus the regular diff's own controls (renderer,
 * dimming, alignment) in the bar above.
 *
 * <p>The set mounts per selected member (the caller keys it by the member): the three documents
 * differ per member, and a row click is a deliberate jump, not a hunk step - the in-place repaint
 * the detail set exists for serves jumps WITHIN a file's changes, which this set does not have.
 * The hosts' frame is static JSX, never a loop: the model always computes three panes.</p>
 *
 * <p>The controls are NOT here: the regular diff's layout picker and its three toggles live in
 * the moves view's own bar ({@link MovesView}), because the set is not always mounted - an
 * ambiguous or unresolvable entry has no window to focus, and its controls must not disappear
 * with it.</p>
 */
export function MovesEditorSet({ entry, prep }) {
  const model = movesPaneModel(entry, prep)
  const group = `moves-set::${entry?.kind ?? ''}::${entry?.name ?? ''}`
  const paneArgs = (pane) => {
    const index = model.panes.indexOf(pane)
    return {
      doc: pane.doc ?? '',
      readOnly: true,
      dimming: pane.dim,
      changeHighlight: pane.changes ?? null,
      scrollGroup: group,
      paneKey: pane.key,
      fileKey: entry?.to ?? null,
      // The alignment peers: this set's three documents, the LAST pane the anchor the others
      // align against (alignPanes.js), exactly as the detail set passes its own.
      alignment: {
        group,
        index,
        docs: model.panes.map((candidate) => candidate.doc ?? ''),
        insertions: model.panes.map(() => null),
      },
      scrollToLine: pane.scrollLine ?? null,
    }
  }
  const host = (paneKey) => (
    <div class={`pane pane-${paneKey}`}>
      <div class="pane-label">
        {model.panes.find((candidate) => candidate.key === paneKey)?.label ?? paneKey}
      </div>
      <div
        class="editor-host"
        oncreate={(el) => {
          const pane = model.panes.find((candidate) => candidate.key === paneKey)
          if (!pane) return
          queueMicrotask(() => {
            if (!el.isConnected) return
            mountCodeEditor({ parent: el, ...paneArgs(pane) })
          })
        }}
      />
    </div>
  )
  if (!model.panes.length) {
    return (
      <div class="note">
        {model.note ?? 'no panes for this member'}
      </div>
    )
  }
  return (
    <div class="moveseditor">
      <div class="panes editor-set moves-set">
        <div class={setClass(detailLayout, model.panes.length)}>
          {host('ours')}
          {host('result')}
          {host('theirs')}
        </div>
      </div>
    </div>
  )
}
