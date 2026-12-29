#!/usr/bin/env bun
/**
 * The renderer selection rules (`src/renderMode.js`): this page's copy of jsxed's module, with
 * this page's own storage key and the same priority — URL (`?editor=` / `?render=`) over
 * localStorage over the default canvas.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  DEFAULT_EDITOR_RENDER,
  EDITOR_RENDER_CANVAS,
  EDITOR_RENDER_DOM,
  EDITOR_RENDER_STORAGE_KEY,
  normalizeEditorRenderMode,
  resolveEditorRenderMode,
  saveEditorRenderMode,
} from '../src/renderMode.js'

/** A Storage stand-in: the module only ever calls getItem and setItem. */
const fakeStorage = (initial = {}) => {
  const data = { ...initial }
  return {
    getItem: (key) => (key in data ? data[key] : null),
    setItem: (key, value) => {
      data[key] = String(value)
    },
    data,
  }
}

test('the storage key and the default are this page\'s own', () => {
  assert.equal(EDITOR_RENDER_STORAGE_KEY, 'merge-review.editor.render')
  assert.notEqual(EDITOR_RENDER_STORAGE_KEY, 'jsxed.editor.render', 'the two tools must not share a key')
  assert.equal(DEFAULT_EDITOR_RENDER, EDITOR_RENDER_CANVAS, 'canvas is the default, as in jsxed')
})

test('normalize accepts jsxed\'s spellings and refuses the rest', () => {
  assert.equal(normalizeEditorRenderMode('canvas'), EDITOR_RENDER_CANVAS)
  assert.equal(normalizeEditorRenderMode('GPU'), EDITOR_RENDER_CANVAS)
  assert.equal(normalizeEditorRenderMode('dom'), EDITOR_RENDER_DOM)
  assert.equal(normalizeEditorRenderMode('dom-editor'), EDITOR_RENDER_DOM)
  assert.equal(normalizeEditorRenderMode('legacy'), EDITOR_RENDER_DOM)
  assert.equal(normalizeEditorRenderMode('nonsense'), null)
  assert.equal(normalizeEditorRenderMode(null), null)
  assert.equal(normalizeEditorRenderMode(''), null)
})

test('the URL wins over storage, and storage over the default', () => {
  const stored = fakeStorage({ [EDITOR_RENDER_STORAGE_KEY]: EDITOR_RENDER_DOM })
  // A URL saying canvas beats a stored dom.
  assert.equal(resolveEditorRenderMode({ search: '?editor=canvas', storage: stored }), EDITOR_RENDER_CANVAS)
  // The `?render=` spelling works too, and loses to `?editor=` when both are present.
  assert.equal(resolveEditorRenderMode({ search: '?render=dom', storage: stored }), EDITOR_RENDER_DOM)
  assert.equal(
    resolveEditorRenderMode({ search: '?render=dom&editor=canvas', storage: stored }),
    EDITOR_RENDER_CANVAS,
  )
  // An unusable URL value falls through to storage rather than to the default.
  assert.equal(resolveEditorRenderMode({ search: '?editor=nonsense', storage: stored }), EDITOR_RENDER_DOM)
  // Nothing stored: the default canvas.
  assert.equal(resolveEditorRenderMode({ search: '', storage: fakeStorage() }), EDITOR_RENDER_CANVAS)
})

test('a denied storage keeps the default instead of throwing', () => {
  const hostile = {
    getItem() {
      throw new Error('private mode')
    },
  }
  assert.equal(resolveEditorRenderMode({ search: '', storage: hostile }), EDITOR_RENDER_CANVAS)
})

test('save normalizes and writes under this page\'s key', () => {
  const storage = fakeStorage()
  assert.equal(saveEditorRenderMode('GPU', storage), true)
  assert.equal(storage.data[EDITOR_RENDER_STORAGE_KEY], EDITOR_RENDER_CANVAS)
  assert.equal(saveEditorRenderMode('legacy', storage), true)
  assert.equal(storage.data[EDITOR_RENDER_STORAGE_KEY], EDITOR_RENDER_DOM)
  // A value that is not one of the two is refused, and the stored choice is left alone.
  assert.equal(saveEditorRenderMode('nonsense', storage), false)
  assert.equal(storage.data[EDITOR_RENDER_STORAGE_KEY], EDITOR_RENDER_DOM)
})

test('save on a denied storage reports false instead of throwing', () => {
  const hostile = {
    setItem() {
      throw new Error('no writes here')
    },
  }
  assert.equal(saveEditorRenderMode(EDITOR_RENDER_DOM, hostile), false)
})