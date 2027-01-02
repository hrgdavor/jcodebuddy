#!/usr/bin/env bun
/**
 * The merge-shape tags (examples/cases.js MERGE_TAGS): stable three-digit codes with a short
 * name and a description for hover info. The codes are the identity that survives translation
 * and text refinement; the patterns are id-defined and OVERLAP on purpose, so an example that
 * is two shapes at once carries both codes. This test pins the taxonomy and the overlaps.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { EXAMPLES, MERGE_TAGS, mergeScenarioKey, mergeTag } from '../examples/cases.js'

/** The frozen taxonomy: 2026-12-29, twelve shapes, codes never renumbered. */
const FROZEN_CODES = [
  'mct001', 'mct002', 'mct003', 'mct004', 'mct005', 'mct006',
  'mct007', 'mct008', 'mct009', 'mct010', 'mct011', 'mct012',
]

test('every tag carries a stable code, a short name and a hover description', () => {
  assert.deepEqual(MERGE_TAGS.map((tag) => tag.code), FROZEN_CODES,
    'the taxonomy is frozen: adding a tag appends a code, never renumbers')
  for (const tag of MERGE_TAGS) {
    assert.match(tag.code, /^mct\d{3}$/, tag.code)
    assert.ok(tag.name.length > 0 && tag.name.length <= 24, `${tag.code} name is short: ${tag.name}`)
    assert.ok(tag.description.length > 20, `${tag.code} description says something`)
    assert.ok(tag.idPatterns.length > 0, `${tag.code} is defined by id patterns`)
    assert.equal(mergeTag(tag.code), tag, 'the lookup resolves every declared code')
  }
})

test('every example carries every tag its id claims, in definition order', () => {
  const definitionIndex = new Map(MERGE_TAGS.map((tag, index) => [tag.code, index]))
  for (const example of EXAMPLES) {
    const claimed = MERGE_TAGS
      .filter((tag) => tag.idPatterns.some((pattern) => example.id.includes(pattern)))
      .map((tag) => tag.code)
    assert.deepEqual(example.tags, claimed, example.id)
    const indices = example.tags.map((code) => definitionIndex.get(code))
    assert.deepEqual(indices, [...indices].sort((a, b) => a - b), `${example.id}: definition order`)
  }
})

test('the scenarios overlap: one merge, several shapes, all codes carried', () => {
  const tagsOf = (id) => EXAMPLES.find((example) => example.id === id)?.tags ?? []
  // A reformat plus an incoming member is both shapes, not a choice between them.
  assert.ok(tagsOf('formatting-add-java').includes('mct001'), 'formatting-add is a reformat')
  assert.ok(tagsOf('formatting-add-java').includes('mct003'), 'formatting-add is an addition')
  // The Python attribute family lands in the addition shape; the indent refusal keeps the
  // python-attribute tag beside the family it refuses in (pinned below with the refusals).
  assert.deepEqual(tagsOf('additive-declarations-python-attributes'), ['mct003', 'mct012'])
  // A refusal boundary keeps its own shape tag beside the family it refuses in.
  assert.deepEqual(tagsOf('refusal-import-collision'), ['mct006', 'mct010'])
  // The insertion families carry the one-sided shape beside the addition shape.
  assert.deepEqual(tagsOf('one-sided-insertion-java'), ['mct003', 'mct004'])
  assert.deepEqual(tagsOf('statement-insertion-java'), ['mct003'])
  // A case's boundary variant claims the refusal shape beside the shape it studies: the tags
  // are defined by id, and mcc0033's two-disjuncts variant names both in its id.
  assert.deepEqual(
    EXAMPLES.find((example) => example.variant === 'two-disjuncts-refusal')?.tags,
    ['mct003', 'mct010'], 'the refusal variant carries both shapes it is')
})

test('tags are the identity the mcc code points at, not a renumbering of it', () => {
  // The mcc scenario code and the mct tags answer different questions: one merge, one code;
  // one merge, several shapes. A scenario's language variants share the code AND the tags.
  const byScenario = new Map()
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (!byScenario.has(scenario)) byScenario.set(scenario, { codes: new Set(), tagSets: new Set() })
    const entry = byScenario.get(scenario)
    entry.codes.add(example.code)
    // Language variants share one tag set; a case's VARIANTS are the exception on purpose -
    // they are the scenario's shape studies, and the boundary variant carries the refusal
    // shape beside the shape it studies (pinned above).
    if (!example.variant) entry.tagSets.add(example.tags.join(','))
  }
  for (const [scenario, entry] of byScenario) {
    assert.equal(entry.codes.size, 1, `${scenario}: one mcc code across its languages`)
    assert.equal(entry.tagSets.size, 1, `${scenario}: one tag set across its languages`)
  }
})