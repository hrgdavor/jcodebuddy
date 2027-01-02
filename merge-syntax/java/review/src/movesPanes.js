/**
 * The moves view's editor model: the SAME pane contract the detail view's editor set mounts
 * (sourcePanes.selectionModelFor's shape - {key, label, doc, dim, changes, scrollLine} per pane),
 * built from the move manifest instead of a merge conflict.
 *
 * <p>The three panes are the same location read three ways - the destination file with the
 * member's window carrying each reading: ours as our side carries it, THEIRS AS IF THEY HAD MADE
 * THE MOVE TOO (their member's text placed at the destination, their intent translated into the
 * moved location), and the merged result (the prepared text where preparation placed it, the port
 * target where it did not). Everything outside the member's window is dimmed in every pane, and
 * the member-scoped diffs light up as the panes' change ranges: the other side's change inside the
 * member in the theirs pane, our move's own edits in ours, the placement in the result. The diff
 * is thus rewritten to map onto the method in its moved location - what happens to the moved
 * member, not to the two files around it.</p>
 *
 * <p>Line offsets live in CodeMirror's normalized space ("\n" only): the manifest's copies may
 * carry CRLF, and decorations measured against a CRLF document land everywhere (the rule
 * sourcePanes.lineSpanRange already states for the report's sources).</p>
 */
import { MARK_DELETE, MARK_INSERT, MARK_TOOL } from './classes.js'
import { lineDiff } from './moves.js'
import { dimRanges, lineSpanRange } from './sourcePanes.js'

/** One line-ending space per document, the one CodeMirror ingests. */
const asLF = (text) =>
  typeof text === 'string' ? text.replace(/\r\n/g, '\n').replace(/\r/g, '\n') : text

/** The text's lines without their terminators. */
const splitBare = (text) => (text == null ? null : String(text).split(/\r?\n/))

/** The member's window clamped to the document, or null when the facts do not name it. */
function windowOf(start, count, total) {
  if (start == null || count == null || !total) {
    return null
  }
  const safeStart = Math.max(0, Math.min(start, total))
  const safeCount = Math.max(0, Math.min(count, total - safeStart))
  return [safeStart, safeCount]
}

/** The member's own lines out of a document's window. */
function memberOf(lines, win) {
  return win && lines ? lines.slice(win[0], win[0] + win[1]) : null
}

/** The document with the member's window carrying the given member text. */
function spliceDoc(doc, win, member) {
  if (!doc || !win || !member) {
    return doc
  }
  const lines = doc.split('\n')
  return [...lines.slice(0, win[0]), ...member, ...lines.slice(win[0] + win[1])].join('\n')
}

/**
 * The diff's changed runs as line spans on one side: a run of non-same ops covers the ops' lines
 * on the chosen side, and whether new lines arrived in it (the gutter mark's direction).
 */
function hunkSpans(ops, side) {
  const spans = []
  let i = 0
  while (i < ops.length) {
    if (ops[i].t === 'same') {
      i++
      continue
    }
    let start = null
    let end = null
    let added = false
    while (i < ops.length && ops[i].t !== 'same') {
      const rel = side === 'a' ? ops[i].a : ops[i].b
      if (rel != null) {
        start = start == null ? rel : Math.min(start, rel)
        end = end == null ? rel : Math.max(end, rel)
      }
      if (ops[i].t === 'add') {
        added = true
      }
      i++
    }
    if (start != null) {
      spans.push({ start, end: end + 1, added })
    }
  }
  return spans
}

/** The spans as decoration ranges in the pane's document, tagged for the gutter mark. */
function rangesFor(doc, spans, winStart, mark) {
  const out = []
  for (const [index, span] of spans.entries()) {
    const range = lineSpanRange(doc, winStart + span.start, winStart + span.end)
    if (range) {
      out.push({
        from: range.from,
        to: range.to,
        className: 'cm-change-focus',
        mark: span.added ? mark.insert : mark.delete,
        selKind: 'move',
        index,
      })
    }
  }
  return out.length ? out : null
}

/**
 * The selected member's three panes, or an empty model with the reason when the entry carries no
 * member window (an ambiguous name names no single window to focus).
 *
 * @param {object|null} entry one `mergePrep.preparations` row
 * @param {object|null} prep the report's `mergePrep` key
 */
export function movesPaneModel(entry, prep) {
  if (!entry) {
    return { panes: [], note: null }
  }
  const destDoc = asLF(prep?.oursSources?.[entry.to])
  const srcDoc = asLF(prep?.theirsSources?.[entry.from])
  const destLines = destDoc == null ? null : destDoc.split('\n')
  const srcLines = srcDoc == null ? null : srcDoc.split('\n')
  const baseLines = splitBare(entry.baseMember)
  const preparedLines = splitBare(entry.preparedDest)
  const destWin = windowOf(entry.destLine, entry.destLines, destLines?.length)
  const srcWin = windowOf(entry.srcLine, entry.srcLines, srcLines?.length)
  if (!destWin || !destLines) {
    return {
      panes: [],
      note: 'the entry carries no member window in the destination'
        + `${entry.reason ? ` (${entry.reason})` : ''}: there is no location to focus the panes on.`,
    }
  }
  const winStart = destWin[0]
  const oursMember = memberOf(destLines, destWin)
  const theirsMember = memberOf(srcLines, srcWin)
  const base = baseLines ?? []
  const theirOps = theirsMember ? lineDiff(base, theirsMember) : null
  const ourOps = lineDiff(base, oursMember ?? [])
  const appliedOps = oursMember && preparedLines
    ? lineDiff(oursMember, preparedLines)
    : null

  // The member window as CHARACTER offsets: dimRanges measures its block in offsets, and the
  // jump decision (decideJumpTarget) reads the landing point off the dimming - passing line
  // numbers here would focus the panes on whatever lines the offsets happen to name.
  const charSpan = (doc, fromLine, toLine) => {
    const range = lineSpanRange(doc, fromLine, toLine)
    return range ? [range.from, range.to] : [0, 0]
  }
  // The window carries NO focus class: paneDecorations subtracts every change tint from the
  // focus ranges, and here the focus would be the whole member - which would swallow every change
  // inside it. The member is marked by staying legible while everything around it fades; with no
  // focus range the jump falls to the plain scroll line, the window's own first line.
  const outside = (doc, fromLine, toLine) =>
    dimRanges(doc, ...charSpan(doc, fromLine, toLine), [])
      .filter((range) => range.className !== 'cm-block-focus')

  // Ours: the destination as our side carries it, our move's own edits lit. The lit lines are the
  // ops' lines on the OURS side (b): the pane's document carries our member at the window, so the
  // base side's line numbers would light the wrong lines of it.
  const oursDim = outside(destDoc, winStart, winStart + (oursMember?.length ?? 0))
  const oursChanges = rangesFor(destDoc, hunkSpans(ourOps, 'b'), winStart, {
    insert: MARK_INSERT,
    delete: MARK_DELETE,
  })
  const oursPane = {
    key: 'ours',
    label: 'ours (destination)',
    doc: destDoc,
    dim: oursDim,
    changes: oursChanges,
    scrollLine: winStart + 1,
  }

  // Theirs as if they had made the move too: their member's text at the destination, their change
  // inside it lit - the intent translated into the moved location.
  const theirsDoc = theirsMember ? spliceDoc(destDoc, destWin, theirsMember) : destDoc
  const theirsWinEnd = winStart + (theirsMember?.length ?? oursMember?.length ?? 0)
  const theirsDim = outside(theirsDoc, winStart, theirsWinEnd)
  const theirsChanges = theirOps
    ? rangesFor(theirsDoc, hunkSpans(theirOps, 'b'), winStart, {
        insert: MARK_INSERT,
        delete: MARK_DELETE,
      })
    : null
  const theirsPane = {
    key: 'theirs',
    label: 'theirs, as if they had moved too',
    doc: theirsDoc,
    dim: theirsDim,
    changes: theirsChanges,
    scrollLine: winStart + 1,
  }

  // The merged result: the prepared text where preparation placed it (the placement lit), the
  // port target where it did not.
  const resultDoc = appliedOps ? spliceDoc(destDoc, destWin, preparedLines) : destDoc
  const resultWinEnd = winStart + (preparedLines?.length ?? oursMember?.length ?? 0)
  const resultDim = outside(resultDoc, winStart, resultWinEnd)
  const resultChanges = appliedOps
    ? rangesFor(resultDoc, hunkSpans(appliedOps, 'b'), winStart, {
        insert: MARK_TOOL,
        delete: MARK_TOOL,
      })
    : null
  const resultPane = {
    key: 'result',
    label: appliedOps ? 'merged result (prepared)' : 'merged result (port target)',
    doc: resultDoc,
    dim: resultDim,
    changes: resultChanges,
    scrollLine: winStart + 1,
    note: appliedOps
      ? null
      : 'preparation placed nothing here: this window is the port target, and the change to port '
        + 'is the one lit in the theirs pane',
  }

  return {
    panes: [oursPane, resultPane, theirsPane],
    note: resultPane.note,
  }
}