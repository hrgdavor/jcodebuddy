#!/usr/bin/env bun
/**
 * The sides viewer's rules (U3): numbered rows, unique lines as a set difference against the other
 * sides, and the collapse threshold for the long generated blocks that buried the decision under
 * scrolling (2026-12-24, real merge: registry-list blocks past 100 lines per side).
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  sideRows,
  collapsible,
  collapsedRows,
  COLLAPSE_THRESHOLD,
  COLLAPSED_WINDOW,
} from '../src/sides.js'

test('a unique line is one no other side carries, compared trimmed', () => {
  const rows = sideRows('a\nb\nc', ['a', 'c'])
  assert.deepEqual(
    rows.map((row) => [row.number, row.text, row.unique]),
    [[1, 'a', false], [2, 'b', true], [3, 'c', false]],
  )
})

test('indentation does not make a line unique', () => {
  // The registry blocks differ in indentation between sides; a respaced line is still shared.
  const rows = sideRows('    total += 1;', ['total += 1;'])
  assert.equal(rows[0].unique, false, 'trimmed comparison: the same line is not unique')
})

test('blank lines are never unique', () => {
  const rows = sideRows('a\n\nb', ['a\nb'])
  assert.equal(rows[1].unique, false, 'an empty line is shared by every side that has one')
})

test('a side is compared against every other side it is given', () => {
  const rows = sideRows('x', ['a', 'x-only-in-second'])
  assert.equal(rows[0].unique, true)
  const shared = sideRows('x', ['x', 'anything'])
  assert.equal(shared[0].unique, false, 'one other side carrying it is enough')
})

test('null text is a missing fact, not a crash', () => {
  const rows = sideRows(null, ['a'])
  assert.equal(rows.length, 1)
  assert.equal(rows[0].unique, false)
})

test('a long side collapses and shows a window when collapsed', () => {
  const rows = sideRows(Array.from({ length: COLLAPSE_THRESHOLD + 5 }, (_, i) => `line ${i}`).join('\n'))
  assert.equal(collapsible(rows), true, 'over the threshold, the side collapses')
  assert.equal(collapsedRows(rows).length, COLLAPSED_WINDOW)
  assert.equal(collapsedRows(rows)[0].number, 1, 'the window starts at the first line')
})

test('a short side never collapses', () => {
  const rows = sideRows(Array.from({ length: COLLAPSE_THRESHOLD }, (_, i) => `line ${i}`).join('\n'))
  assert.equal(collapsible(rows), false, 'exactly at the threshold does not collapse')
})