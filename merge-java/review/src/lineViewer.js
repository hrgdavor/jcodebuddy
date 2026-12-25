import { proposedCodeFor } from './decisions.js'

/**
 * The current-line viewer's rules (quality plan Phase 5, note 3): what one line's
 * local / final / incoming view is, given the report's facts and nothing else.
 *
 * <p>The rules live here and not in the component so they can be tested without a DOM — the
 * same shape `blocks.js` and `decisions.js` use. The component owns rendering; this module owns
 * the answers: which segment a line belongs to, which lines each row shows, and what to say when
 * the report cannot answer at all.
 *
 * <p>Two degradations are said out loud rather than rendered as empty rows (the page's standing
 * rule — a missing field is said out loud):
 * <ul>
 *   <li>a report that carries no composition for the conflict — an older writer, or a consumer
 *       predating the key — gets a note, not silence;</li>
 *   <li>a conflict with no base side is not composable — the ranges are built against a base —
 *       and the note says so, because showing one column and pretending would claim a
 *       comparison that was never possible.</li>
 * </ul>
 */

/** The lines of a side's text, empty-safe: `null` sides are a missing fact, not a crash. */
export function linesOf(text) {
  return (text ?? '').split('\n')
}

/**
 * The segment whose ours-stretch contains the current line, or `null` when no composition
 * covers it. Segments tile the ours lines exactly once (that is `BlockComposition.audit`'s
 * guarantee), so a valid index inside a composable composition always finds one.
 */
export function segmentForLine(composition, lineIndex) {
  for (const segment of composition?.segments ?? []) {
    if (lineIndex >= segment.leftStart && lineIndex < segment.leftEnd) {
      return segment
    }
  }
  return null
}

/**
 * The three rows for the current line of one conflict.
 *
 * @param sides       the conflict's sides (`{base, branch1, branch2}`) — the local lines are
 *                    the current-line index into
 * @param composition the conflict's per-line composition, or `null`/`undefined`
 * @param resolution  the paired resolution, for the contested row's answer
 * @param lineIndex   the current line, clamped into the local side
 *
 * @returns rows with `lineCount`, `current`, `localLines`, the segment's ours-stretch
 *   (`segmentStart`/`segmentEnd`, `null` when none), `incomingLines`, `finalLines`,
 *   `finalNote`, `changed` (the stretch is not plain unchanged) and `note` (the degradation
 *   to say, or `null`).
 */
export function lineRows({ sides, composition, resolution }, lineIndex) {
  const local = linesOf(sides?.branch1)
  const incoming = linesOf(sides?.branch2)
  const lineCount = local.length
  const current = Math.max(0, Math.min(lineIndex, Math.max(0, lineCount - 1)))

  const base = {
    lineCount,
    current,
    localLines: local,
    segmentStart: null,
    segmentEnd: null,
    incomingLines: [],
    finalLines: [],
    finalNote: null,
    changed: false,
    note: null,
  }

  if (!composition) {
    return { ...base, note: 'the report carries no per-line composition for this conflict' }
  }
  if (composition.composable !== true) {
    // A4: when the absence is git's doing, say how to undo it. Git's default merge style
    // (`merge`) writes ours/theirs markers without the base, so the tool has nothing to compose
    // against and the per-line view degrades to two columns. `zdiff3` records the base in the
    // markers; re-merging with it gives the next run the third side (2026-12-24, real merge: every
    // block of the run came from a default-style merge).
    const noBaseRecorded = !(sides?.base ?? '').trim()
    return {
      ...base,
      note: noBaseRecorded
        ? 'not composable — the block has no base side. git recorded none: re-merge with '
          + '`git config merge.conflictStyle zdiff3` so the markers carry the base, then re-run '
          + 'the tool for the per-line view.'
        : 'not composable — the block has no base side',
    }
  }
  const segment = segmentForLine(composition, current)
  if (!segment) {
    return { ...base, note: 'no composition covers this line' }
  }

  const changed = segment.kind !== 'UNCHANGED'
  const incomingLines = incoming.slice(segment.rightStart, segment.rightEnd)
  let finalLines
  let finalNote = null
  switch (segment.kind) {
    case 'UNCHANGED':
    case 'AGREED':
    case 'LEFT_ONLY':
      // The local line stands: nothing on the other side moved this stretch, or both sides
      // moved it to the same text.
      finalLines = [local[current] ?? '']
      break
    case 'RIGHT_ONLY': {
      // Only theirs moved: map the offset within the stretch onto theirs' coordinates.
      const mapped = segment.rightStart + (current - segment.leftStart)
      finalLines = mapped < segment.rightEnd ? [incoming[mapped] ?? ''] : []
      if (finalLines.length === 0) {
        finalNote = 'the incoming stretch has no line at this offset'
      }
      break
    }
    case 'CONTESTED': {
      // Both sides moved it: the resolution's answer is the final text — the suggestion's code
      // when there is one, else the resolved code (the same rule the editor preview uses).
      const answer = (proposedCodeFor(resolution) ?? '').trim()
      if (answer) {
        finalLines = linesOf(answer)
        finalNote = "the resolution's answer for this block"
      } else {
        finalNote = 'contested — no composed answer yet'
      }
      break
    }
    default:
      finalNote = `unknown segment kind: ${segment.kind}`
  }

  return {
    ...base,
    segmentStart: segment.leftStart,
    segmentEnd: segment.leftEnd,
    incomingLines,
    finalLines,
    finalNote,
    changed,
  }
}

