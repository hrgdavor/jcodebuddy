#!/usr/bin/env bun
/**
 * The example catalog's reference codes (examples/cases.js): one mccNNNN per merge SCENARIO,
 * shared by every language variant of that merge, so a search for the code finds the whole
 * merge at once. The mapping below is FROZEN: codes are references people search by, and an
 * edit that renumbers a scenario fails here instead of silently breaking those references.
 * Adding a scenario at the end of the catalog takes the next code and must add its row here.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { EXAMPLES, mergeScenarioKey } from '../examples/cases.js'

/** The frozen scenario -> code mapping, first pinned 2026-12-29 (31 scenarios), extended
 *  2026-12-29 with the classic-git motivation family (2 scenarios, appended at the end), then
 *  with the enum-constant union scenario (1 scenario, appended at the end). */
const FROZEN = {
  formatting: 'mcc0001',
  'formatting-disjoint': 'mcc0002',
  'formatting-overlap': 'mcc0003',
  'formatting-incoming': 'mcc0004',
  'formatting-add': 'mcc0005',
  'additive-declarations': 'mcc0006',
  'one-sided-insertion': 'mcc0007',
  'statement-insertion': 'mcc0008',
  'new-container-implements': 'mcc0009',
  'new-container-jsharp-implements': 'mcc0010',
  'keyed-entry': 'mcc0011',
  'grammar-field-return-and-parameter': 'mcc0012',
  'grammar-field-jsharp-return-and-parameter': 'mcc0013',
  documentation: 'mcc0014',
  'documentation-python-attributes': 'mcc0015',
  'additive-declarations-python-attributes': 'mcc0016',
  imports: 'mcc0017',
  'import-specifiers': 'mcc0018',
  'first-import': 'mcc0019',
  'refusal-doc-conflict': 'mcc0020',
  'refusal-import-collision': 'mcc0021',
  'refusal-keyed-entry-conflict': 'mcc0022',
  'refusal-grammar-field-conflict': 'mcc0023',
  'refusal-python-indent': 'mcc0024',
  'refusal-parse-error': 'mcc0025',
  'refusal-unhandled-code': 'mcc0026',
  'research-gap-add-imports-and-classes': 'mcc0027',
  'research-gap-same-line-edits': 'mcc0028',
  'research-gap-rename-and-body-edit': 'mcc0029',
  'research-gap-rename-and-new-caller': 'mcc0030',
  'research-gap-add-next-to-modify': 'mcc0031',
  'classic-git-both-add-imports': 'mcc0032',
  'classic-git-formatting-vs-change': 'mcc0033',
  'enum-constants': 'mcc0034',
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
