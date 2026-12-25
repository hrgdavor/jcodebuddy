/**
 * The per-file state of a merge run, and the three numbers the file list shows (plan step 4.13, deliverable 4).
 *
 * <p>The list is what turns the page from "one file at a time" into a run: a reviewer resolves a file, moves to
 * the next, comes back to the first, and then exports once. That is why the state is computed from the report
 * plus the decisions accepted so far, and why it is a pure function — a number that only existed inside a
 * component could not be asserted, and the count is the metric § 10.3 asks for.</p>
 *
 * <h3>Three numbers, and why not one</h3>
 * <ul>
 *   <li><b>{@code decided}</b> — conflicts the tool answered automatically. Nobody needed to look.</li>
 *   <li><b>{@code accepted}</b> — conflicts a person accepted. Split into {@code accepted} (one at a time) and
 *       {@code acceptedInOneAction} (by the block action, which is the number § 10.3 names: *blocks accepted in
 *       one action*).</li>
 *   <li><b>{@code open}</b> — conflicts still needing somebody, **or another editor**. Named "open" rather than
 *       "conflicted" on purpose: a conflict is one way to be open and a missing answer is another, and calling
 *       both "conflicted" would say the page's own completeness is the merge's.</li>
 * </ul>
 */
import { blocksOf } from './blocks.js'
import { hasAnswer, isResolved } from './decisions.js'
import { changesFor } from './changes.js'
import { jumpEntries } from './sourcePanes.js'

/** Whether a decision entry was made by the reviewer in this session. */
function isDecidedNow(entry) {
  return entry?.decidedNow === true
}

/** Whether a decision came from the block action, as its explanation records. */
function isBlockAction(entry) {
  return typeof entry?.explanation === 'string' && entry.explanation.includes('whole block')
}

/**
 * The state of one file, given the decisions accepted so far.
 *
 * @param file      one entry of the report's `files`
 * @param accepted  the decisions the page holds (the same list the export is built from)
 */
export function fileStatus(file, accepted = []) {
  const blocks = blocksOf(file)
  const mine = accepted.filter((entry) => entry?.filePath === file?.filePath)

  let decided = 0
  let open = 0
  let answeredNotTaken = 0
  for (const block of blocks) {
    for (const entry of block.entries) {
      const taken = mine.some((decision) => decision.conflict === entry.conflict
        || (decision.conflict?.signature && decision.conflict.signature === entry.conflict?.signature))
      if (taken) {
        continue
      }
      if (isResolved(entry.resolution)) {
        decided++
      } else if (hasAnswer(entry)) {
        // An offer nobody has taken yet: it still needs a person, which is what `open` counts.
        answeredNotTaken++
        open++
      } else {
        open++
      }
    }
  }

  const acceptedOneByOne = mine.filter((entry) => isDecidedNow(entry) && !isBlockAction(entry)).length
  const acceptedInOneAction = mine.filter((entry) => isDecidedNow(entry) && isBlockAction(entry)).length
  const swept = mine.filter((entry) => !isDecidedNow(entry)).length

  // Blocks the report left marked that no detector classified: they carry no conflict entry, so the loop
  // above never sees them — and their markers are still on disk, needing a person exactly as a manual
  // conflict does. Counting only the conflicts loop is how a marked-up file read as finished here.
  const leftover = (file?.leftoverBlocks ?? []).length
  open += leftover

  const total = blocks.reduce((sum, block) => sum + block.entries.length, 0) + leftover
  return {
    filePath: file?.filePath ?? '',
    blocks: blocks.length,
    /** Blocks whose every conflict has an answer — what the block action can take. */
    blocksReady: blocks.filter((block) => block.entries.length > 0 && block.entries.every(hasAnswer)).length,
    total,
    decided,
    accepted: acceptedOneByOne,
    acceptedInOneAction,
    swept,
    answeredNotTaken,
    open,
    leftover,
    /** Whether the page has nothing left for a person in this file — never a claim about the merge. */
    finishedHere: open === 0,
  }
}

/**
 * What a reviewer has decided on one file so far: the accepted and rejected tallies, counted from
 * the two lists the page holds (the summary view's rows show them beside the file's status).
 *
 * <p>Counted by file path rather than by conflict key because the summary row is about the file,
 * not about one conflict: "two accepted, one refused on this file" is the fact a reviewer reads
 * while deciding where to go next. Both lists default to empty, so a caller with only one of them
 * still gets a complete pair.</p>
 *
 * @param {{filePath?: string}} file  one entry of the report's `files`
 * @param {Array} accepted  the decisions the page holds
 * @param {Array} rejected  the refusals the page holds
 */
export function decisionTallies(file, accepted = [], rejected = []) {
  const mine = (list) => (list ?? []).filter((entry) => entry?.filePath === file?.filePath).length
  return { accepted: mine(accepted), rejected: mine(rejected) }
}

/** The same for every file of a run, plus the run's own totals. */
export function runStatus(files = [], accepted = []) {
  const perFile = files.map((file) => fileStatus(file, accepted))
  const sum = (key) => perFile.reduce((total, status) => total + status[key], 0)
  return {
    files: perFile,
    decided: sum('decided'),
    accepted: sum('accepted'),
    acceptedInOneAction: sum('acceptedInOneAction'),
    swept: sum('swept'),
    open: sum('open'),
  }
}

/**
 * One file's badge for the summary list: the awareness fact the user asked for — whether git
 * could resolve the file alone, and if not how many blocks it left, or if it did how many
 * changes it merged that a reviewer can still look at.
 *
 * <p>A file is CONFLICTED when it carries blocks git could not resolve (conflict blocks or
 * leftover blocks — both are markers still on disk); its label counts them. Otherwise it is
 * CLEAN: git merged it alone, and the label carries the changes git made there — the count from
 * `changes`, which an older report may lack entirely (missing is empty, not unknown). The
 * decision tallies stay beside conflicted rows; a clean file has no decisions to tally.</p>
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {{kind: 'conflicted'|'clean', blocks: number, changes: number, label: string}}
 */
export function fileBadge(file) {
  const blocks = blocksOf(file).length + (file?.leftoverBlocks ?? []).length
  const changes = changesFor(file).length
  if (blocks > 0) {
    return {
      kind: 'conflicted',
      blocks,
      changes,
      label: `conflicted — ${blocks} block${blocks === 1 ? '' : 's'}`,
    }
  }
  return {
    kind: 'clean',
    blocks: 0,
    changes,
    label: changes > 0
      ? `clean — git merged alone, ${changes} change${changes === 1 ? '' : 's'}`
      : 'clean — git merged alone, no changes',
  }
}

/**
 * The suffix each jump-dropdown entry carries for the decisions taken on it so far: `accepted`
 * when EVERY conflict in the entry's block is taken, `rejected` when any of them was refused
 * (and the block is not fully accepted). Hunks and leftovers carry no suffix: a clean-merged
 * file has no decisions to take, and a leftover has no accept action on this page.
 *
 * <p>Matching is the summary rows' own (fileStatus): a decision is the block's conflict by
 * object identity or by signature. Keyed by the entry's id so the dropdown can append the
 * suffix to its label without knowing any of this.</p>
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @param {Array} accepted the decisions the page holds
 * @param {Array} rejected the refusals the page holds
 * @returns {Record<string, 'accepted'|'rejected'>}
 */
export function changeSuffixes(file, accepted = [], rejected = []) {
  const out = {}
  const blocks = blocksOf(file)
  const mineAccepted = (accepted ?? []).filter((entry) => entry?.filePath === file?.filePath)
  const mineRejected = (rejected ?? []).filter((entry) => entry?.filePath === file?.filePath)
  const taken = (decision, conflict) =>
    decision?.conflict === conflict ||
    Boolean(conflict?.signature && decision?.signature === conflict.signature) ||
    Boolean(decision?.conflict?.signature && decision.conflict.signature === conflict?.signature)
  for (const entry of jumpEntries(file)) {
    if (entry.selKind !== 'block') continue
    const block = blocks[entry.index]
    if (!block?.entries?.length) continue
    const allTaken = block.entries.every(({ conflict }) => mineAccepted.some((d) => taken(d, conflict)))
    const anyRefused = block.entries.some(({ conflict }) => mineRejected.some((d) => taken(d, conflict)))
    if (allTaken) out[entry.id] = 'accepted'
    else if (anyRefused) out[entry.id] = 'rejected'
  }
  return out
}
