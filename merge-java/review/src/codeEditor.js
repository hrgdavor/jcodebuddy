/**
 * The page's code editors: CodeMirror 6 with the renderer setup jsxed uses.
 *
 * <p>Mirrors jsxed's `src/editor/createEditorView.js`: the resolved render mode (see
 * `renderMode.js`) decides between the GPU canvas (`@acode.app/canvas-view`) and the DOM
 * `EditorView`, a WebGL2 probe guards the canvas, and any canvas failure — the probe, the import,
 * or the constructor — falls through to the DOM editor silently rather than losing the document.
 * Java highlighting (`@codemirror/lang-java`), line numbers, and the read-only/editable split come
 * from the CodeMirror packages: the two side panes mount read-only, the result pane mounts
 * editable and reports every change through its `onChange`, which is what binds it to the
 * decisions flow's per-card code state.</p>
 *
 * <p><b>Two deviations from jsxed, both forced by this page's constraints.</b> First, canvas-view
 * is a dynamic import inside the canvas branch rather than a top-level one: the published build
 * touches `Element.prototype` at module top level, so a static import throws in any environment
 * without a DOM — and this module must stay importable under `bun test`, where the mount guard is
 * what keeps headless tests away from the DOM. In a browser the import resolves before the
 * constructor runs, and the probe and the fallback are unchanged. Second, jsxed's
 * `CanvasView.jsxedAvailable` stub check has no counterpart here: that marker exists only for
 * jsxed's no-canvas build variant, and this package has no such variant — the probe is the only
 * gate.</p>
 *
 * <p><b>The detail rebuild added two things.</b> Dimming: a pane can be mounted with line-covering
 * decoration ranges (`dimming`, from `sourcePanes.dimRanges`) — the block's lines bright, every
 * other line dimmed — as a StateField that maps its ranges through later edits, so the dimming
 * follows the text. Both renderers show it: the DOM view applies the classes and the page's CSS
 * fades them, and the canvas view reads the same classes through the theme's `classes` map
 * (canvas-view supports colour and background for decorations, not opacity, so a dimmed canvas
 * line is drawn in a muted colour instead of faded). Block tracking: the editable result pane can
 * be mounted with the block's character range (`block`), which an update listener maps through
 * every change, so {@link getBlockCode} reads the block's CURRENT text out of the whole-file
 * document and {@link setBlockCode} splices new code into exactly that range.</p>
 *
 * <p>The mounting is imperative and registry-based, like the rest of this page's interactive
 * parts. `mountCodeEditor` returns at once and instantiates on a microtask, because jsx6's
 * `oncreate` fires before the node is attached to the document; the registry remembers each
 * mount's arguments, so `setRenderMode` can re-create every editor when the reviewer switches
 * renderer — reading each editor's live document first, so a reviewer's edits survive the switch.
 * Entries whose parent has left the document are dropped instead of remounted into nothing.</p>
 */
import { EditorState, Range, StateField } from '@codemirror/state'
// Decoration lives in @codemirror/view (it is a view-side range value), beside EditorView.
import { Decoration, EditorView, keymap, lineNumbers } from '@codemirror/view'
import { java } from '@codemirror/lang-java'
import { defaultKeymap, history, historyKeymap } from '@codemirror/commands'
import { defaultHighlightStyle, syntaxHighlighting } from '@codemirror/language'
// The panes' shared scrollTop (scrollSync.js): the scrolling element is `view.scrollDOM` in both
// renderers, and the sync is pure enough to live in its own tested module.
import { horizontalSyncAllowed, scrollElementOf, syncContributionAllowed, syncScrollLeft, syncScrollTop, SYNC_ECHO_WINDOW_MS } from './scrollSync.js'
import { DEFAULT_LAYOUT } from './views.js'
import {
  EDITOR_RENDER_CANVAS,
  EDITOR_RENDER_DOM,
  normalizeEditorRenderMode,
  resolveEditorRenderMode,
  saveEditorRenderMode,
} from './renderMode.js'

/**
 * The computed style of the element an editor mounts into, or nothing when there is no DOM to
 * ask. jsxed reads its theme and font off the parent the same way; the guard is this page's, so
 * the theme helpers stay callable headless (and testable) where jsxed's are not.
 *
 * @param {HTMLElement} [parent]
 */
function computedStyleOf(parent) {
  if (!parent || typeof globalThis.getComputedStyle !== 'function') return undefined
  try {
    return globalThis.getComputedStyle(parent)
  } catch {
    return undefined
  }
}

/** One CSS custom property off the parent, or the fallback when it is not set (or no DOM). */
function cssVar(parent, name, fallback) {
  const value = computedStyleOf(parent)?.getPropertyValue?.(name)?.trim()
  return value || fallback
}

/**
 * The canvas theme, in jsxed's shape: every colour read off the parent as a custom property with
 * a fallback, so the page's own palette drives the canvas.
 *
 * <p>It is the function form `@acode.app/canvas-view` accepts: it receives the theme the view
 * resolved from its own CSS (the light base, highlight specs included) and overrides the colours
 * this page sets. That is why the highlight specs survive — the canvas colours Java tokens from
 * the same tag list the DOM view's `defaultHighlightStyle` colours them from — and why there is
 * no `highlight` key of this page's own to maintain.</p>
 *
 * @param {HTMLElement} parent
 */
export function canvasTheme(parent) {
  return (base) => ({
    ...base,
    dark: false,
    background: cssVar(parent, '--cm-bg', base?.background ?? '#ffffff'),
    foreground: cssVar(parent, '--cm-fg', base?.foreground ?? '#383a42'),
    gutterBackground: cssVar(parent, '--cm-gutter-bg', base?.gutterBackground ?? '#f5f5f5'),
    gutterForeground: cssVar(parent, '--cm-gutter-fg', base?.gutterForeground ?? '#9d9d9f'),
    gutterBorder: cssVar(parent, '--cm-gutter-border', base?.gutterBorder ?? '#e2e0dc'),
    activeLine: cssVar(parent, '--cm-active-line', base?.activeLine ?? '#f2f6ff'),
    selection: cssVar(parent, '--cm-selection', base?.selection ?? '#c9d8f5'),
    cursor: cssVar(parent, '--cm-caret', base?.cursor ?? '#526fff'),
    // The dimming classes, as canvas decoration styles. canvas-view resolves a decoration's
    // classes through the theme's `classes` map (its DecoState -> CanvasTheme.classStyle), and a
    // class style carries colour and background — not opacity — so the canvas draws a dimmed line
    // in a muted colour (the ~35%-opacity blend of the foreground over the background) instead of
    // fading it, and tints the block's own lines. The DOM view needs none of this: its decoration
    // classes land on the line elements and the page's CSS does the fading.
    classes: {
      ...(base?.classes ?? {}),
      'cm-dimmed': { color: cssVar(parent, '--cm-dimmed', '#a9a9a8') },
      // The active change's blue: the same variable the DOM rules read, so the selection stands
      // out identically in either renderer. The selection's lines carry THIS class ALONE —
      // paneDecorations subtracts the focus ranges out of the change tints, because the canvas
      // merges a line's classes in RangeSet span order, not in the array order (measured
      // 2026-12-25: overlapping tints let the amber win and the active hunk looked like the rest).
      'cm-block-focus': { background: cssVar(parent, '--cm-block-tint', 'rgba(47, 111, 235, 0.18)') },
      // The dimming toggle's off state: every change in the file carries this tint, except the
      // selected change's lines — those carry the blue above instead, the additional highlight.
      // A tint, not an opacity: the canvas carries colour, not fading.
      'cm-change-focus': { background: cssVar(parent, '--cm-change-tint', 'rgba(212, 160, 23, 0.18)') },
    },
  })
}

/**
 * The canvas font, read off the parent as jsxed reads it: the computed font family and size, so
 * the canvas draws in the same face and size the page's code boxes use.
 *
 * @param {HTMLElement} parent
 */
export function canvasFont(parent) {
  const style = computedStyleOf(parent)
  const size = Number.parseFloat(style?.fontSize || '') || 13
  return {
    family: style?.fontFamily || 'monospace',
    size,
  }
}

/**
 * Whether the canvas renderer can be used here: a DOM to make a probe canvas in, a WebGL2
 * implementation to ask for, and a parent to mount into. jsxed's probe, unchanged — including
 * releasing the probe context immediately, so the probe itself costs nothing to keep.
 *
 * @param {HTMLElement} [parent]
 */
export function canUseCanvas(parent) {
  if (typeof globalThis.document === 'undefined') return false
  if (typeof globalThis.WebGL2RenderingContext === 'undefined') return false
  try {
    const probe = globalThis.document.createElement('canvas')
    const context = probe.getContext('webgl2')
    if (!context) return false
    context.getExtension('WEBGL_lose_context')?.loseContext?.()
    return Boolean(parent)
  } catch {
    return false
  }
}

/**
 * Which renderer to use for one mount: the canvas only when the resolved mode allows it AND the
 * probe passes; the DOM otherwise. Pure, so the decision is testable without a GPU or a DOM.
 *
 * @param {{ mode: 'canvas'|'dom', canvasOk: boolean }} options
 * @returns {'canvas'|'dom'}
 */
export function pickRenderer({ mode, canvasOk }) {
  return mode !== EDITOR_RENDER_DOM && canvasOk ? EDITOR_RENDER_CANVAS : EDITOR_RENDER_DOM
}

/**
 * The decoration set for one pane's block dimming: the ranges the caller computed (line-covering
 * `{from, to, className}` triples — `sourcePanes.dimRanges` produces them) as mark decorations.
 *
 * <p>Mark decorations over explicit ranges, because both renderers read them the same way: the
 * DOM view puts the class on the spans the range covers, and canvas-view's DecoState reads the
 * same ranges through the `EditorView.decorations` facet. Ranges that are not sane (inverted,
 * non-finite, classless) are dropped rather than decorating nothing.</p>
 *
 * @param {Array<{from: number, to: number, className: string}>|null|undefined} dimming
 * @returns {import('@codemirror/state').RangeSet<import('@codemirror/view').Decoration>}
 */
export function dimDecorationSet(dimming) {
  return Decoration.set(
    (dimming ?? [])
      .filter(
        (range) =>
          Number.isFinite(range?.from) &&
          Number.isFinite(range?.to) &&
          range.to >= range.from &&
          typeof range.className === 'string' &&
          range.className.length > 0,
      )
      .map((range) => new Range(range.from, range.to, Decoration.mark({ class: range.className }))),
    true,
  )
}

/**
 * The decoration field for one pane's block dimming: the set {@link dimDecorationSet} builds,
 * mapped through later edits so the dimming follows the text. A StateField because the ranges
 * must survive the document changing: a plain facet value would be read unmapped against the
 * new text.
 *
 * <p>The ranges are computed against the document at mount time. An editor re-created after edits
 * (a renderer switch) reuses them as they are — a visual guide that may sit slightly off in a
 * document the reviewer has since rewritten, never a crash.</p>
 *
 * @param {Array<{from: number, to: number, className: string}>} dimming
 * @returns {import('@codemirror/state').StateField<import('@codemirror/state').RangeSet<import('@codemirror/view').Decoration>>}
 */
function dimField(dimming) {
  const set = dimDecorationSet(dimming)
  return StateField.define({
    create: () => set,
    update: (current, tr) => (tr.docChanged ? current.map(tr.changes) : current),
    provide: (field) => EditorView.decorations.from(field),
  })
}

/**
 * The extensions every editor on this page carries: Java highlighting, line numbers, and the
 * read-only/editable split. NO word wrap (the ask of 2026-12-25): long lines scroll sideways
 * instead of folding, which also makes the line-space scroll metrics exact — one line, one
 * height. Editing commands and history belong to the editable pane only — a read-only side has
 * nothing to undo.
 *
 * <p>Two optional parts serve the detail rebuild. `dimming` is the pane's line-covering decoration
 * ranges (see {@link dimField}). `blockState` is the editable pane's block range as a MUTABLE
 * `{from, to}` object: a listener registered FIRST maps it through every change, so the caller's
 * object always describes the block in the CURRENT document — that is what lets
 * {@link getBlockCode} read the block's text out of the whole-file document after edits.</p>
 *
 * @param {{ readOnly: boolean, onChange?: ((code: string) => void)|null,
 *           dimming?: Array<{from: number, to: number, className: string}>|null,
 *           blockState?: {from: number, to: number}|null }} options
 */
export function editorExtensions({ readOnly, onChange = null, dimming = null, blockState = null }) {
  // Order matters: the block mapper must run before the change handler reads the block's text.
  const listeners = []
  if (blockState) {
    listeners.push(
      EditorView.updateListener.of((update) => {
        if (update.docChanged) {
          blockState.from = update.changes.mapPos(blockState.from, 1)
          blockState.to = update.changes.mapPos(blockState.to, -1)
        }
      }),
    )
  }
  if (onChange) {
    listeners.push(
      EditorView.updateListener.of((update) => {
        if (update.docChanged) onChange(update.state.doc.toString())
      }),
    )
  }
  return [
    java(),
    syntaxHighlighting(defaultHighlightStyle, { fallback: true }),
    lineNumbers(),
    EditorState.readOnly.of(readOnly),
    EditorView.editable.of(!readOnly),
    ...(readOnly
      ? []
      : [history(), keymap.of([...defaultKeymap, ...historyKeymap])]),
    ...(dimming?.length ? [dimField(dimming)] : []),
    ...listeners,
  ]
}

/**
 * The editor state for one pane: its document, and the extensions for whether it is editable.
 * Pure — building a state touches no DOM — so the document and the read-only facet are assertable
 * headless.
 *
 * @param {{ doc?: string, readOnly?: boolean, onChange?: ((code: string) => void)|null,
 *           dimming?: Array<{from: number, to: number, className: string}>|null,
 *           blockState?: {from: number, to: number}|null }} options
 * @returns {import('@codemirror/state').EditorState}
 */
export function editorStateFor({ doc = '', readOnly = false, onChange = null, dimming = null, blockState = null } = {}) {
  return EditorState.create({
    // Normalised here so the state's document and the offsets the model computed (sourcePanes'
    // lineSpanRange normalises too) live in the same line-ending space; CodeMirror would
    // normalise internally anyway, but the decoration ranges must be measured in that space.
    doc: typeof doc === 'string' ? doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : doc,
    extensions: editorExtensions({ readOnly, onChange, dimming, blockState }),
  })
}

// ---------------------------------------------------------------------------
// The mount registry. Module-level and imperative like the page's other interactive state: no
// signal is read inside a subtree the renderer may rebuild, and every editor's arguments live
// here so a renderer switch can re-create it with the same document, read-only flag and change
// handler.
// ---------------------------------------------------------------------------

/** Every live mount, in mount order. */
const mounted = []

/** The mounts the decisions flow pushes code into, keyed by the decision's key. */
const syncEntries = new Map()

/**
 * The mounts whose panes scroll together, keyed by the card's scroll group: every member's
 * scrollDOM listens, and a scroll writes the group's other positions (scrollSync.js). Registered
 * at instantiate — when the view exists, because the listener lives on the view's scroller — and
 * dropped at unmount, so a rebuilt card's old listeners die with its old DOM.
 */
const scrollGroups = new Map()

/**
 * The page's current detail layout, for the horizontal sync's grid exception
 * ({@link horizontalSyncAllowed}): the group's scroll listener reads it at event time, so a
 * layout switch needs no re-registration — the page writes it through {@link setScrollLayout}
 * whenever `detailLayout` moves.
 */
let scrollLayout = DEFAULT_LAYOUT

/** Set the detail layout the horizontal sync rule reads. */
export function setScrollLayout(layout) {
  scrollLayout = layout
}

let nextGen = 0

/** The render mode this page resolved once, set by {@link setRenderMode} or the first read. */
let resolvedMode = null

/**
 * The renderer this page uses, resolved once from the URL and localStorage (see `renderMode.js`)
 * and kept in step by {@link setRenderMode}.
 *
 * @returns {'canvas'|'dom'}
 */
export function currentRenderMode() {
  if (resolvedMode === null) resolvedMode = resolveEditorRenderMode()
  return resolvedMode
}

/**
 * Switch the renderer: normalize the mode, persist it under this page's storage key, and
 * re-create every mounted editor with it. jsxed switches renderer by rebuilding its editor; on a
 * page whose editors are mounted inside rebuildable cards, the registry is what makes the switch
 * reach every pane at once.
 *
 * @param {'canvas'|'dom'} mode
 * @param {Storage|null} [storage] injectable for tests; defaults to `localStorage`
 * @returns {boolean} whether the mode was one of the two
 */
export function setRenderMode(mode, storage = undefined) {
  const normalized = normalizeEditorRenderMode(mode)
  if (!normalized) return false
  resolvedMode = normalized
  saveEditorRenderMode(normalized, storage)
  remountAll()
  return true
}

/** Whether the panes dim the lines around the selection — the top bar's toggle state. */
let dimmingEnabled = true

/**
 * Whether the panes dim the lines around the selection. The toggle's state, ON by default: the
 * dimming is the page's default way of showing what changed, and a reviewer turns it off to read
 * the whole file at full brightness.
 *
 * @returns {boolean}
 */
export function currentDimming() {
  return dimmingEnabled
}

/**
 * The `ranges` with every `cuts` range taken out: a range one cut overlaps is split into the
 * pieces that lie outside the cut, in order; a range the cut covers entirely leaves nothing.
 * Ranges no cut touches pass through unchanged.
 *
 * <p>Why the decorations must not overlap at all: the two renderers compose a line that carries
 * TWO decoration classes differently. The DOM view nests them (the compound CSS paints the inner
 * span), but the canvas view merges them per span in the order `RangeSet.spans` reports the active
 * decorations — the ranges' start order, NOT the array order the page builds them in (measured
 * 2026-12-25: the selection's `cm-block-focus` under a change range lost the merge and the active
 * hunk drew amber like every other one). Subtracting the selection's ranges from the change tints
 * means every line carries exactly ONE class in both renderers, so the selection stands out
 * identically no matter how either renderer composes. Pure, so the split is assertable headless.</p>
 *
 * @param {Array<{from: number, to: number, className: string}>} ranges
 * @param {Array<{from: number, to: number, className?: string}>} cuts
 * @returns {Array<{from: number, to: number, className: string}>}
 */
export function subtractRanges(ranges, cuts) {
  if (!Array.isArray(ranges) || !ranges.length) return []
  if (!Array.isArray(cuts) || !cuts.length) return [...ranges]
  const out = []
  for (const range of ranges) {
    const inside = cuts
      .filter((cut) => cut && cut.from < range.to && range.from < cut.to)
      .sort((a, b) => a.from - b.from)
    if (!inside.length) {
      out.push(range)
      continue
    }
    let cursor = range.from
    for (const cut of inside) {
      if (cut.from > cursor) out.push({ from: cursor, to: cut.from, className: range.className })
      cursor = Math.max(cursor, cut.to)
    }
    if (cursor < range.to) out.push({ from: cursor, to: range.to, className: range.className })
  }
  return out
}

/**
 * The decoration ranges one pane's editor carries under the dimming toggle. ON: the dimmed
 * background PLUS every change in the file (`changeHighlight`, the model's `changes`) — the
 * surroundings fade, but the changes stay visible under their tint. OFF: every change bright with
 * the selection's own `cm-block-focus` ranges on top — the surroundings stay at full brightness,
 * every change stays visible, and the selected change carries the additional highlight.
 *
 * <p>In both states the change tints are SUBTRACTED of the selection's `cm-block-focus` ranges
 * ({@link subtractRanges}): a line under the selection carries the focus class ALONE, never both
 * tints, so the DOM's nested spans and the canvas's span-order merge agree on which class paints
 * it (the docstring of subtractRanges carries the measurement). Pure (the toggle is a parameter
 * defaulting to the module state), so the rule is assertable headless.</p>
 *
 * @param {Array<{from: number, to: number, className: string}>|null|undefined} dimming
 * @param {Array<{from: number, to: number, className: string}>|null|undefined} changeHighlight
 * @param {boolean} [enabled]
 * @returns {Array<{from: number, to: number, className: string}>|null}
 */
export function paneDecorations(dimming, changeHighlight, enabled = dimmingEnabled) {
  const dim = dimming ?? []
  const focus = dim.filter((range) => range?.className === 'cm-block-focus')
  const changes = subtractRanges(Array.isArray(changeHighlight) ? changeHighlight : [], focus)
  const kept = enabled ? [...changes, ...dim] : [...changes, ...focus]
  return kept.length ? kept : null
}

/**
 * Set the dimming toggle and re-create every mounted editor with it — the registry is what makes
 * the switch reach every pane at once, the same pass {@link setRenderMode} uses. The re-creation
 * preserves each pane's scroll position (remountAll keeps the line at the top of the viewport),
 * so toggling dims or brightens WITHOUT moving the view. Editors mounted
 * after the switch read the live state at instantiate, so a pane layout entered later carries it
 * too.
 *
 * @param {boolean} on
 * @returns {boolean} whether the toggle moved
 */
export function setDimming(on) {
  const next = Boolean(on)
  if (next === dimmingEnabled) return false
  dimmingEnabled = next
  remountAll()
  return true
}

/** Take one mount out of the registry and tear its view down. */
function unmount(entry) {
  entry.destroyed = true
  detachScrollSync(entry)
  detachScrollbarDrag(entry)
  if (entry.scrollGroup) {
    const group = scrollGroups.get(entry.scrollGroup)
    if (group) {
      group.delete(entry)
      if (!group.size) scrollGroups.delete(entry.scrollGroup)
    }
  }
  const view = entry.view
  entry.view = null
  entry.renderer = null
  view?.destroy?.()
  const index = mounted.indexOf(entry)
  if (index >= 0) mounted.splice(index, 1)
  if (entry.syncKey && syncEntries.get(entry.syncKey) === entry) syncEntries.delete(entry.syncKey)
}

/** The hit margin (px) around the 4px thumb strips canvas-view draws at the panes' edges. */
const SCROLLBAR_STRIP_PX = 8

/**
 * How far a scrollbar thumb travels along its track, in px — mirroring canvas-view's OWN thumb
 * sizing so a drag matches the drawn indicator 1:1: the thumb is `max(24, box²/content)` long
 * (canvas-view dist: `vSize` for the vertical strip, `hSize` for the horizontal, the horizontal
 * content being the room PLUS the scroll range), and it slides over `box - size`. canvas-view
 * draws the strip as an indicator ONLY — no drag is implemented in the package (0.0.18 ≡ 0.0.19
 * in scroll code, measured by diffing the two dists 2026-12-25) — so the page adds the drag
 * ({@link attachScrollbarDrag}) on top. Pure, so the geometry is assertable headless.
 *
 * @param {number} boxPx the track's length (the viewport's height or the content's room)
 * @param {number} contentPx the content the thumb is sized against (scrollHeightPx, or room +
 *   maxScrollLeft for the horizontal strip)
 * @param {number} maxScroll the range the thumb spans when dragged
 * @returns {number} the thumb's travel in px, 0 when there is nothing to scroll
 */
export function scrollbarThumbTravel(boxPx, contentPx, maxScroll) {
  if (!(maxScroll > 0) || !(boxPx > 0) || !(contentPx > 0)) return 0
  const size = Math.max(24, (boxPx * boxPx) / contentPx)
  return Math.max(1, boxPx - size)
}

/**
 * Make the canvas view's drawn scrollbar DRAGGABLE. canvas-view owns scrolling (a touch/fling/
 * wheel controller behind defined scrollTop/scrollLeft properties) and paints its thumbs as
 * indicators only — mouse input on a strip falls through to its MouseSelection, a TEXT drag (the
 * measured side effect of 2026-12-25: dragging the vertical strip moved scrollLeft by 88px).
 * This attaches a capture-phase pointerdown on the mount's PARENT — capture there fires before
 * the target (scrollDOM) ever sees the event — claims the strips (the right edge for vertical,
 * the bottom edge for horizontal), stopPropagations so canvas-view's own handling never starts,
 * captures the pointer on the parent, and maps the drag 1:1 onto the thumb via
 * {@link scrollbarThumbTravel}: pointer px × range ÷ thumb travel, written through the scroller's
 * defined property — the same write the group's sync makes, so the controller and the group ride
 * it unchanged. The DOM view keeps its native scrollbar; nothing attaches for it.
 *
 * @param {object} entry the mount (view, parent)
 */
function attachScrollbarDrag(entry) {
  const view = entry.view
  const el = scrollElementOf(view)
  const host = entry.parent
  if (!view || !el || !host || typeof host.addEventListener !== 'function') return
  let drag = null
  const onDown = (e) => {
    if (e.pointerType !== 'mouse' || e.button !== 0 || drag) return
    const rect = el.getBoundingClientRect()
    if (typeof rect?.width !== 'number') return
    const x = e.clientX - rect.left
    const y = e.clientY - rect.top
    const vertical = x >= rect.width - SCROLLBAR_STRIP_PX
    const horizontal = !vertical && y >= rect.height - SCROLLBAR_STRIP_PX
    if (!vertical && !horizontal) return
    const maxTop = Number(view.maxScrollTop) || 0
    const maxLeft = Number(view.maxScrollLeft) || 0
    if (vertical && maxTop <= 0) return
    if (!vertical && maxLeft <= 0) return
    // The strip belongs to the drag now: canvas-view's pointer handling on the scrollDOM must
    // never see it (its mouse path would start a text-selection drag on the strip).
    e.preventDefault()
    e.stopPropagation()
    const room = Math.max(1, rect.width - (Number(view.contentLeft) || 0))
    drag = {
      pointerId: e.pointerId,
      vertical,
      startX: e.clientX,
      startY: e.clientY,
      startTop: Number(el.scrollTop) || 0,
      startLeft: Number(el.scrollLeft) || 0,
      maxTop,
      maxLeft,
      travelV: scrollbarThumbTravel(rect.height, Number(view.scrollHeightPx) || 0, maxTop),
      travelH: scrollbarThumbTravel(room, room + maxLeft, maxLeft),
    }
    try {
      host.setPointerCapture(e.pointerId)
    } catch {
      // Capture is an enhancement: without it the drag simply ends when the pointer leaves.
    }
  }
  const onMove = (e) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    e.preventDefault()
    if (drag.vertical) {
      const dy = e.clientY - drag.startY
      el.scrollTop = drag.startTop + (drag.travelV > 0 ? (dy * drag.maxTop) / drag.travelV : 0)
    } else {
      const dx = e.clientX - drag.startX
      el.scrollLeft = drag.startLeft + (drag.travelH > 0 ? (dx * drag.maxLeft) / drag.travelH : 0)
    }
  }
  const onUp = (e) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    try {
      host.releasePointerCapture(e.pointerId)
    } catch {
      // Already released, or the pointer went away: the drag record is what matters.
    }
    drag = null
  }
  host.addEventListener('pointerdown', onDown, true)
  host.addEventListener('pointermove', onMove, true)
  host.addEventListener('pointerup', onUp, true)
  host.addEventListener('pointercancel', onUp, true)
  entry.scrollbarDrag = { host, onDown, onMove, onUp }
}

/** Take the scrollbar-drag listeners off the mount's parent, if it had them. */
function detachScrollbarDrag(entry) {
  const d = entry.scrollbarDrag
  if (!d) return
  d.host.removeEventListener('pointerdown', d.onDown, true)
  d.host.removeEventListener('pointermove', d.onMove, true)
  d.host.removeEventListener('pointerup', d.onUp, true)
  d.host.removeEventListener('pointercancel', d.onUp, true)
  entry.scrollbarDrag = null
}

/**
 * Put this mount's scroller under its group's sync: one listener on `view.scrollDOM` — the
 * scrolling element in BOTH renderers (CodeMirror's DOM view and the canvas view's CanvasView
 * expose it; the canvas one carries a defined scrollTop property) — writing the group's other
 * positions on scroll. Attached at instantiate, when the view exists; the echo of a write is a
 * no-op (scrollSync compares positions and carries the re-entrance flag).
 */
function attachScrollSync(entry) {
  const el = scrollElementOf(entry.view)
  if (!el || !entry.scrollGroup) return
  entry.onScroll = () => {
    if (!entry.view) return
    // An ORPHANED pane — one whose host has left the document (a previous selection's, awaiting
    // the next rebuild's prune) — must not drive the sync. Its detached canvas still fires scroll
    // events (its ResizeObserver measuring a zero-height box, its controller settling), and a
    // detached canvas reports a garbage scrollTop (maxScrollTop grows without bound as height
    // goes to 0). Syncing that garbage drags every LIVE pane to its own maxScrollTop — the
    // observed "selecting a change sends the editor to the bottom" (2026-12-24, real report: the
    // group carried the prior selection's three panes plus the new two, and a detached canvas's
    // 180000px scrollTop pinned all of them to the bottom). The prune drops these eventually, but
    // only on the NEXT mount, so the guard has to live here.
    if (!entry.parent?.isConnected) return
    // Two windows keep the group riding USER scrolls only. (1) The selection's own
    // scroll-to-region write (settleUntil): its echo is not a user scroll, and syncing it would
    // drag every pane to one position, undoing each pane's own jump to its focus (Task-6, bug 3).
    // (2) The sync's own echo targets (echoUntil): a pane the sync just wrote to — and the
    // CodeMirror measure corrections that ride its scroll events (EditorView.measure pins the
    // anchor line when lazily-measured heights correct, shifting scrollTop by the difference) —
    // must not re-drive the group: propagating them was a cascade in which every pane's
    // correction dragged the next, and the group converged on whichever pane corrected last
    // (observed 2026-12-24: a 3000 write landed the panes at 2589; a wheel could be cancelled
    // outright — "scroll does not work on dom render mode"). Both windows are short and
    // self-expiring, so neither swallows the first real user scroll.
    if (!syncContributionAllowed(entry)) return
    const group = scrollGroups.get(entry.scrollGroup)
    if (!group) return
    const members = [...group]
    if (syncScrollTop(entry.view, members.map((member) => member.view))) {
      const echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
      for (const member of members) {
        if (member.view !== entry.view) member.echoUntil = echoUntil
      }
    }
    // The horizontal axis (asked 2026-12-25): the same user scroll drives the group's sideways
    // positions too — a pane compares the same column of code across the others — with the grid
    // exception (scrollSync.horizontalSyncAllowed): in grid the result pane keeps vertical-only
    // scrolling, so it neither rides a sideways scroll nor drives one. The echo window marks
    // only the horizontal targets: a sideways write says nothing about the vertical positions.
    if (horizontalSyncAllowed(entry, scrollLayout)) {
      const targets = members.filter((member) => member !== entry && horizontalSyncAllowed(member, scrollLayout))
      if (syncScrollLeft(entry.view, targets.map((member) => member.view))) {
        const echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
        for (const member of targets) member.echoUntil = echoUntil
      }
    }
  }
  el.addEventListener('scroll', entry.onScroll)
}

/** Take the sync listener off the scroller the mount was built with, if it had one. */
function detachScrollSync(entry) {
  if (!entry.onScroll) return
  scrollElementOf(entry.view)?.removeEventListener?.('scroll', entry.onScroll)
  entry.onScroll = null
}

/**
 * Drop every mount whose parent has left the document: a rebuilt card's editors go with it.
 *
 * <p>The gate is `wasConnected`, not `!isConnected` alone: jsx6 builds a subtree bottom-up, so
 * during one synchronous construction pass a freshly mounted editor's parent is not attached
 * YET — pruning on plain disconnectedness discarded eight of nine mounts of one card set (the
 * first mount of each pass pruned the previous ones), and only the last mount of the pass
 * survived. An entry counts as a candidate for pruning only once it has been instantiated in a
 * connected document; a mount that has never been attached is this pass's own work, not a stale
 * generation.</p>
 */
function pruneMounted() {
  for (const entry of [...mounted]) {
    if (entry.wasConnected && !entry.parent?.isConnected) unmount(entry)
  }
}

/**
 * Re-create every mounted editor under the current render mode. Each editor's live document AND
 * its scroll state are read before its view goes away, so what a reviewer typed and where they
 * are looking survive the switch; a mount whose parent has left the document is dropped instead
 * of remounted into nothing.
 */
function remountAll() {
  pruneMounted()
  for (const entry of mounted) {
    entry.doc = entry.view?.state?.doc?.toString?.() ?? entry.doc
    // The toggle must not move the view: preserve the LINE at the top of the viewport — the
    // portable scroll state (a px offset does not survive an empty height oracle: the same px
    // lands on a different line once the wrapped lines above are re-measured) — and let the new
    // mount's applyScrollToLine land it with the write + rAF correction the jump uses.
    entry.preservedScrollLine = topVisibleLineOf(entry.view)
    detachScrollSync(entry)
    detachScrollbarDrag(entry)
    entry.view?.destroy?.()
    entry.view = null
    entry.renderer = null
    // A generation bump is what makes an in-flight instantiate (waiting on the canvas import)
    // abandon itself instead of mounting a view under the mode it was no longer asked for.
    entry.gen++
    queueMicrotask(() => {
      void instantiate(entry)
    })
  }
}

/**
 * Build one editor's view under the current render mode: the canvas when the mode allows it and
 * the probe passes, the DOM otherwise — and the DOM again when the canvas import or constructor
 * fails, because a document that renders in the fallback beats one that renders nowhere.
 */
async function instantiate(entry) {
  const gen = entry.gen
  const stale = () => entry.destroyed || gen !== entry.gen || !entry.parent?.isConnected
  if (stale()) {
    unmount(entry)
    return
  }
  // The parent is connected here (the microtask runs after the synchronous construction pass
  // attached the tree), so this mount is a live generation from here on: a later rebuild may
  // prune it, but this pass's other mounts may not.
  entry.wasConnected = true
  const state = editorStateFor({
    doc: entry.doc,
    readOnly: entry.readOnly,
    onChange: entry.onChange,
    dimming: paneDecorations(entry.dimming, entry.changeHighlight),
    blockState: entry.block,
  })
  if (currentRenderMode() !== EDITOR_RENDER_DOM && canUseCanvas(entry.parent)) {
    try {
      const { CanvasView } = await import('@acode.app/canvas-view')
      if (stale()) {
        unmount(entry)
        return
      }
      entry.view = new CanvasView({
        parent: entry.parent,
        state,
        theme: canvasTheme(entry.parent),
        font: canvasFont(entry.parent),
        lineNumbers: true,
        lineWrapping: false,
      })
      entry.renderer = EDITOR_RENDER_CANVAS
      attachScrollSync(entry)
      // canvas-view draws its scrollbar as an indicator only; the page adds the drag (the DOM
      // view keeps its native scrollbar — nothing attaches for it).
      attachScrollbarDrag(entry)
      applyScrollToLine(entry)
      scheduleScrollCorrection(entry)
      return
    } catch {
      // WebGL/font/IME failure: fall through to the DOM editor rather than losing the document.
    }
  }
  if (stale()) {
    unmount(entry)
    return
  }
  entry.view = new EditorView({ state, parent: entry.parent })
  entry.renderer = EDITOR_RENDER_DOM
  attachScrollSync(entry)
  applyScrollToLine(entry)
  scheduleScrollCorrection(entry)
}

/**
 * The mount-time scroll pass can run before the browser has measured the wrapped lines: the
 * content turns out taller than what was measured when the write happened, and the focus line
 * ends up below the fold instead of at its top (measured 509px off on the real report, 2026-12-24).
 * Re-applying on the next macrotask corrects the position once the heights are real; the settling
 * window covers this write's echo too, so the sync group still only rides user scrolls.
 */
function scheduleScrollCorrection(entry) {
  // The next frame is after the browser's layout pass, which is when the wrapped lines' heights
  // are real; the macrotask is the fallback where requestAnimationFrame is missing.
  const run = () => applyScrollToLine(entry)
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(run)
  else setTimeout(run, 0)
}

const SETTLE_WINDOW_MS = 1000

/**
 * The line at the TOP of a view's viewport, 1-based — the portable scroll state to preserve
 * across a re-creation. A px offset is not portable: a fresh view's height oracle starts empty,
 * and the same px lands on a different line once the wrapped lines above are re-measured (the
 * corrections that moved the panes by ±100-400px in the cascade evidence). The line IS what the
 * eye is on; applyScrollToLine lands it with the write + rAF correction the selection jump
 * already uses, so the restored view shows the same content at the top.
 *
 * @param {object|null|undefined} view an EditorView or CanvasView
 * @returns {number|null} the 1-based top line, or null when there is no scroller to read
 */
export function topVisibleLineOf(view) {
  const el = scrollElementOf(view)
  const top = el?.scrollTop
  if (!Number.isFinite(top)) return null
  try {
    const pos = view.lineBlockAtHeight?.(top)?.from
    if (Number.isInteger(pos)) {
      const n = view.state?.doc?.lineAt?.(pos)?.number
      if (Number.isInteger(n) && n >= 1) return n
    }
  } catch {
    // A view without the line machinery falls to the px estimate below.
  }
  const lineHeight = Number(view.lineHeight) || 18
  return Math.max(1, Math.floor(top / lineHeight) + 1)
}

/**
 * The 1-based line at a client Y coordinate over a view's scroller — the click-to-focus mapping
 * (index.jsx attaches the click listener at the pane host; both renderers answer it the same
 * way: the scroller's rect plus its scrollTop is the height into the document). Exact through
 * the view's line machinery when it has one, the px-and-lineHeight estimate otherwise — the
 * same two paths as {@link topVisibleLineOf}, for the same reason.
 *
 * @param {object|null|undefined} view an EditorView or CanvasView
 * @param {number} clientY the event's clientY
 * @returns {number|null} the 1-based line, or null when there is no scroller to measure
 */
export function lineAtClientYOf(view, clientY) {
  const el = scrollElementOf(view)
  if (!el || typeof el.getBoundingClientRect !== 'function' || !Number.isFinite(clientY)) return null
  const rect = el.getBoundingClientRect()
  const h = Math.max(0, clientY - rect.top + (Number.isFinite(el.scrollTop) ? el.scrollTop : 0))
  try {
    const pos = view.lineBlockAtHeight?.(h)?.from
    if (Number.isInteger(pos)) {
      const n = view.state?.doc?.lineAt?.(pos)?.number
      if (Number.isInteger(n) && n >= 1) return n
    }
  } catch {
    // A view without the line machinery falls to the px estimate below.
  }
  const lineHeight = Number(view.lineHeight) || 18
  return Math.max(1, Math.floor(h / lineHeight) + 1)
}

/**
 * Where a selection jump lands one pane's view, as a 1-based top line number:
 *
 * - the selection's focus range is ALREADY FULLY VISIBLE where the reviewer was (the previous
 *   set's top line — the new set is built before the old one leaves the document, so the prior
 *   view is still alive in the registry when this one mounts): the view STAYS there. The group
 *   does not move; the highlight simply lands (the ask of 2026-12-25: a jump that scrolls an
 *   already-visible change to the top is a scroll the reviewer did not ask for).
 * - otherwise the block is SHORTER than the viewport (block lines under the viewport's line
 *   capacity — line space, the portable metric a wrapped line's extra height is not counted
 *   in): CENTER it — the top line sits a pad above the block, pad = half the slack — instead
 *   of sticking it to the top the way this used to.
 * - otherwise (taller than the viewport, or nothing to decide from): top-stick at the focus
 *   start, the old behaviour.
 *
 * `null` when the focus range is missing or malformed — the caller keeps its plain line.
 *
 * @param {number|null|undefined} priorTopLine the 1-based line at the top of the viewport where
 *   the reviewer was, or null when there is no prior view (a file's first jump)
 * @param {number|null|undefined} focusFrom the focus range's first line, 1-based
 * @param {number|null|undefined} focusTo the focus range's last line, 1-based, inclusive
 * @param {number|null|undefined} visibleLines how many lines the viewport holds
 * @returns {number|null}
 */
export function jumpScrollLine(priorTopLine, focusFrom, focusTo, visibleLines) {
  if (!Number.isInteger(focusFrom) || !Number.isInteger(focusTo) || focusTo < focusFrom) return null
  const blockLines = focusTo - focusFrom + 1
  const visible = Number.isInteger(visibleLines) && visibleLines > 0 ? visibleLines : null
  if (visible && Number.isInteger(priorTopLine)) {
    const top = Math.max(1, priorTopLine)
    if (focusFrom >= top && focusTo <= top + visible - 1) return top
  }
  if (visible && blockLines < visible) {
    const pad = Math.floor((visible - blockLines) / 2)
    return Math.max(1, focusFrom - pad)
  }
  return focusFrom
}

/**
 * The focus range's lines in the document's own line space, 1-based inclusive: the selection's
 * `cm-block-focus` range from the pane's decoration set (paneDecorations keeps it in BOTH
 * dimming states), offsets turned into lines through the document. `null` when the pane carries
 * no selection range or the document has no line machinery.
 *
 * @param {object|null|undefined} doc a CodeMirror TextDocument
 * @param {Array<{from: number, to: number, className: string}>|null|undefined} dimming
 * @returns {{from: number, to: number}|null}
 */
function focusRangeLines(doc, dimming) {
  const range = (dimming ?? []).find((r) => r?.className === 'cm-block-focus')
  if (!doc?.lines || !range || !Number.isInteger(range.from) || !Number.isInteger(range.to)) return null
  const clampPos = (p) => Math.max(0, Math.min(p, doc.length))
  const from = doc.lineAt(clampPos(range.from)).number
  // The range's `to` includes the last line's newline (lineSpanRange's convention): the
  // position BEFORE it is the last line's own last character. An empty anchor range names one
  // line on both ends.
  const to = range.to > range.from ? doc.lineAt(clampPos(range.to - 1)).number : from
  return { from, to: Math.max(from, Math.min(to, doc.lines)) }
}

/**
 * The line at the top of the viewport of the PREVIOUS selection's pane of the same kind: when
 * the selection changes, jsx6 builds the new set before removing the old, so the old set's
 * mounts are still in the registry — matched by the file and the pane kind the mount carries.
 * The LAST match wins: the most recent prior set. `null` when there is none (a file's first
 * jump) or the prior view has no readable position.
 *
 * @param {object} entry the mounting entry (fileKey, paneKey, scrollGroup)
 * @returns {number|null} the 1-based top line, or null
 */
function priorTopLineOf(entry) {
  if (!entry.fileKey || !entry.paneKey) return null
  let line = null
  for (const other of mounted) {
    if (other === entry || other.destroyed || !other.view) continue
    if (other.fileKey !== entry.fileKey || other.paneKey !== entry.paneKey) continue
    if (other.scrollGroup === entry.scrollGroup) continue
    const top = topVisibleLineOf(other.view)
    if (Number.isInteger(top)) line = top
  }
  return line
}

/**
 * The jump's landing decision for one pane, once: the focus range in the pane's document, the
 * viewport's line capacity (clientHeight over the line height — the same portable line-space
 * metric the preserved scroll uses), and the prior set's top line. `null` when there is nothing
 * to decide from (no focus range, no viewport measured yet): the caller keeps the plain line,
 * and the rAF correction pass — when the heights are real — decides then.
 *
 * @param {object} entry the mount
 * @param {object} view the built view
 * @returns {number|null} the 1-based top line, or null
 */
function decideJumpTarget(entry, view) {
  const focus = focusRangeLines(view.state?.doc, entry.dimming)
  if (!focus) return null
  const el = scrollElementOf(view)
  const viewportPx = el && Number.isFinite(el.clientHeight) ? el.clientHeight : 0
  if (viewportPx <= 0) return null
  const lineHeight = Number(view.lineHeight) || 18
  const visibleLines = Math.max(1, Math.floor(viewportPx / lineHeight))
  return jumpScrollLine(entry.priorScrollLine, focus.from, focus.to, visibleLines)
}

/**
 * Scroll the built view to the line it should show: a RE-CREATED mount restores the line it was
 * showing (`entry.preservedScrollLine`, kept by remountAll so a toggle does not move the view),
 * a fresh mount lands the selection's jump where {@link jumpScrollLine} decides — stay when the
 * change is already fully visible, center it when it fits the viewport, top-stick otherwise. The DOM
 * view through CodeMirror's own `scrollIntoView` effect, the canvas view by writing its scroller's
 * `scrollTop` at the line's height — the canvas measures its own lines (`view.lineHeight`), and
 * its scroller's `scrollTop` is a defined property (scrollSync.js), so both renderers answer the
 * same write. A line past the document clamps to its last line; no line named, nothing happens.
 */
function applyScrollToLine(entry) {
  const view = entry.view
  if (!view) return
  // A fresh selection jump decides its landing ONCE and keeps it: the decision reads the prior
  // set's position and the viewport, and the correction pass (below) must re-land the SAME line,
  // not re-decide — by then the prior set may be gone from the registry. An unmeasured pass
  // decides nothing (null) and the correction, when the heights are real, does.
  if (entry.preservedScrollLine == null && entry.jumpTarget == null && entry.scrollToLine != null) {
    entry.jumpTarget = decideJumpTarget(entry, view) ?? entry.scrollToLine
  }
  const target = entry.preservedScrollLine ?? entry.jumpTarget ?? entry.scrollToLine
  if (target == null) return
  const doc = view.state?.doc
  if (!doc?.lines) return
  const line = Math.max(1, Math.min(Math.round(target), doc.lines))
  const block = doc.line(line)
  // This write settles the pane for a WINDOW: its echo (and the correction re-apply's echo) is
  // not a user scroll, so attachScrollSync skips it while the window is open. The window also
  // self-expires when the write moved nothing and no echo will ever come, so it cannot swallow
  // the first real user scroll.
  entry.settleUntil = Date.now() + SETTLE_WINDOW_MS
  if (entry.renderer === EDITOR_RENDER_DOM && typeof view.dispatch === 'function') {
    view.dispatch({ effects: EditorView.scrollIntoView(block.from, { y: 'start' }) })
    return
  }
  const el = scrollElementOf(view)
  if (!el) return
  const lineHeight = Number(view.lineHeight) || 18
  el.scrollTop = Math.max(0, (line - 1) * lineHeight)
}

/**
 * Mount one editor into `parent`. Returns at once — jsx6's `oncreate` fires before the node is
 * attached, so the view is built on a microtask, by which time the page's tree is in the
 * document. Headless (no DOM), this is `null` and nothing is scheduled: the guard is what keeps
 * `bun test` away from the DOM.
 *
 * @param {{ parent: HTMLElement, doc?: string, readOnly?: boolean,
 *           onChange?: ((code: string) => void)|null, syncKey?: string|null,
 *           dimming?: Array<{from: number, to: number, className: string}>|null,
 *           changeHighlight?: Array<{from: number, to: number, className: string}>|null,
 *           block?: {from: number, to: number}|null, scrollGroup?: string|null,
 *           scrollToLine?: number|null, paneKey?: string|null, fileKey?: string|null }} options
 * @returns {object|null} the registry entry, or `null` without a DOM
 */
export function mountCodeEditor({ parent, doc = '', readOnly = false, onChange = null, syncKey = null, dimming = null, changeHighlight = null, block = null, scrollGroup = null, scrollToLine = null, paneKey = null, fileKey = null } = {}) {
  if (typeof globalThis.document === 'undefined' || !parent) return null
  // Prune before pushing: the entry added below is not in the list yet, so this only drops the
  // editors of cards an earlier rebuild has already taken out of the document.
  pruneMounted()
  const entry = {
    parent,
    doc,
    readOnly,
    onChange,
    syncKey,
    dimming,
    // Every change in the file as decoration ranges in this pane's document: the dimming
    // toggle's off-state set (paneDecorations), kept on the entry so a toggle or a renderer
    // switch re-creates the view with it.
    changeHighlight,
    // The block range as a MUTABLE copy: the change listener maps THIS object, and
    // getBlockCode/setBlockCode read it, so the three always agree on where the block is now.
    block: block ? { from: block.from, to: block.to } : null,
    scrollGroup,
    // The 1-based line the selection names: applied once the view exists (applyScrollToLine),
    // and kept on the entry so a renderer switch scrolls there again.
    scrollToLine,
    // The line at the top of the viewport when a re-creation pass (a toggle, a renderer switch)
    // preserved it — applyScrollToLine prefers it over the selection's line, so the switch does
    // not move the view; a fresh mount has none and jumps to the selection.
    preservedScrollLine: null,
    // The canvas scrollbar-drag listeners (attachScrollbarDrag): on the mount's PARENT, not the
    // view's scroller — dropped with the mount at detach/unmount, re-attached per canvas view.
    scrollbarDrag: null,
    // Which pane kind and which file this mount belongs to: the prior selection's set is still
    // in the registry when this one mounts (jsx6 builds the new subtree before removing the
    // old), and priorTopLineOf matches on these two to read where the reviewer was looking.
    paneKey,
    fileKey,
    // The line at the top of the PREVIOUS set's viewport for this pane, captured at mount time
    // while that view is still alive — the selection jump's "already fully visible, stay" check
    // reads it (jumpScrollLine).
    priorScrollLine: null,
    onScroll: null,
    view: null,
    renderer: null,
    gen: nextGen++,
    destroyed: false,
    wasConnected: false,
  }
  entry.priorScrollLine = priorTopLineOf(entry)
  mounted.push(entry)
  if (syncKey) syncEntries.set(syncKey, entry)
  if (scrollGroup) {
    if (!scrollGroups.has(scrollGroup)) scrollGroups.set(scrollGroup, new Set())
    scrollGroups.get(scrollGroup).add(entry)
  }
  queueMicrotask(() => {
    void instantiate(entry)
  })
  return entry
}

/**
 * Drop every mount whose parent has left the document — the registry's prune on its own, for the
 * page's layout handler: switching to the diff layout unmounts the panes without mounting
 * anything else, and nothing else would call the prune, leaving the old views' listeners and
 * canvases attached to detached DOM until the next mount happened to run it.
 */
export function pruneEditors() {
  if (typeof globalThis.document === 'undefined') return
  pruneMounted()
}

/**
 * Push new code into the editor the decisions flow keys by `syncKey`, when one is mounted.
 * Used by the card's textarea and its fix-path select to keep the result pane in step: the
 * document is compared before the dispatch, so a change that originates HERE is a no-op and the
 * two widgets cannot ping-pong.
 *
 * @param {string} syncKey the decision key the editor was mounted with
 * @param {string} code the code to show
 */
export function pushCodeToEditor(syncKey, code) {
  const entry = syncKey ? syncEntries.get(syncKey) : null
  const view = entry?.view
  const doc = view?.state?.doc?.toString?.()
  if (view && typeof doc === 'string' && doc !== code && typeof view.dispatch === 'function') {
    view.dispatch({ changes: { from: 0, to: doc.length, insert: code } })
  }
}

/**
 * The block's CURRENT text in the editor keyed by `syncKey` — the whole-file document sliced at
 * the block's mapped range — or `null` when no editor is mounted or it carries no tracked block.
 *
 * <p>This is what the result pane's Accept reads: the pane shows the whole file, and the decision
 * exported is the block's text within it. The range the slice uses is the one the change listener
 * keeps mapped through every edit, so what comes out is the block as the reviewer left it.</p>
 *
 * @param {string|null|undefined} syncKey the decision key the editor was mounted with
 * @returns {string|null}
 */
export function getBlockCode(syncKey) {
  const entry = syncKey ? syncEntries.get(syncKey) : null
  const block = entry?.block
  const doc = entry?.view?.state?.doc?.toString?.()
  if (!block || typeof doc !== 'string') return null
  const from = Math.max(0, Math.min(block.from, doc.length))
  const to = Math.max(from, Math.min(block.to, doc.length))
  return doc.slice(from, to)
}

/**
 * Put `code` where the block is: the editor keyed by `syncKey` replaces its tracked block range
 * with the code, and the tracked range follows (its end moves to the inserted text's end).
 *
 * <p>With no tracked block — the sample report's fallback pane, whose document IS the code — this
 * is {@link pushCodeToEditor}'s whole-document replacement, so one call site serves both shapes.
 * Returns whether the document changed; a code identical to what is there changes nothing, which
 * is what keeps a prefill from dispatching a pointless transaction.</p>
 *
 * @param {string|null|undefined} syncKey the decision key the editor was mounted with
 * @param {string} code the block's new text
 * @returns {boolean}
 */
export function setBlockCode(syncKey, code) {
  const entry = syncKey ? syncEntries.get(syncKey) : null
  const view = entry?.view
  const doc = view?.state?.doc?.toString?.()
  if (!view || typeof doc !== 'string' || typeof view.dispatch !== 'function') return false
  const block = entry.block
  if (block) {
    const from = Math.max(0, Math.min(block.from, doc.length))
    const to = Math.max(from, Math.min(block.to, doc.length))
    if (doc.slice(from, to) === code) return false
    view.dispatch({ changes: { from, to, insert: code } })
    // The mapper listener has already run (dispatch is synchronous and the listener is
    // registered first): the deleted range collapsed to a point at `from`. Extend it over the
    // inserted text, which is where the block is now.
    block.to = block.from + code.length
    return true
  }
  if (doc === code) return false
  view.dispatch({ changes: { from: 0, to: doc.length, insert: code } })
  return true
}
