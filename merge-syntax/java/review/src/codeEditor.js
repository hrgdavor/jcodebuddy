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
 * <p><b>Alignment spacers (2026-12-25).</b> A mount can carry alignment materials (`alignment`:
 * the editor set's group, the pane's index in it, the set's documents) — then the pane carries a
 * directly-provided `DecorationSet` of block-widget blank rows (`spacers.js`) computed by
 * `alignPanes.js`, so the panes' equivalent lines sit at the same vertical position under the
 * shared scrollTop. The toggle is `setAlignment`/`currentAlignment` (ON by default, session-only),
 * the same registry re-creation shape as the dimming toggle; the set is fixed per mount and a
 * moved map re-anchors on the next re-creation (spacers.js's header).</p>
 *
 * <p>The mounting is imperative and registry-based, like the rest of this page's interactive
 * parts. `mountCodeEditor` returns at once and instantiates on a microtask, because jsx6's
 * `oncreate` fires before the node is attached to the document; the registry remembers each
 * mount's arguments, so `setRenderMode` can re-create every editor when the reviewer switches
 * renderer — reading each editor's live document first, so a reviewer's edits survive the switch.
 * Entries whose parent has left the document are dropped instead of remounted into nothing.</p>
 */
import { EditorState, Range, RangeSet, StateEffect, StateField } from '@codemirror/state'
// Decoration lives in @codemirror/view (it is a view-side range value), beside EditorView; the
// gutter marker half (GutterMarker, gutter) lives there too — the scroll marker's home.
import { Decoration, EditorView, GutterMarker, gutter, keymap, lineNumbers } from '@codemirror/view'
import { java } from '@codemirror/lang-java'
import { defaultKeymap, history, historyKeymap } from '@codemirror/commands'
import { defaultHighlightStyle, syntaxHighlighting } from '@codemirror/language'
// The alignment spacers: the row maps are pure rules (alignPanes.js), the widget and the set are
// the CodeMirror half (spacers.js). Both import cleanly headless.
import { alignmentSpacers, emptyRegionTints } from './alignPanes.js'
import { buildSpacers, retintSpacerDom, spacerRowsBefore } from './spacers.js'
// The panes' shared scrollTop (scrollSync.js): the scrolling element is `view.scrollDOM` in both
// renderers, and the sync is pure enough to live in its own tested module.
import { horizontalSyncAllowed, scrollElementOf, scrollEventIsWriteEcho, syncContributionAllowed, syncScrollLeft, syncScrollTop, SYNC_ECHO_WINDOW_MS } from './scrollSync.js'
import { DEFAULT_LAYOUT } from './views.js'
import {
  EDITOR_RENDER_CANVAS,
  EDITOR_RENDER_DOM,
  normalizeEditorRenderMode,
  resolveEditorRenderMode,
  saveEditorRenderMode,
} from './renderMode.js'
// The gutter scroll marker's vocabulary (classes.js): the glyph of every mark per pane and its
// colour — the result pane's arrows and dots, the sides' plus/minus.
import { MARK_COLORS, MARK_CONFLICT, MARK_GLYPHS, MARK_TOOL, markGlyph } from './classes.js'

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
 * The line height in px the editor lays its text out at — the number the alignment spacers must
 * match exactly (`count * lineHeight`, or the two panes drift). Read off the mount's parent the
 * way the canvas font is: the computed `line-height` when it resolves to px (the page sets
 * `font: 12px/1.45` on `.editor-host`, so this is 17.4px), else the computed font size times the
 * page's 1.45 ratio, else the fallback. Both renderers derive their text box from the same host
 * font — the DOM view's `.cm-line` inherits it, canvas-view measures a probe with it — so one
 * number serves both.
 *
 * <p>The host's number is only the rendered one while nothing between host and row overrides the
 * line-height: canvas-view's global base theme puts a unitless `1.4` on `.cm-scroller` (every view
 * built after its import), which would render 16.8px rows against these 17.4px spacers. index.html
 * pins `.pane .editor-host .cm-scroller { line-height: 1.45; }` to keep the two equal — that rule
 * and this number are one contract; changing either changes both.</p>
 *
 * @param {HTMLElement} [parent]
 * @param {number} [fallback]
 * @returns {number}
 */
export function lineHeightPxOf(parent, fallback = 18) {
  const style = computedStyleOf(parent)
  if (!style) return fallback
  const lineHeight = Number.parseFloat(style.lineHeight || '')
  if (Number.isFinite(lineHeight) && lineHeight > 0) return lineHeight
  const size = Number.parseFloat(style.fontSize || '')
  if (Number.isFinite(size) && size > 0) return size * 1.45
  return fallback
}

/**
 * The row height (px) every row→pixel scroll computation uses: the RENDERED line box, read off
 * the view's scroller — the same 17.4px the alignment spacers are built at (index.html pins
 * `.pane .editor-host .cm-scroller { line-height: 1.45; }`, lineHeightPxOf's contract).
 *
 * <p>NOT `view.lineHeight`: CodeMirror's view exposes no such property (the height oracle's
 * pre-measurement guess is `defaultLineHeight` — 14 until the first layout). Every site that read
 * `Number(view.lineHeight) || 18` therefore computed against 18 while the rows render at 17.4: a
 * drift of ~3.5% of the scroll depth that grows with the row number — a jump to row 1579 landed
 * 55 rows past its target, beyond the render margin, so the change region never rendered (the
 * invisible hunk 7 of 2026-12-25).</p>
 *
 * @param {object|null|undefined} view an EditorView or CanvasView
 * @returns {number}
 */
export function rowHeightOf(view) {
  return lineHeightPxOf(scrollElementOf(view) ?? view?.dom, 18)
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
 * The effect that replaces one pane's decoration ranges IN PLACE: its value is the range list
 * {@link dimDecorationSet} builds a set from. A selection change repaints the highlight on the
 * LIVE view through it ({@link updateCodeEditor}) instead of re-creating the mount — the ask of
 * 2026-12-25, second selection report: moving the selection is a repaint, not a teardown.
 */
export const setDimRanges = StateEffect.define()

/**
 * The decoration field for one pane's block dimming: the set {@link dimDecorationSet} builds,
 * mapped through later edits so the dimming follows the text, and REBUILT from the range list a
 * {@link setDimRanges} effect arrives with (a selection change repaints in place). A StateField
 * because the ranges must survive the document changing: a plain facet value would be read
 * unmapped against the new text.
 *
 * <p>The ranges are computed against the document at mount time. An editor re-created after edits
 * (a renderer switch) reuses them as they are — a visual guide that may sit slightly off in a
 * document the reviewer has since rewritten, never a crash.</p>
 *
 * <p>Exported for the tests only: the field is a state-side value, so the effect's rebuild is
 * testable headless without mounting a view.</p>
 *
 * @param {Array<{from: number, to: number, className: string}>} dimming
 * @returns {import('@codemirror/state').StateField<import('@codemirror/state').RangeSet<import('@codemirror/view').Decoration>>}
 */
export function dimField(dimming) {
  const set = dimDecorationSet(dimming)
  return StateField.define({
    create: () => set,
    update: (current, tr) => {
      for (const effect of tr.effects) {
        if (effect.is(setDimRanges)) return dimDecorationSet(effect.value)
      }
      return tr.docChanged ? current.map(tr.changes) : current
    },
    provide: (field) => EditorView.decorations.from(field),
  })
}

// The gutter scroll marker (the ask of 2026-12-26, second report: the underline was "too
// aggressive and noisy" — the marker moved to a coloured icon beside the line numbers). One icon
// per LINE of every change region — the tints are rather thin (sixth report), so per-line markers
// make the region noticeable — the same across the blocks and both renderers, answering "what
// happened here, to WHOSE lines" — classes.js's MARK_* vocabulary: the result's arrows point the way the
// lines travel (fifth report): green ← in from theirs, blue → ours' lines the merge dropped,
// purple ● tool-resolved, red ● still
// conflict. The icon rides a GUTTER column (CM6's `gutter` + `GutterMarker`), left of the line
// numbers in both renderers: the DOM view appends the marker's `toDOM` span and the page's CSS
// paints it; the canvas view asks `toCanvas` first (canvas-view's `Gutters.look` draws a shape —
// the dot — or text with a colour, straight from the palette) and falls back to the DOM element's
// text and inline style. One value each: MARK_COLORS and index.html's `--mark-*` hold the same
// hexes.

/**
 * The effect that replaces one pane's gutter marks IN PLACE: its value is the pane's change range
 * list ({@link allChangesRanges}'s output — every range carries its `mark`) which
 * {@link classMarkSet} turns into marker positions. A selection change repaints the marks on the
 * LIVE view through it, the same one-transaction shape {@link setDimRanges} uses.
 */
export const setClassMarks = StateEffect.define()

/**
 * One gutter marker: a coloured icon beside the line numbers. `eq` compares the mark so CM6 keeps
 * a rendered element when the same mark comes back (a selection move that leaves another region
 * marked reuses the element); `elementClass` carries the mark's class for the gutter element's CSS
 * (and canvas-view's gutter tint read); `toDOM`/`toCanvas` are the two renderers' halves.
 */
class ClassMark extends GutterMarker {
  constructor(mark, glyph) {
    super()
    this.mark = mark
    this.glyph = glyph
  }

  eq(other) {
    return other?.mark === this.mark
  }

  get elementClass() {
    return `cm-mark-${this.mark}`
  }

  toDOM() {
    const span = document.createElement('span')
    span.className = `cm-class-mark cm-mark-${this.mark}`
    span.textContent = this.glyph ?? ''
    span.setAttribute('aria-label', `change: ${this.mark}`)
    return span
  }

  toCanvas() {
    const color = MARK_COLORS[this.mark] ?? MARK_COLORS[MARK_CONFLICT]
    return this.mark === MARK_TOOL || this.mark === MARK_CONFLICT
      ? { shape: 'dot', style: { background: color } }
      : { text: this.glyph ?? '', style: { color } }
  }
}

/**
 * One pane's gutter mark set: every LINE of every change range that carries a `mark` drops an
 * icon — not one per region: the region's tint is rather thin (the ask of 2026-12-26, sixth report:
 * "with this would be noticeable"), so the marker rides every highlighted line and the region
 * reads at a glance. Two ranges covering one line share one icon (the FIRST wins — blocks are
 * pushed before hunks, so a class dot outranks a hunk arrow where they overlap): canvas draws at
 * most one marker per line per column, and the DOM would stack two. A range without a mark, or
 * with a mark outside the vocabulary, is skipped rather than drawing nothing.
 *
 * <p>The glyph is the PANE's (the ask of 2026-12-26, third report): the result pane draws the
 * arrows and dots, ours and theirs plus/minus ({@link markGlyph}). A SIDE pane additionally skips
 * the change's ANCHOR (fourth report): an empty range — the one `allChangesRanges` tags `anchor` —
 * means the side carries none of the change's lines, it did not contribute, so a +/− there would
 * mark a line the side never had. The blank block stays discernible through its tint, just
 * unmarked. Anchors only ever carry hunk marks ('insert'/'delete'), so the dots are untouched.
 * The result pane KEEPS its arrows at the anchor: there → is the merge's own story (ours' lines
 * left the result), told in the document the arrows describe.</p>
 *
 * @param {Array<{from?: number, mark?: string, anchor?: boolean}>|null|undefined} marks the pane's
 *   change ranges
 * @param {string|null|undefined} doc the pane's document, to walk each range's lines
 * @param {string|null|undefined} [paneSide] the pane key ('ours'/'theirs'/'result') whose glyph
 *   table the marks draw in
 * @returns {import('@codemirror/state').RangeSet<ClassMark>}
 */
export function classMarkSet(marks, doc, paneSide = 'result') {
  if (!Array.isArray(marks) || !marks.length || typeof doc !== 'string') return RangeSet.empty
  const out = []
  const seen = new Set()
  // A side pane skips the anchors: the side contributed nothing at them (see the doc above).
  const side = paneSide === 'ours' || paneSide === 'theirs'
  const lineStartOf = (offset) => doc.lastIndexOf('\n', offset - 1) + 1
  for (const range of marks) {
    const mark = range?.mark
    if (typeof mark !== 'string' || !MARK_GLYPHS[mark]) continue
    if (!Number.isFinite(range.from)) continue
    if (side && range.anchor) continue
    // Every line the range covers — an empty range (the result pane's anchor) is its one line.
    const last = lineStartOf(range.to > range.from ? range.to - 1 : range.from)
    for (let line = lineStartOf(range.from); line <= last; ) {
      if (!seen.has(line)) {
        seen.add(line)
        out.push(new Range(line, line, new ClassMark(mark, markGlyph(mark, paneSide))))
      }
      const next = doc.indexOf('\n', line)
      if (next === -1) break
      line = next + 1
    }
  }
  return RangeSet.of(out, true)
}

/**
 * The gutter mark field for one pane: the set {@link classMarkSet} builds, mapped through later
 * edits so an icon follows its line, and REBUILT from the range list a {@link setClassMarks}
 * effect arrives with (a selection change repaints in place). The gutter's `markers` function
 * reads this field — CM6 re-reads it on every update (`SingleGutterView.update`) and repaints when
 * the set differs — the same field shape {@link dimField} uses for the tints.
 *
 * @param {Array<object>|null|undefined} marks the pane's change ranges at mount time
 * @param {string} doc the pane's document at mount time
 * @returns {import('@codemirror/state').StateField<import('@codemirror/state').RangeSet<ClassMark>>}
 */
export function classMarkField(marks, doc, paneSide = 'result') {
  const set = classMarkSet(marks, doc, paneSide)
  return StateField.define({
    create: () => set,
    update: (current, tr) => {
      for (const effect of tr.effects) {
        if (effect.is(setClassMarks)) return classMarkSet(effect.value, tr.state.doc.toString(), paneSide)
      }
      return tr.docChanged ? current.map(tr.changes) : current
    },
  })
}

/**
 * The gutter extension: a narrow column beside the line numbers carrying the pane's change marks.
 * It rides EVERY mount, empty mark list included (the dimming field's rule): the column keeps a
 * fixed width so the tints and the text do not shift when a selection arrives, and an empty set
 * decorates nothing. Placed BEFORE `lineNumbers()` in the extension list so the column sits left
 * of the numbers — the order canvas-view draws marker columns in too.
 *
 * @param {Array<object>|null|undefined} marks the pane's change ranges
 * @param {string} doc the pane's document
 * @returns {import('@codemirror/state').Extension}
 */
export function classMarkGutter(marks, doc, paneSide = 'result') {
  const field = classMarkField(marks, doc, paneSide)
  return [
    field,
    gutter({
      class: 'cm-class-gutter',
      markers: (view) => view.state.field(field),
    }),
  ]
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
 * <p>The alignment spacers are a third optional part: `spacers` is the pane's `Map<lineNo, count>`
 * (see `alignPanes.js`), `spacerDoc` the document those line numbers name, `spacerLineHeight` the
 * host's line height in px, `spacerTints` the SHARED tint map the widgets read at render time.
 * Present, the pane carries the spacer set as a DIRECT `EditorView.decorations` facet entry —
 * block-widget blank rows between the lines, never document text. Direct, not a field: the
 * facet's doc reserves vertical-layout influence for directly-provided sets (spacers.js's header
 * — the measured history of the invisible-spacers bug of 2026-12-25).</p>
 *
 * <p>The gutter scroll marker is a fourth part: `marks` is the pane's change range list (every
 * range carries its `mark` — {@link allChangesRanges}'s output), `marksDoc` the document those
 * offsets name, and `marksPane` the pane key whose glyph table the icons draw in (the result
 * pane's arrows, the sides' plus/minus — classes.js). {@link classMarkGutter} turns them into
 * the icons beside the line numbers. It rides EVERY mount, empty list included — the dimming
 * field's rule.</p>
 *
 * @param {{ readOnly: boolean, onChange?: ((code: string) => void)|null,
 *           dimming?: Array<{from: number, to: number, className: string}>|null,
 *           blockState?: {from: number, to: number}|null,
 *           spacers?: Map<number, number>|null, spacerDoc?: string,
 *           spacerLineHeight?: number, spacerTints?: Map<number, string>|null,
 *           marks?: Array<object>|null, marksDoc?: string, marksPane?: string|null }} options
 */
export function editorExtensions({
  readOnly,
  onChange = null,
  dimming = null,
  blockState = null,
  spacers = null,
  spacerDoc = '',
  spacerLineHeight = 18,
  spacerTints = null,
  marks = null,
  marksDoc = '',
  marksPane = 'result',
}) {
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
    // The gutter marks ride EVERY mount, empty list included — and BEFORE lineNumbers() so the
    // marker column sits left of the numbers, the order canvas-view draws marker columns in too.
    ...classMarkGutter(marks, marksDoc, marksPane),
    lineNumbers(),
    EditorState.readOnly.of(readOnly),
    EditorView.editable.of(!readOnly),
    ...(readOnly
      ? []
      : [history(), keymap.of([...defaultKeymap, ...historyKeymap])]),
    // The dimming field rides EVERY mount, empty range list included — the spacer field's rule
    // (see below): a selection change repaints the highlight on the LIVE view through
    // `setDimRanges`, and a field that only exists when the list is non-empty would drop those
    // updates. An empty set decorates nothing, so the cost of carrying it is nil.
    dimField(dimming ?? []),
    // The spacer set rides EVERY aligned mount, empty map included — as a DIRECT facet entry,
    // never a field: the facet's doc reserves vertical-layout influence for direct sets
    // (spacers.js's header). An empty map builds an empty set, which decorates nothing; the
    // entry is here so the shape is uniform and the re-creation that follows a moved map always
    // carries the fresh set.
    ...(spacers instanceof Map
      ? [EditorView.decorations.of(buildSpacers(spacers, spacerDoc, spacerLineHeight, spacerTints))]
      : []),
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
 *           blockState?: {from: number, to: number}|null,
 *           spacers?: Map<number, number>|null, spacerLineHeight?: number,
 *           spacerTints?: Map<number, string>|null,
 *           marks?: Array<object>|null, marksPane?: string|null }} options
 * @returns {import('@codemirror/state').EditorState}
 */
export function editorStateFor({
  doc = '',
  readOnly = false,
  onChange = null,
  dimming = null,
  blockState = null,
  spacers = null,
  spacerLineHeight = 18,
  spacerTints = null,
  marks = null,
  marksPane = 'result',
} = {}) {
  // Normalised here so the state's document and the offsets the model computed (sourcePanes'
  // lineSpanRange normalises too) live in the same line-ending space; CodeMirror would
  // normalise internally anyway, but the decoration ranges must be measured in that space.
  const normalised = typeof doc === 'string' ? doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : doc
  return EditorState.create({
    doc: normalised,
    extensions: editorExtensions({
      readOnly,
      onChange,
      dimming,
      blockState,
      // The spacer map's line numbers name the NORMALISED document — the same space the state's
      // document lands in (alignPanes splits on "\n", and a CRLF document would shift every line).
      spacers,
      spacerDoc: typeof normalised === 'string' ? normalised : '',
      spacerLineHeight,
      spacerTints,
      // The gutter marks' offsets name the same NORMALISED document (classMarkSet walks "\n").
      marks,
      marksDoc: typeof normalised === 'string' ? normalised : '',
      marksPane,
    }),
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
    // The fragment keeps every field the range carried (the change's `cls` marker above all):
    // subtracting the selection's ranges splits a change tint into pieces, and a piece that lost
    // the marker would drop the scroll marker exactly inside the selected change.
    let cursor = range.from
    for (const cut of inside) {
      if (cut.from > cursor) out.push({ ...range, from: cursor, to: cut.from })
      cursor = Math.max(cursor, cut.to)
    }
    if (cursor < range.to) out.push({ ...range, from: cursor, to: range.to })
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

// ---------------------------------------------------------------------------
// The line alignment toggle: equivalent lines of the panes sit at the same vertical position,
// via block-widget spacer rows (alignPanes.js computes the maps, spacers.js renders them). Same
// shape as the dimming toggle above: module state read at instantiate, the registry's re-creation
// pass carrying the switch to every pane, scroll preserved.
// ---------------------------------------------------------------------------

/** Whether the panes pad their shorter sides so equivalent lines align — ON by default. */
let alignmentEnabled = true

/**
 * Whether the panes align their equivalent lines with spacer rows. The toggle's state, ON by
 * default (the ask of 2026-12-25): flipped off, every pane drops its spacers and returns to its
 * natural layout — the spacers are decorations, so nothing else moves.
 *
 * @returns {boolean}
 */
export function currentAlignment() {
  return alignmentEnabled
}

/**
 * Set the alignment toggle and re-create every mounted editor with it — the same pass
 * {@link setDimming} uses, scroll preserved. Editors mounted after the switch read the live state
 * at instantiate, so a pane layout entered later carries it too.
 *
 * @param {boolean} on
 * @returns {boolean} whether the toggle moved
 */
export function setAlignment(on) {
  const next = Boolean(on)
  if (next === alignmentEnabled) return false
  alignmentEnabled = next
  remountAll()
  return true
}

/**
 * This mount's spacer map and line height, or `null` when the pane carries no alignment
 * materials or the toggle is off. The peers' documents are read LIVE from the registry when their
 * views are alive (the editable result pane's edits must reach the maps), falling back to the
 * documents the selection carried at mount. Pure of the DOM beyond that read: the map arithmetic
 * is `alignmentSpacers`, tested headless.
 *
 * @param {object} entry the mount (alignment: {group, index, docs})
 * @returns {{ spacers: Map<number, number>, lineHeight: number }|null}
 */
function alignmentFor(entry) {
  const materials = entry.alignment
  if (!materials || !alignmentEnabled) return null
  const docs = materials.docs.map((fallback, i) => {
    // This pane's own document is the entry's: remountAll keeps `entry.doc` read from the live
    // view before the old one goes away, so it is the freshest text at re-creation time.
    if (i === materials.index) return entry.doc ?? fallback
    const peer = mounted.find(
      (other) =>
        other !== entry &&
        !other.destroyed &&
        other.alignment?.group === materials.group &&
        other.alignment?.index === i,
    )
    if (!peer) return fallback
    // A peer with a live view reads its live document; a peer mid re-creation (remountAll
    // destroyed its view before this microtask ran) reads `peer.doc`, which remountAll kept
    // fresh from the live view — never the stale selection-time document.
    if (peer.view) return peer.view.state.doc.toString?.() ?? peer.doc ?? fallback
    return peer.doc ?? fallback
  })
  const spacers = alignmentSpacers(docs, undefined, materials.insertions ?? null).get(materials.index) ?? new Map()
  if (!spacers.size) return null
  return { spacers, lineHeight: lineHeightPxOf(entry.parent) }
}

/**
 * Whether two spacer maps ask for the same rows: the same size and the same count per line. The
 * recompute dispatches only what moved, so a keystroke that changes nothing about the alignment
 * dispatches nothing.
 *
 * @param {Map<number, number>} a
 * @param {Map<number, number>|null|undefined} b
 * @returns {boolean}
 */
export function sameSpacerMap(a, b) {
  // A missing map is the empty map: "no spacers" and "spacers that ask for no rows" are the
  // same layout, and the recompute must not dispatch for the difference.
  const left = a instanceof Map ? a : new Map()
  const right = b instanceof Map ? b : new Map()
  if (left.size !== right.size) return false
  for (const [line, count] of left) {
    if (right.get(line) !== count) return false
  }
  return true
}

// There is no edit-time spacer rebuild — and there cannot be one: the set is provided DIRECTLY
// to the decorations facet (spacers.js's header — the facet's doc reserves vertical-layout
// influence for directly-provided sets), so it is fixed for the state's lifetime and no effect
// can move it. What an edit does NOT do is map it through either: CodeMirror re-runs the height
// builder with the SAME set at the new document's coordinates (HeightMap.applyChanges), so after
// an edit the spacer positions are stale against the edited document until the next re-creation.
// That window is narrow by construction: the editable pane is read-only at every hunk selection
// (editing lives in the block selection's result pane only), and any document change escalates
// the next selection repaint to a re-creation — the in-place path requires an unchanged document
// AND escalates when the fresh map differs from the rendered one (updateCodeEditor), every
// toggle re-creates (setAlignment / setDimming), and a file switch does. A stale set is never
// carried across a navigation.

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
 * positions on scroll. Attached at instantiate, when the view exists; the echo of a write is
 * consumed BY VALUE (wroteTop — the position recorded at the write), and the re-entrance flag
 * plus the position comparison keep a sync's own echoes from feeding it again.
 */
function attachScrollSync(entry) {
  // A fresh view carries no pending write echo: whatever the previous view's scroll pass left
  // in wroteTop is a position of a view that no longer exists — a stale match could consume
  // the new view's first event by mistake.
  entry.wroteTop = null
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
    // What keeps the group riding USER scrolls is CAUSAL, not temporal. The echo of a position
    // the page wrote to THIS pane — the jump's landing or the sync's write to it as a target —
    // is consumed BY VALUE (wroteTop, recorded at the write): it never drives the group,
    // whenever its event arrives. The 2026-12-25 report is what the old time-window got wrong:
    // settleUntil blocked EVERY scroll event of the pane for a full second after a jump, so a
    // reviewer who started scrolling the moment the landing settled got no sync until the
    // hidden timer expired. Two short windows remain, for what a value cannot name:
    // (1) settleUntil — the scrollIntoView landing, whose final position CodeMirror resolves
    // itself and may correct on the measure pass; (2) echoUntil — the measure corrections that
    // ride a write (EditorView.measure pins the anchor line when lazily-measured heights
    // correct, shifting scrollTop by the difference; propagating them was the 2026-12-24
    // cascade — a 3000 write landing the panes at 2589, a wheel cancelled outright) and the
    // echo targets of a sync write. Both are short and self-expiring.
    if (scrollEventIsWriteEcho(entry, el.scrollTop)) {
      entry.wroteTop = null
      return
    }
    if (!syncContributionAllowed(entry)) return
    const group = scrollGroups.get(entry.scrollGroup)
    if (!group) return
    const members = [...group]
    if (syncScrollTop(entry.view, members.map((member) => member.view))) {
      const top = el.scrollTop
      const echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
      for (const member of members) {
        if (member.view !== entry.view) {
          member.echoUntil = echoUntil
          // The value the sync just wrote to this target: its echo event is consumed by value
          // too, so the target rides user scrolls the moment the correction window expires.
          if (Number.isFinite(top)) member.wroteTop = top
        }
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
  // The alignment spacers, resolved per re-creation: the live toggle, the group's live peer
  // documents, the host's line height. An aligned mount carries the set even with an empty map
  // (see editorExtensions); `current` records the map the directly-provided set was built from —
  // the rendered truth the in-place path compares a fresh map against (a move escalates to this
  // re-creation, which rebuilds the set from the fresh map).
  const alignment = alignmentFor(entry)
  const spacerMap = alignment?.spacers ?? (entry.alignment ? new Map() : null)
  if (entry.alignment) entry.alignment.current = spacerMap
  // The blank blocks beside a single-line tint carry that tint AS WELL AS the line: the block is
  // the region's visual body on this pane, the line its participant — both keep the mark
  // (alignPanes.emptyRegionTints; the 2026-12-26 reversal of the 2026-12-25 move, which left the
  // participant line unlit beside its block). Without a spacer map this is a passthrough.
  const aligned = emptyRegionTints(
    entry.doc,
    paneDecorations(entry.dimming, entry.changeHighlight),
    spacerMap,
  )
  // The widget tints are a SHARED map: the widgets built from it read it at render time, and the
  // in-place repaint mutates it + patches the rendered DOM (spacers.js's header). Keeping the
  // reference on the mount is what lets updateCodeEditor reach the very map the widgets hold.
  if (entry.alignment) entry.alignment.tints = aligned.tints
  const state = editorStateFor({
    doc: entry.doc,
    readOnly: entry.readOnly,
    onChange: entry.onChange,
    dimming: aligned.kept,
    blockState: entry.block,
    spacers: spacerMap,
    spacerTints: aligned.tints,
    spacerLineHeight: alignment?.lineHeight ?? 18,
    // The gutter marks ride every mount (the dimming field's rule): the pane's change ranges,
    // each carrying its mark, turned into icons beside the line numbers — in THIS pane's glyph
    // table (the result pane's arrows, the sides' plus/minus).
    marks: entry.changeHighlight ?? [],
    marksPane: entry.paneKey ?? 'result',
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
      // The late pass: canvas-view's lazy block measurement moves `top` after the frame (the
      // spacer-row double count of 2026-12-26); re-landing the kept row once it settles keeps
      // the group aligned. A no-op where the landing held.
      scheduleScrollSettleCorrection(entry)
      // And the watcher: answers each self-move the moment it fires, so the misalignment
      // between the drift and the settle pass is never painted (the window of 2026-12-26,
      // second jump report).
      watchScrollDrift(entry)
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
 * Move one LIVE mount to a new selection IN PLACE — the selection repaint, not a re-creation (the
 * ask of 2026-12-25, second selection report). A selection change used to re-create the whole
 * editor set: the pane hosts' keys carried the selection, so every jump tore three full-file
 * views down and built them again, and the reviewer saw the panes clear between the two. The
 * hosts stay (their key is the pane, not the selection) and this carries the new model into the
 * live editors:
 *
 * <ul>
 *   <li><b>Read-only panes with an unchanged document AND an unmoved spacer map</b> — hunk-to-hunk
 *   and none-to-hunk moves — take ONE transaction: the decoration ranges are replaced through
 *   {@link setDimRanges}; the spacer tints ride the SHARED map the widgets read (mutated in
 *   place, the rendered DOM patched on top — spacers.js's header), the set itself staying fixed
 *   for the state's lifetime; and the scroll lands on the new target. No view goes away, so
 *   nothing clears.</li>
 *   <li><b>Anything that changes the state's SHAPE</b> — the document (a block's spliced result
 *   vs the merged document), the read-only facet (the block's editable result pane), the block
 *   range (its mapper is bound at state creation), or the spacer MAP (a directly-provided set
 *   cannot be re-pointed without a new state — spacers.js's header) — re-creates the view
 *   INSIDE the same host: the old view is destroyed, {@link instantiate} builds the new one on
 *   a microtask with the fresh map, and the host — and every listener attached to it — never
 *   leaves the document.</li>
 * </ul>
 *
 * <p>The scroll landing re-decides like a fresh selection jump: the line at the viewport's top
 * BEFORE the move is the prior position the stay/center check reads, and the kept landing
 * ({@link applyScrollToLine}'s jumpTarget) is cleared so the new target decides once.</p>
 *
 * @param {object|null|undefined} entry the mount ({@link mountCodeEditor}'s return)
 * @param {object} next this pane's new-model arguments — the same shape {@link mountCodeEditor}
 *        takes (doc, readOnly, dimming, changeHighlight, block, syncKey, onChange, scrollRow,
 *        scrollRowHeight, scrollToLine, alignment, paneKey, fileKey)
 * @returns {boolean} whether the mount carried the update (false when there is no live mount)
 */
export function updateCodeEditor(entry, next = {}) {
  if (!entry || entry.destroyed || !entry.parent?.isConnected) return false
  const prevDoc = entry.doc
  const prevReadOnly = entry.readOnly
  const prevBlock = entry.block
  const nextReadOnly = Boolean(next.readOnly)
  const nextDoc = typeof next.doc === 'string' ? next.doc : prevDoc
  const nextBlock = next.block ? { from: next.block.from, to: next.block.to } : null
  // Fields every path carries into the mount: instantiate reads them on the re-creation path,
  // the in-place path reads them after the dispatch.
  entry.doc = nextDoc
  entry.dimming = next.dimming ?? null
  entry.changeHighlight = next.changeHighlight ?? null
  entry.scrollToLine = next.scrollToLine ?? null
  entry.scrollRow = next.scrollRow ?? null
  entry.scrollRowHeight = next.scrollRowHeight ?? null
  if (next.alignment) entry.alignment = { ...entry.alignment, ...next.alignment }
  if (next.paneKey != null) entry.paneKey = next.paneKey
  if (next.fileKey != null) entry.fileKey = next.fileKey
  if ('syncKey' in next && next.syncKey !== entry.syncKey) {
    if (entry.syncKey && syncEntries.get(entry.syncKey) === entry) syncEntries.delete(entry.syncKey)
    entry.syncKey = next.syncKey
    if (entry.syncKey) syncEntries.set(entry.syncKey, entry)
  }
  if ('onChange' in next) entry.onChange = next.onChange
  // The in-place path: read-only on both sides, no block on either (its mapper is bound at state
  // creation and cannot be re-pointed without one), the same document, AND a spacer map that has
  // not moved — a moved map means the rendered blank rows no longer sit where the panes' anchors
  // are, and a directly-provided set cannot be re-pointed without a new state (spacers.js's
  // header), so such a move escalates to the re-creation path below. Everything else — including
  // any move involving the editable result pane — re-creates the view regardless.
  let inPlace =
    Boolean(entry.view) &&
    prevReadOnly === nextReadOnly &&
    prevBlock == null &&
    nextBlock == null &&
    prevDoc === nextDoc
  let spacerMap = null
  if (inPlace) {
    // The spacer map the new decorations ask for: the live peers' documents feed it (the same
    // read instantiate makes), compared against the map the RENDERED set was built from.
    const alignment = alignmentFor(entry)
    spacerMap = alignment?.spacers ?? (entry.alignment ? new Map() : null)
    if (
      spacerMap instanceof Map &&
      entry.alignment?.current instanceof Map &&
      !sameSpacerMap(spacerMap, entry.alignment.current)
    ) {
      inPlace = false
    }
  }
  if (inPlace) {
    if (entry.alignment) entry.alignment.current = spacerMap
    const aligned = emptyRegionTints(
      entry.doc,
      paneDecorations(entry.dimming, entry.changeHighlight),
      spacerMap,
    )
    // ONE transaction: the decoration ranges are replaced. The spacer tints are not a
    // transaction — the set is fixed for the state's lifetime — so the SHARED map the widgets
    // read is mutated in place and the rendered DOM is patched on top of it (a spacer not yet
    // rendered picks the new tint up on its next render; spacers.js's header).
    // ONE transaction carries both repaints: the tint ranges and the gutter marks (the marks'
    // field rebuilds from the fresh range list against the unchanged document).
    entry.view.dispatch({
      effects: [setDimRanges.of(aligned.kept ?? []), setClassMarks.of(entry.changeHighlight ?? [])],
    })
    const tints = entry.alignment?.tints
    if (tints instanceof Map) {
      tints.clear()
      for (const [lineNo, tintClass] of aligned.tints) tints.set(lineNo, tintClass)
      retintSpacerDom(entry.view.dom, tints)
    }
    // The position BEFORE the move is the prior one the landing decision reads.
    entry.priorScrollLine = topVisibleLineOf(entry.view)
    const el = scrollElementOf(entry.view)
    const lineHeight = rowHeightOf(entry.view)
    entry.priorScrollRow =
      el && Number.isFinite(el.scrollTop) && lineHeight > 0
        ? Math.max(0, Math.round(el.scrollTop / lineHeight))
        : null
    entry.preservedScrollLine = null
    entry.jumpTarget = null
    entry.jumpRow = null
    applyScrollToLine(entry)
    scheduleScrollCorrection(entry)
    return true
  }
  // The re-creation path: the view is rebuilt inside the SAME host — the host and its listeners
  // never leave the document, so the panes do not clear.
  // THE PRIOR POSITION IS CAPTURED BEFORE THE OLD VIEW GOES (the ask of 2026-12-26, jump report):
  // the landing decision's stay/center check reads where the reviewer WAS, and this path used to
  // destroy the view without recording it — the re-created mount then decided from the prior the
  // ORIGINAL mount had captured (or none at all), so a jump that escalates a pane landed it on a
  // different row than its synced peers: the left side misaligned in canvas (measured 2026-12-26:
  // ours 15834px against the merge panes' 15173px after a card-to-hunk-5 jump, back when that
  // jump swapped the left pane's document). The in-place path has always captured here; this
  // mirrors it, on the live view, before the destroy.
  if (entry.view) {
    entry.priorScrollLine = topVisibleLineOf(entry.view)
    const priorEl = scrollElementOf(entry.view)
    const priorLineHeight = rowHeightOf(entry.view)
    entry.priorScrollRow =
      priorEl && Number.isFinite(priorEl.scrollTop) && priorLineHeight > 0
        ? Math.max(0, Math.round(priorEl.scrollTop / priorLineHeight))
        : null
  }
  entry.readOnly = nextReadOnly
  entry.block = nextBlock
  entry.preservedScrollLine = null
  entry.jumpTarget = null
  entry.jumpRow = null
  detachScrollSync(entry)
  detachScrollbarDrag(entry)
  entry.view?.destroy?.()
  entry.view = null
  entry.renderer = null
  // A generation bump abandons an in-flight instantiate (waiting on the canvas import) instead
  // of letting it mount a view under the shape it was no longer asked for.
  entry.gen++
  queueMicrotask(() => {
    void instantiate(entry)
  })
  return true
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

// canvas-view's idle measure pass starts ~30ms after the frame and steps every 16ms until the
// heights settle; the observed drift is done by ~60ms after the rAF correction (traced
// 2026-12-26). The settle pass waits past all of it.
const SCROLL_SETTLE_MS = 150

/**
 * The LATE landing correction, canvas only (the ask of 2026-12-26, jump report: the left side
 * misaligned after a card-to-hunk-5 jump). canvas-view counts a block widget's rows lazily: a
 * spacer standing far above the first render window counts as ZERO rows in the height map until
 * the idle measure pass expands it, and `keepAnchor` then moves `top` to hold whatever sat at
 * the viewport top when the landing write hit the STALE map — so the panes land identically and
 * drift apart afterwards (measured: ours ended at 16025px against the merge panes' 15364, the
 * 39 spacer rows above the anchor counted twice over; the left pane showed the change region
 * 39 rows below its top). The row target is kept once decided, so re-applying it after the
 * measure passes settle lands the SAME row on the CORRECT map. Where nothing drifted the write
 * matches the current position, moves nothing and fires no event — the pass is a no-op on every
 * jump that was already fine, which is why it is safe to run on every canvas mount. The DOM
 * renderer resolves positions inside CodeMirror and never drifted; it gets no settle pass.
 *
 * @param {object} entry the mount (gen-checked: a later re-creation abandons this pass)
 */
function scheduleScrollSettleCorrection(entry) {
  const gen = entry.gen
  setTimeout(() => {
    if (entry.destroyed || gen !== entry.gen) return
    if (entry.renderer !== EDITOR_RENDER_CANVAS) return
    applyScrollToLine(entry)
  }, SCROLL_SETTLE_MS)
}

// The drift watcher's re-land budget: canvas-view's measure passes step every 16ms until the
// heights settle, so a handful of answers covers them; past that the settle pass owns the
// window and the watcher stands down.
const SCROLL_DRIFT_BUDGET = 6

/**
 * Answer canvas-view's OWN moves of `top` the moment they fire (the ask of 2026-12-26, after the
 * jump report: "when I return from bottom one to above these is small window when it is
 * misaligned and then corrects itself"). The settle pass waits the measure passes OUT (~150ms);
 * between a `keepAnchor` move (~30-60ms after the landing) and that pass, the misalignment was
 * PAINTED — the window the reviewer saw. This listener re-lands on the first self-move, so the
 * drift and the re-land happen inside one task and nothing wrong is ever on screen.
 *
 * Armed only for a selection jump's kept row target (the drift is the jump's landing being moved
 * under it): a preserved line (a toggle) carries no kept row, and a user's own scroll inside the
 * short window is answered like a drift — the trade of killing the window at all. Own writes are
 * consumed by value (`wroteTop`), so a re-land's echo never answers itself.
 *
 * @param {object} entry the mount (gen-checked: a later re-creation abandons this watcher)
 */
function watchScrollDrift(entry) {
  const el = entry.view && scrollElementOf(entry.view)
  if (!el || typeof el.addEventListener !== 'function') return
  // Only a selection jump's kept row on the alignment grid: preservedScrollLine (a toggle's
  // restore) carries no row, and with the toggle off there are no spacer rows to drift over.
  if (entry.preservedScrollLine != null || entry.scrollRow == null || !alignmentEnabled) return
  const gen = entry.gen
  let left = SCROLL_DRIFT_BUDGET
  const off = () => el.removeEventListener?.('scroll', onScroll)
  function onScroll() {
    if (entry.destroyed || gen !== entry.gen || left <= 0 || !entry.view) {
      off()
      return
    }
    const live = scrollElementOf(entry.view)
    if (!live) {
      off()
      return
    }
    const target = Math.max(0, (entry.jumpRow ?? entry.scrollRow) * rowHeightOf(entry.view))
    // At the target already, or at our own write's echo: nothing to answer.
    if (Math.abs(live.scrollTop - target) < 1) return
    if (entry.wroteTop != null && Math.abs(live.scrollTop - entry.wroteTop) < 1) return
    left--
    applyScrollToLine(entry)
  }
  el.addEventListener('scroll', onScroll)
  setTimeout(off, SCROLL_SETTLE_MS + 50)
}

// The scrollIntoView landing's settle window — the one landing whose final position a value
// cannot name (CodeMirror resolves it itself, and the measure pass may correct it), so its
// echo is suppressed by TIME rather than consumed by value (wroteTop). Every other write uses
// the value-consumed echo plus the short correction window (SYNC_ECHO_WINDOW_MS).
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
  const lineHeight = rowHeightOf(view)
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
  const lineHeight = rowHeightOf(view)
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
 * The same landing decision as {@link jumpScrollLine}, in the SHARED ALIGNMENT GRID's row space
 * (0-based rows) instead of a pane's line space — the ask of 2026-12-25: with spacers, the change
 * region occupies the SAME rows in every pane, so the jump targets one row and each pane writes
 * `row * lineHeight`, landing the group's scrollTop identically. A pure insertion or deletion has
 * an empty focus on one side, whose line is the anchor AFTER the block (a row BELOW the region);
 * a row target read off the side that carries the lines (sourcePanes.alignedScrollRegion) is the
 * region's top in all of them, which a per-pane line cannot express.
 *
 * <p>Identical branches to the line rule: STAY when the region is already fully visible where the
 * reviewer was, CENTER when it is shorter than the viewport, otherwise TOP-STICK at the region's
 * top. `null` when the region is missing or malformed — the caller keeps its plain row.</p>
 *
 * @param {number|null|undefined} priorTopRow the 0-based row at the top of the prior set's
 *   viewport, or null when there is none (a file's first jump)
 * @param {number|null|undefined} fromRow the region's first row, 0-based
 * @param {number|null|undefined} toRow the region's last row, 0-based, inclusive
 * @param {number|null|undefined} visibleLines how many rows the viewport holds
 * @returns {number|null} the 0-based row to land the viewport top on
 */
export function jumpScrollRow(priorTopRow, fromRow, toRow, visibleLines) {
  if (!Number.isInteger(fromRow) || fromRow < 0 || !Number.isInteger(toRow) || toRow < fromRow) return null
  const blockRows = toRow - fromRow + 1
  const visible = Number.isInteger(visibleLines) && visibleLines > 0 ? visibleLines : null
  if (visible && Number.isInteger(priorTopRow) && priorTopRow >= 0) {
    if (fromRow >= priorTopRow && toRow <= priorTopRow + visible - 1) return priorTopRow
  }
  if (visible && blockRows < visible) {
    const pad = Math.floor((visible - blockRows) / 2)
    return Math.max(0, fromRow - pad)
  }
  return fromRow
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
 * The 0-based row at the TOP of the PREVIOUS selection's pane of the same kind — the row-space
 * sibling of {@link priorTopLineOf}, read off the prior view's scroller while it is still alive.
 * With no word wrap every row is exactly one line height, so `scrollTop / lineHeight` IS the row
 * (the same exactness the canvas jump's write relies on); rounding to the nearest row is enough
 * for the stay/center decision. `null` when there is no prior view or no readable position.
 *
 * @param {object} entry the mounting entry (fileKey, paneKey, scrollGroup)
 * @returns {number|null} the 0-based top row, or null
 */
function priorTopRowOf(entry) {
  if (!entry.fileKey || !entry.paneKey) return null
  let row = null
  for (const other of mounted) {
    if (other === entry || other.destroyed || !other.view) continue
    if (other.fileKey !== entry.fileKey || other.paneKey !== entry.paneKey) continue
    if (other.scrollGroup === entry.scrollGroup) continue
    const el = scrollElementOf(other.view)
    const lineHeight = rowHeightOf(other.view)
    if (el && Number.isFinite(el.scrollTop) && lineHeight > 0) {
      row = Math.max(0, Math.round(el.scrollTop / lineHeight))
    }
  }
  return row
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
  const lineHeight = rowHeightOf(view)
  const visibleLines = Math.max(1, Math.floor(viewportPx / lineHeight))
  return jumpScrollLine(entry.priorScrollLine, focus.from, focus.to, visibleLines)
}

/**
 * The row-space landing decision for one pane, once: the region's row span (the model's
 * `scrollRow` / `scrollRowHeight` — the SAME rows in every pane), the viewport's row capacity, and
 * the prior set's top row. `null` when there is nothing to decide from (no viewport measured yet):
 * the caller keeps the plain row, and the rAF correction pass decides when the heights are real.
 *
 * @param {object} entry the mount (scrollRow, scrollRowHeight, priorScrollRow)
 * @param {object} view the built view
 * @returns {number|null} the 0-based row to land on, or null
 */
function decideJumpRow(entry, view) {
  const el = scrollElementOf(view)
  const viewportPx = el && Number.isFinite(el.clientHeight) ? el.clientHeight : 0
  if (viewportPx <= 0) return null
  const lineHeight = rowHeightOf(view)
  const visibleLines = Math.max(1, Math.floor(viewportPx / lineHeight))
  const height = Number.isInteger(entry.scrollRowHeight) && entry.scrollRowHeight > 0 ? entry.scrollRowHeight : 1
  return jumpScrollRow(entry.priorScrollRow, entry.scrollRow, entry.scrollRow + height - 1, visibleLines)
}

/**
 * Scroll the built view to where it should show: a RE-CREATED mount restores the line it was
 * showing (`entry.preservedScrollLine`, kept by remountAll so a toggle does not move the view);
 * a fresh mount with ALIGNMENT ON lands the selection's jump on the change region's ROW
 * ({@link jumpScrollRow}) — the same row in every pane, so the group's scrollTop is identical;
 * otherwise (alignment off, or no region row) the legacy line path runs, landing where
 * {@link jumpScrollLine} decides on the pane's own focus line.
 *
 * <p>THE ROW WRITE IS UNIFORM (the ask of 2026-12-25): with no word wrap every row — code line or
 * spacer block — is exactly one `lineHeight`, and the row grid starts at scrollTop 0 in both
 * renderers (the canvas scroller's `scrollTop` is a defined property, the DOM scroller native
 * overflow), so `scrollTop = row * lineHeight` lands the viewport top on that row in EITHER
 * renderer with no per-renderer arithmetic. The legacy line path keeps its split — the DOM view's
 * `scrollIntoView` resolves the position itself, the canvas adds the spacer rows above the line —
 * because a LINE target needs the pane's own map to become a pixel; a ROW target does not.</p>
 *
 * <p>The `lineHeight` of every one of those writes is {@link rowHeightOf} — the RENDERED row box
 * off the scroller — never `view.lineHeight`, a property CodeMirror's view does not have: its
 * `|| 18` fallback computed each row→pixel conversion against 18 while the rows render at 17.4,
 * drifting ~3.5% of the scroll depth and landing deep jumps past the render margin with the
 * change region never drawn (the invisible hunk 7 of 2026-12-25).</p>
 */
function applyScrollToLine(entry) {
  const view = entry.view
  if (!view) return
  // ROW-TARGETED JUMP (alignment on): one row for the change region — alignmentSpacers puts the
  // region at the SAME row in every pane, so writing `row * lineHeight` lands the group's scrollTop
  // identically. A pure insertion/deletion's empty side has no line at the region's top (it is
  // inside a spacer block), which a line target cannot express — the row can. The decision is kept
  // once made, but an UNMEASURED pass (no viewport yet) decides nothing and leaves the row null, so
  // the rAF correction — when the heights are real — decides then; until then the plain row lands.
  if (entry.preservedScrollLine == null && entry.scrollRow != null && alignmentEnabled) {
    if (entry.jumpRow == null) entry.jumpRow = decideJumpRow(entry, view)
    const el = scrollElementOf(view)
    if (!el) return
    const lineHeight = rowHeightOf(view)
    // The landing write RECORDS ITS VALUE (wroteTop) so its echo event is consumed by value —
    // the pane rides user scrolls the moment the correction window expires, not a second later
    // (the 2026-12-25 report). Only a write that MOVED opens the window: the rAF correction
    // re-applies every jump, and a re-apply landing on the same pixels fires no event and must
    // not extend the swallow.
    const before = el.scrollTop
    el.scrollTop = Math.max(0, (entry.jumpRow ?? entry.scrollRow) * lineHeight)
    if (el.scrollTop !== before) {
      entry.wroteTop = el.scrollTop
      entry.echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
    }
    return
  }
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
  // The scrollIntoView landing resolves its final position INSIDE CodeMirror (and the measure
  // pass may correct it) — a value cannot name that echo, so THIS branch alone keeps the time
  // window: the pane does not drive the group until the landing and its corrections settle.
  // The canvas write below records its value instead — echo consumed by value, like the row
  // branch above.
  if (entry.renderer === EDITOR_RENDER_DOM && typeof view.dispatch === 'function') {
    entry.settleUntil = Date.now() + SETTLE_WINDOW_MS
    view.dispatch({ effects: EditorView.scrollIntoView(block.from, { y: 'start' }) })
    return
  }
  const el = scrollElementOf(view)
  if (!el) return
  const lineHeight = rowHeightOf(view)
  // The canvas view's write is in raw line heights, so spacer rows above the target line count
  // too — otherwise a jump lands short by exactly the alignment this pane was given (the DOM
  // branch needs no such arithmetic: CodeMirror's scrollIntoView resolves the position itself).
  const spacerRows = alignmentEnabled ? spacerRowsBefore(entry.alignment?.current, line) : 0
  const before = el.scrollTop
  el.scrollTop = Math.max(0, (line - 1 + spacerRows) * lineHeight)
  if (el.scrollTop !== before) {
    entry.wroteTop = el.scrollTop
    entry.echoUntil = Date.now() + SYNC_ECHO_WINDOW_MS
  }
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
 *           scrollToLine?: number|null, scrollRow?: number|null, scrollRowHeight?: number|null,
 *           paneKey?: string|null, fileKey?: string|null,
 *           alignment?: {group: string, index: number, docs: string[]}|null }} options
 * @returns {object|null} the registry entry, or `null` without a DOM
 */
export function mountCodeEditor({ parent, doc = '', readOnly = false, onChange = null, syncKey = null, dimming = null, changeHighlight = null, block = null, scrollGroup = null, scrollToLine = null, scrollRow = null, scrollRowHeight = null, paneKey = null, fileKey = null, alignment = null } = {}) {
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
    // The 1-based line the selection names: the LEGACY jump target (alignment off, or no region
    // row), applied once the view exists (applyScrollToLine), and kept on the entry so a renderer
    // switch scrolls there again.
    scrollToLine,
    // The selection jump's ROW-TARGET (alignment on): the change region's first row in the shared
    // alignment grid — the SAME row in every pane, so `row * lineHeight` lands the group's scrollTop
    // identically (sourcePanes.alignedScrollRegion). `scrollRowHeight` is the rows the region
    // spans, for the jump's center decision. `jumpRow` is the landing once decided (kept), and
    // `priorScrollRow` the prior set's top row the stay/center check reads.
    scrollRow,
    scrollRowHeight,
    jumpRow: null,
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
    // The alignment materials: {group, index, docs} — the editor set's scroll group, this pane's
    // position in the set (the LAST is the anchor the others align against), and the set's
    // documents at selection time (peer edits read live from the registry instead). `current` is
    // the map the mount's directly-provided spacer set was built from — the re-creation rebuilds
    // it, the in-place path compares a fresh map against it, and `tints` is the SHARED map the
    // widgets read (instantiate stores it; the in-place repaint mutates it + patches the DOM).
    alignment,
    // The line at the top of the PREVIOUS set's viewport for this pane, captured at mount time
    // while that view is still alive — the selection jump's "already fully visible, stay" check
    // reads it (jumpScrollLine), and priorScrollRow its row-space sibling (jumpScrollRow).
    priorScrollLine: null,
    priorScrollRow: null,
    onScroll: null,
    view: null,
    renderer: null,
    gen: nextGen++,
    destroyed: false,
    wasConnected: false,
  }
  entry.priorScrollLine = priorTopLineOf(entry)
  entry.priorScrollRow = priorTopRowOf(entry)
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
 * Drop every mount whose parent has left the document — the registry's prune on its own. The
 * page no longer calls it directly: the editor frame is static (mounted once per file, hidden
 * across the diff boundary rather than deleted), so the only thing that detaches a host is a
 * file switch, and the next file's mounts run {@link mountCodeEditor}'s prune over the old
 * file's detached hosts. Kept exported for the tests and for any future caller that unmounts
 * panes without mounting anything else.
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
 * The text a whole-line block replacement inserts: the block's code kept whole-line-shaped.
 *
 * <p>The tracked range spans whole lines (its end sits at the next line's start), so code without
 * a line ending would carry the replaced line's terminator away and pull the line below up onto
 * the block's last line — two statements on one (2026-12-28, RoleEnum: the custom proposer's
 * single-line answer spliced over the COUNT line joined the static_values line onto it). A
 * non-empty code without ending gets one, the rule the merged document's splice states; EMPTY
 * code leaves an empty line at the block — where a code-less fix path says the reviewer writes —
 * instead of deleting the block's line out from under the decision.</p>
 *
 * @param {string} code the block's new text
 * @returns {string} the text to insert over the whole-line range
 */
export function blockCodeReplacement(code) {
  if (code.length === 0) return '\n'
  return code.endsWith('\n') ? code : `${code}\n`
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
 * <p><b>Whole-line replacement keeps whole-line structure.</b> The tracked range spans whole
 * lines — its end sits at the NEXT line's start — so code without a line ending would carry the
 * replaced line's terminator away with it and pull the line below up onto the block's last line
 * (2026-12-28, RoleEnum: the custom proposer's single-line answer spliced over the COUNT line
 * joined the static_values line onto it, two statements on one). A non-empty code without ending
 * gets one here, the same rule the merged document's splice states; EMPTY code leaves an empty
 * line at the block — the place a code-less fix path says the reviewer writes — rather than
 * deleting the block's line out from under the decision.</p>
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
    const replacement = blockCodeReplacement(code)
    if (doc.slice(from, to) === replacement) return false
    view.dispatch({ changes: { from, to, insert: replacement } })
    // The mapper listener has already run (dispatch is synchronous and the listener is
    // registered first): the deleted range collapsed to a point at `from`. Extend it over the
    // inserted text, which is where the block is now.
    block.to = block.from + replacement.length
    return true
  }
  if (doc === code) return false
  view.dispatch({ changes: { from: 0, to: doc.length, insert: code } })
  return true
}
