/**
 * The pane alignment rules: which lines of the editors count as EQUIVALENT, and how many blank
 * spacer rows each pane needs so the equivalent lines sit at the same vertical position.
 *
 * <p>The ask (2026-12-25): the side-by-side panes drift apart because the three documents differ
 * at every change block — a line that reads at row N in `ours` reads at row N+k in `theirs` the
 * moment a block above it costs k lines more on one side. The scroll group keeps one scrollTop
 * across the panes, so the fix is to give every pane the SAME row grid: walk the documents
 * together, and where a run of lines exists on only one side, pad the OTHER side with blank rows
 * (CodeMirror block-widget spacers — `src/spacers.js` carries the widget) up to the next
 * equivalent line. The spacer rows are decorations, never document text: line numbers, undo and
 * `doc.toString()` do not move.</p>
 *
 * <p><b>The anchor.</b> The LAST pane in the list is the anchor — `theirs` in every model this
 * page builds (`selectionModelFor` orders the panes ours | result | theirs, and a two-pane
 * fallback is ours | theirs). Each other pane is walked against the anchor with a line-based
 * LCS; a theirs line counts as a COMMON ANCHOR when every walk matched it, and the segments
 * between consecutive common anchors are the gaps. A gap's row count is the MAXIMUM of the
 * three sides' segment lengths — the longest side shows its real lines, the shorter sides are
 * padded to the same count — so the next anchor lands on the same row in every pane.</p>
 *
 * <p><b>What aligns and what does not.</b> Lines the LCS matched align exactly. Inside a gap the
 * sides' extra lines merely STACK (an ours-only line and a theirs-only line in the same gap share
 * no row) — v1 does not sub-align within a gap, and the gap IS the change region, where "which
 * line corresponds to which" is the reviewer's judgement anyway. The walk trims the common
 * prefix/suffix first, so a whole-file alignment costs only what the change regions cost; a
 * pathological pair (no shared structure at all) falls back to "nothing matches" — every pane
 * stacks from the top, padded to the longest — instead of grinding a quadratic table.</p>
 *
 * <p>Pure string/number rules, no DOM and no CodeMirror: the spacer map is data, assertable
 * headless (`src_build/alignPanes.test.js`).</p>
 */

/**
 * The document's lines the way CodeMirror counts them: `split('\n')`, so a document ending in a
 * newline carries its final empty line and `lines.length` equals `doc.lines`. Non-strings yield
 * the empty list.
 *
 * @param {string|null|undefined} doc
 * @returns {string[]}
 */
export function splitLines(doc) {
  return typeof doc === 'string' ? doc.split('\n') : []
}

/**
 * The LCS of two line arrays on their middles: the common prefix and suffix are matched as they
 * stand (they cannot be part of a better alignment), and only what is between them goes through
 * the dynamic-programming table. Returns the matched pairs `[aIndex, bIndex]`, 0-based, in
 * ascending order.
 *
 * <p>The table is a flat `Uint32Array` over the two middles; past `maxCells` cells the walk gives
 * up and reports NOTHING matched rather than allocating a table no review will ever need (the
 * real files are ~2500 lines; their change regions are tens of lines). Prefix/suffix trimming is
 * what keeps the realistic case cheap: two documents identical outside a block DP only the block.</p>
 *
 * @param {string[]} aLines
 * @param {string[]} bLines
 * @param {number} [maxCells] the table's cell budget
 * @returns {Array<[number, number]>}
 */
export function lcsLineMatches(aLines, bLines, maxCells = 25_000_000) {
  if (!Array.isArray(aLines) || !Array.isArray(bLines)) return []
  let start = 0
  while (start < aLines.length && start < bLines.length && aLines[start] === bLines[start]) start++
  let endA = aLines.length
  let endB = bLines.length
  while (endA > start && endB > start && aLines[endA - 1] === bLines[endB - 1]) {
    endA--
    endB--
  }
  const pairs = []
  for (let k = 0; k < start; k++) pairs.push([k, k])
  const a = aLines.slice(start, endA)
  const b = bLines.slice(start, endB)
  const n = a.length
  const m = b.length
  if (n > 0 && m > 0 && n * m <= maxCells) {
    const stride = m + 1
    const table = new Uint32Array((n + 1) * stride)
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        table[i * stride + j] =
          a[i] === b[j]
            ? table[(i + 1) * stride + (j + 1)] + 1
            : Math.max(table[(i + 1) * stride + j], table[i * stride + (j + 1)])
      }
    }
    let i = 0
    let j = 0
    while (i < n && j < m) {
      if (a[i] === b[j]) {
        pairs.push([start + i, start + j])
        i++
        j++
      } else if (table[(i + 1) * stride + j] >= table[i * stride + (j + 1)]) {
        i++
      } else {
        j++
      }
    }
  }
  // The trimmed common SUFFIX is a match in its own right: without these pairs the tail lines of
  // the documents would never be anchors, and everything past the last interior anchor would be
  // treated as one gap. (The prefix pairs above are the same fact at the head.)
  for (let t = 0; endA + t < aLines.length; t++) pairs.push([endA + t, endB + t])
  return pairs
}

/**
 * The spacer map for a set of pane documents: `Map<paneIndex, Map<lineNo, count>>`, `lineNo`
 * 1-based and naming the line the spacer rows go BEFORE. A key of `lineCount + 1` is the
 * end-of-document sentinel — spacer rows AFTER the final line (the caller attaches those at
 * `doc.length` with `side: 1`).
 *
 * <p>`docs` is the panes' documents IN ORDER — ours | result | theirs for this page's models —
 * and the LAST entry is the anchor every other pane is walked against. Fewer than two documents,
 * or none to align: the empty map, and every pane keeps its natural layout.</p>
 *
 * @param {string[]} docs the panes' documents, in pane order
 * @param {number} [maxCells] the LCS budget, passed through to {@link lcsLineMatches}
 * @param {Array<Array<number>|null|undefined>|null|undefined} [hints] per pane (parallel to
 *   `docs`), 1-based lines a gap must sit BEFORE — the change records' own knowledge of where the
 *   blank space stands (sourcePanes' per-pane `hints`). A hint re-keys this pane's gap only when
 *   its line falls inside that gap's segment; otherwise the walk's key stands.
 * @returns {Map<number, Map<number, number>>}
 */
export function alignmentSpacers(docs, maxCells = undefined, hints = null) {
  const out = new Map()
  if (!Array.isArray(docs) || docs.length < 2) return out
  const lines = docs.map(splitLines)
  const anchorIndex = docs.length - 1
  const anchorLen = lines[anchorIndex].length
  // Where every non-anchor pane's lines sit against the anchor's: paneMatch[p][j] = the index in
  // pane p matched to anchor line j, -1 when the walk did not match it.
  const paneMatch = []
  for (let p = 0; p < anchorIndex; p++) {
    const map = new Int32Array(anchorLen).fill(-1)
    for (const [i, j] of lcsLineMatches(lines[p], lines[anchorIndex], maxCells)) map[j] = i
    paneMatch.push(map)
  }
  // A common anchor: a theirs line every walk matched. The segments between consecutive common
  // anchors (plus the virtual bounds before the first line and after the last) are the gaps.
  const common = []
  for (let j = 0; j < anchorLen; j++) {
    let matchedByAll = true
    for (const map of paneMatch) {
      if (map[j] < 0) {
        matchedByAll = false
        break
      }
    }
    if (matchedByAll) common.push(j)
  }
  const boundaries = [-1, ...common, anchorLen]
  // The position a pane stands at a boundary: -1 before the first line, the pane's length after
  // the last, the matched index at a common anchor (the anchor pane sits AT its own line j).
  const posAt = (p, b) => {
    if (b === -1) return -1
    if (b === anchorLen) return lines[p].length
    return p === anchorIndex ? b : paneMatch[p][b]
  }
  for (let s = 0; s < boundaries.length - 1; s++) {
    const j1 = boundaries[s]
    const j2 = boundaries[s + 1]
    const lens = []
    for (let p = 0; p < docs.length; p++) lens.push(posAt(p, j2) - posAt(p, j1) - 1)
    const gapRows = Math.max(...lens)
    if (gapRows <= 0) continue
    for (let p = 0; p < docs.length; p++) {
      const count = gapRows - lens[p]
      if (count <= 0) continue
      // The spacer rows go before the pane's first line of the NEXT segment: the line the next
      // anchor matched there, or — for the tail segment — after the document's last line.
      let key = j2 === anchorLen ? lines[p].length + 1 : posAt(p, j2) + 1
      // A record's hint re-keys this gap when its line falls inside the segment: the blank space
      // standing in for the other side's content belongs BESIDE the pane's own change lines, not
      // merely before whatever line the walk matched next — with duplicate lines around, the walk
      // can match a change's own line to an earlier copy and leave the block one line below it
      // (the mis-placed blank block reported 2026-12-26: the insertion above the left side's
      // annotation rendered below it, so the annotation sat on top of the gap, unaligned).
      const paneHints = Array.isArray(hints) && Array.isArray(hints[p]) ? hints[p] : null
      if (paneHints && j2 !== anchorLen) {
        const lo = posAt(p, j1) + 1
        const hi = posAt(p, j2)
        for (const line of paneHints) {
          if (Number.isInteger(line) && line - 1 >= lo && line - 1 <= hi) {
            key = line
            break
          }
        }
      }
      const map = out.get(p) ?? new Map()
      map.set(key, (map.get(key) ?? 0) + count)
      out.set(p, map)
    }
  }
  return out
}

/**
 * The classes that paint a MARKED region: the change tint and the selection's block tint. The
 * dimming complement (`cm-dimmed`) is not a mark and never moves to a spacer.
 */
const TINT_CLASSES = new Set(['cm-change-focus', 'cm-block-focus'])

/** The 1-based line an offset sits on — the same convention `sourcePanes`' lineOfOffset uses. */
function lineAt(doc, offset) {
  let line = 1
  const end = Math.max(0, Math.min(offset, doc.length))
  for (let i = 0; i < end; i++) {
    if (doc[i] === '\n') line++
  }
  return line
}



/**
 * The empty regions' tints the spacer widgets carry, and the decoration list with those regions
 * taken off the lines.
 *
 * <p>THE RULE (2026-12-26, reversing the 2026-12-25 move): a TINT triple that covers exactly one
 * line whose spacer map has rows keyed at that line, or at the NEXT line (key `line + 1`: the
 * block sits below the anchor line, measured 2026-12-25 when change [6] anchored ours 1155 while
 * the gap's key was 1156, and the sentinel case is this rule's special shape) paints that widget
 * carrying its class — AND THE LINE KEEPS ITS TINT. The blank block is the region's visual body
 * on this pane; the line is the change's participant on it. Both carry the mark, because they say
 * different things: the block says "blank space stands in for the other side", the line says
 * "this line is part of the change".</p>
 *
 * <p>WHY THE MOVE THIS REPLACES WAS WRONG: moving the tint off the line left the participant line
 * unmarked — and with the dimming toggle on, dimmed, which read as "the left side is empty" where
 * the change touches it (reported 2026-12-26: the left pane's annotation lost its background to
 * the blank block beside it — "that override line did not have background and should have"). The
 * 2026-12-25 report ("the wrong line is marked") wanted the line unlit; the 2026-12-26 report
 * wanted it lit. Lit wins.</p>
 *
 * <p>THE ANCHOR EXCEPTION (the ask of 2026-12-26, second and third reports): an empty range's
 * triple rides tagged `anchor` — the side carries no lines there, so its anchor line is NOT a
 * participant and must stay unlit ("the NextPreview line is actually untouched"), but the blank
 * block standing in for the other side's content must still read as part of the change ("blank
 * blocks we inject have no coloring to be discernable as part of change"). An anchor triple
 * therefore paints its widget carrying the tint and is STRIPPED from the returned line list: the
 * block says "this gap is the change" while the line beside it stays ordinary source.</p>
 *
 * <p>Precedence: later triples win the same key, and the merged decoration list carries the
 * selection's focus AFTER the change tints (`codeEditor.paneDecorations`), so the block's class
 * paints the widget over a change's — the same precedence the lines have. Never tints a widget:
 * a `cm-dimmed` complement, a multi-line triple (a real region with real lines), and a single-
 * line triple whose line has no spacer rows beside it (alignment off, or no gap ends there). The
 * line list passes through unchanged apart from the anchors it strips — no complement is ever
 * added or removed here.</p>
 *
 * <p>The offset space matches the decorations' own: the document is line-ending-normalised the
 * way `sourcePanes.lineSpanRange` and `codeEditor.editorStateFor` normalise before measuring.</p>
 *
 * @param {string|null|undefined} doc the pane's document
 * @param {Array<{from: number, to: number, className: string}>|null|undefined} decorations
 *        the pane's merged decoration triples (`codeEditor.paneDecorations`' output)
 * @param {Map<number, number>|null|undefined} spacerMap the pane's alignment map
 *        (`alignmentSpacers`' per-pane entry)
 * @returns {{ tints: Map<number, string>, kept: Array<{from: number, to: number, className: string}>|null }}
 */
export function emptyRegionTints(doc, decorations, spacerMap) {
  const list = Array.isArray(decorations) ? decorations : []
  // The line list: every triple except the anchors — an anchor's line is not a participant, so
  // nothing of its tint stays on it (2026-12-26, second report).
  const lines = list.filter((r) => !r?.anchor)
  const tints = new Map()
  if (!(spacerMap instanceof Map) || spacerMap.size === 0 || typeof doc !== 'string' || doc.length === 0) {
    return { tints, kept: lines.length ? lines : null }
  }
  const flat = doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  for (const triple of list) {
    const { from, to, className } = triple ?? {}
    if (!TINT_CLASSES.has(className)) continue
    if (!Number.isFinite(from) || !Number.isFinite(to) || to < from) continue
    // One line only: a real region with real lines keeps its tint on its lines, never on a widget.
    if (lineAt(flat, from) !== lineAt(flat, Math.max(from, to - 1))) continue
    const line = lineAt(flat, from)
    // The anchor of an empty range names the line at the insertion point; the gap's spacer rows
    // sit BEFORE the next common line — which is the anchor's line when the anchor names it, and
    // the anchor's line + 1 when the anchor names the line the gap ENDS AT (an insertion anchored
    // at the end of the document, or before a line the walk matched earlier: measured 2026-12-25,
    // change [6] anchored ours 1155 while the gap's key was 1156 — the triple stayed lit on the
    // line beside the unlit block). Key L wins; else key L+1 puts the tint on the block BELOW the
    // line, which is the same gap seen from the other side.
    const key = spacerMap.has(line) ? line : spacerMap.has(line + 1) ? line + 1 : null
    if (key == null) continue
    tints.set(key, className)
  }
  // The lines keep every non-anchor triple: a participant's tint stays on its line AND paints the
  // widget beside it; an anchor's tint paints only the widget.
  return { tints, kept: lines.length ? lines : null }
}