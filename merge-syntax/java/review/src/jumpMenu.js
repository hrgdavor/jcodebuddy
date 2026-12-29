/**
 * The jump dropdown's per-entry class (the ask of 2026-12-28: the detail view's change picker
 * "should be nicer and show each change its badge like summary has").
 *
 * <p>The summary's file rows carry the three change classes as count badges
 * (classes.js): trivial (git merged it silently), tool-resolved (our tooling answered it), still
 * conflict (a person must). The jump menu carries the SAME vocabulary per entry, so the list a
 * reviewer picks from says — in the colours the gutter marker already uses — which change needs
 * them: a block's class is its block's class (blockClass), a leftover is a conflict on disk full
 * stop, and a hunk is by definition a change git merged silently.</p>
 *
 * <p>Kept out of the component because it is a rule about data, tested without a DOM — the shape
 * `classes.js`, `blocks.js` and `status.js` use.</p>
 */
import { blocksOf } from './blocks.js'
import { blockClass, CLASS_CONFLICT, CLASS_TRIVIAL } from './classes.js'

/**
 * One jump entry's change class, in the file list's vocabulary.
 *
 * @param {object|null|undefined} file the report's file row the entries came from
 * @param {{selKind?: string, index?: number}|null|undefined} entry one entry of `jumpEntries`
 * @returns {'trivial'|'tool'|'conflict'}
 */
export function entryClass(file, entry) {
  if (entry?.selKind === 'block') {
    const blocks = blocksOf(file)
    return blockClass(blocks[entry.index])
  }
  if (entry?.selKind === 'leftover') return CLASS_CONFLICT
  // A hunk is a change git merged silently: trivial, by definition.
  return CLASS_TRIVIAL
}
