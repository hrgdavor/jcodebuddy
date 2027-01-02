/**
 * The editor set's layout controls: the one picker both the detail bar and the moves view carry,
 * so a layout means the same thing on both pages and one writer moves it.
 *
 * <p>{@code detailLayout} is a plain store variable (a pane-to-pane switch must not rebuild the
 * top bar), so the buttons' active state moves by hand here, like the rest of the bar: the picker
 * markup carries the same classes in both places and this function repaints every one of them.</p>
 */
import { setScrollLayout } from './codeEditor.js'
import { DEFAULT_LAYOUT, normalizeLayout, setClass } from './views.js'
import { detailLayout, layoutGen, setDetailLayout } from './store.js'

/**
 * The picker's icons, one per layout, as static SVG markup set through `oncreate`: stroke
 * `currentColor` so the active button's colour carries into the icon, 16px boxes that read at
 * the bar's height. Each mirrors its layout: columns = three vertical bars, rows = three
 * horizontal bars, grid = ours and theirs side by side over the full-width result, diff = the
 * two panes with a removed line on one side and an added one on the other.
 */
export const LAYOUT_ICONS = {
  columns: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2.5" width="3.2" height="11" rx="0.8"/><rect x="6.4" y="2.5" width="3.2" height="11" rx="0.8"/><rect x="10.8" y="2.5" width="3.2" height="11" rx="0.8"/></svg>',
  rows: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2" width="12" height="3.2" rx="0.8"/><rect x="2" y="6.4" width="12" height="3.2" rx="0.8"/><rect x="2" y="10.8" width="12" height="3.2" rx="0.8"/></svg>',
  grid: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2" y="2" width="5.4" height="4.8" rx="0.8"/><rect x="8.6" y="2" width="5.4" height="4.8" rx="0.8"/><rect x="2" y="8.6" width="12" height="5.4" rx="0.8"/></svg>',
  diff: '<svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"><rect x="1.8" y="2" width="5.4" height="12" rx="0.9"/><rect x="8.8" y="2" width="5.4" height="12" rx="0.9"/><path d="M3.4 6.2h2.2M10.2 6.2h2.2M11.3 5.1v2.2"/></svg>',
}

/**
 * Move the editor set's layout: the one writer of {@code detailLayout} and of the scroll sync's
 * layout reading, hiding every mounted editor set across the diff boundary and repainting the
 * mounted pane containers pane-to-pane. Editors stay mounted across the boundary (a toggle must
 * not re-create the views); only their boxes change shape, and the buttons' active state moves
 * here by hand because the variable nothing re-renders from.
 */
export function applyLayout(value) {
  const next = normalizeLayout(value) ?? DEFAULT_LAYOUT
  const prev = detailLayout
  if (prev === next) return
  setDetailLayout(next)
  setScrollLayout(next)
  if ((prev === 'diff') !== (next === 'diff')) {
    for (const el of document.querySelectorAll('.panes.editor-set')) {
      el.style.display = next === 'diff' ? 'none' : ''
    }
    layoutGen(layoutGen() + 1)
  } else {
    // The class must carry the set's pane count exactly as the set's own render computes it
    // (`two` for a two-pane set): repainting with the bare layout class dropped `two`.
    for (const el of document.querySelectorAll('.panes-body')) {
      el.className = setClass(next, el.querySelectorAll('.pane').length)
    }
  }
  for (const btn of document.querySelectorAll('.layout-picker .layout-btn')) {
    const active = btn.dataset.layout === next
    btn.classList.toggle('active', active)
    btn.setAttribute('aria-pressed', active ? 'true' : 'false')
  }
}