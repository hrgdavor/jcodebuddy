#!/usr/bin/env bun
/**
 * The view-mode and layout rules (`src/views.js`): which view the page opens on, what the nav
 * normalizes, and the CSS class each conflict layout puts on its panes container.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  DEFAULT_LAYOUT,
  LAYOUTS,
  VIEWS,
  initialView,
  normalizeLayout,
  normalizeView,
  panesClass,
  setClass,
} from '../src/views.js'

const files = [{ filePath: 'src/W.java' }, { filePath: 'src/Other.java' }]

test('the views and the layouts are the ones the nav and the selector offer', () => {
  assert.deepEqual(VIEWS, ['init', 'summary', 'moves', 'detail'])
  // The fourth layout is `diff`: not an arrangement of the panes but their replacement — the
  // card's body becomes the file's changes strip. The user's hor/ver words map onto columns/rows.
  assert.deepEqual(LAYOUTS, ['columns', 'rows', 'grid', 'diff'])
  assert.equal(DEFAULT_LAYOUT, 'columns', 'the three panes start side by side')
})

test('the moves view is a known view, so the route can name it', () => {
  assert.equal(normalizeView('moves'), 'moves')
  assert.equal(normalizeView('MOVES'), 'moves')
})

test('normalize accepts exactly the known values', () => {
  assert.equal(normalizeView('detail'), 'detail')
  assert.equal(normalizeView('SUMMARY'), 'summary')
  assert.equal(normalizeView('nonsense'), null)
  assert.equal(normalizeView(null), null)
  assert.equal(normalizeLayout('grid'), 'grid')
  assert.equal(normalizeLayout('Columns'), 'columns')
  assert.equal(normalizeLayout('diff'), 'diff')
  assert.equal(normalizeLayout('DIFF'), 'diff')
  assert.equal(normalizeLayout('sideways'), null)
})

test('a ?file= deep-link lands in detail — the rule the page has always had', () => {
  assert.equal(initialView(files, 'src/Other.java'), 'detail')
  // An unknown path does not deep-link; the summary is the honest first view.
  assert.equal(initialView(files, 'src/Gone.java'), 'summary')
  assert.equal(initialView(files, null), 'summary')
})

test('a run with no files has nothing to show but the launcher', () => {
  assert.equal(initialView([], null), 'init')
  assert.equal(initialView([], 'src/W.java'), 'init', 'a deep-link into a run with no files cannot land in detail')
  assert.equal(initialView(undefined, undefined), 'init')
})

test('the panes class is the container\'s, and an unknown layout falls back to the default', () => {
  assert.equal(panesClass('columns'), 'panes-body layout-columns')
  assert.equal(panesClass('rows'), 'panes-body layout-rows')
  assert.equal(panesClass('grid'), 'panes-body layout-grid')
  // diff normalizes like the others and gets its class for symmetry — but the component never
  // renders a panes-body in diff mode (the strip takes the body's place), so nothing styles it.
  assert.equal(panesClass('diff'), 'panes-body layout-diff')
  assert.equal(panesClass('sideways'), `panes-body layout-${DEFAULT_LAYOUT}`)
  assert.equal(panesClass(null), `panes-body layout-${DEFAULT_LAYOUT}`)
})

test('the editor set\'s body class gives a two-pane set the layout\'s own tracks', () => {
  // Three panes: the layout's class as it is.
  assert.equal(setClass('columns', 3), 'panes-body layout-columns')
  assert.equal(setClass('grid', 3), 'panes-body layout-grid')
  // Two panes (a clean-merged file's ours | merged result, a leftover's sides): the `two` class
  // is what the CSS keys on to hand back the third pane's share.
  assert.equal(setClass('columns', 2), 'panes-body layout-columns two')
  assert.equal(setClass('rows', 2), 'panes-body layout-rows two')
  assert.equal(setClass('grid', 2), 'panes-body layout-grid two')
  // An unknown layout still falls back to the default before the two-pane modifier.
  assert.equal(setClass('sideways', 2), `panes-body layout-${DEFAULT_LAYOUT} two`)
})
