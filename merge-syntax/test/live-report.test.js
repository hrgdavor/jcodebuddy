#!/usr/bin/env bun
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { blocksOf } from '../java/review/src/blocks.js'
import {
  conflictForResolution,
  proposedCodeFor,
  suggestionOf,
} from '../java/review/src/decisions.js'
import { EXAMPLES, liveFilePathFor } from '../examples/cases.js'
import { buildLiveReport } from '../scripts/live-report.js'
import { resolveMerge } from '../src/index.js'

const results = []
for (const example of EXAMPLES) {
  results.push(await resolveMerge({
    language: example.language,
    base: example.base,
    ours: example.ours,
    theirs: example.theirs,
  }))
}
const report = buildLiveReport(EXAMPLES, results)

test('the live report has one deep-linkable review file per example', () => {
  assert.equal(report.exampleMode, true)
  assert.equal(report.schemaVersion, 2)
  assert.equal(report.files.length, EXAMPLES.length)
  assert.equal(new Set(report.files.map((file) => file.filePath)).size, EXAMPLES.length)
  for (const [index, example] of EXAMPLES.entries()) {
    const file = report.files[index]
    assert.equal(file.filePath, liveFilePathFor(example))
    // The gallery card id the back link hash-navigates to: every file carries its example's id.
    assert.equal(file.docsAnchor, example.id)
    assert.equal(file.sources.base, example.base)
    assert.equal(file.sources.ours, example.ours)
    assert.equal(file.sources.theirs, example.theirs)
    assert.equal(file.resolutions[0].kind, results[index].kind)
    assert.equal(file.resolutions[0].type, results[index].strategy)
    assert.deepEqual(file.resolutions[0].evidence, results[index].evidence)
    assert.deepEqual(file.resolutions[0].diagnostics, results[index].diagnostics)
  }
})

test('the live report uses the real review data layer bindings and candidate rules', () => {
  for (const file of report.files) {
    const [block] = blocksOf(file)
    assert.equal(block.entries.length, 1)
    const { resolution, conflict } = block.entries[0]
    assert.equal(conflictForResolution(file.conflicts, resolution), conflict)
    assert.equal(conflict.type, resolution.type)
    if (resolution.kind === 'SUGGESTION') {
      assert.equal(resolution.resolvedCode, '')
      assert.equal(suggestionOf(resolution)?.code, resolution.suggestion.code)
      assert.equal(proposedCodeFor(resolution), resolution.suggestion.code)
    } else if (resolution.kind === 'AUTO') {
      assert.equal(proposedCodeFor(resolution), resolution.resolvedCode)
    } else {
      assert.equal(resolution.resolvedCode, '')
      assert.equal(proposedCodeFor(resolution), '')
    }
  }
})

test('the live report carries the actual outcome counts', () => {
  // The live report measures the built catalog, so these counts are its truth as of 2026-12-29.
  // The counts grew through one day of passes - the classic-git motivation family and the coverage
  // audit adding language variants, the engine-gap pass closing adapter gaps, the enum-constant
  // scenario adding six SUGGESTION unions - then the gallery's honesty rule moved every card onto
  // a fixture that is a REAL git failure (no companion crutches): twenty-five AUTO successes became
  // reviews or refusals and the parse-error scenario stayed UNSUPPORTED. The STATEMENT_UNION rule
  // then turned statement-insertion (now mcc0007) back into a success - both branches add a
  // different statement at the same spot in one body, the add/add git stops on, and the rule
  // composes them as a SUGGESTION, because same-spot statement order is a choice.
  //
  // The consolidation then removed two scenarios that re-told a story another already told:
  // formatting-overlap (the same merge as formatting) and documentation-python-attributes (the
  // same merge as documentation, in Python). Nine REVIEW files left the catalog (eight + one) and
  // every later scenario renumbered, so review 45 -> 36 and files 213 -> 204. Then the
  // refactored-condition-addition scenario (mcc0033, java) appended one SUGGESTION file: an
  // incoming condition term folded into a locally refactored condition. The variant support
  // (2027-01-02) then gave that case two more files inside its own folders - the raw-term fold
  // (SUGGESTION) and the two-disjuncts boundary the rule refuses (MANUAL) - so suggestion
  // 56 -> 57, manual 56 -> 57, files 205 -> 207. The per-language expansion (2027-01-02) then
  // gave mcc0033 the other seven languages - twenty-one more files: jsharp folds like java
  // (two SUGGESTION files) and the rest measure the textual rule's boundary (MANUAL), since
  // the rule reads the `boolean` keyword and `&&`/`||`/`!` - so suggestion 57 -> 59, manual
  // 57 -> 76, files 207 -> 228. The counts below are the current truth:
  // 33 scenarios, 228 files.
  assert.equal(report.summary.autoResolutions, 49)
  assert.equal(report.summary.suggestionResolutions, 59)
  assert.equal(report.summary.reviewResolutions, 36)
  assert.equal(report.summary.manualResolutions, 76)
  assert.equal(report.summary.unsupportedResolutions, 8)
  assert.equal(report.summary.files, 228)
  assert.equal(report.docsHref, '../index.html')
})
