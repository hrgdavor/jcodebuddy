/**
 * The changes git made while it was merging — the report's `files[].changes`, as rules.
 *
 * <p>The user's ask, in the module's terms: "even without conflicts I want to be able to see
 * changes, cuz I need to review those automated resolutions. if git reported conflicts I must be
 * able to see all changes and be aware of files git was not able to resolve alone." The report
 * grew `changes` on every file — an array, ALWAYS present (empty when there are none), each entry
 * `{oursStart, oursEnd, theirsStart, theirsEnd, kind, oursLines[], theirsLines[]}` — half-open
 * 0-based line ranges (DiffRange convention: an empty range on one side is a pure insertion or
 * deletion on the other), `kind` ∈ INSERTION | DELETION | REPLACEMENT, and the line texts
 * verbatim with endings already normalised to LF. So the page can show what git merged
 * SILENTLY: around the conflict blocks of a conflicted file, and the whole file for a file git
 * resolved alone — which now appears in `files[]` with empty conflicts/resolutions/leftoverBlocks.
 * A repo with no commit produces no changes (no baseline), and an older report may lack the key
 * entirely: missing is empty, never an error.</p>
 *
 * <p>Rules about data live here, tested without a DOM (the shape `blocks.js`, `status.js` and
 * `sourcePanes.js` use): what a hunk's header says, which lines carry which marker, what to say
 * when a file has no changes, and the DOM id the jump dropdown addresses a hunk by.</p>
 */

/** The kinds a hunk can carry; anything else is labelled plainly rather than trusted. */
const KINDS = new Set(['INSERTION', 'DELETION', 'REPLACEMENT'])

/**
 * The muted notes for a file whose changes list is empty — one per context, because the two
 * contexts are different facts: a conflicted file's strip is about what git merged AROUND the
 * blocks, a clean-merged file's about the whole file. The page says the absence out loud rather
 * than showing an empty box: "git merged nothing around the blocks" and "git merged it with
 * nothing to review" are each the reviewer's actual question answered.
 */
export const CONFLICT_NO_CHANGES_NOTE = 'git merged nothing around the blocks'
export const CLEAN_NO_CHANGES_NOTE = 'git merged it with nothing to review'

/**
 * One file's changes as a list, normalised: the key missing or not an array (an older report) is
 * an empty list, and entries that are not objects are dropped rather than rendered as garbage.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {Array<object>}
 */
export function changesFor(file) {
  const list = file?.changes
  return Array.isArray(list) ? list.filter((change) => change && typeof change === 'object') : []
}

/** One side's range as the header shows it: half-open 0-based, exactly as the report gives it. */
const rangeText = (side, start, end) => `${side} L${start}-${end}`

/**
 * One hunk's header line: the kind, then where it sits on each side.
 *
 * <p>The empty side is the pure-insertion-or-deletion fact, and the header says WHERE it is:
 * `INSERTION after ours L2 / theirs L0-3` (nothing removed from ours at position 2; three lines
 * added at theirs 0–3, end-exclusive as the half-open range reads), `DELETION ours L4-7 / after
 * theirs L2`, `REPLACEMENT ours L4-7 / theirs L2-5`. A hunk whose ranges are not sane numbers
 * says only its kind — a label that guesses line numbers would be worse than none.</p>
 *
 * @param {object|null|undefined} change one entry of `changes`
 * @returns {string}
 */
export function hunkLabel(change) {
  const kind = KINDS.has(change?.kind) ? change.kind : 'CHANGE'
  const os = change?.oursStart
  const oe = change?.oursEnd
  const ts = change?.theirsStart
  const te = change?.theirsEnd
  if (![os, oe, ts, te].every((n) => Number.isInteger(n) && n >= 0)) return kind
  const ours = rangeText('ours', os, oe)
  const theirs = rangeText('theirs', ts, te)
  if (kind === 'INSERTION' && oe <= os) return `INSERTION after ours L${os} / ${theirs}`
  if (kind === 'DELETION' && te <= ts) return `DELETION ${ours} / after theirs L${ts}`
  return `${kind} ${ours} / ${theirs}`
}

/**
 * A conflicted file's hunk as the dropdown labels it: the strip's hunk header says where the hunk
 * sits on BOTH sides, but the two coordinate spaces name different documents — ours coords walk
 * branch 1's file (HEAD, rebuilt from the records by `sourcePanes.reconstructHead`) and theirs
 * coords walk the merge reconstruction — so the dropdown's entry names the side the reviewer can
 * see directly, ours, and says the hunk was merged silently:
 * `silent merge: INSERTION ours L410-410`. Each pane lights its side in its own document's
 * coords; the panes' line numbers differ by the silent merges' drift.
 *
 * @param {object|null|undefined} change one entry of `changes`
 * @returns {string}
 */
export function silentHunkLabel(change) {
  const kind = KINDS.has(change?.kind) ? change.kind : 'CHANGE'
  const os = change?.oursStart
  const oe = change?.oursEnd
  if (!Number.isInteger(os) || os < 0 || !Number.isInteger(oe)) return `silent merge: ${kind}`
  return `silent merge: ${kind} ours L${os}-${oe}`
}

/**
 * One hunk's lines as the strip renders them: the ours side first with a − marker (what HEAD
 * carried there), then the theirs side with a + (what the merge brought in). Line texts pass
 * through verbatim — the report normalised them to LF; the strip's CSS is what keeps the shape.
 *
 * @param {object|null|undefined} change
 * @returns {Array<{marker: '−'|'+', text: string}>}
 */
export function hunkLines(change) {
  const out = []
  const push = (list, marker) => {
    for (const text of Array.isArray(list) ? list : []) {
      out.push({ marker, text: typeof text === 'string' ? text : String(text ?? '') })
    }
  }
  push(change?.oursLines, '−')
  push(change?.theirsLines, '+')
  return out
}

/**
 * One hunk as diff ops: the ours side as the deletion run, the theirs side as the addition run -
 * the shape the moves view's panes diff, so the strip's hunks render through the SAME diff
 * component (reading control in the head, per-change icons on the run heads, the line reading's
 * intra-line markup) instead of a second row renderer none of those controls reach. Each side's
 * line numbers ride on the op from the hunk's own half-open range, so a hunk row carries the
 * numbers both documents give the line.
 *
 * @param {object|null|undefined} change
 * @returns {Array<object>}
 */
export function hunkOps(change) {
  const base = (start, index) => (Number.isInteger(start) ? start + index : index)
  const map = (list, t, start, side) => (Array.isArray(list) ? list : []).map((text, index) => ({
    t,
    text: typeof text === 'string' ? text : String(text ?? ''),
    [side]: base(start, index),
  }))
  return [
    ...map(change?.oursLines, 'del', change?.oursStart, 'a'),
    ...map(change?.theirsLines, 'add', change?.theirsStart, 'b'),
  ]
}

/**
 * A hunk's stable DOM id: the file and the hunk's position — the jump dropdown's target for a
 * clean-merged file's hunks, the same addressing scheme `cardIdFor` gives conflict cards.
 *
 * @param {string} filePath
 * @param {number} index
 * @returns {string}
 */
export function hunkCardId(filePath, index) {
  return `hunk::${filePath}::${index}`
}
