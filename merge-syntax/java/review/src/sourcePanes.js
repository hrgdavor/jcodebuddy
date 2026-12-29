/**
 * The detail view's panes as rules, not components.
 *
 * <p>The user's ask, in the module's terms: the editor must show the FULL source with unrelated
 * source dimmed. The report grew `files[].sources` — `{ours, theirs, base}`, the whole-file versions
 * of the three sides as the marker parser reconstructed them — so a pane's document is no longer
 * the block's few lines but the file around the change, and the block's own lines are what stays
 * bright while everything else fades. That is a set of rules about data, and rules about data
 * belong where they can be tested without a DOM (the shape `blocks.js`, `sides.js` and
 * `lineViewer.js` already use): where a block sits in a whole source, what the result pane's
 * document is, which lines dim, and what the jump dropdown offers.</p>
 *
 * <p><b>Locating the block (Task-6, bug 1).</b> The block's place in each pane's document is
 * LINE ARITHMETIC, never a text search: {@link orderedBlockList} lays the file's blocks out in
 * file order with the worktree block length (`wtLen`) and each pane's side length, and
 * {@link blockDocStarts} walks them — `docStart(k) = (region.startLine - 1) - sum over j<k of
 * (wtLen_j - len_j)` — so every pane knows which of its lines the block's side occupies. The old
 * verbatim-substring search the real report killed twice over: a side like `"\tOverride"` occurs
 * many times in a 2426-line file (it lit the FIRST one, 700 lines above the block), and a side
 * whose line endings disagree with the document's (LF text against a CRLF source) never matches
 * verbatim at all. Data missing (no region, no sources) leaves the range `null` and the pane
 * UNDIMMED rather than dimming against a guess.</p>
 *
 * <p><b>The fallback.</b> A report without `sources` (the sample's contract) gets today's
 * behaviour exactly: the side panes hold the sides' own text, the result pane holds the code, and
 * nothing dims — there is no whole file to dim against, and pretending otherwise would fade lines
 * that are not there.</p>
 *
 * <p><b>Selection (Task-5).</b> The detail view is ONE editor set, not one per card: the open
 * file's changes are selected (a block, a leftover, or a hunk — see `jumpEntries`), and
 * {@link selectionModelFor} turns the selection into the set's panes: the FULL sources with the
 * selected change's region bright and everything else dimmed, the result document recomputed for
 * the selection, and the line the panes scroll to. A file git merged alone has two panes — ours
 * (HEAD) and the merged result — because theirs IS the merge result; a conflicted file's hunk
 * selection is the two sides around the hunk, and its block selection is the three panes.</p>
 */
import { alignmentSpacers } from './alignPanes.js'
import { blockLabel, blocksOf } from './blocks.js'
import { changesFor, hunkCardId, hunkLabel, silentHunkLabel } from './changes.js'
import { CLASS_CONFLICT, blockClass, hunkMark } from './classes.js'
import { MANUAL_MARKER, proposedCodeFor } from './decisions.js'
import { spacerRowsBefore } from './spacers.js'

/**
 * The side text for one side of a block, in both spellings the report has used.
 *
 * <p>`branch1Code` / `branch2Code` are the names the detail rebuild was specified against; the
 * reports on disk carry `branch1` / `branch2`. Accepting both keeps the page working across the
 * two, and `null` when the side carries no text is a fact the caller renders, not a crash.</p>
 *
 * @param {{branch1?: string|null, branch2?: string|null, branch1Code?: string|null, branch2Code?: string|null}|null|undefined} sides
 * @param {'ours'|'theirs'} side
 * @returns {string|null}
 */
export function sideTextFor(sides, side) {
  if (!sides || typeof sides !== 'object') return null
  if (side === 'ours') {
    return typeof sides.branch1Code === 'string' ? sides.branch1Code
      : typeof sides.branch1 === 'string' ? sides.branch1
      : null
  }
  if (side === 'theirs') {
    return typeof sides.branch2Code === 'string' ? sides.branch2Code
      : typeof sides.branch2 === 'string' ? sides.branch2
      : null
  }
  return null
}

/**
 * The line count of a side or code text — the offset walk's `sideLen`: how many lines of a pane's
 * document the block's side occupies there. An empty text is zero lines.
 *
 * <p><b>Every split segment is a line, trailing empty segment included.</b> The writer joins a
 * block's side lines with `"\n"` (`ConflictMarkerParser`'s `String.join`), so a side whose LAST
 * line is blank serialises with a trailing newline — and that newline stands FOR the blank line,
 * not after it: `"a\nb\n"` is the side `[a, b, ""]`, three lines of the document, not two. The old
 * reading (a trailing newline is the last line's ENDING) was the fixture's handwriting, not the
 * writer's contract, and the real report proved the difference (2026-12-28, DispatchModule.java): a
 * PARAM_ADD block whose ours side ended in a blank line counted two lines, the walk put every
 * LATER block one line early, and the selected block's splice ate the blank line above the one it
 * was meant to replace. The one thing this cannot express: a side that IS a single blank line
 * serialises to `""`, indistinguishable from no side — it counts zero.</p>
 *
 * <p>This replaced the old verbatim-substring location, which the real report killed twice over:
 * a side like `"\tOverride"` occurs MANY times in a 2426-line file (the substring search lit the
 * FIRST one, 700 lines above the block), and a side whose line endings disagree with the document's
 * (LF side text against a CRLF source) never matches verbatim at all. Line arithmetic from the
 * report's own region and side lengths is deterministic; searching for text is not.</p>
 *
 * @param {string|null|undefined} text the side's own text
 * @returns {number}
 */
export function textLineCount(text) {
  if (typeof text !== 'string' || text.length === 0) return 0
  return text.split('\n').length
}

/**
 * The line count of a resolution's CODE — the same question {@link textLineCount} asks of a SIDE,
 * answered the other way, because the two texts reach the document by different routes.
 *
 * <p>A side is spliced nowhere: it is COUNTED against the document the marker parser reconstructed,
 * whose lines are the join's segments (the rule above). Code IS spliced — by {@link mergedResultDoc}
 * and by the block selection — and both splices normalise the fragment first: a code whose last
 * line has no ending gets one (`code.endsWith('\n') ? code : code + '\n'`), so the fragment in the
 * document ALWAYS ends with a newline, and the lines it contributes are its segments minus that
 * final empty one. `"r1\nr2\nr3\n"` is three lines of document; `"r1\nr2\nr3"` spliced becomes the
 * same three; `"r1\n\n"` (a trailing blank line) is two. Counting the pre-normalise text with
 * {@link textLineCount} would walk one line high at every resolved block — the failure the old
 * single rule hid by undercounting SIDES, the failure this split must not repeat for code.</p>
 *
 * @param {string|null|undefined} text the resolution's resolved code or suggestion code
 * @returns {number}
 */
export function codeLineCount(text) {
  if (typeof text !== 'string' || text.length === 0) return 0
  const parts = text.split('\n')
  return parts.length - (parts[parts.length - 1] === '' ? 1 : 0)
}

/**
 * The file's ordered block list: its conflict blocks (resolutions grouped by identical region,
 * regions in file order) plus its leftover blocks, sorted by where they sit in the file. The
 * offset walk needs EVERY block that can shift a pane's lines — a leftover included — and the
 * per-block lengths the walk subtracts: the worktree block's length (`wtLen`, the region's span)
 * and each pane's side length (`oursLen`/`theirsLen`, the side texts' line counts). A grouped
 * block's sides are its first conflict's; its result length is its first resolution's code.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {Array<{kind: 'block'|'leftover', block?: object, leftover?: object,
 *   region: {startLine: number, endLine: number}|null,
 *   wtLen: number, oursLen: number, theirsLen: number, resLen: number}>}
 */
export function orderedBlockList(file) {
  const spanOf = (region) =>
    Number.isInteger(region?.startLine) && Number.isInteger(region?.endLine) && region.endLine >= region.startLine
      ? region.endLine - region.startLine + 1
      : 0
  const out = []
  for (const block of blocksOf(file)) {
    const first = block.entries?.[0] ?? {}
    const sides = first.conflict?.sides ?? first.resolution?.sides ?? null
    out.push({
      kind: 'block',
      block,
      region: block.region ?? null,
      wtLen: spanOf(block.region),
      oursLen: textLineCount(sideTextFor(sides, 'ours')),
      theirsLen: textLineCount(sideTextFor(sides, 'theirs')),
      resLen: codeLineCount(first.resolution?.resolvedCode),
      // The change's class (classes.js): the merge view's scroll marker reads it off every range
      // this list produces, so the walk carries it rather than each consumer re-deriving it.
      classKind: blockClass(block),
    })
  }
  for (const leftover of Array.isArray(file?.leftoverBlocks) ? file.leftoverBlocks : []) {
    const region = { startLine: leftover?.startLine, endLine: leftover?.endLine }
    out.push({
      kind: 'leftover',
      leftover,
      region,
      wtLen: spanOf(region),
      oursLen: textLineCount(sideTextFor(leftover?.sides ?? null, 'ours')),
      theirsLen: textLineCount(sideTextFor(leftover?.sides ?? null, 'theirs')),
      resLen: 0,
      // A leftover carries no conflict entry and no answer: it is a conflict on disk, full stop.
      classKind: CLASS_CONFLICT,
    })
  }
  // File order: by the region's first line. A block the report did not locate sorts last and the
  // walk gives it no start (null), which is the "data missing, no dim" fallback.
  return out.sort((a, b) => (a.region?.startLine ?? Infinity) - (b.region?.startLine ?? Infinity))
}

/**
 * The gap keys the CONFLICT records know for the ours pane: a block whose two sides are disjoint
 * members at the same spot (KEEP_BOTH's "same spot, disjoint changes") carries its union's own
 * order in the resolved code, and that order says where the OTHER side's blank space stands
 * relative to ours' lines. Branch 2's content ABOVE branch 1's — the union keeping both members
 * with the annotation last — puts the blank space standing in for branch 2's content ABOVE the
 * region's ours-side line, not after it: the alignment walk keys a gap before the next line every
 * pane matched, and theirs carrying no annotation means that line is the one after it, so the
 * block sank below the annotation (the mis-placed blank block reported 2026-12-26). The reverse
 * order keys nothing: theirs' gap then sits after branch 2's content, where the walk puts it.
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {(k: number) => number|null} oursLineOf the block's index → the 1-based line its ours
 *   side starts at in the ours pane's document (null when the walk did not place it)
 * @returns {Array<number>} the 1-based lines the ours pane's gaps must sit before
 */
function unionOrderHints(ordered, oursLineOf) {
  const hints = []
  const firstLine = (text) => {
    for (const line of String(text ?? '').split('\n')) {
      if (line.trim() !== '') return line.trim()
    }
    return ''
  }
  for (let k = 0; k < ordered.length; k++) {
    const e = ordered[k]
    if (e.kind !== 'block' && e.kind !== 'leftover') continue
    const isBlock = e.kind === 'block'
    const first = isBlock ? (e.block?.entries?.[0] ?? null) : e.leftover
    const sides = isBlock
      ? (first?.conflict?.sides ?? first?.resolution?.sides ?? null)
      : (first?.sides ?? null)
    const code =
      typeof first?.resolution?.resolvedCode === 'string'
        ? first.resolution.resolvedCode
        : typeof first?.resolvedCode === 'string'
          ? first.resolvedCode
          : ''
    const b1 = firstLine(sides?.branch1)
    const b2 = firstLine(sides?.branch2)
    if (!b1 || !b2 || !code) continue
    const b1At = code.indexOf(b1)
    const b2At = code.indexOf(b2)
    if (b1At < 0 || b2At < 0 || b2At >= b1At) continue
    const line = oursLineOf(k)
    if (Number.isInteger(line) && line > 0) hints.push(line)
  }
  return hints
}

/**
 * The offset walk: where each ordered block's side sits in ONE pane's document, 0-based.
 *
 * <p>`docStart(k) = (region.startLine - 1) - sum over j<k of (wtLen_j - len_j)`, the worktree
 * line the block starts on walked back by what every earlier block costs in THIS pane: the
 * worktree carries the marked-up block (`wtLen` lines) where the pane carries only its side
 * (`len` lines — oursLen for ours, theirsLen for theirs, and for the result pane the spliced
 * code's length at the selected block, the other blocks' ours-side lengths elsewhere). The sum is
 * per pane because each pane replaces the worktree's block differently.</p>
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {'ours'|'theirs'|'result'} paneKind whose lengths walk against
 * @param {number} [selectedIndex] the result pane's spliced block (its code length)
 * @param {number} [codeLines] the spliced code's line count at `selectedIndex`
 * @returns {Array<number|null>} one 0-based start line per ordered block, null when unlocated
 */
export function blockDocStarts(ordered, paneKind, selectedIndex = -1, codeLines = 0) {
  const lenOf = (j) =>
    paneKind === 'theirs'
      ? ordered[j].theirsLen
      : paneKind === 'result'
        ? (j === selectedIndex ? codeLines : ordered[j].oursLen)
        : ordered[j].oursLen
  return blockStartsWithLengths(ordered, lenOf)
}

/**
 * The walk itself, on per-block lengths instead of a pane kind: where each ordered block starts,
 * the worktree line walked back by what every earlier block costs HERE (`lenAt`). Every pane is
 * this walk with its own lengths — a side pane the side text's lines, the result pane the spliced
 * code's — and so is the merged result document ({@link mergedResultDoc}): resolved blocks carry
 * their resolution's code, the others the theirs side.
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {(j: number) => number} lenAt the lines block j occupies in the document walked
 * @returns {Array<number|null>} one 0-based start line per ordered block, null when unlocated
 */
function blockStartsWithLengths(ordered, lenAt) {
  const starts = []
  let shift = 0
  for (let k = 0; k < ordered.length; k++) {
    const region = ordered[k].region
    const located = Number.isInteger(region?.startLine) && region.startLine >= 1
    starts.push(located ? region.startLine - 1 - shift : null)
    if (located && Number.isInteger(region.endLine)) shift += ordered[k].wtLen - lenAt(k)
  }
  return starts
}

/**
 * The lines each ordered block occupies in the MERGED result document: the resolution's code's
 * line count at a resolved block, the OURS side's length elsewhere. The one length list the
 * merged document's walk and its decoration ranges share, so a block's start and its span never
 * disagree ({@link mergedResultDoc}, {@link allChangesRanges}' `merged` space).
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @returns {number[]} one line count per ordered block
 */
function mergedLengthsOf(ordered, codes) {
  const list = Array.isArray(ordered) ? ordered : []
  // The code list is a parameter so ONE walk serves every reader of the merged document: the
  // unselected view's default (every block's offered answer), the selected view's (the same list
  // with the SELECTED block carrying the editor's own code). Passing the list in is what keeps a
  // block's start and its span agreeing wherever the document is walked.
  const list2 = Array.isArray(codes) ? codes : mergedBlockCodes(list)
  // `!= null`, not a truthiness test: a resolution whose code is the EMPTY STRING is a deletion
  // resolution — zero lines in the merged document, not "unresolved, keep the ours side".
  return list.map((e, j) => (list2[j] != null ? codeLineCount(list2[j]) : e?.oursLen ?? 0))
}

/**
 * Each ordered block's code in the MERGED result document: the answer the PAGE offers for the
 * block — the suggestion's code when the tool proposed one, else the resolution's own resolved
 * code — in LF space, or `null` when nothing is offered (unresolved, a leftover, a manual
 * refusal, or a proposal too blank to be an answer) — those blocks keep the ours side in the
 * merged document, exactly where {@link mergedResultDoc} leaves them.
 *
 * <p>THE TWO VIEWS AGREE (2026-12-28, DispatchModule PARAM_ADD): the block selection's result pane
 * splices the editor's code — proposedCodeFor, the offered answer — over the block's ours-side
 * span, so the unselected document reading only `resolvedCode` showed the ours side at a
 * SUGGESTION while the selected view showed the union: two added parameters in one pane, three in
 * the other, at exactly the block under review. Reading the same offer here is what makes the
 * unselected result and the selected one agree at every block, the rule mergedResultDoc states.
 *
 * <p><b>Two kinds of "code" are not answers, and splicing either corrupted the document</b>
 * (2026-12-28, DispatchModule.java, both halves seen in one report): a {@code SUGGESTION} keeps its
 * text in `suggestion.code` and an EMPTY `resolvedCode` by design — reading `resolvedCode` alone
 * read that empty string as a DELETION and dropped the block's lines from the merged document;
 * and a {@code MANUAL} resolution's `resolvedCode` is the engine's marker, the ABSENCE of an
 * answer ({@link MANUAL_MARKER}, decisions.js) — splicing it put
 * `<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>` into the result pane as if the merge had
 * produced it. proposedCodeFor reads the proposal off the channel instead, and the marker is
 * refused above; a SUGGESTION whose proposal is blank stays null, the ours side standing.</p>
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @returns {Array<string|null>} one code (or null) per ordered block
 */
export function mergedBlockCodes(ordered) {
  const list = Array.isArray(ordered) ? ordered : []
  return list.map((e) => {
    const resolution = e?.block?.entries?.[0]?.resolution
    if (!resolution) return null
    // The answer the page itself offers: proposedCodeFor — the suggestion's code when the tool
    // proposed one, else the resolution's own resolved code. Reading resolvedCode alone dropped
    // every SUGGESTION here while the block selection spliced its proposal over the same block.
    const code = proposedCodeFor(resolution)
    if (typeof code !== 'string' || code.includes(MANUAL_MARKER)) return null
    if (code.length === 0) {
      // An empty proposal or a manual refusal offers nothing: the ours side stands until a
      // reviewer decides. An empty RESOLVED code is different — that is a deletion (the rule
      // mergedLengthsOf states), and the automatic kinds below reach it.
      return resolution.kind === 'SUGGESTION' || resolution.kind === 'MANUAL' ? null : ''
    }
    return code.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  })
}

/**
 * The character range one ordered block's span occupies in the MERGED document — the merged
 * sibling of {@link blockRangeFor}: the walk on the merged lengths ({@link mergedLengthsOf}), so
 * a resolved block spans its resolution's code and an unresolved one the ours side, exactly where
 * {@link mergedResultDoc} put them. `null` when the block is unlocated or the document is absent.
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {number} k the ordered block's index
 * @param {string|null|undefined} doc the merged document
 * @param {Array<string|null>} [codes] the code list the document was built from (the selected
 *   view's override list); the default offered answers when absent
 * @returns {{from: number, to: number}|null}
 */
export function mergedRangeFor(ordered, k, doc, codes) {
  const list = Array.isArray(ordered) ? ordered : []
  const lengths = mergedLengthsOf(list, codes)
  const starts = blockStartsWithLengths(list, (j) => lengths[j])
  const start = starts[k]
  if (!Number.isInteger(start) || typeof doc !== 'string') return null
  return lineSpanRange(doc, start, start + lengths[k])
}

/**
 * The merged result document of a conflicted file: `sources.ours` with every RESOLVED block's
 * ours-side span replaced by its resolution's code — the union the merge actually produced.
 *
 * <p>WHY (the ask of 2026-12-25): the writer's `sources.theirs` is the whole file with every
 * conflict block replaced by THEIRS SIDE's text (MergeConflictResolver's WholeSources contract),
 * so an unselected review pane built on it shows branch 2 raw — a KEEP_BOTH union's `@Override`
 * (branch 1's line, kept by the resolution) was MISSING from the result pane until the block was
 * selected, because only the block selection splices the resolved code. The merge result is not a
 * side: it is the sides' resolution applied, and the report carries every piece of it (the block
 * regions, the sides' spans, each resolution's code).</p>
 *
 * <p>OUR BASIS, NOT THEIRS' (the consistency rule): the block selection's result pane is
 * `sources.ours` with the selected block's code spliced over the block's OURS-side span, so an
 * ours-based merged document is the block selection's document with every block's resolution
 * applied — the unselected view and the selected view agree line for line at the selected block,
 * blank lines included (a theirs-based walk would carry theirs' post-block context and separate
 * the union's annotation from its declaration by a line the selection's view does not have).
 * Unresolved blocks keep the ours side: at a spot nothing resolved, the result is branch 1 until
 * a reviewer resolves it, the same text the ours pane shows there.</p>
 *
 * <p>The splice replaces WHOLE lines and a code whose last line has no ending gets one here, the
 * same rule the block selection's splice applies: without it the code's last line merges into the
 * line after the block. Positions come from the offset walk on the merged lengths
 * ({@link blockStartsWithLengths}): a resolved block costs `codeLines` where ours carried
 * `oursLen`, and every later block's start moves by the difference.</p>
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {string|null|undefined} oursWhole the LF-normalised sources.ours
 * @param {Array<string|null>} [codes] the code list the document is built from — the default
 *   offered answers, or the selected view's list with the SELECTED block carrying the editor's
 *   own code. ONE document in both views: clicking a change swaps one block's code and moves
 *   nothing else (the ask of 2026-12-28, the no-difference rule).
 * @returns {string|null} the merged document, or null without an ours document to walk
 */
export function mergedResultDoc(ordered, oursWhole, codes) {
  if (typeof oursWhole !== 'string' || oursWhole.length === 0) return null
  const list = Array.isArray(ordered) ? ordered : []
  const lengths = mergedLengthsOf(list, codes)
  const starts = blockStartsWithLengths(list, (j) => lengths[j])
  const list2 = Array.isArray(codes) ? codes : mergedBlockCodes(list)
  let doc = oursWhole
  for (let k = 0; k < list.length; k++) {
    const code = list2[k]
    const start = starts[k]
    if (code == null || !Number.isInteger(start)) continue
    // The span the block occupies in the document SO FAR: before its own splice that is the
    // ours side's length (what the walk's start was walked against for the blocks after it).
    // A ZERO-length ours side — a pure addition — splices at the insertion POINT, not over the
    // line {@link lineSpanRange}'s empty-span rule anchors: replacing that line let the added
    // code EAT the line at its position (2026-12-28, SampleService: the added canPong
    // replaced `canPing()`'s opening line and stranded its body underneath as orphan code).
    const off = lineStartOffset(doc, start)
    const from = list[k].oursLen > 0 ? lineSpanRange(doc, start, start + list[k].oursLen) : { from: off, to: off }
    if (!from) continue
    const spliced = code.length > 0 && !code.endsWith('\n') ? `${code}\n` : code
    doc = spliceResult(doc, from.from, from.to, spliced)
  }
  return doc
}

/**
 * The character offset where a 0-based line begins in `doc`, clamped to the text's end — the
 * insertion POINT a zero-length span names. {@link lineSpanRange} anchors an empty span to the
 * ONE line the position names (the decoration rule: something to brighten); a SPLICE over a
 * zero-length ours side needs the point itself, or the addition replaces the line it lands on.
 *
 * @param {string} doc the LF document walked
 * @param {number} line the 0-based line whose start is wanted
 * @returns {number} the offset, clamped
 */
function lineStartOffset(doc, line) {
  if (line <= 0) return 0
  let offset = 0
  let seen = 0
  while (offset < doc.length && seen < line) {
    if (doc[offset] === '\n') seen++
    offset++
  }
  return Math.min(offset, doc.length)
}

/**
 * The character range one ordered block's side occupies in one pane's document — the decoration's
 * target. `null` when the block is unlocated or the pane has no document: the pane then shows its
 * source UNDIMMED rather than lighting the wrong lines (the real report's failure mode).
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {number} k the ordered block's index
 * @param {'ours'|'theirs'|'result'} paneKind
 * @param {string|null|undefined} doc the pane's document
 * @param {number} [codeLines] the result pane's spliced code length
 * @returns {{from: number, to: number}|null}
 */
export function blockRangeFor(ordered, k, paneKind, doc, codeLines = 0) {
  const start = blockDocStarts(ordered, paneKind, k, codeLines)[k]
  if (!Number.isInteger(start) || typeof doc !== 'string') return null
  const len =
    paneKind === 'theirs'
      ? ordered[k].theirsLen
      : paneKind === 'result'
        ? codeLines
        : ordered[k].oursLen
  return lineSpanRange(doc, start, start + len)
}

/**
 * The block deltas a position in `sources.ours` has to cross to reach the theirs-side document:
 * for every ordered block entirely before `start` in the ours document, what the theirs side
 * costs more (or less) than the ours side (`theirsLen - oursLen`). A conflicted file's change
 * records carry theirs coords that walk `sources.ours` (MergeReviewTool's lineChanges second
 * argument), but the result and theirs panes show `sources.theirs` — the two documents differ at
 * every block by exactly those deltas. Hunks lie OUTSIDE blocks by construction (they are the
 * silent merges), so one delta before the hunk applies to both of its ends.
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {number} start the position in the ours document, 0-based
 * @returns {number}
 */
export function hunkTheirsDelta(ordered, start) {
  if (!Number.isInteger(start) || start < 0) return 0
  const oursStarts = blockDocStarts(ordered, 'ours')
  let delta = 0
  for (const [j, entry] of ordered.entries()) {
    const s = oursStarts[j]
    if (!Number.isInteger(s)) continue
    if (s + entry.oursLen <= start) delta += entry.theirsLen - entry.oursLen
  }
  return delta
}

/**
 * The merged document's hunk delta: what every ordered block lying before `start` (same
 * ours-space test as {@link hunkTheirsDelta}) gained or lost against the OURS side in the MERGED
 * document — a resolved block's code lines instead of the ours side's. A change record's theirs
 * coords walk `sources.ours`, and the merged document IS ours-based at the unresolved blocks, so
 * this delta alone carries the record onto it: no theirs-side walk to add.
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {number} start the position in ours-space the delta is measured from
 * @param {Array<string|null>} [codes] the code list the merged document was built from; the
 *   default offered answers when absent
 * @returns {number}
 */
export function mergedExtraDelta(ordered, start, codes) {
  if (!Number.isInteger(start) || start < 0) return 0
  const oursStarts = blockDocStarts(ordered, 'ours')
  const lengths = mergedLengthsOf(ordered, codes)
  let delta = 0
  for (const [j, entry] of ordered.entries()) {
    const s = oursStarts[j]
    if (!Number.isInteger(s)) continue
    if (s + entry.oursLen <= start) delta += (lengths[j] ?? entry.oursLen) - entry.oursLen
  }
  return delta
}

/**
 * The 1-based lines each pane's gaps must sit BEFORE, from the change records' own knowledge —
 * ONE construction every selection branch (block, leftover, hunk) uses, so the spacer map is a
 * function of the documents and the records alone. It does not move when the selection moves
 * between two changes that share their documents, and those jumps repaint in place instead of
 * re-creating every editor (the ask of 2026-12-26, the stability report: the branches used to
 * key their gaps differently — the block branch alone over the blocks' union order, the hunk
 * branch over its own records walk with the SELECTED change's deltas carried across every
 * change — so the maps differed and every such jump was a rebuild).
 *
 * <p>Per pane, in the pane's OWN document's line space: the ours pane (HEAD — the rebuilt branch
 * 1 file on a conflicted one, sources.ours on a clean one which IS HEAD — walked by the record's
 * OURS coords), the result pane (the merged document when `mergedResult`:
 * the theirs coords across each change's own {@link mergedExtraDelta}; otherwise the theirs
 * coords as they stand — a clean file's result IS sources.theirs), the theirs pane
 * (sources.theirs: the theirs coords across each change's own {@link hunkTheirsDelta}). A pure
 * insertion/deletion's empty side keys its anchor line (start + 1); the short side of a ragged
 * replacement keys its tail/prefix fact (the blank block's side); the union order over the
 * blocks' own ranges keys the ours pane's gaps (disjoint sides at the same spot — see
 * {@link unionOrderHints}). Each change's deltas are measured across the blocks lying before
 * THAT change — the old code carried the selected change's delta across every change's keys,
 * so the other hunks' keys named lines their pane's document does not have them at.</p>
 *
 * @param {Array<object>} ordered the file's orderedBlockList
 * @param {Array<object>} changes the file's change records
 * @param {{ hasConflicts: boolean, oursDoc: string|null|undefined, mergedResult: boolean,
 *   codes?: Array<string|null> }} options `codes` is the merged document's code list when the
 *   caller built one (the selected view's override); the default offered answers when absent
 * @returns {Array<Array<number>>} the three panes' hint lists
 */
export function changeGapHints(ordered, changes, { hasConflicts, oursDoc, mergedResult, codes }) {
  const hintLists = [[], [], []]
  const list = Array.isArray(changes) ? changes : []
  const ord = Array.isArray(ordered) ? ordered : []
  for (const c of list) {
    const tDelta = hasConflicts ? hunkTheirsDelta(ord, c.theirsStart) : 0
    const rDelta = mergedResult ? mergedExtraDelta(ord, c.theirsStart, codes) : tDelta
    // The ours pane's document is HEAD in EVERY case — the rebuilt branch 1 file on a conflicted
    // one, sources.ours on a clean one (which IS HEAD there) — and the record's OURS coords walk
    // HEAD, so the ours pane's keys are the ours coords on both.
    const oStart = Number.isInteger(c.oursStart) ? c.oursStart : -1
    const oEnd = Number.isInteger(c.oursEnd) ? c.oursEnd : -1
    const rStart = Number.isInteger(c.theirsStart) ? c.theirsStart + rDelta : -1
    const rEnd = Number.isInteger(c.theirsEnd) ? c.theirsEnd + rDelta : -1
    const tStart = Number.isInteger(c.theirsStart) ? c.theirsStart + tDelta : -1
    const tEnd = Number.isInteger(c.theirsEnd) ? c.theirsEnd + tDelta : -1
    const oursLen = Number.isInteger(c.oursStart) && Number.isInteger(c.oursEnd) ? c.oursEnd - c.oursStart : -1
    const theirsLen =
      Number.isInteger(c.theirsStart) && Number.isInteger(c.theirsEnd) ? c.theirsEnd - c.theirsStart : -1
    let shortSide = null
    let fact = null
    if (oursLen >= 0 && theirsLen >= 0 && oursLen !== theirsLen) {
      const ourLines = Array.isArray(c.oursLines) ? c.oursLines : []
      const theirLines = Array.isArray(c.theirsLines) ? c.theirsLines : []
      const shortList = oursLen < theirsLen ? ourLines : theirLines
      const longList = oursLen < theirsLen ? theirLines : ourLines
      const lo = Math.min(shortList.length, longList.length)
      const hi = Math.max(shortList.length, longList.length)
      if (lo > 0 && lo < hi) {
        const isTail = shortList.every((line, k) => line === longList[longList.length - lo + k])
        const isPrefix = shortList.every((line, k) => line === longList[k])
        fact = isTail ? 'tail' : isPrefix ? 'prefix' : null
      }
      if (fact) shortSide = oursLen < theirsLen ? 0 : 2
    }
    const hint = (start, end, paneIdx) => {
      if (start < 0 || end < 0) return
      if (start === end) {
        hintLists[paneIdx].push(start + 1)
        return
      }
      if (shortSide !== paneIdx || fact == null) return
      hintLists[paneIdx].push(fact === 'tail' ? start + 1 : end + 1)
    }
    hint(oStart, oEnd, 0)
    hint(rStart, rEnd, 1)
    hint(tStart, tEnd, 2)
  }
  // The union order over the blocks' own ranges, read off the ours pane's document — HEAD on a
  // conflicted file, where each block's ours-walk position shifts across the changes lying
  // before it (headLineDelta, the shift the 'head' space applies); sources.ours on a clean one,
  // where no blocks stand. Every branch's ours-pane hints are the same list over the same doc.
  const blockStarts = ord.length ? blockDocStarts(ord, 'ours') : null
  hintLists[0].push(
    ...unionOrderHints(ord, (kk) => {
      if (!oursDoc || !blockStarts) return null
      const s = blockStarts[kk]
      if (!Number.isInteger(s)) return null
      const at = hasConflicts ? s + headLineDelta(list, s) : s
      const r = lineSpanRange(oursDoc, at, at + ord[kk].oursLen)
      return r ? lineOfOffset(oursDoc, r.from) : null
    }),
  )
  return hintLists
}

/**
 * Snaps a modeled line range to where the record's OWN lines actually sit in the document. The
 * modeled position sums the blocks' side-text line deltas onto the record's coordinates, but the
 * two source documents do not differ by side text ALONE: a side text ending in a newline splices
 * an extra blank line into its document (measured 2026-12-25 on the real report — branch2's
 * text ends in "\n", branch1's does not, so sources.theirs carries one blank line more than
 * sources.ours at that block and every line after it sat one line off in the modeled mapping: the
 * hunk lit the unchanged line BEFORE the added one). The record carries the content itself
 * (`theirsLines`): search for it verbatim within `window` lines of the modeled position and take
 * the span it actually occupies; nothing found, the modeled range stands. Pure, so the snap is
 * assertable headless.
 *
 * @param {string} doc the pane's document (CRLF tolerated, offsets in "\n" space)
 * @param {{from: number, to: number}|null} modeled the modeled range
 * @param {Array<string>} lines the record's theirsLines
 * @param {number} [window] how far from the modeled position to search, in lines
 * @returns {{from: number, to: number}|null}
 */
export function snapRangeToLines(doc, modeled, lines, window = 80) {
  if (!modeled || typeof doc !== 'string' || doc.length === 0) return modeled ?? null
  if (!Array.isArray(lines) || lines.length === 0) return modeled
  const norm = doc.indexOf('\r') >= 0 ? doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : doc
  const starts = [0]
  for (let i = 0; i < norm.length; i++) {
    if (norm[i] === '\n') starts.push(i + 1)
  }
  const lineCount = starts.length
  // The range's `to` includes the line ending (lineSpanRange's convention); the CONTENT
  // comparison must not — the record's lines carry no newline, so the slice stops AT it.
  const lineEnd = (n) => {
    const nl = norm.indexOf('\n', starts[n])
    return nl < 0 ? norm.length : nl + 1
  }
  const textEnd = (n) => {
    const nl = norm.indexOf('\n', starts[n])
    return nl < 0 ? norm.length : nl
  }
  let modeLine = lineCount - 1
  for (let n = 0; n < lineCount; n++) {
    if (starts[n] > modeled.from) {
      modeLine = Math.max(0, n - 1)
      break
    }
  }
  const first = Math.max(0, modeLine - window)
  const last = Math.min(lineCount - 1, modeLine + window)
  for (let line = first; line <= last; line++) {
    if (line + lines.length > lineCount) break
    let ok = true
    for (let k = 0; k < lines.length && ok; k++) {
      ok = norm.slice(starts[line + k], textEnd(line + k)) === lines[k]
    }
    if (ok) return { from: starts[line], to: lineEnd(line + lines.length - 1) }
  }
  return modeled
}

/**
 * Rebuilds branch 1's (HEAD's) whole file from a conflicted file's report.
 *
 * <p>A conflicted file's `changes` is `lineChanges(HEAD, sources.ours)` (MergeReviewTool): every
 * record carries the HEAD-side range and lines (`oursStart/oursEnd`, `oursLines`) together with
 * the reconstruction-side range and lines (`theirsStart/theirsEnd`, `theirsLines`), where the
 * theirs coords walk `sources.ours` — the document the page already shows. HEAD itself is not in
 * the report, but the records describe the whole HEAD↔reconstruction delta, so HEAD can be
 * rebuilt exactly: start from `sources.ours` and, walking the changes LAST to FIRST, replace
 * each theirs range with its ours lines. Descending order is what keeps every earlier
 * coordinate valid while the later splices move it.</p>
 *
 * <p>This is the left pane's document on a conflicted file, in EVERY selection and the
 * unselected view alike (the ask of 2026-12-26, third report: the left pane is branch 1's file —
 * the one that did not have the block — and where the merge spliced lines in, the area is the
 * empty placeholder the alignment walk pads, tinted by whether the change is the selection).
 * HEAD-everywhere is what keeps the stability promise too: the document does not move under the
 * selection, so marked lines never trade places between selections and the editors repaint in
 * place instead of re-creating. A clean file's `sources.ours` IS HEAD and needs no rebuild.</p>
 *
 * @param {object|null} file the report's file
 * @returns {string|null} HEAD's text with LF line endings, or null when no whole source carries
 *   it; with no changes HEAD IS the reconstruction and the source comes back as-is
 */
export function reconstructHead(file) {
  const sources = file?.sources ?? null
  const ours =
    typeof sources?.ours === 'string'
      ? sources.ours.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
      : null
  if (ours == null) return null
  const changes = Array.isArray(file?.changes) ? file.changes : []
  if (!changes.length) return ours
  const lines = ours.split('\n')
  const ordered = changes
    .filter((c) => Number.isInteger(c?.theirsStart) && Number.isInteger(c?.theirsEnd))
    .sort((a, b) => b.theirsStart - a.theirsStart)
  for (const c of ordered) {
    const added = Array.isArray(c.oursLines) ? c.oursLines : []
    lines.splice(c.theirsStart, c.theirsEnd - c.theirsStart, ...added)
  }
  return lines.join('\n')
}

/**
 * The character range a half-open 0-based line range covers, whole lines included — the hunk
 * ranges (`changes.js`' DiffRange convention: `oursStart/oursEnd`, `theirsStart/theirsEnd`,
 * end-exclusive) turned into what a decoration wants.
 *
 * <p>An EMPTY range on a side is the pure-insertion-or-deletion fact, and there is nothing to
 * brighten there — so the range anchors the ONE line the position names (clamped into the text):
 * the insertion's anchor, the deletion point's line. A range that is not a sane pair of numbers,
 * or a document that is not text, is `null` — the pane stays undimmed rather than guessing.</p>
 *
 * @param {string|null|undefined} doc the pane's document
 * @param {number} start the range's first line, 0-based
 * @param {number} endExclusive the range's end, 0-based, exclusive (`end <= start` anchors)
 * @returns {{from: number, to: number}|null}
 */
export function lineSpanRange(doc, start, endExclusive) {
  // CodeMirror ingests a document with its line endings normalised to "\n", so decoration offsets
  // must be computed in that same space: a CRLF report string carries one "\r" per line, and
  // offsets measured against it land every preceding line further down (observed 2026-12-24 on the
  // real report: +19 lines at 890, +26 at 1156 — displacement proportional to line count).
  if (typeof doc === 'string' && doc.indexOf('\r') >= 0) {
    doc = doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  }
  if (typeof doc !== 'string' || doc.length === 0) return null
  if (!Number.isInteger(start) || start < 0) return null
  const starts = [0]
  for (let i = 0; i < doc.length; i++) {
    if (doc[i] === '\n') starts.push(i + 1)
  }
  const last = starts.length - 1
  const clamp = (n) => Math.max(0, Math.min(n, last))
  let fromLine
  let toLine
  if (!Number.isInteger(endExclusive) || endExclusive < 0 || endExclusive <= start) {
    // Empty or malformed: the anchor line is the one the position names.
    fromLine = toLine = clamp(start)
  } else {
    fromLine = clamp(start)
    toLine = clamp(endExclusive - 1)
  }
  const from = starts[fromLine]
  const nl = doc.indexOf('\n', starts[toLine])
  const to = nl < 0 ? doc.length : nl + 1
  return {
    from: Math.min(from, doc.length),
    to: Math.max(from, Math.min(to, doc.length)),
  }
}

/**
 * The anchor a hunk range wants when its range on one side is EMPTY — the pure-insertion-or-
 * deletion fact, and there is nothing to light up there: the range anchors the ONE line the
 * position names. When that line is blank there is nothing to light, so it falls back to the line
 * the insertion follows — the content the new lines attach to. (Real report 2026-12-24:
 * "INSERTION after ours L1155" anchored on the blank line 1156 and lit nothing in ours.)
 */
function anchorRange(doc, range) {
  let out = lineSpanRange(doc, range.start, range.end)
  if (out && range.start === range.end && range.start > 0 && doc.slice(out.from, out.to).trim() === '') {
    const previous = lineSpanRange(doc, range.start - 1, range.start)
    if (previous) out = previous
  }
  return out
}

/**
 * The line delta HEAD carries over the reconstruction at a position: for every change whose
 * theirs range ENDS at or before `linePos` (in `sources.ours` line space), what HEAD costs more —
 * its ours lines — than the reconstruction's theirs lines. Hunks never overlap blocks, so a
 * block lies entirely outside every change and sits at its ours-space line plus this delta in
 * the rebuilt HEAD.
 *
 * @param {Array<object>} changes the file's change records
 * @param {number} linePos a position in `sources.ours` line space, 0-based
 * @returns {number}
 */
function headLineDelta(changes, linePos) {
  if (!Number.isInteger(linePos) || linePos < 0) return 0
  let delta = 0
  for (const c of Array.isArray(changes) ? changes : []) {
    const ts = c?.theirsStart
    const te = c?.theirsEnd
    if (!Number.isInteger(ts) || !Number.isInteger(te) || te <= 0) continue
    if (te <= linePos) delta += (Array.isArray(c.oursLines) ? c.oursLines.length : 0) - (te - ts)
  }
  return delta
}

/**
 * Every change in the file — every block and leftover, every silent-merge hunk — as decoration
 * ranges in ONE pane document's coordinate space, each carrying `cm-change-focus`. This is the
 * dimming toggle's OFF-state decoration: the surroundings stay at full brightness while every
 * change stays visible, and the selection's own `cm-block-focus` ranges land ON TOP of the
 * selected change's entries here — the additional highlight the off state asks for.
 *
 * <p>Each space reaches the records the way its document does. `ours` (`sources.ours`): hunks walk
 * the records' theirs coords directly — they walk this document — and blocks walk the ours-side
 * lengths. `theirs` (`sources.theirs`): blocks walk the theirs lengths; hunks' theirs coords are
 * mapped across the block deltas before each hunk ({@link hunkTheirsDelta}). `result` (the ours
 * document with the selected block's code spliced over it): blocks walk the result lengths
 * ({@link blockDocStarts} with the selected index); hunks keep their ours-space lines before the
 * splice and shift by the splice's line delta after it. `head` (the rebuilt HEAD): hunks walk the
 * ours coords directly — they walk HEAD — and blocks sit at the ours walk shifted by
 * {@link headLineDelta}.</p>
 *
 * <p>Every range also carries the gutter mark it draws (`mark`: the hunk's side-aware arrow —
 * 'insert'/'delete' via {@link hunkMark} — or the block's class, 'tool'/'conflict' — classes.js):
 * the gutter icon beside the line numbers reads it (codeEditor's ClassMark), and it is a separate
 * field from `className` so the tint classes' exact comparisons in codeEditor.js (the selection's
 * subtraction, the focus filter) keep working untouched.</p>
 *
 * @param {{ ordered: Array<object>, changes: Array<object>, doc: string|null|undefined,
 *           space: 'ours'|'theirs'|'result'|'head', codeLines?: number,
 *           selectedIndex?: number, codes?: Array<string|null> }} options `codes` is the merged
 *   document's code list for the `merged` space — the selected view's override list; the default
 *   offered answers when absent
 * @returns {Array<{from: number, to: number, className: string, mark?: string,
 *   selKind: 'block'|'leftover'|'hunk', region?: object|null, index?: number}>|null}
 */
export function allChangesRanges({ ordered, changes, doc, space, codeLines = 0, selectedIndex = -1, codes }) {
  if (typeof doc !== 'string' || doc.length === 0 || !Array.isArray(ordered)) return null
  const list = Array.isArray(changes) ? changes : []
  const out = []
  // The identity each range carries for click-to-focus: a block or leftover names the REGION the
  // report carries — the stable key, because the offset walk re-runs blocksOf and object
  // identity does not survive between passes — and a hunk its change index. {@link tagIndex}
  // turns either into the position jumpEntries builds its entries from.
  const tagOf = (k) => ({ selKind: ordered[k].kind, region: ordered[k].region ?? null })
  if (space === 'result') {
    const starts = blockDocStarts(ordered, 'result', selectedIndex, codeLines)
    for (let k = 0; k < ordered.length; k++) {
      const s = starts[k]
      if (!Number.isInteger(s)) continue
      const len = k === selectedIndex ? codeLines : ordered[k].oursLen
      const range = lineSpanRange(doc, s, s + len)
      if (range) out.push({ ...range, className: 'cm-change-focus', mark: ordered[k].classKind ?? CLASS_CONFLICT, ...tagOf(k) })
    }
  } else if (space === 'theirs') {
    for (let k = 0; k < ordered.length; k++) {
      const range = blockRangeFor(ordered, k, 'theirs', doc)
      if (range) out.push({ ...range, className: 'cm-change-focus', mark: ordered[k].classKind ?? CLASS_CONFLICT, ...tagOf(k) })
    }
  } else if (space === 'merged') {
    // The merged result document (mergedResultDoc): every block spans the code list it was built
    // from — the offered answers, or the selected view's list with the selected block's editor
    // code — the walk on those lengths is the document's own.
    const lengths = mergedLengthsOf(ordered, codes)
    const starts = blockStartsWithLengths(ordered, (j) => lengths[j])
    for (let k = 0; k < ordered.length; k++) {
      const s = starts[k]
      if (!Number.isInteger(s)) continue
      const range = lineSpanRange(doc, s, s + lengths[k])
      if (range) out.push({ ...range, className: 'cm-change-focus', mark: ordered[k].classKind ?? CLASS_CONFLICT, ...tagOf(k) })
    }
  } else {
    // 'ours' and 'head' share the ours-side walk; HEAD shifts every block across the changes
    // lying before it.
    const starts = blockDocStarts(ordered, 'ours')
    for (let k = 0; k < ordered.length; k++) {
      const s = starts[k]
      if (!Number.isInteger(s)) continue
      const at = space === 'head' ? s + headLineDelta(list, s) : s
      const range = lineSpanRange(doc, at, at + ordered[k].oursLen)
      if (range) out.push({ ...range, className: 'cm-change-focus', mark: ordered[k].classKind ?? CLASS_CONFLICT, ...tagOf(k) })
    }
  }
  for (const [i, c] of list.entries()) {
    let start = null
    let end = null
    if (space === 'ours') {
      start = c?.theirsStart
      end = c?.theirsEnd
    } else if (space === 'head') {
      start = c?.oursStart
      end = c?.oursEnd
    } else if (space === 'theirs') {
      const delta = hunkTheirsDelta(ordered, c?.theirsStart)
      start = Number.isInteger(c?.theirsStart) ? c.theirsStart + delta : null
      end = Number.isInteger(c?.theirsEnd) ? c.theirsEnd + delta : null
    } else if (space === 'merged') {
      // The merged document is ours-based at unresolved blocks and code-based at resolved ones:
      // the record's theirs coords (which walk sources.ours) plus what every earlier resolved
      // block gained or lost against the ours side. The record's own lines snap the rest.
      const delta = mergedExtraDelta(ordered, c?.theirsStart, codes)
      start = Number.isInteger(c?.theirsStart) ? c.theirsStart + delta : null
      end = Number.isInteger(c?.theirsEnd) ? c.theirsEnd + delta : null
    } else {
      // result: ours-space lines, shifted across the splice when the hunk lies after it.
      const starts = blockDocStarts(ordered, 'ours')
      const selStart = Number.isInteger(starts[selectedIndex]) ? starts[selectedIndex] : null
      const selLen = ordered[selectedIndex]?.oursLen ?? 0
      start = c?.theirsStart
      end = c?.theirsEnd
      if (selStart !== null && codeLines !== selLen) {
        const shift = codeLines - selLen
        if (Number.isInteger(start) && start >= selStart + selLen) start += shift
        if (Number.isInteger(end) && end >= selStart + selLen) end += shift
      }
    }
    // An EMPTY range is a position, not a participant (the ask of 2026-12-26, second report): the
    // side that carries no lines of the change must not mark its anchor line as one — but the
    // blank block standing in for the OTHER side's content must stay discernible as part of the
    // change (the ask of 2026-12-26, third report: an uncoloured block read as plain padding). So
    // the range rides along TAGGED `anchor`: emptyRegionTints paints its widget carrying the tint
    // and strips it from the line list, and the dimming complement's keep spares nothing — the
    // anchor line stays dimmed like the source around it.
    if (Number.isInteger(start) && Number.isInteger(end) && start === end) {
      const anchor = anchorRange(doc, { start, end })
      if (anchor) {
        out.push({ ...anchor, className: 'cm-change-focus', mark: hunkMark(c), selKind: 'hunk', index: i, anchor: true })
      }
      continue
    }
    // 'theirs' walks sources.theirs, whose lines the block deltas only MODEL (snapRangeToLines):
    // snap the range to the record's own lines there. The other spaces walk the document their
    // coords were computed in, so their modeled range stands.
    const range = snapRangeToLines(
      doc,
      anchorRange(doc, { start, end }),
      space === 'theirs' || space === 'merged' ? c?.theirsLines : null,
    )
    if (range) out.push({ ...range, className: 'cm-change-focus', mark: hunkMark(c), selKind: 'hunk', index: i })
  }
  return out.length ? out : null
}

/**
 * The change a clicked line belongs to, as the tag {@link allChangesRanges} carries on each of
 * its ranges — `{selKind: 'block'|'leftover', ref}` or `{selKind: 'hunk', index}` — or `null`
 * when the line lies outside every change. `line` is 1-based; the FIRST range covering the line
 * wins, so a block takes the overlap where a hunk's anchor falls inside it.
 *
 * @param {{ doc?: string|null, changes?: Array<object>|null, line?: number }} options
 * @returns {object|null} the tagged range, or null
 */
export function changeAtLine({ doc, changes, line } = {}) {
  if (typeof doc !== 'string' || doc.length === 0 || !Array.isArray(changes) || !Number.isInteger(line) || line < 1) {
    return null
  }
  // The clicked line's first character offset: one walk to the line.
  let off = 0
  let at = 1
  while (at < line && off < doc.length) {
    if (doc[off] === '\n') at++
    off++
  }
  if (off >= doc.length) return null // past the document's last character: nothing to hit
  for (const range of changes) {
    if (Number.isFinite(range?.from) && Number.isFinite(range?.to) && off >= range.from && off < range.to) {
      return range
    }
  }
  return null
}

/**
 * The position a range's click-to-focus tag names: a hunk's change index directly; a block or
 * leftover's index within blocksOf / leftoverBlocks, matched by the region pair (the stable key
 * — object identity does not survive the offset walk re-running blocksOf). `-1` when the tag is
 * missing or matches nothing, so the caller simply does not select.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @param {{ selKind?: string, region?: object|null, index?: number }|null|undefined} tag
 * @returns {number}
 */
export function tagIndex(file, tag) {
  if (!tag) return -1
  if (tag.selKind === 'hunk') return Number.isInteger(tag.index) ? tag.index : -1
  const list = tag.selKind === 'block' ? blocksOf(file) : Array.isArray(file?.leftoverBlocks) ? file.leftoverBlocks : []
  return list.findIndex((item) => sameRegion(item?.region ?? null, tag.region ?? null))
}

/**
 * The direction ONE alt+wheel event steps the selection through the file's changes: the sign
 * of its delta — `+1` (down, the next change), `-1` (up, the previous one), `0` for a delta of
 * none. ONE EVENT IS ONE STEP: a discrete mouse steps ~100px per physical click, and the
 * accumulated threshold that came before (120px) sat just above a notch, so every step took two
 * clicks — "it reacts on every second scroll", measured 2026-12-25. Smooth-scroller bursts are
 * explicitly NOT optimized for: a trackpad flick walks the changes one event at a time, which
 * is the trade the reviewer picked. Pure, so the gesture rule is assertable headless; the
 * wiring that calls it lives in the page (index.jsx).
 *
 * @param {number} deltaY one wheel event's delta
 * @returns {-1|0|1}
 */
export function wheelStep(deltaY) {
  if (!Number.isFinite(deltaY) || deltaY === 0) return 0
  return deltaY > 0 ? 1 : -1
}

/**
 * The direction ONE Ctrl+Arrow keydown steps the selection through the file's changes — the
 * keyboard twin of {@link wheelStep} (asked 2026-12-25): ArrowDown is the next change (+1),
 * ArrowUp the previous one (-1), and any key without Ctrl is no step (0) — the cursor's own
 * keys stay the editor's. ONE KEYDOWN IS ONE STEP, the wheel's rule: the page does not
 * accumulate, and the gesture owns the keys while Ctrl+Arrow is held — the page's listener runs
 * in capture and stops the event there, so the editor's key handling never sees it (CodeMirror
 * binds neither arrow on Windows/Linux; the capture also beats any platform default). Pure, so
 * the gesture rule is assertable headless; the wiring that calls it lives in the page
 * (index.jsx).
 *
 * @param {string} key one keydown event's key — 'ArrowUp' / 'ArrowDown' / anything else
 * @param {boolean} ctrlKey whether the event carried Ctrl
 * @returns {-1|0|1}
 */
export function keyStep(key, ctrlKey) {
  if (!ctrlKey) return 0
  if (key === 'ArrowDown') return 1
  if (key === 'ArrowUp') return -1
  return 0
}

/** The 1-based line an offset sits on — the scroll target when a region names no lines. */
function lineOfOffset(doc, offset) {
  let line = 1
  const end = Math.max(0, Math.min(offset, doc.length))
  for (let i = 0; i < end; i++) {
    if (doc[i] === '\n') line++
  }
  return line
}

/**
 * The selection jump's target as a ROW of the shared alignment grid — `{ row, height }`, or
 * `null` when no pane carries the change's lines.
 *
 * <p>WHY A ROW AND NOT A LINE (the ask of 2026-12-25): alignmentSpacers puts every common anchor
 * at the same row in every pane, so the change region — the gap between two anchors — occupies the
 * SAME rows in all of them. A line target cannot express that: a pure insertion or deletion has an
 * EMPTY focus on one side, and that side's anchor line (anchorRange) sits at or BELOW the region,
 * so its row would land the viewport past the block (measured on the live report: the insertion at
 * ours 410 scrolled ours to row 427 while result/theirs landed on row 410 — a 17-row spread, up to
 * 169 on a whole-file insertion).</p>
 *
 * <p>THE REGION'S TOP IS THE TOPMOST FOCUS START. The side the change lives in starts its focus at
 * the region's top row; the empty side's anchor is the line AFTER the gap, at or below the region's
 * bottom — so the MINIMUM focus-start row across the panes is the region top. (A blank anchor line
 * falls back to the line the insertion follows, one row above the region — the min still lands on
 * that content line, which is what the legacy jump asked for.) `height` is the tallest side's line
 * count — the rows the region spans, for the jump's center decision.</p>
 *
 * @param {Array<{doc?: string|null, block?: {from: number, to: number}|null}>} panes the set's
 *        panes in order, each with its document and focus range
 * @returns {{row: number, height: number}|null}
 */
function alignedScrollRegion(panes) {
  const list = Array.isArray(panes) ? panes : []
  const docs = list.map((p) => p?.doc ?? '')
  if (docs.length < 2) return null
  // The same gap keys the mounts render with: a hint re-key moves the region's rows too, so the
  // jump lands on the block's top row instead of the line beside a mis-placed one.
  const maps = alignmentSpacers(docs, undefined, list.map((p) => p?.hints ?? null))
  let row = null
  let height = 1
  for (let i = 0; i < panes.length; i++) {
    const block = panes[i]?.block
    if (!block || !Number.isInteger(block.from) || !Number.isInteger(block.to) || block.to <= block.from) continue
    const doc = panes[i].doc ?? ''
    const fromLine = lineOfOffset(doc, block.from)
    const toLine = lineOfOffset(doc, Math.max(block.from, block.to - 1))
    const candidate = (fromLine - 1) + spacerRowsBefore(maps.get(i), fromLine)
    row = row == null ? candidate : Math.min(row, candidate)
    height = Math.max(height, toLine - fromLine + 1)
  }
  return row == null ? null : { row, height }
}

/** A region's start line when it is one, `null` otherwise. */
function saneStartLine(region) {
  return region && Number.isInteger(region.startLine) && region.startLine >= 1 ? region.startLine : null
}

/**
 * The result pane's document: the whole source with the block's range replaced by the code.
 *
 * <p>Pure string surgery — the same splice the page used to do on the block's few lines, now
 * over the whole file, which is what keeps the result readable in its file's context.</p>
 *
 * @param {string} whole
 * @param {number} from
 * @param {number} to
 * @param {string|null|undefined} code
 * @returns {string}
 */
export function spliceResult(whole, from, to, code) {
  const text = typeof code === 'string' ? code : ''
  return whole.slice(0, from) + text + whole.slice(to)
}

/**
 * The decoration ranges for one pane: the block's own lines at full strength, every other line
 * dimmed. Line-covering, because the ask is about lines — "lines outside the block get a
 * decoration class" — and a character range that stopped mid-line would fade half a line.
 *
 * <p>Each range covers its whole line INCLUDING the trailing newline (capped at the document's
 * end), so the class lands on the full visual line rather than its text only. An empty trailing
 * line after the final newline produces nothing: a zero-length range at the document's end would
 * decorate an empty line nobody sees.</p>
 *
 * <p>The `keep` ranges — every change in the file ({@link allChangesRanges}) — stay OUT of the
 * dimmed complement: the dimming toggle dims the noise around the changes, and the changes
 * themselves stay visible under their own tint. The block is checked first, so its lines keep
 * `cm-block-focus` even where a kept range covers them too.</p>
 *
 * @param {string} doc the pane's document
 * @param {number} from the block's start offset in `doc`
 * @param {number} to the block's end offset in `doc`
 * @param {Array<{from: number, to: number}>} [keep] ranges to leave undimmed
 * @returns {Array<{from: number, to: number, className: 'cm-dimmed'|'cm-block-focus'}>}
 */
export function dimRanges(doc, from, to, keep = []) {
  const out = []
  if (typeof doc !== 'string' || !Number.isFinite(from) || !Number.isFinite(to) || to < from) return out
  let lineStart = 0
  for (;;) {
    const nl = doc.indexOf('\n', lineStart)
    const lineEnd = nl < 0 ? doc.length : nl // exclusive end of the line's text
    // The line belongs to the block when the block touches any of it: the line's text starts
    // before the block ends and ends at or after the block starts.
    const inBlock = lineStart < to && lineEnd >= from
    // The same touch test for the kept ranges: a kept line gets no dimmed class — the change's
    // own tint decorates it, and dimming the changes with everything else would hide them.
    const inKeep = !inBlock && (keep ?? []).some(
      (r) => Number.isFinite(r?.from) && Number.isFinite(r?.to) && lineStart < r.to && lineEnd >= r.from,
    )
    const rangeEnd = Math.min(lineEnd + 1, doc.length)
    if (rangeEnd > lineStart && !inKeep) {
      out.push({ from: lineStart, to: rangeEnd, className: inBlock ? 'cm-block-focus' : 'cm-dimmed' })
    }
    if (nl < 0) break
    lineStart = nl + 1
  }
  return out
}

/** The kinds a resolution can carry without asking a person to decide it. */
const EASY_KINDS = new Set(['AUTO', 'REVIEW'])

/**
 * Two regions are the same block's: the same object, or the same pair of 1-based lines. The
 * offset walk re-runs blocksOf, so identity does not survive between the dropdown's list and the
 * selection's; the region the report carries is the stable key.
 */
function sameRegion(a, b) {
  if (a === b) return true
  if (!a || !b || !Number.isInteger(a.startLine) || !Number.isInteger(b.startLine)) return false
  return a.startLine === b.startLine && a.endLine === b.endLine
}

/**
 * A card's stable DOM id: the file, the kind of block, and its lines — so the jump dropdown can
 * name a card the way a reviewer names it ("the one at lines 9–24"), and a rebuild of the page
 * keeps addressing the same card. Index-based when the report does not say where the block is.
 *
 * @param {string} filePath
 * @param {'block'|'leftover'} kind
 * @param {{startLine?: number, endLine?: number}|null|undefined} region
 * @param {number} index
 * @returns {string}
 */
export function cardIdFor(filePath, kind, region, index) {
  const where =
    region && Number.isInteger(region.startLine) && Number.isInteger(region.endLine)
      ? `${region.startLine}-${region.endLine}`
      : `idx${index}`
  return `card::${filePath}::${kind}::${where}`
}

/**
 * One hunk as a SELECTION entry — the shape the jump dropdown and the strip's hunk clicks both
 * hand to the page's selection state (`{id, label, difficulty, kind, selKind, index}`). A hunk is
 * selectable on ANY file that carries changes: a clean-merged file's hunks are its whole list,
 * and a conflicted file's silent hunks select around the hunk's ranges when clicked in the strip.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @param {number} index the hunk's position in `changes`
 * @returns {object|null} the entry, or null when the file has no such hunk
 */
export function hunkEntryFor(file, index) {
  const change = changesFor(file)[index]
  if (!change) return null
  return {
    id: hunkCardId(file?.filePath ?? '', index),
    label: hunkLabel(change),
    difficulty: 'easy',
    kind: 'change',
    selKind: 'hunk',
    index,
  }
}

/**
 * The jump dropdown's entries: every change in the open file, in the shape the file has.
 *
 * <p>A CONFLICTED file lists its conflict blocks and leftover blocks, each labelled with its line
 * range, its type, and whether it resolves easy or needs a human — AND its silent hunks (Task-6,
 * bug 2): "only conflicts are selectable" was the user's complaint, so the dropdown lists the
 * hunks too, labelled `silent merge: KIND ours L..-L..`, selecting the two sides around the hunk
 * like a strip hunk click does. A file git merged ALONE has no blocks to list — its hunks are the
 * changes, and the dropdown lists them (kind + line ranges) so the reviewer can move hunk to
 * hunk through what git merged silently.</p>
 *
 * <p>Easy is every resolution in the block carrying a kind that does not ask for a person
 * (`AUTO`, `REVIEW`); anything else — `MANUAL`, a suggestion awaiting judgement, an unknown kind —
 * and every leftover is "needs a human". A block with several conflicts is easy only when every
 * one of them is: the dropdown marks the work, not the majority of it.</p>
 *
 * <p>Every label leads with its ordinal — `3/9` — its place in the list as displayed (file order,
 * {@link numbered}): the reviewer knows where in the process they are, and the number is what
 * they cite when reporting a problem with one change (the ask of 2026-12-26, jump-list report).</p>
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {Array<{id: string, label: string, difficulty: 'easy'|'manual', kind: 'conflict'|'leftover'|'change', selKind: 'block'|'leftover'|'hunk', index: number}>}
 */
/**
 * The dropdown's order: by where each change sits in the FILE, not by kind — a block between two
 * hunks lists between them. The reviewer reads the code top to bottom; a block first in the box
 * while its lines sit mid-file reads as a lie (reported 2026-12-25). Ties keep build order.
 *
 * @param {Array<object>} entries the entries carrying their `pos`
 * @returns {Array<object>} the entries without the position field, in file order
 */
function byPosition(entries) {
  return [...entries]
    .sort((a, b) => (a.pos ?? Infinity) - (b.pos ?? Infinity))
    .map(({ pos, ...entry }) => entry)
}

/**
 * The ordinal in every title (the ask of 2026-12-26, jump-list report: "titles of each change
 * must contain 1/3 2/3 etc so I know where I am in the process. also then I have number to report
 * what part has issues"). Each label leads with its place in the list — `3/9` — counted over the
 * list AS THE DROPDOWN SHOWS IT (file order, {@link byPosition}), so the number a reviewer cites
 * is the number they see. Applied after the sort: the ordinal is the displayed position, not the
 * build order, and not the per-kind `index` (which each consumer keeps as its own).
 *
 * @param {Array<object>} entries the entries in display order
 * @returns {Array<object>} the same entries with the ordinal prefixed to their label
 */
function numbered(entries) {
  const total = entries.length
  return entries.map((entry, i) => ({ ...entry, label: `${i + 1}/${total} · ${entry.label}` }))
}

export function jumpEntries(file) {
  const filePath = file?.filePath ?? ''
  const entries = []
  const blocks = blocksOf(file)
  const leftovers = file?.leftoverBlocks ?? []
  // A file git merged alone: no blocks to jump to, so its hunks are the dropdown's list.
  if (!blocks.length && !leftovers.length) {
    for (const [index, change] of changesFor(file).entries()) {
      entries.push({
        id: hunkCardId(filePath, index),
        label: hunkLabel(change),
        difficulty: 'easy',
        kind: 'change',
        selKind: 'hunk',
        index,
        pos: Number.isInteger(change?.oursStart) ? change.oursStart : Infinity,
      })
    }
    return numbered(byPosition(entries))
  }
  for (const block of blocks) {
    const kinds = block.entries.map((entry) => entry.resolution?.kind)
    const easy = kinds.length > 0 && kinds.every((kind) => EASY_KINDS.has(kind))
    const type =
      block.entries.length === 1
        ? block.entries[0].resolution?.type ?? block.entries[0].conflict?.type ?? 'change'
        : `${block.entries.length} conflicts`
    entries.push({
      id: cardIdFor(filePath, 'block', block.region, entries.length),
      label: `${blockLabel(block)} · ${type} · ${easy ? 'easy' : 'needs a human'}`,
      difficulty: easy ? 'easy' : 'manual',
      kind: 'conflict',
      selKind: 'block',
      index: entries.length,
      pos: Number.isInteger(block.region?.startLine) ? block.region.startLine : Infinity,
    })
  }
  for (const [index, leftover] of leftovers.entries()) {
    entries.push({
      id: cardIdFor(filePath, 'leftover', { startLine: leftover.startLine, endLine: leftover.endLine }, index),
      label: `lines ${leftover.startLine}–${leftover.endLine} · unclassified · needs a human`,
      difficulty: 'manual',
      kind: 'leftover',
      selKind: 'leftover',
      index,
      pos: Number.isInteger(leftover.startLine) ? leftover.startLine : Infinity,
    })
  }
  // A conflicted file's silent hunks are selections too (Task-6, bug 2): the dropdown lists them
  // after the blocks, labelled as what they are — merged silently, ours-side coords — and a hunk
  // click in the strip selects the same entry. The theirs side's highlight is mapped from ours
  // through the block deltas (see selectionModelFor), never read off the report's theirs coords.
  for (const [index, change] of changesFor(file).entries()) {
    entries.push({
      id: hunkCardId(filePath, index),
      label: silentHunkLabel(change),
      difficulty: 'easy',
      kind: 'change',
      selKind: 'hunk',
      index,
      pos: Number.isInteger(change?.oursStart)
        ? change.oursStart
        : Number.isInteger(change?.theirsStart) ? change.theirsStart : Infinity,
    })
  }
  return numbered(byPosition(entries))
}

/**
 * The editor set's model for one SELECTION: the panes the single set shows, each pane's document,
 * its decoration ranges (the selected region bright, everything else dimmed), and the line the
 * panes scroll to. This is Task-5's whole rule in one function — the component only mounts.
 *
 * <p><b>Block selection</b> (conflicted file): the three panes — the whole sources with the
 * block's side walked to in each ({@link blockRangeFor}), the result the whole ours file with the
 * block's CURRENT code spliced over it — plus each pane's own scroll line. <b>Leftover
 * selection</b>: the same three panes, the result carrying the MERGED document ({@link
 * mergedResultDoc}) walked to the leftover's region and theirs carrying sources.theirs. <b>Hunk
 * selection</b>: three panes dimmed around the hunk's own ranges — an empty range anchors its
 * line ({@link lineSpanRange}), falling back to the line it follows when the named one is blank,
 * but leaves the anchor line itself unmarked: the side carrying no lines of the change has no
 * participant, so its focus range shrinks to zero length at the anchor and the anchor line stays
 * ordinary source — dimmed like the context around it — while the blank block beside it carries
 * the change's tint, so the gap still reads as part of the change (the asks of 2026-12-26, second
 * and third reports); on a conflicted file the result pane is the merged document and the hunk's
 * range walks it the same way. A hunk's record walks TWO documents: the ours-side range reads in
 * branch 1's file and the theirs-side range in the merge reconstruction, whose coords walk
 * `sources.ours`. The ours pane is branch 1's FILE — the rebuilt HEAD on a conflicted one,
 * `sources.ours` on a clean one which IS HEAD — in the unselected, block, leftover AND hunk
 * views alike (the ask of 2026-12-26, third report: the left pane is the file that did NOT have
 * the block; its area is the empty placeholder, and the placeholder must not affect alignment —
 * the walk pads HEAD's gap with the tinted blank block, the shared rows untouched).
 * HEAD-everywhere is also the stability ask's shape (the first report): the document does not
 * move between selections, so marked lines never trade places and a selection change between two
 * changes that share their documents is a marker-only repaint, never a re-creation. The panes'
 * line numbers differ by exactly the blocks' drift, each pane scrolling to its own document's
 * line for the same change. Without whole sources there is nothing to dim against and no documents to
 * show: the panes are empty and the strip carries the change (the fallback contract), except a
 * block or leftover selection, which keeps the sides'-text fallback exactly as before. With no
 * selection at all and sources present, the full sources show
 * UNDIMMED (a clean file git merged with nothing to select) — and a CONFLICTED file's result
 * pane shows the MERGED document ({@link mergedResultDoc}: the ours side with every resolution's
 * code applied — the block selection's own basis), not the raw theirs side the writer emits, so a
 * resolution's union is visible before anything is selected.</p>
 *
 * @param {{ file?: object|null, entry?: object|null, code?: string|null }} options
 * @returns {{ fallback: boolean, twoPane: boolean, scrollLine: number|null,
 *   scrollRow: number|null, scrollRowHeight: number|null,
 *   panes: Array<{key: 'ours'|'result'|'theirs', label: string, doc: string,
 *                 block: {from: number, to: number}|null,
 *                 dim: Array<{from: number, to: number, className: string}>|null,
 *                 changes: Array<{from: number, to: number, className: string}>|null}> }}
 */
export function selectionModelFor({ file, entry, code } = {}) {
  const blocks = blocksOf(file)
  const leftovers = Array.isArray(file?.leftoverBlocks) ? file.leftoverBlocks : []
  const changes = changesFor(file)
  const sources = file?.sources ?? null
  const hasSources =
    Boolean(sources) && (typeof sources?.ours === 'string' || typeof sources?.theirs === 'string')
  const hasConflicts = blocks.length > 0 || leftovers.length > 0
  // Normalised once, at the source: every offset the model computes (focus, dim complement, the
  // result splice) then lives in one line-ending space, the one CodeMirror ingests.
  const asLF = (text) =>
    typeof text === 'string' ? text.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : text
  const oursWhole = hasSources && typeof sources.ours === 'string' ? asLF(sources.ours) : null
  const theirsWhole = hasSources && typeof sources.theirs === 'string' ? asLF(sources.theirs) : null
  // The left pane is branch 1's FILE (the ask of 2026-12-26, third report: "left pane is file
  // that did not have that code block ... that area ... should have been empty placeholder and
  // it should not affect alignment at all"): on a conflicted file that is the rebuilt HEAD
  // ({@link reconstructHead}). The working file carries the silent merges' spliced lines, and
  // showing them on the left reads as branch 1 having had the text; HEAD lacks them, the
  // alignment walk pads the gap with the tinted placeholder, and the shared rows stay shared.
  // HEAD-EVERYWHERE is also the stability ask's shape: the document does not move between
  // selections (unselected, block, leftover, hunk alike), so marked lines never trade places.
  // On a clean file sources.ours IS HEAD and stands as it is.
  const headWhole = hasConflicts ? reconstructHead(file) : null
  const oursDoc = headWhole ?? oursWhole

  const pane = (key, label, doc, block, changes = null, hints = null) => {
    // One line-ending space per pane: the focus offsets arrive in normalised ("\n") space
    // (lineSpanRange normalises), so the dim complement and the scroll line must be measured in
    // the same space — measuring them against a CRLF document puts dim ranges over the focused
    // lines and shows holes in the highlight (observed 2026-12-24 on the real report).
    const lf = typeof doc === 'string' ? doc.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : (doc ?? '')
    return {
      key,
      label,
      doc: lf,
      block: block ?? null,
      // The dimmed complement EXCLUDES every change (the `keep` ranges): the toggle dims the
      // noise around the changes, and the changes themselves stay visible under their tint. An
      // ANCHOR triple is excluded from keep too: its line is not a participant (2026-12-26,
      // second report), so it stays dimmed like the source around it — its tint rides the blank
      // block beside it instead (emptyRegionTints), not the line.
      dim:
        typeof doc === 'string' && doc.length > 0 && block
          ? dimRanges(
              lf,
              block.from,
              block.to,
              (Array.isArray(changes) ? changes : []).filter((r) => !r?.anchor),
            )
          : null,
      // Every change in the file as decoration ranges in THIS pane's document, tagged with the
      // change's identity (selKind + ref/index): the toggle's off-state decoration carries them,
      // its on-state carries them over the dimmed background, and a click inside one selects it.
      changes: Array.isArray(changes) ? changes : null,
      // The 1-based lines this pane's gaps must sit BEFORE, from the records' own knowledge of
      // where the blank space stands: every selection branch keys them with the ONE
      // {@link changeGapHints} construction — the blocks' union order plus the change records'
      // knowledge of every gap — so the map is a function of the documents and the records alone
      // and does not move when the selection moves between changes that share their documents
      // (the ask of 2026-12-26, the stability report). The unselected view leaves it null and
      // the alignment walk keys its gaps alone. alignmentSpacers re-keys a gap only when the line
      // falls inside that gap's segment.
      hints: Array.isArray(hints) ? hints : null,
      // The line THIS pane scrolls to when the selection changes: the start of its own focus
      // range, 1-based. The panes' documents differ, so their focus lines differ — one shared
      // scroll line would put some pane's top on the wrong line (Task-6, bug 3).
      scrollLine:
        typeof doc === 'string' && block
          ? lineOfOffset(lf, block.from)
          : null,
    }
  }
  const fullSources = () => {
    if (!hasSources) return { fallback: true, twoPane: !hasConflicts, scrollLine: null, panes: [] }
    // Always THREE panes — ours | result | theirs — whatever the change type: the frame never
    // changes shape, only the layout selector rearranges it. With no selection there is no region
    // to light; on a clean-merged file the result and theirs are the one merge document.
    const ordered = orderedBlockList(file)
    // A CONFLICTED file's result pane is the MERGED document, not sources.theirs: the writer's
    // sources.theirs replaces every block with THEIRS SIDE's text (WholeSources' contract), so a
    // resolution's union — KEEP_BOTH keeping branch 1's line beside branch 2's method — was
    // MISSING from the unselected result until the block was selected and its code spliced over
    // ours (the ask of 2026-12-25). mergedResultDoc applies every resolution over the ours side —
    // the block selection's own basis, so both views agree; a clean file's sources.theirs IS the
    // merge result and stays as it is.
    const resultDoc = hasConflicts ? mergedResultDoc(ordered, oursWhole) : theirsWhole
    const panes = [
      pane('ours', hasConflicts ? 'ours (branch 1)' : 'ours (HEAD)', oursDoc, null,
        allChangesRanges({ ordered, changes, doc: oursDoc, space: 'head' })),
      pane('result', hasConflicts ? 'result' : 'merged result', resultDoc, null,
        allChangesRanges({ ordered, changes, doc: resultDoc, space: hasConflicts ? 'merged' : 'theirs' })),
      pane('theirs', hasConflicts ? 'theirs (branch 2)' : 'theirs', theirsWhole, null,
        allChangesRanges({ ordered, changes, doc: theirsWhole, space: 'theirs' })),
    ]
    // No selection: nothing to jump to, so no region row (the panes carry no focus range anyway).
    return { fallback: false, twoPane: false, scrollLine: null, scrollRow: null, scrollRowHeight: null, panes }
  }

  if (!entry) return fullSources()

  if (entry.selKind === 'block') {
    const block = blocks[entry.index] ?? null
    if (!block) return fullSources()
    const first = block.entries?.[0] ?? null
    const sides = first?.conflict?.sides ?? first?.resolution?.sides ?? null
    const codeText = typeof code === 'string' ? code : ''
    // Without whole sources there is nothing to dim against: the sides' own text and the code,
    // exactly the sample's contract, unchanged.
    if (!hasSources) {
      return {
        fallback: true,
        twoPane: false,
        scrollLine: saneStartLine(block.region),
        panes: [
          pane('ours', 'ours (branch 1)', sideTextFor(sides, 'ours') ?? '', null),
          pane('result', 'result', codeText, null),
          pane('theirs', 'theirs (branch 2)', sideTextFor(sides, 'theirs') ?? '', null),
        ],
      }
    }
    // The offset walk (Task-6, bug 1): where the block's side sits in each pane's document, from
    // the region and the sides' line counts — never by searching the document for the side text.
    // The ordered list re-runs blocksOf, so object identity does not survive: match on the region
    // the report itself carries.
    const ordered = orderedBlockList(file)
    const k = ordered.findIndex((e) => e.kind === 'block' && sameRegion(e.region, block.region))
    if (k < 0) return fullSources()
    // The focus range walks HEAD — the left pane's document, branch 1's file rebuilt — at the
    // block's ours-walk position shifted across the changes lying before it. The splice basis is
    // a DIFFERENT range: the result document is built over sources.ours, so the block's ours-side
    // range in THAT document is what the code splices over.
    const blockStart = blockDocStarts(ordered, 'ours')[k]
    const headAt = Number.isInteger(blockStart) ? blockStart + headLineDelta(changes, blockStart) : null
    const oursRange =
      oursDoc && headAt != null
        ? lineSpanRange(oursDoc, headAt, headAt + ordered[k].oursLen)
        : null
    const theirsRange = theirsWhole ? blockRangeFor(ordered, k, 'theirs', theirsWhole) : null
    // ONE result document in both views (the ask of 2026-12-28, the no-difference rule): the
    // merged document — every block carrying the answer the page holds, offered or accepted —
    // with the SELECTED block carrying the editor's own code, confirmed or not. Clicking a change
    // swaps one block's code and moves no other block's content: what the reviewer reads at a
    // block is the proposal before confirmation and the same proposal after, in both views —
    // never git's conflict text and never the ours side where the page holds an answer.
    //
    // NO CODE, NO SPLICE (2026-12-28, DispatchModule.java): an unanswered block's editor code is '' —
    // proposedCodeFor's "write the code" prefill — and splicing '' over the block's span DELETED
    // the block's lines from the result pane. An empty editor leaves the ours side standing, the
    // rule mergedResultDoc states for a spot nothing resolved; an empty resolvedCode from an
    // automatic resolution IS the deletion and splices like the unselected view does.
    const mergedCode = mergedBlockCodes(ordered)[k]
    const isDeletion = codeText.length === 0 && mergedCode === ''
    const hasCode = codeText.length > 0 || isDeletion
    const mergedCodes = mergedBlockCodes(ordered)
    mergedCodes[k] = hasCode ? (codeText.length > 0 ? asLF(codeText) : '') : null
    // The gap keys: the SAME construction every selection branch shares ({@link changeGapHints})
    // — the blocks' union order plus the change records' knowledge of every gap — so the spacer
    // map is a function of the documents and the records alone: a selection change between two
    // changes that share their documents moves only the markers (the ask of 2026-12-26, the
    // stability report). The union order itself: disjoint sides at the same spot, the union
    // keeping both with branch 2's content first, put the blank space standing in for it ABOVE
    // ours' annotation line — the walk keys the gap before the next line every pane matched, and
    // theirs carrying no annotation sinks the block below it.
    const [oursHints, resultHints, theirsHints] = changeGapHints(ordered, changes, {
      hasConflicts: true,
      oursDoc,
      mergedResult: true,
      codes: mergedCodes,
    })
    const resultDoc = oursWhole ? mergedResultDoc(ordered, oursWhole, mergedCodes) : null
    // The selected block's span in THAT document: the merged walk's own span at the override
    // code's length — not the ours-side range in oursWhole coordinates, which the other blocks'
    // splices have shifted.
    const resultRange = resultDoc ? mergedRangeFor(ordered, k, resultDoc, mergedCodes) : null
    const resultPane = resultDoc
      ? pane(
          'result',
          'result',
          resultDoc,
          resultRange,
          allChangesRanges({ ordered, changes, doc: resultDoc, space: 'merged', codes: mergedCodes }),
          resultHints,
        )
      : pane('result', 'result', codeText, null, null, [])
    const blockPanes = [
      pane('ours', 'ours (branch 1)', oursDoc, oursRange,
        allChangesRanges({ ordered, changes, doc: oursDoc, space: 'head' }), oursHints),
      resultPane,
      pane('theirs', 'theirs (branch 2)', theirsWhole, theirsRange,
        allChangesRanges({ ordered, changes, doc: theirsWhole, space: 'theirs' }), theirsHints),
    ]
    const region = alignedScrollRegion(blockPanes)
    return {
      fallback: false,
      twoPane: false,
      scrollLine:
        (oursDoc && oursRange ? lineOfOffset(oursDoc, oursRange.from) : null) ??
        saneStartLine(block.region),
      scrollRow: region?.row ?? null,
      scrollRowHeight: region?.height ?? null,
      panes: blockPanes,
    }
  }

  if (entry.selKind === 'leftover') {
    const leftover = leftovers[entry.index] ?? null
    if (!leftover) return fullSources()
    if (!hasSources) {
      return {
        fallback: true,
        twoPane: true,
        scrollLine: saneStartLine({ startLine: leftover.startLine }),
        panes: [
          pane('ours', 'ours (branch 1)', sideTextFor(leftover.sides ?? null, 'ours') ?? '', null),
          pane('theirs', 'theirs (branch 2)', sideTextFor(leftover.sides ?? null, 'theirs') ?? '', null),
        ],
      }
    }
    // A leftover walks like any block: its region and sides shift the panes like every block
    // before it does, and the two sides carry the decoration around it.
    const ordered = orderedBlockList(file)
    const k = ordered.findIndex((e) => e.kind === 'leftover' && e.leftover === leftover)
    if (k < 0) return fullSources()
    // The focus range walks HEAD — the left pane's document — at the leftover's ours-walk
    // position shifted across the changes lying before it, like every block.
    const blockStart = blockDocStarts(ordered, 'ours')[k]
    const headAt = Number.isInteger(blockStart) ? blockStart + headLineDelta(changes, blockStart) : null
    const oursRange =
      oursDoc && headAt != null
        ? lineSpanRange(oursDoc, headAt, headAt + ordered[k].oursLen)
        : null
    const theirsRange = theirsWhole ? blockRangeFor(ordered, k, 'theirs', theirsWhole) : null
    // The result pane is the MERGED document, the same document the unselected view shows — the
    // raw theirs side hid every resolution's union from a leftover selection too (the ask of
    // 2026-12-25). A leftover is unresolved by definition, so its span in the merged document is
    // the ours side at the walked position (mergedRangeFor); the theirs pane keeps sources.theirs.
    const merged = hasConflicts && Boolean(oursWhole)
    const resultDoc = merged ? (mergedResultDoc(ordered, oursWhole) ?? theirsWhole) : theirsWhole
    const resultRange = merged ? mergedRangeFor(ordered, k, resultDoc ?? '') : theirsRange
    const resultChanges = merged
      ? allChangesRanges({ ordered, changes, doc: resultDoc, space: 'merged' })
      : allChangesRanges({ ordered, changes, doc: theirsWhole, space: 'theirs' })
    // The same gap keys as the block branch ({@link changeGapHints}) — one construction for every
    // selection branch, so the spacer map does not move when the documents do not.
    const [oursHints, resultHints, theirsHints] = changeGapHints(ordered, changes, {
      hasConflicts: true,
      oursDoc,
      mergedResult: true,
    })
    const leftoverPanes = [
      pane('ours', 'ours (branch 1)', oursDoc, oursRange,
        allChangesRanges({ ordered, changes, doc: oursDoc, space: 'head' }), oursHints),
      pane('result', 'result', resultDoc, resultRange, resultChanges, resultHints),
      pane('theirs', 'theirs (branch 2)', theirsWhole, theirsRange,
        allChangesRanges({ ordered, changes, doc: theirsWhole, space: 'theirs' }), theirsHints),
    ]
    const region = alignedScrollRegion(leftoverPanes)
    return {
      fallback: false,
      twoPane: false,
      scrollLine:
        (oursDoc && oursRange ? lineOfOffset(oursDoc, oursRange.from) : null) ??
        saneStartLine({ startLine: leftover.startLine }),
      scrollRow: region?.row ?? null,
      scrollRowHeight: region?.height ?? null,
      panes: leftoverPanes,
    }
  }

  if (entry.selKind === 'hunk') {
    const change = changes[entry.index] ?? null
    if (!change) return fullSources()
    // Without whole sources there is no document to dim against and nothing the sides could
    // show that the strip does not already: the panes stay empty and the strip carries it.
    if (!hasSources) return { fallback: true, twoPane: true, scrollLine: null, panes: [] }
    // A hunk's record walks TWO documents (MergeReviewTool's lineChanges(HEAD, sources.ours)):
    // the ours-side range and lines read in branch 1's file, the theirs-side range and lines in
    // the merge reconstruction, whose coords walk sources.ours. The LEFT pane's document is
    // branch 1's FILE — HEAD, rebuilt — in EVERY view (the ask of 2026-12-26, third report: the
    // left pane is the file that did not have the block, its area the empty placeholder, and the
    // placeholder must not affect alignment — the walk pads HEAD's gap with the tinted blank
    // block, the shared rows untouched). HEAD-everywhere is also the stability ask's shape (the
    // first report: "two line in left panel trade places depending is change is selected or not
    // ... should be just marker change causes dom render ... to be slow"): the document does not
    // move between selections, so the marked lines never trade and the editors repaint in place.
    // A pure insertion's OURS range is empty on HEAD: the focus range anchors (zero length, the
    // line unlit) and the walk's placeholder carries the tint. The merge-side documents differ
    // from sources.ours at every block: the theirs pane shows sources.theirs, whose line delta is
    // {@link hunkTheirsDelta}, and the result pane shows the MERGED document ({@link
    // mergedResultDoc}), whose delta is {@link mergedExtraDelta} — the record's theirs coords are
    // mapped across the blocks lying before the hunk by whichever of the two the pane's document
    // is; hunks sit outside blocks, so one delta covers both of its ends. Each pane scrolls to
    // its own document's line for the same change.
    const oursDoc = headWhole ?? oursWhole
    const ordered = orderedBlockList(file)
    const delta = hasConflicts ? hunkTheirsDelta(ordered, change.theirsStart) : 0
    // An empty range anchors the scroll but marks no LINE (allChangesRanges rides its triple
    // tagged `anchor`): the focus range shrinks to zero length AT the anchor offset, so dimRanges
    // dims the pane's surroundings without lighting the anchor line — the side carries no lines
    // of the change, so it has no participant to highlight (the ask of 2026-12-26, second report:
    // the anchor line "is just an anchor and not an actual participant in the change"). The
    // scroll line still reads the anchor offset; the blank block beside it carries the change's
    // tint through emptyRegionTints, so the gap stays discernible as part of the change (the ask
    // of 2026-12-26, third report).
    const oursEmpty = Number.isInteger(change.oursStart) && change.oursStart === change.oursEnd
    const theirsEmpty =
      Number.isInteger(change.theirsStart) && change.theirsStart === change.theirsEnd
    const anchorOrZero = (empty, range) => (empty && range ? { from: range.from, to: range.from } : range)
    // The left pane's change position: the OURS range in EVERY case — the document is HEAD (the
    // rebuilt branch 1 file on a conflicted one, sources.ours on a clean one which IS HEAD), and
    // the ours coords walk HEAD. An empty ours range is the pure insertion: HEAD carries no lines
    // there, so the focus range anchors and the walk pads the gap with the placeholder.
    const oursSideRange = { start: change.oursStart, end: change.oursEnd }
    const oursSideEmpty = oursEmpty
    const oursRange = anchorOrZero(oursSideEmpty, anchorRange(oursDoc ?? '', oursSideRange))
    // The modeled theirs span is snapped to the record's own lines: the block deltas model the
    // two documents' side texts, not the blank lines a newline-terminated side text splices in
    // (see snapRangeToLines).
    const theirsRange = anchorOrZero(
      theirsEmpty,
      snapRangeToLines(
        theirsWhole ?? '',
        anchorRange(theirsWhole ?? '', {
          start: hasConflicts ? change.theirsStart + delta : change.theirsStart,
          end: hasConflicts ? change.theirsEnd + delta : change.theirsEnd,
        }),
        change.theirsLines,
      ),
    )
    // Always THREE panes — ours | result | theirs. A hunk is a silent merge git already resolved,
    // so on a conflicted file the result and theirs are the one merge document (theirs), and on a
    // clean-merged file likewise; the frame stays three-wide for every change type (Task-8).
    // Every change lights up in each pane's own document: the ours pane in HEAD — the rebuilt
    // branch 1 file on a conflicted one, sources.ours on a clean one which IS HEAD — the merge
    // panes in theirs.
    const oursChanges = allChangesRanges({
      ordered,
      changes,
      doc: oursDoc,
      space: 'head',
    })
    const theirsChanges = allChangesRanges({ ordered, changes, doc: theirsWhole, space: 'theirs' })
    // On a CONFLICTED file the result pane is the MERGED document — the same document the
    // unselected view shows (mergedResultDoc): the raw theirs side hid every resolution's union
    // from a silent-merge selection too (the ask of 2026-12-25). Its focus range walks the merged
    // document: the record's theirs coords walk sources.ours, and the merged document is
    // ours-based at the unresolved blocks and code-based at the resolved ones, so the resolved
    // blocks' delta carries the coords onto it (mergedExtraDelta) and the record's own lines snap
    // the rest. The theirs pane keeps sources.theirs with its own walk.
    const merged = hasConflicts && Boolean(oursWhole)
    const resultDoc = merged ? (mergedResultDoc(ordered, oursWhole) ?? theirsWhole) : theirsWhole
    const mergedDelta = merged ? mergedExtraDelta(ordered, change.theirsStart) : 0
    const resultRange = merged
      ? anchorOrZero(
          theirsEmpty,
          snapRangeToLines(
            resultDoc ?? '',
            anchorRange(resultDoc ?? '', {
              start: change.theirsStart + mergedDelta,
              end: change.theirsEnd + mergedDelta,
            }),
            change.theirsLines,
          ),
        )
      : theirsRange
    const resultChanges = merged
      ? allChangesRanges({ ordered, changes, doc: resultDoc, space: 'merged' })
      : theirsChanges
    // The selection's tint on the blank block too (the ask of 2026-12-26, fourth report): the
    // empty side's block IS the change's body on that pane — while THIS change is the selection,
    // the merge panes' inserted lines carry the selection's blue, so the block standing in for
    // them on the empty side must follow (it stayed the plain change tint: "empty block we
    // inject is colored for default unselected but does not change tint when selected"). The
    // anchor tag stays on the triple: the line beside the block keeps no tint of its own (the
    // second report), and the unselected view never reaches here, so its block keeps the plain
    // change tint (the third report).
    for (const list of [oursChanges, theirsChanges, resultChanges]) {
      if (!Array.isArray(list)) continue
      for (const r of list) {
        if (r?.anchor && r.selKind === 'hunk' && r.index === entry.index) r.className = 'cm-block-focus'
      }
    }
    // The gap keys: ONE construction every selection branch shares ({@link changeGapHints}) —
    // the records' own knowledge of where every pane's gaps sit, over the blocks' union order.
    // The branches used to key differently (this one over its own walk, carrying the SELECTED
    // change's deltas across every change's keys; the block branch over the union order alone),
    // so the spacer maps differed and every jump between two changes that shared their documents
    // re-created the editors. Shared hints over shared documents are a shared map, and those
    // jumps repaint in place — markers only (the ask of 2026-12-26, the stability report).
    const [oursHints, resultHints, theirsHints] = changeGapHints(ordered, changes, {
      hasConflicts,
      oursDoc,
      mergedResult: merged,
    })
    const panes = [
      pane('ours', hasConflicts ? 'ours (branch 1)' : 'ours (HEAD)', oursDoc, oursRange, oursChanges, oursHints),
      pane('result', hasConflicts ? 'result' : 'merged result', resultDoc, resultRange, resultChanges, resultHints),
      pane('theirs', hasConflicts ? 'theirs (branch 2)' : 'theirs', theirsWhole, theirsRange, theirsChanges, theirsHints),
    ]
    const region = alignedScrollRegion(panes)
    return {
      fallback: false,
      twoPane: false,
      // The scroll line names the LEFT pane's document: the OURS coords, which walk HEAD — the
      // rebuilt branch 1 file on a conflicted one, sources.ours on a clean one which IS HEAD.
      // The legacy line the row target supersedes; the panes land on scrollRow.
      scrollLine: (() => {
        const line = change.oursStart
        return Number.isInteger(line) && line >= 0 ? line + 1 : null
      })(),
      scrollRow: region?.row ?? null,
      scrollRowHeight: region?.height ?? null,
      panes,
    }
  }

  return fullSources()
}
