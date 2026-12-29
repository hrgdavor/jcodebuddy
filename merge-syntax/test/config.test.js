#!/usr/bin/env bun
/**
 * Per-merge configuration (src/config.js) and its integration with resolveMerge.
 *
 * Pins the three knobs a user can set per mcc / scenario / strategy: enable or disable a rule,
 * choose a different default (the union ORDER), and escalate or downgrade the verdict. Also pins
 * the key resolution (mcc code, scenario key, strategy name, with precedence) and the validation
 * that refuses a bad knob instead of silently ignoring it.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { resolveMerge } from '../src/index.js'
import {
  DEFAULT_CONFIG,
  VERDICT_ORDER,
  applyVerdictConfig,
  configFor,
  normalizeConfig,
  strategyEnabled,
  strategyOptions,
} from '../src/config.js'

// The STATEMENT_UNION shape: both branches insert a different statement at the same spot.
const STMT_BASE = 'class A {\n  void m() {\n    int x = 1;\n  }\n}\n'
const STMT_OURS = 'class A {\n  void m() {\n    int x = 1;\n    x = x + 1;\n  }\n}\n'
const STMT_THEIRS = 'class A {\n  void m() {\n    int x = 1;\n    x = x + 2;\n  }\n}\n'
// The ADDITIVE_DECLARATIONS shape: both branches add a distinct field at the same anchor.
const ADD_BASE = 'class A {\n  int x = 1;\n}\n'
const ADD_OURS = 'class A {\n  int x = 1;\n  int y = 2;\n}\n'
const ADD_THEIRS = 'class A {\n  int x = 1;\n  int z = 3;\n}\n'

test('normalizeConfig: no input is the empty default, every rule enabled', () => {
  const cfg = normalizeConfig(undefined)
  assert.deepEqual(cfg, { defaults: {}, strategies: {}, scenarios: {}, mcc: {} })
  assert.deepEqual(DEFAULT_CONFIG.strategies, {})
  // An unknown strategy is enabled by default.
  assert.equal(strategyEnabled(cfg, {}, 'STATEMENT_UNION'), true)
  assert.deepEqual(strategyOptions(cfg, {}, 'STATEMENT_UNION'), {})
})

test('normalizeConfig: refuses a bad knob instead of ignoring it', () => {
  const cases = [
    ['unknown knob', { strategies: { X: { nope: 1 } } }, /unknown knob 'nope'/],
    ['non-boolean enabled', { strategies: { X: { enabled: 'yes' } } }, /'enabled' must be a boolean/],
    ['unknown verdict', { strategies: { X: { verdict: 'WONKY' } } }, /unknown verdict 'WONKY'/],
    ['unknown option', { strategies: { X: { options: { colour: 'red' } } } }, /unknown option 'colour'/],
    ['bad order value', { strategies: { X: { options: { order: 'sideways' } } } }, /'order' must be one of/],
    ['bad mcc key', { mcc: { mcc99: { enabled: false } } }, /not a valid mcc code/],
    ['unknown level', { rules: {} }, /unknown level 'rules'/],
    ['entry not an object', { strategies: { X: true } }, /expected an object/],
  ]
  for (const [label, cfg, pattern] of cases) {
    assert.throws(() => normalizeConfig(cfg), pattern, label)
  }
})

test('VERDICT_ORDER lists the kinds from least to most human involvement', () => {
  assert.deepEqual(VERDICT_ORDER, ['UNSUPPORTED', 'MANUAL', 'REVIEW', 'SUGGESTION', 'AUTO'])
})

test('configFor: precedence is defaults < strategy < scenario < mcc', () => {
  const cfg = normalizeConfig({
    defaults: { options: { order: 'ours-first' } },
    strategies: { STATEMENT_UNION: { options: { order: 'ours-first' }, verdict: 'SUGGESTION' } },
    scenarios: { 'statement-insertion': { options: { order: 'theirs-first' } } },
    mcc: { mcc0007: { verdict: 'AUTO' } },
  })
  // Strategy alone: its own order, its verdict.
  let eff = configFor(cfg, { strategy: 'STATEMENT_UNION' })
  assert.equal(eff.options.order, 'ours-first')
  assert.equal(eff.verdict, 'SUGGESTION')
  // Scenario overrides the strategy's order but not its verdict (it sets none).
  eff = configFor(cfg, { scenario: 'statement-insertion', strategy: 'STATEMENT_UNION' })
  assert.equal(eff.options.order, 'theirs-first')
  assert.equal(eff.verdict, 'SUGGESTION')
  // mcc is most specific: its verdict wins, the scenario's order still applies.
  eff = configFor(cfg, { mcc: 'mcc0007', scenario: 'statement-insertion', strategy: 'STATEMENT_UNION' })
  assert.equal(eff.options.order, 'theirs-first')
  assert.equal(eff.verdict, 'AUTO')
})

test('configFor: enabled false at any level disables, true everywhere else', () => {
  const cfg = normalizeConfig({ scenarios: { s: { enabled: false } } })
  assert.equal(configFor(cfg, { scenario: 's', strategy: 'X' }).enabled, false)
  assert.equal(configFor(cfg, { scenario: 'other', strategy: 'X' }).enabled, true)
})

test('applyVerdictConfig: relabels the kind and records a diagnostic', () => {
  const cfg = normalizeConfig({ strategies: { STATEMENT_UNION: { verdict: 'AUTO' } } })
  const result = applyVerdictConfig(cfg, { strategy: 'STATEMENT_UNION' },
    { kind: 'SUGGESTION', strategy: 'STATEMENT_UNION', text: 'x', diagnostics: [] })
  assert.equal(result.kind, 'AUTO')
  assert.ok(result.diagnostics.some((d) => d.includes('verdict relabelled SUGGESTION -> AUTO')))
  // No configured verdict: the result is untouched.
  const plain = applyVerdictConfig(normalizeConfig(undefined), {},
    { kind: 'REVIEW', strategy: 'X', diagnostics: [] })
  assert.equal(plain.kind, 'REVIEW')
})

test('resolveMerge default: STATEMENT_UNION is ours-first (branch 1 then branch 2)', async () => {
  const r = await resolveMerge({ language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS })
  assert.equal(r.kind, 'SUGGESTION')
  assert.equal(r.strategy, 'STATEMENT_UNION')
  assert.equal(r.text, 'class A {\n  void m() {\n    int x = 1;\n    x = x + 1;\n    x = x + 2;\n  }\n}\n')
})

test('resolveMerge config: order theirs-first swaps the two same-spot statements', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: { strategies: { STATEMENT_UNION: { options: { order: 'theirs-first' } } } },
  })
  assert.equal(r.strategy, 'STATEMENT_UNION')
  assert.equal(r.text, 'class A {\n  void m() {\n    int x = 1;\n    x = x + 2;\n    x = x + 1;\n  }\n}\n')
})

test('resolveMerge config: ADDITIVE_DECLARATIONS order is configurable too', async () => {
  const oursFirst = await resolveMerge({ language: 'java', base: ADD_BASE, ours: ADD_OURS, theirs: ADD_THEIRS })
  assert.equal(oursFirst.strategy, 'ADDITIVE_DECLARATIONS')
  assert.equal(oursFirst.text, 'class A {\n  int x = 1;\n  int y = 2;\n  int z = 3;\n}\n')
  const theirsFirst = await resolveMerge({
    language: 'java', base: ADD_BASE, ours: ADD_OURS, theirs: ADD_THEIRS,
    config: { strategies: { ADDITIVE_DECLARATIONS: { options: { order: 'theirs-first' } } } },
  })
  assert.equal(theirsFirst.text, 'class A {\n  int x = 1;\n  int z = 3;\n  int y = 2;\n}\n')
})

test('resolveMerge config: disabling a strategy lets the shape fall through to MANUAL', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: { strategies: { STATEMENT_UNION: { enabled: false } } },
  })
  assert.equal(r.kind, 'MANUAL')
  assert.equal(r.strategy, 'NO_COMPILER_FREE_RULE')
  assert.equal(r.text, null)
})

test('resolveMerge config: a verdict override relabels the result', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: { strategies: { STATEMENT_UNION: { verdict: 'AUTO' } } },
  })
  assert.equal(r.kind, 'AUTO')
  assert.equal(r.strategy, 'STATEMENT_UNION')
  assert.ok(r.text !== null, 'the candidate is still produced; only the label changed')
})

test('resolveMerge config: an mcc scope applies that code\'s settings', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: { mcc: { mcc0007: { options: { order: 'theirs-first' } } } },
    mcc: 'mcc0007',
  })
  assert.equal(r.text, 'class A {\n  void m() {\n    int x = 1;\n    x = x + 2;\n    x = x + 1;\n  }\n}\n')
})

test('resolveMerge config: a scenario scope applies that scenario\'s settings', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: { scenarios: { 'statement-insertion': { verdict: 'AUTO' } } },
    scenario: 'statement-insertion',
  })
  assert.equal(r.kind, 'AUTO')
})

test('resolveMerge config: an mcc disable beats a strategy enable for that scenario', async () => {
  const r = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: {
      strategies: { STATEMENT_UNION: { enabled: true, options: { order: 'theirs-first' } } },
      mcc: { mcc0007: { enabled: false } },
    },
    mcc: 'mcc0007',
  })
  assert.equal(r.kind, 'MANUAL')
  assert.equal(r.text, null)
})

test('resolveMerge: without config the behaviour is exactly the engine default', async () => {
  const a = await resolveMerge({ language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS })
  const b = await resolveMerge({
    language: 'java', base: STMT_BASE, ours: STMT_OURS, theirs: STMT_THEIRS,
    config: normalizeConfig(undefined),
  })
  assert.equal(a.kind, b.kind)
  assert.equal(a.strategy, b.strategy)
  assert.equal(a.text, b.text)
})