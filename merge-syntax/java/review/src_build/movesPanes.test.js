import { test } from 'bun:test'
import assert from 'node:assert'
import { movesPaneModel } from '../src/movesPanes.js'

const BASE_MEMBER = '    public boolean ping() {\n        return ok;\n    }'
const ENTRY = {
  kind: 'member',
  name: 'ping',
  from: 'A.java',
  to: 'B.java',
  status: 'UNRESOLVABLE',
  reason: 'the other side\'s change does not locate in the moved copy at B.java',
  theirChangeRanges: 1,
  destDiffersFromBase: false,
  preparedDest: null,
  patch: null,
  destLine: 4,
  destLines: 3,
  srcLine: 4,
  srcLines: 3,
  baseMember: BASE_MEMBER,
}
const PREP = {
  oursSources: {
    'B.java': 'package b;\n\npublic class B {\n\n    public boolean ping() {\n'
      + '        return ok;\n    }\n}\n',
  },
  theirsSources: {
    'A.java': 'package a;\n\npublic class A {\n\n    public boolean ping() {\n'
      + '        return ok;\n    }\n}\n',
  },
}

test('the model is the detail set pane contract: three panes, each the file with its window', () => {
  const model = movesPaneModel(ENTRY, PREP)
  assert.deepEqual(model.panes.map((pane) => pane.key), ['ours', 'result', 'theirs'])
  for (const pane of model.panes) {
    assert.equal(typeof pane.doc, 'string')
    assert.ok(Array.isArray(pane.dim) && pane.dim.length > 0, `${pane.key} dims outside the member`)
    assert.equal(pane.scrollLine, 5, 'the set scrolls to the member window')
  }
  assert.equal(model.panes[0].doc, PREP.oursSources['B.java'],
    'ours is the destination as it stands')
  // The dim is measured in CHARACTER offsets (dimRanges' contract) and carries no focus class:
  // the member window stays legible (undimmed) so the change tints inside it survive paneDecorations'
  // subtraction, and the dimmed lines are exactly the file around the window.
  const doc = model.panes[0].doc
  const dimmed = model.panes[0].dim
  assert.ok(dimmed.length > 0, 'the file around the member is dimmed')
  assert.equal(dimmed.some((range) => range.className === 'cm-block-focus'), false,
    'the window carries no focus class: the changes inside it keep their tints')
  const lineOf = (offset) => doc.slice(0, offset).split('\n').length - 1
  const covered = new Set()
  for (const range of dimmed) {
    for (let line = lineOf(range.from); line <= lineOf(range.to - 1); line++) covered.add(line)
  }
  assert.equal(covered.has(0) && covered.has(7), true, 'the file around the window is dimmed')
  assert.equal(covered.has(4) || covered.has(5) || covered.has(6), false,
    'the member window itself is left legible')
})

test('the ours pane lights the ours side of the move diff, not the base side', () => {
  // The base member is two lines, ours gained one: the addition is an ADD op, which names no line
  // on the base side. Lighting the base side would light nothing; the pane's document carries OUR
  // member, so the lit line must be the addition's own line in it.
  const model = movesPaneModel(
    { ...ENTRY, baseMember: '    public boolean ping() {\n    }' },
    {
      ...PREP,
      oursSources: {
        'B.java': 'package b;\n\npublic class B {\n\n    public boolean ping() {\n'
          + '        added;\n    }\n}\n',
      },
    },
  )
  const ours = model.panes.find((pane) => pane.key === 'ours')
  assert.equal(ours.changes?.length, 1, 'the addition is lit once')
  const line = ours.doc.slice(0, ours.changes[0].from).split('\n').length - 1
  assert.equal(line, 5, 'the lit line is the addition in the destination document')
})

test('theirs reads as if they had moved too: their member text at the destination', () => {
  const theirsPrep = {
    ...PREP,
    theirsSources: {
      'A.java': 'package a;\n\npublic class A {\n\n    public boolean ping() {\n'
        + '        return ok && alive;\n    }\n}\n',
    },
  }
  const model = movesPaneModel(ENTRY, theirsPrep)
  const theirs = model.panes.find((pane) => pane.key === 'theirs')
  assert.equal(theirs.doc.includes('return ok && alive;'), true,
    'their member text sits at the destination location')
  assert.equal(theirs.doc.includes('package a;'), false,
    'the old home own lines are not in the destination document')
  assert.ok(theirs.changes?.length > 0, 'their change inside the member is lit')
  const ours = model.panes.find((pane) => pane.key === 'ours')
  assert.equal(ours.changes, null, 'our move changed nothing here, so nothing is lit in ours')
})

test('the result pane is the prepared text when preparation placed it, the port target when not', () => {
  const unplaced = movesPaneModel(ENTRY, PREP)
  const result = unplaced.panes.find((pane) => pane.key === 'result')
  assert.equal(result.doc, PREP.oursSources['B.java'],
    'the port target is the destination as it stands')
  assert.equal(result.changes, null)
  assert.ok(result.note.includes('port target'))

  const placed = movesPaneModel({
    ...ENTRY,
    status: 'PREPARED',
    preparedDest: '    public boolean ping() {\n        return ok && alive;\n    }',
    patch: '@@ -1,3 +1,3 @@\n',
  }, PREP)
  const placedResult = placed.panes.find((pane) => pane.key === 'result')
  assert.equal(placedResult.doc.includes('return ok && alive;'), true)
  assert.ok(placedResult.changes?.length > 0, 'the placement is lit in the result pane')
})

test('an entry with no member window answers with the reason, not with panes', () => {
  const model = movesPaneModel({ ...ENTRY, destLine: null, destLines: null }, PREP)
  assert.deepEqual(model.panes, [])
  assert.ok(model.note.includes('no member window'))
})