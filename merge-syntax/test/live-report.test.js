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
  // 2026-12-29: the classic-git motivation family added three resolver results — two AUTO unions
  // (Java imports, formatting-vs-change) and one SUGGESTION union (Python imports). The same day
  // mcc0032 gained the six remaining languages that carry imports (JavaScript, TypeScript, C#,
  // C3, Zig, J#): two more AUTO unions (C#, J#) and four more SUGGESTION unions (the rest). The
  // coverage audit then filled the two genuine oversights: mcc0033's git framing in the seven
  // remaining languages (seven AUTO) and mcc0022's keyed-entry refusal in JavaScript and Python
  // (two REVIEW — the languages' keyed-list adapters already existed). The final pass removed
  // every remaining single-language analog: the eleven Java-only scenarios gained all seven other
  // languages (seven AUTO compositions, fourteen REVIEW refusals, seven MANUAL import collisions,
  // seven UNSUPPORTED parse errors, and 42 MANUAL no-rule/research-gap results). The engine-gap
  // pass then closed the three adapter gaps: eight SUGGESTIONs (the TypeScript implements union,
  // C#/Zig keyed-entry merges, five grammar-field merges) and seven REVIEW refusals (C#/Zig
  // keyed-entry conflicts, five grammar-field conflicts). JavaScript has no type annotations and
  // C3's grammar cannot parse structs or designated initializers, so those stay out. The
  // enum-constant scenario (mcc0034) then added six SUGGESTION unions — Java, J#, TypeScript,
  // C#, Zig and C3 each merging distinct branch additions into one enum list.
  assert.equal(report.summary.autoResolutions, 74)
  assert.equal(report.summary.suggestionResolutions, 47)
  assert.equal(report.summary.reviewResolutions, 27)
  assert.equal(report.summary.manualResolutions, 57)
  assert.equal(report.summary.unsupportedResolutions, 8)
  assert.equal(report.summary.files, 213)
  assert.equal(report.docsHref, '../index.html')
})
