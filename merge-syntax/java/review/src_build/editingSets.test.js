#!/usr/bin/env bun
/**
 * The editing sets (`editing-sets.js`) against jsxed's ownership rule: a file no set owns is
 * invisible in every set's file tree and tab list and filtered out of the source↔DOM index, so
 * alt-clicking its elements leads nowhere - how the whole moves view once became uneditable in
 * jsxed. Every source file the page builds must therefore belong to at least one set.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { editingSets } from '../editing-sets.js'

const REVIEW_ROOT = join(import.meta.dir, '..')

/** Every `.js`/`.jsx` under `src/`, as project-relative POSIX paths. */
function walk(dir) {
  const out = []
  for (const entry of readdirSync(dir)) {
    const path = join(dir, entry)
    if (statSync(path).isDirectory()) {
      out.push(...walk(path))
    } else if (/\.(js|jsx)$/.test(entry)) {
      out.push(path.slice(REVIEW_ROOT.length + 1).split('\\').join('/'))
    }
  }
  return out.sort()
}

test('every source file the review page builds is owned by some editing set', () => {
  const owned = new Set(editingSets.flatMap((set) => set.owns ?? []))
  const unowned = walk(join(REVIEW_ROOT, 'src')).filter((path) => !owned.has(path))
  assert.deepEqual(
    unowned, [],
    'a file no editing set owns cannot be opened or alt-clicked to in jsxed; add it to the set '
    + 'that owns its area (a shared module goes to every set that reaches it)')
})

test('the diff components are owned by the sets whose view renders them', () => {
  const ownersOf = (path) => editingSets
    .filter((set) => (set.owns ?? []).includes(path))
    .map((set) => set.id)
    .sort()
  assert.deepEqual(ownersOf('src/components/DiffPane.jsx'), ['review-detail', 'review-moves'],
    'the detail view\'s hunks render through DiffPane, and the moves view is its home')
  assert.deepEqual(ownersOf('src/components/MovesView.jsx'), ['review-moves'])
  assert.deepEqual(ownersOf('src/diffControls.js'), ['review-detail', 'review-moves'],
    'the reading control lives in every diff component head, on both views')
})