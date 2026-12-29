#!/usr/bin/env bun
/**
 * The checked-in sparse-tier report is produced by MergeFileTool and MergeReportWriter, not
 * hand-authored. Its central fact is that two conflicts have one resolution: a stronger claim
 * settled the other conflict, so the list lengths differ and only an explicit binding is valid.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { blocksOf } from '../src/blocks.js'
import { acceptAllResolved, buildDecisions, conflictForResolution } from '../src/decisions.js'

const report = await Bun.file(new URL('./fixtures/sparse-tier-report.json', import.meta.url)).json()
const file = report.files[0]

test('the generated sparse-tier report carries an explicit, checkable binding', () => {
  assert.equal(report.schemaVersion, 2)
  assert.equal(file.conflicts.length, 2, 'both detected conflicts remain visible')
  assert.equal(file.resolutions.length, 1, 'the settled conflict has no claim of its own')

  const resolution = file.resolutions[0]
  assert.equal(resolution.conflictIndex, 1)
  assert.equal(resolution.conflictSignature, file.conflicts[1].signature)
  assert.notEqual(file.conflicts[0].signature, file.conflicts[1].signature)
  assert.equal(conflictForResolution(file.conflicts, resolution), file.conflicts[1])
  assert.equal(conflictForResolution(file.conflicts, {
    ...resolution,
    conflictSignature: file.conflicts[0].signature,
  }), null)
})

test('the sparse binding reaches the page and exports a decision for the right conflict', () => {
  const [block] = blocksOf(file)
  assert.equal(block.entries.length, 1)
  assert.equal(block.entries[0].conflict.type, 'MEMBER_ADD')
  assert.equal(block.entries[0].conflict.signature, file.conflicts[1].signature)

  const accepted = acceptAllResolved([file])
  assert.equal(accepted.length, 1)
  assert.equal(accepted[0].conflict.signature, file.conflicts[1].signature)

  const document = buildDecisions({ branchName: file.branchName, accepted })
  assert.equal(document.decisions.length, 1)
  assert.equal(document.decisions[0].signature, file.conflicts[1].signature)
  assert.equal(document.decisions[0].type, 'MEMBER_ADD')
  assert.deepEqual(document.decisions[0].branch1, file.conflicts[1].sides.branch1)
})
