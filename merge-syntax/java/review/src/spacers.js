/**
 * The blank-row spacers that align the panes' equivalent lines (`src/alignPanes.js` computes the
 * maps; this module is the CodeMirror half that puts blank rows into the editors).
 *
 * <p>The mechanism, and the reasons for each piece:</p>
 * <ul>
 *   <li><b>Block widget decorations, never text.</b> A spacer is a `WidgetType` rendered between
 *   lines (`block: true`, `side: -1` before the target line), so it is not document content:
 *   `state.doc.toString()` is byte-identical with and without spacers, line numbering is untouched
 *   (the gutter shows nothing opposite a spacer row because a spacer row is not a line), and the
 *   widget ignores events — clicking a spacer places no cursor inside a fake line.</li>
 *   <li><b>A DIRECT decoration-set facet entry, not a state field.</b> A spacer changes the
 *   editor's vertical layout structure — its height is part of the document's height — and the
 *   `EditorView.decorations` facet's doc reserves that influence for directly-provided sets:
 *   "Only decoration sets provided directly are allowed to influence the editor's vertical
 *   layout structure. The ones provided as functions are called _after_ the new viewport has
 *   been computed, and thus **must not** introduce block widgets." So `buildSpacers` builds the
 *   set once per mount and the mount provides it directly; the set is fixed for the state's
 *   lifetime, and the paths that move the map re-anchor it on the next re-creation — a selection
 *   whose fresh map differs from the rendered one escalates (`codeEditor.updateCodeEditor`), as
 *   do every toggle and a file switch. Both renderers read the same facet: the DOM view renders
 *   the widget DOM between lines and counts it in the height map; canvas-view's BlockLayer
 *   places the widget's DOM over the canvas and counts its rows from the measured height (its
 *   `estimatedHeight` is what keeps scrolling and height measurement from jumping before the
 *   measure lands).</li>
 *   <li><b>Tints are imperative, not baked into the set.</b> A selection change repaints the LIVE
 *   view without re-creating it (the ask of 2026-12-25, second selection report), but a directly
 *   provided set is fixed for the state's lifetime. The widget therefore reads its tint from the
 *   shared `tints` map AT RENDER TIME (`toDOM`), and {@link retintSpacerDom} patches the class of
 *   the spacers already in the DOM — a spacer that has not rendered yet picks the new tint up on
 *   its next render. `eq` deliberately ignores the tint: a retint is a class patch, not a redraw.</li>
 *   <li><b>Exact heights.</b> The spacer's height is `lines * lineHeight` with the SAME lineHeight
 *   in `toDOM`, `estimatedHeight` and the row arithmetic — or the two panes drift. The mount
 *   derives the lineHeight from the editor host's computed style (`codeEditor.lineHeightPxOf`:
 *   the page sets `font: 12px/1.45` on the host, and both renderers lay text out at that box), so
 *   a spacer row is exactly as tall as a code row in either renderer.</li>
 * </ul>
 *
 * <p>What the field channel this replaced actually did (measured 2026-12-25, on the real report):
 * `decorations.from(field)` is a COMPUTE provider — `Facet.from` builds it from the field, and
 * `state.facet()` resolves the compute to its value BEFORE `staticDeco`'s function filter runs,
 * so the field's widgets were counted in the height map all along (the align on/off scroll-height
 * delta matched the spacer rows exactly). The invisible hunk 7 was therefore never the height: it
 * was the row→pixel arithmetic reading `view.lineHeight` — a property CodeMirror's view does not
 * have (the oracle's pre-measurement guess is `defaultLineHeight`) — so every scroll write
 * computed against the `|| 18` fallback while the rows render at 17.4px, drifting ~3.5% of the
 * scroll depth: the region landed 55 rows past its target, beyond the render margin, and the
 * focus never rendered. `codeEditor.rowHeightOf` (the scroller's rendered box) is the fix.</p>
 *
 * <p>Document edits do NOT map the set: `HeightMap.applyChanges` re-runs the builder with the
 * SAME set at the new document's coordinates, so after an edit the spacer positions are stale
 * against the edited document — re-interpreted at their old numbers — until the next
 * re-creation. The window is narrow by construction: the panes are read-only at every hunk
 * selection (editing lives in the block selection's result pane only), and any document change
 * escalates the next selection repaint to a re-creation (the in-place path requires an unchanged
 * document — `codeEditor.updateCodeEditor`), which rebuilds the set from the fresh map; every
 * toggle and a file switch re-create too. A stale set is never carried across a navigation.</p>
 *
 * <p>The map this module consumes: `Map<lineNo, count>`, `lineNo` 1-based — `count` blank rows
 * BEFORE that line — and the end-of-document sentinel `lineCount + 1` for rows AFTER the final
 * line (attached at `doc.length` with `side: 1`). Counts `<= 0` are skipped.</p>
 */
import { Decoration, WidgetType } from '@codemirror/view'

/**
 * One spacer's blank rows: `lines` rows of the editor's line height. `eq` compares the count, the
 * line height AND the line it stands before so CodeMirror does not redraw an unchanged spacer
 * (and canvas-view's widget reuse keeps its measured height) — deliberately NOT the tint: a
 * retint patches the rendered DOM's class ({@link retintSpacerDom}), it is not a redraw.
 * `ignoreEvent` keeps the spacer out of every interaction.
 *
 * <p>The tint is read from the SHARED `tints` map (`Map<lineNo, className>`) at render time, not
 * baked in at construction: the set is fixed for the state's lifetime, but a selection change
 * repaints the tints on the live view (alignPanes' `emptyRegionTints` paints the blank block
 * beside a marked single-line region — the block is the region's visual body on this pane, and for
 * a participant line the block carries the same tint the line keeps, 2026-12-26; an ANCHOR line
 * keeps no tint of its own, so the block is the ONLY place its change's tint shows, 2026-12-26
 * third report). The class joins the widget's own, so the page's compound
 * `.cm-diff-spacer.<tint>` rule paints the block.</p>
 */
export class SpacerWidget extends WidgetType {
  /**
   * @param {number} lines how many blank rows
   * @param {number} lineHeight the editor's line height in px
   * @param {Map<number, string>} [tints] the SHARED tint map this widget reads at render time
   * @param {number} [lineNo] the 1-based line this spacer stands before — the tint map's key and
   *        the `data-spacer-line` attribute {@link retintSpacerDom} patches by
   */
  constructor(lines, lineHeight, tints, lineNo) {
    super()
    this.lines = lines
    this.lineHeight = lineHeight
    this.tints = tints instanceof Map ? tints : new Map()
    this.lineNo = Number.isInteger(lineNo) ? lineNo : 0
  }

  /** @param {SpacerWidget} other */
  eq(other) {
    return (
      other instanceof SpacerWidget &&
      other.lines === this.lines &&
      other.lineHeight === this.lineHeight &&
      other.lineNo === this.lineNo
    )
  }

  /** @returns {HTMLElement} */
  toDOM() {
    const el = document.createElement('div')
    el.className = spacerClass(this.tints, this.lineNo)
    // The attribute the in-place retint patches by: a selection change mutates the shared map and
    // calls retintSpacerDom, which finds the rendered spacers by their line.
    el.setAttribute('data-spacer-line', String(this.lineNo))
    // FLOOR the pixel height — do NOT write `lines * lineHeight` verbatim. canvas-view counts a
    // block widget's rows as `ceil(offsetHeight / lineHeight - 0.01)` off the element's INTEGER
    // offsetHeight (BlockLayer.rowsOf reads `r.target.offsetHeight`), and that 0.01-row tolerance
    // is smaller than the ~0.5px offsetHeight's rounding adds. An exact `32 * 17.4 = 556.8px`
    // height rounds its offsetHeight UP to 557, divides back to 32.0015 rows, and the spacer comes
    // out a row TALLER than the lines it stands for — everything below it in the pane then sits a
    // row off the panes it aligns with (observed 2026-12-25: the 32-row spacer under ours L410).
    // It only bites when the fractional part of `lines * lineHeight` lands in the half-pixel band
    // that rounds up past the tolerance, so it looks random per gap size. Flooring keeps
    // offsetHeight <= lines * lineHeight for EVERY line height, so the count is exactly `lines`;
    // the cost is at most one pixel of hatch. This is also the height the DOM view lays out at,
    // so both renderers show the same box.
    el.style.height = `${Math.floor(this.lines * this.lineHeight)}px`
    return el
  }

  /**
   * The height the measure pass uses before the DOM lands. This stays the EXACT `lines *
   * lineHeight` — it does not need the floor `toDOM` applies. canvas-view's row count
   * (`ceil(h / lineHeight - 0.01)`) already yields exactly `lines` for the exact float (the -0.01
   * absorbs the fraction); the floor is only needed on the element's INTEGER `offsetHeight`,
   * which rounds up past that tolerance. Both numbers therefore count as `lines` rows, so the
   * pre- and post-measure heights never disagree and scrolling does not jump.
   * A GETTER, not a method: the base `WidgetType` declares `get estimatedHeight() { return -1; }`
   * and the height map reads `widget.estimatedHeight` as a PROPERTY (view's `point()` feeds it to
   * `HeightMapBlock`). A method there lands a function object in the height arithmetic — every
   * comparison of a function is false, the height goes NaN, and the first viewport query walks
   * `Text.lineInner` off the tree (the DOM-renderer crash of 2026-12-25).
   */
  get estimatedHeight() {
    return this.lines * this.lineHeight
  }

  /** Spacers are never the target of an event: no cursor, no selection, no drag. */
  ignoreEvent() {
    return true
  }
}

/**
 * The class a spacer's element carries for the tint map's current value at `lineNo` — the ONE
 * spelling `toDOM` and {@link retintSpacerDom} share, so a rendered spacer and a later-rendered
 * one never disagree.
 *
 * @param {Map<number, string>} tints the shared tint map
 * @param {number} lineNo the spacer's line
 * @returns {string}
 */
function spacerClass(tints, lineNo) {
  const tint = tints instanceof Map ? tints.get(lineNo) : undefined
  return typeof tint === 'string' && tint ? `cm-diff-spacer ${tint}` : 'cm-diff-spacer'
}

/** The 1-based start offset of a document line, computed without CodeMirror's line machinery. */
function lineFrom(doc, lineNo) {
  let from = 0
  for (let n = 1; n < lineNo; n++) {
    const nl = doc.indexOf('\n', from)
    if (nl < 0) return doc.length
    from = nl + 1
  }
  return from
}

/**
 * The blank rows the map puts before a 1-based line — the row offset a scroll target needs once
 * spacers sit above it: every spacer whose line is at or before `lineNo` pushes that line down.
 * The end-of-document sentinel never counts (it sits after every line).
 *
 * @param {Map<number, number>|null|undefined} map
 * @param {number} lineNo 1-based
 * @returns {number}
 */
export function spacerRowsBefore(map, lineNo) {
  if (!(map instanceof Map) || !Number.isInteger(lineNo)) return 0
  let rows = 0
  for (const [line, count] of map) {
    if (Number.isInteger(line) && line <= lineNo && count > 0) rows += count
  }
  return rows
}

/**
 * The decoration ranges one spacer map asks for: a block widget per entry, `side: -1` before the
 * target line, `side: 1` at the document's end for the sentinel. Entries with a non-positive or
 * non-integer count are dropped; a line number past the document's last line is treated as the
 * end-of-document sentinel.
 *
 * <p>`tints` (`Map<lineNo, className>`, the same keys as the map) is the SHARED map every widget
 * reads at render time — alignPanes' `emptyRegionTints` produces it when the blank block beside a
 * marked single-line region carries the region's tint (a participant line keeps the same tint; an
 * anchor line keeps none, the block being the tint's only home there). The widget keeps the
 * reference, not the value: the map mutates in place on a selection change and the DOM is retinted
 * on top of that ({@link retintSpacerDom}).</p>
 *
 * @param {Map<number, number>|null|undefined} map
 * @param {string} doc the document the line numbers name
 * @param {number} lineHeight the editor's line height in px
 * @param {Map<number, string>|null|undefined} [tints]
 * @returns {import('@codemirror/state').Range<import('@codemirror/view').Decoration>[]}
 */
export function spacerRanges(map, doc, lineHeight, tints) {
  if (!(map instanceof Map) || typeof doc !== 'string') return []
  const lineCount = doc.split('\n').length
  const ranges = []
  for (const [lineNo, count] of map) {
    if (!Number.isInteger(count) || count <= 0) continue
    if (!Number.isInteger(lineNo)) continue
    const widget = new SpacerWidget(count, lineHeight, tints, lineNo)
    if (lineNo > lineCount) {
      ranges.push(Decoration.widget({ widget, block: true, side: 1 }).range(doc.length))
    } else if (lineNo >= 1) {
      ranges.push(Decoration.widget({ widget, block: true, side: -1 }).range(lineFrom(doc, lineNo)))
    }
  }
  return ranges
}

/**
 * The decoration set one spacer map asks for — sorted, per `Decoration.set`'s contract. The mount
 * provides the set DIRECTLY (`EditorView.decorations.of(...)`): the facet's doc reserves
 * vertical-layout influence for directly-provided sets (this module's header).
 *
 * @param {Map<number, number>|null|undefined} map
 * @param {string} doc the document the line numbers name
 * @param {number} lineHeight the editor's line height in px
 * @param {Map<number, string>|null|undefined} [tints] the SHARED tint map the widgets read
 * @returns {import('@codemirror/state').RangeSet<import('@codemirror/view').Decoration>}
 */
export function buildSpacers(map, doc, lineHeight, tints) {
  return Decoration.set(spacerRanges(map, doc, lineHeight, tints), true)
}

/**
 * Repaint the tints of the spacer rows already rendered under `root` — the selection-change
 * channel: the set is fixed for the state's lifetime, so `updateCodeEditor` mutates the shared
 * tint map and calls this to move the class on the live DOM. A spacer that has not rendered yet
 * (outside the viewport window) needs no patch here — its `toDOM` reads the mutated map on its
 * next render, so the two channels never disagree.
 *
 * <p>`root` is the view's DOM (or anything containing the spacers); a root without
 * `querySelectorAll` — headless, or a canvas view whose widget DOM lives elsewhere — is a no-op:
 * the canvas re-renders its widgets through `toDOM`, which reads the same mutated map.</p>
 *
 * @param {Element|null|undefined} root
 * @param {Map<number, string>|null|undefined} tints the shared tint map (mutated by the caller)
 * @returns {void}
 */
export function retintSpacerDom(root, tints) {
  if (!root || !(tints instanceof Map) || typeof root.querySelectorAll !== 'function') return
  for (const el of root.querySelectorAll('.cm-diff-spacer[data-spacer-line]')) {
    const lineNo = Number(el.getAttribute?.('data-spacer-line'))
    el.className = spacerClass(tints, lineNo)
  }
}
