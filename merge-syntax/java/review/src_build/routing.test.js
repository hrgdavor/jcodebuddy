#!/usr/bin/env bun
/**
 * The review page's URL routing rules (`src/routing.js`): reading a route out of a query string and
 * writing one back, for the view / open file / selected change the page navigates by. Pins the
 * `?file=` backward compatibility, the view normalization, the fixed parameter order, and the
 * round-trip that lets the page compare a candidate URL to the current one.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { parseRoute, serializeRoute } from '../src/routing.js'

test('a full route reads back as view, file and change', () => {
  const route = parseRoute('?view=detail&file=src%2FW.java&change=hunk%3A3')
  assert.deepEqual(route, { view: 'detail', file: 'src/W.java', change: 'hunk:3' })
})

test('an absent or empty query is all nulls, not an error', () => {
  assert.deepEqual(parseRoute(''), { view: null, file: null, change: null })
  assert.deepEqual(parseRoute(undefined), { view: null, file: null, change: null })
  assert.deepEqual(parseRoute('?view=&file=&change='), { view: null, file: null, change: null })
})

test('the view is normalized, and an unknown view is null so the page falls back', () => {
  assert.equal(parseRoute('?view=DETAIL').view, 'detail')
  assert.equal(parseRoute('?view=Summary').view, 'summary')
  assert.equal(parseRoute('?view=bogus').view, null)
})

test('the file deep-link keeps its original parameter name and meaning', () => {
  // The `?file=` link the page has always answered to still opens the file, with no view named.
  const route = parseRoute('?file=src/Other.java')
  assert.deepEqual(route, { view: null, file: 'src/Other.java', change: null })
})

test('a change id survives URL encoding round-tripped through a file path', () => {
  const id = 'card:block:src/W.java:12-18'
  const search = serializeRoute({ view: 'detail', file: 'src/W.java', change: id })
  assert.deepEqual(parseRoute(search), { view: 'detail', file: 'src/W.java', change: id })
})

test('the route is written in a fixed order so the same state gives the same string', () => {
  // Order matters: the page compares a candidate URL to the current one to skip a redundant entry.
  const search = serializeRoute({ view: 'detail', file: 'src/W.java', change: 'c1' })
  assert.equal(search, '?view=detail&file=src%2FW.java&change=c1')
})

test('empty route values are omitted, and an empty route is an empty string', () => {
  assert.equal(serializeRoute({ view: 'summary', file: 'src/W.java' }), '?view=summary&file=src%2FW.java')
  assert.equal(serializeRoute({ view: 'init' }), '?view=init')
  assert.equal(serializeRoute({}), '')
  assert.equal(serializeRoute(), '')
})

test('a valid route round-trips through serialize then parse', () => {
  const route = { view: 'detail', file: 'src/a/B.java', change: 'hunk:0' }
  assert.deepEqual(parseRoute(serializeRoute(route)), route)
})