#!/usr/bin/env bun
/**
 * The example catalog's reference codes (examples/cases.js): one mccNNNN per merge SCENARIO,
 * shared by every language variant of that merge, so a search for the code finds the whole
 * merge at once.
 *
 * mcc codes are STABLE, APPEND-ONLY references. A new scenario takes the next code and adds its
 * row below; an existing code is never renumbered, reused, or removed. People search by these
 * codes and the per-mcc configuration in src/config.js keys by them, so a changed code would
 * silently repoint a reference. The mapping below is FROZEN to that rule: an edit that changes an
 * existing code fails here. The one renumber (the 2026-12-29 consolidation) was an early-phase
 * exception taken for a cleaner catalog and is not a precedent to repeat.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { EXAMPLES, mergeScenarioKey } from '../examples/cases.js'

/** The frozen scenario -> code mapping, first pinned 2026-12-29 (31 scenarios), extended
 *  2026-12-29 with the classic-git motivation family (2 scenarios, appended at the end), then
 *  with the enum-constant union scenario (1 scenario, appended at the end).
 *
 *  Appended after the enum-constants union: the refactored-condition-addition scenario, the
 *  structural fold of an incoming condition term onto a locally refactored condition (mcc0009).
 *
 *  The variant support (2027-01-02) added no scenario: a case's variants live inside its own
 *  folders (variants/<slug>/) and share the case's code and scenario identity, pinned below.
 *
 *  2027-01-02: the J# implements telling joined new-container-implements as a language -
 *  its separate scenario is gone - and refactored-condition-addition moved into the freed
 *  mcc0009 slot, so mcc0033 is the new empty slot at the end.
 *
 *  2026-12-29 (consolidation): two scenarios that told a story another scenario already told were
 *  removed - formatting-overlap (the same "both branches reformat the same region" merge as
 *  formatting) and documentation-python-attributes (the same "both branches attach docs to one
 *  unit" merge as documentation, in Python, whose languages already include it). Every later
 *  scenario shifted down to keep the codes sequential, so this map was renumbered. That renumber
 *  was the one early-phase exception; from here the map is APPEND-ONLY - a new scenario takes the
 *  next code and adds a row, and no existing code ever changes. */
const FROZEN = {
  formatting: 'mcc0001',
  'formatting-disjoint': 'mcc0002',
  'formatting-incoming': 'mcc0003',
  'formatting-add': 'mcc0004',
  'additive-declarations': 'mcc0005',
  'one-sided-insertion': 'mcc0006',
  'statement-insertion': 'mcc0007',
  'new-container-implements': 'mcc0008',
  'keyed-entry': 'mcc0010',
  'grammar-field-return-and-parameter': 'mcc0011',
  'grammar-field-jsharp-return-and-parameter': 'mcc0012',
  documentation: 'mcc0013',
  'additive-declarations-python-attributes': 'mcc0014',
  imports: 'mcc0015',
  'import-specifiers': 'mcc0016',
  'first-import': 'mcc0017',
  'refusal-doc-conflict': 'mcc0018',
  'refusal-import-collision': 'mcc0019',
  'refusal-keyed-entry-conflict': 'mcc0020',
  'refusal-grammar-field-conflict': 'mcc0021',
  'refusal-python-indent': 'mcc0022',
  'refusal-parse-error': 'mcc0023',
  'refusal-unhandled-code': 'mcc0024',
  'research-gap-add-imports-and-classes': 'mcc0025',
  'research-gap-same-line-edits': 'mcc0026',
  'research-gap-rename-and-body-edit': 'mcc0027',
  'research-gap-rename-and-new-caller': 'mcc0028',
  'research-gap-add-next-to-modify': 'mcc0029',
  'classic-git-both-add-imports': 'mcc0030',
  'classic-git-formatting-vs-change': 'mcc0031',
  'enum-constants': 'mcc0032',
  'refactored-condition-addition': 'mcc0009',
}

test("every example carries its scenario's frozen code", () => {
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    assert.equal(example.code, FROZEN[scenario],
      `${example.id}: the frozen code for '${scenario}' is ${FROZEN[scenario]}`)
  }
})

test('the same merge in another language is the same code', () => {
  const codesByScenario = new Map()
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (!codesByScenario.has(scenario)) codesByScenario.set(scenario, new Set())
    codesByScenario.get(scenario).add(example.code)
  }
  for (const [scenario, codes] of codesByScenario) {
    assert.equal(codes.size, 1, `${scenario} must carry one code across its language variants`)
  }
  // The ask of 2026-12-29, pinned by name: the families whose language variants used to be
  // tempted into per-language codes stay one merge, one code.
  assert.equal(codesByScenario.get('one-sided-insertion').size, 1)
  assert.equal(codesByScenario.get('statement-insertion').size, 1)
  assert.equal(codesByScenario.get('formatting').size, 1)
})

test("a case's variants share the case: one code, one scenario identity", () => {
  // A variant is the same merge scenario under a different shape, not a new merge: it carries
  // the scenario's frozen code, whatever its id spells.
  const variants = EXAMPLES.filter((example) => example.variant)
  assert.ok(variants.length > 0, 'the catalog carries variants of at least one case')
  for (const example of variants) {
    const scenario = mergeScenarioKey(example)
    assert.equal(example.code, FROZEN[scenario],
      `${example.id}: a variant carries the scenario's frozen code, never one of its own`)
  }
})

test('codes are well formed and sequential in catalog first-appearance order', () => {
  const firstAppearances = []
  for (const example of EXAMPLES) {
    const scenario = mergeScenarioKey(example)
    if (firstAppearances.at(-1) !== scenario) firstAppearances.push(scenario)
  }
  firstAppearances.forEach((scenario, index) => {
    assert.equal(FROZEN[scenario], `mcc${String(index + 1).padStart(4, '0')}`,
      `scenario '${scenario}' should hold code mcc${String(index + 1).padStart(4, '0')}`)
  })
  assert.equal(new Set(EXAMPLES.map((example) => example.code)).size, firstAppearances.length,
    'one code per scenario, never one per variant')
  for (const code of new Set(Object.values(FROZEN))) {
    assert.match(code, /^mcc\d{4}$/, code)
  }
})
