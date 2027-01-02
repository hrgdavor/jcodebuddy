#!/usr/bin/env bun
/**
 * The moves view's rules (`src/moves.js`): the per-entry defaults the triage opens with, the
 * override the reviewer's toggles write, the order and counts the head shows, and the export
 * payload. Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  agentPromptFor,
  autoRuleFor,
  blockMapOf,
  collapseDiff,
  collapseRows,
  compactOps,
  DIFF_RULES,
  diffRows,
  defaultDecision,
  destinationLabel,
  DESTINATIONS,
  effectiveDecision,
  groups,
  hasIncoming,
  lineDiff,
  moveChangesPayload,
  moveCounts,
  moveDecisionsPayload,
  moveKey,
  moveOrder,
  movePairs,
  needsEyes,
  nothingToTranslate,
  opsSides,
  innermostAt,
  reWrapClause,
  wordDiff,
} from '../src/moves.js'

const prepared = {
  kind: 'member', name: 'canPong', from: 'W.java', to: 'B.java',
  status: 'PREPARED', theirChangeRanges: 0, patch: null,
}
const changed = {
  kind: 'member', name: 'getNext', from: 'W.java', to: 'B.java',
  status: 'UNRESOLVABLE', theirChangeRanges: 1, patch: null, reason: 'the change does not locate',
}
const patched = {
  kind: 'member', name: 'ping', from: 'W.java', to: 'B.java',
  status: 'PREPARED', theirChangeRanges: 2, patch: '@@ -1 +1 @@\n-old\n+new\n',
}

test('the defaults follow the facts: prepared is confirmed, a left-behind change is hand, a patch applies', () => {
  assert.deepEqual(defaultDecision(prepared), { confirmed: true, destination: 'defer' },
    'a prepared member the other side left alone: confirmed, nothing to update at the destination')
  assert.deepEqual(defaultDecision(changed), { confirmed: false, destination: 'hand' },
    'an unplaced member with a change behind it: a human decides both questions')
  assert.deepEqual(defaultDecision(patched), { confirmed: true, destination: 'prepared-patch' },
    'a placed member carrying a patch: confirmed, and the tool applies it')
})

test('the reviewer\'s choice overrides the default, field by field', () => {
  const decisions = { [moveKey(changed)]: { confirmed: true } }
  assert.deepEqual(effectiveDecision(changed, decisions), { confirmed: true, destination: 'hand' },
    'confirming an unplaced member leaves the destination at its default')
  const cleared = { [moveKey(prepared)]: { confirmed: false, destination: 'hand' } }
  assert.deepEqual(effectiveDecision(prepared, cleared), { confirmed: false, destination: 'hand' })
  assert.deepEqual(effectiveDecision(prepared, {}), defaultDecision(prepared),
    'an untouched entry is exactly its default')
})

test('the key names the entry: kind, source, name and destination', () => {
  assert.equal(moveKey(changed), 'member::W.java::getNext::B.java')
  const fileEntry = { kind: 'file', name: null, from: 'A.java', to: 'B.java', status: 'PREPARED' }
  assert.equal(moveKey(fileEntry), 'file::A.java::::B.java',
    'a file entry has no name: the empty segment keeps the key stable')
})

test('what needs the reviewer\'s eyes is a change left behind or a failed placement', () => {
  assert.equal(needsEyes(changed), true)
  assert.equal(needsEyes(patched), true, 'a change inside a placed member still needs the eyes')
  assert.equal(needsEyes(prepared), false)
  assert.equal(needsEyes(ambiguous), true,
    'a candidate carrying the other side\'s change needs the eyes')
  assert.equal(needsEyes(ambiguousIdle), false,
    'an ambiguous name whose candidates were left alone has nothing to translate: not a decision')
})

test('the triage order puts the entries needing eyes first, the rest in manifest order', () => {
  const ordered = moveOrder([prepared, changed, patched, ambiguousIdle])
  assert.deepEqual(ordered.map((entry) => entry.name),
    ['getNext', 'ping', 'canPong', 'retryDue'],
    'the quiet ambiguous entry sinks with the unchanged ones')
  assert.deepEqual(moveOrder([]), [])
})

test('the head counts: totals by status, the changed and patch tallies', () => {
  const counts = moveCounts([prepared, changed, patched])
  assert.equal(counts.total, 3)
  assert.deepEqual(counts.byStatus, { PREPARED: 2, UNRESOLVABLE: 1 })
  assert.equal(counts.changed, 2)
  assert.equal(counts.withPatch, 1)
  assert.equal(counts.idle, 1, 'the untouched prepared member has nothing to translate')
  assert.deepEqual(moveCounts([]),
    { total: 0, byStatus: {}, changed: 0, withPatch: 0, idle: 0 })
})

test('the head line names every from → to pair the map declares', () => {
  assert.deepEqual(movePairs([prepared, changed, patched]), ['W.java → B.java'])
  const two = { ...prepared, from: 'C.java', to: 'D.java' }
  assert.deepEqual(movePairs([prepared, two]), ['W.java → B.java', 'C.java → D.java'])
})

test('nothing to translate is no incoming change and no patch, however the status reads', () => {
  assert.equal(nothingToTranslate(prepared), true)
  assert.equal(nothingToTranslate(changed), false, 'a left-behind change needs attention')
  assert.equal(nothingToTranslate(patched), false, 'a change inside a placed member needs attention')
  assert.equal(nothingToTranslate({ ...prepared, theirChangeRanges: 1 }), false)
  assert.equal(nothingToTranslate(ambiguous), false,
    'a candidate carrying the other side\'s change is work, not quiet')
  assert.equal(nothingToTranslate(ambiguousIdle), true,
    'the ambiguous name itself is map hygiene, not a merge decision')
})

test('lineDiff diffs the member copies with both sides line numbers', () => {
  const ops = lineDiff(['one', 'two', 'three'], ['one', 'TWO', 'three'])
  assert.deepEqual(ops.map((op) => op.t), ['same', 'del', 'add', 'same'])
  assert.equal(ops[1].text, 'two')
  assert.equal(ops[1].a, 1)
  assert.equal(ops[1].b, null, 'a del names only its line on the left')
  assert.equal(ops[2].text, 'TWO')
  assert.equal(ops[2].b, 1)
  assert.equal(ops[2].a, null, 'an add names only its line on the right')
  assert.deepEqual(lineDiff(null, null), [])
})

test('lineDiff reads indentation-only differences as unchanged', () => {
  // A move lands the member in a file with another indentation style: the lines are the same
  // lines, and the diff must not call every one of them changed.
  const ops = lineDiff(['\tone', '\ttwo'], ['    one', '    two'])
  assert.deepEqual(ops.map((op) => op.t), ['same', 'same'])
  assert.equal(ops[0].text, '\tone', 'the printed row keeps the left side\'s own text')
})

test('lineDiff trims the common prefix and suffix so the diff is the changed middle', () => {
  const a = Array.from({ length: 50 }, (_, i) => `line ${i}`)
  const b = [...a]
  b[25] = 'changed'
  const changed = lineDiff(a, b).filter((op) => op.t !== 'same')
  assert.deepEqual(changed.map((op) => op.text), ['line 25', 'changed'])
  assert.equal(changed[0].a, 25)
  assert.equal(changed[1].b, 25)
})

test('collapseDiff folds long unchanged runs and keeps short ones whole', () => {
  const same = (count, offset = 0) => Array.from({ length: count }, (_, i) => (
    { t: 'same', a: i + offset, b: i + offset, text: `l${i + offset}` }
  ))
  const ops = [
    ...same(4),
    { t: 'add', a: null, b: 4, text: 'new' },
    ...same(20, 5),
  ]
  const folded = collapseDiff(ops, 3)
  const gaps = folded.filter((op) => op.t === 'gap')
  assert.equal(gaps.length, 1)
  assert.equal(gaps[0].count, 14, 'the run of twenty folds to three plus three plus a count')
  assert.equal(collapseDiff(same(5), 3).length, 5,
    'a run of five stays whole: folding it hides more than it shows')
})

test('the tree groups by destination class with its unchanged/attention counts', () => {
  const other = { ...prepared, name: 'elsewhere', to: 'C.java' }
  const list = groups([prepared, changed, patched, other])
  assert.equal(list.length, 2)
  assert.equal(list[0].to, 'B.java')
  assert.equal(list[0].entries.length, 3)
  assert.equal(list[0].idle, 1, 'only the untouched prepared member has nothing to translate')
  assert.equal(list[0].attention, 2)
  assert.equal(list[1].to, 'C.java')
  assert.equal(list[1].idle, 1)
  assert.equal(list[1].attention, 0)
  assert.deepEqual(groups([]), [])
})

test('the export carries every entry with its effective decision, in manifest order', () => {
  const decisions = { [moveKey(prepared)]: { confirmed: false } }
  const payload = moveDecisionsPayload([prepared, changed], decisions)
  assert.equal(payload.length, 2)
  assert.deepEqual(payload[0], {
    kind: 'member', name: 'canPong', from: 'W.java', to: 'B.java', status: 'PREPARED',
    theirChangeRanges: 0, confirmed: false, destination: 'defer',
  })
  assert.deepEqual(payload[1], {
    kind: 'member', name: 'getNext', from: 'W.java', to: 'B.java', status: 'UNRESOLVABLE',
    theirChangeRanges: 1, confirmed: false, destination: 'hand',
  })
  assert.deepEqual(DESTINATIONS, ['prepared-patch', 'hand', 'defer'])
})

const ambiguous = {
  kind: 'member', name: 'ping', from: 'W.java', to: 'B.java',
  status: 'AMBIGUOUS', theirChangeRanges: 0,
  candidates: [
    {
      display: 'ping(Long orgId)',
      baseMember: 'public boolean ping(Long orgId) {\n    return true;\n}',
      theirsMember: 'public boolean ping(Long orgId) {\n    return true && orgId > 0;\n}',
      destMember: 'public boolean ping(Long orgId) {\n    return true;\n}',
      destLine: 4,
      theirChangeRanges: 1,
    },
    {
      display: 'ping(Long orgId, Long serviceId)',
      baseMember: 'public boolean ping(Long orgId, Long serviceId) {\n    return false;\n}',
      theirsMember: 'public boolean ping(Long orgId, Long serviceId) {\n    return false;\n}',
      theirChangeRanges: 0,
    },
  ],
}

/** The quiet ambiguous entry: the name collides, but their side changed nothing inside it. */
const ambiguousIdle = {
  kind: 'member', name: 'retryDue', from: 'W.java', to: 'B.java',
  status: 'AMBIGUOUS', theirChangeRanges: 0,
  candidates: [
    { display: 'retryDue(Long orgId)', theirChangeRanges: 0 },
    { display: 'retryDue(Agent agent)', theirChangeRanges: 0 },
  ],
}

test('incoming knowledge is a change range or a candidate, and nothing else', () => {
  assert.equal(hasIncoming(changed), true, 'a left-behind range is incoming')
  assert.equal(hasIncoming(ambiguous), true, 'a candidate carrying the change makes it incoming')
  assert.equal(hasIncoming(ambiguousIdle), false,
    'candidates the other side left alone are not incoming change')
  assert.equal(hasIncoming(prepared), false, 'a prepared member the other side left alone has no incoming change')
  assert.equal(hasIncoming(null), false)
})

test('the destination\'s words are honest about a change the reviewer refuses', () => {
  assert.equal(destinationLabel('defer', prepared), 'nothing to update at the destination')
  assert.equal(destinationLabel('defer', changed),
    'leave the destination alone: do not bring the other side\'s change in',
    'a member with an incoming change left alone says so, it does not claim there is nothing to update')
  assert.equal(destinationLabel('defer', ambiguous),
    'leave the destination alone: do not bring the other side\'s change in')
  assert.equal(destinationLabel('hand', changed), 'I will port the other side\'s change by hand',
    'the other destinations keep their plain words')
})

test('an ambiguous name with candidates defaults to hand, not defer', () => {
  assert.deepEqual(defaultDecision(ambiguous), { confirmed: false, destination: 'hand' },
    'the candidates carry the other side\'s change: a human decides, nothing is silent')
  assert.deepEqual(defaultDecision(ambiguousIdle), { confirmed: false, destination: 'defer' },
    'with nothing inside any candidate changed, there is nothing to port')
})

test('the change record carries one row per incoming member, one per candidate declaration', () => {
  const prep = {
    theirsSources: { 'W.java': 'x\npublic boolean getNext() {\n    return old;\n}\ny' },
    preparations: [
      prepared,
      {
        ...changed,
        srcLine: 1,
        srcLines: 3,
        theirsHistory: [{ commit: 'abc1234', subject: 'their fix', when: 'now', changes: [] }],
      },
      ambiguous,
    ],
  }
  const rows = moveChangesPayload(prep, {})
  assert.equal(rows.length, 3, 'the untouched prepared member has no row; the other two do')
  assert.equal(rows[0].name, 'getNext')
  assert.equal(rows[0].display, null, 'a resolvable member is one row: the member itself')
  assert.equal(rows[0].baseMember, null, 'no base text was carried for this entry')
  assert.equal(rows[0].theirsMember, 'public boolean getNext() {\n    return old;\n}',
    'the row carries the other side\'s member text out of the whole-file source')
  assert.deepEqual(rows[0].theirCommits, ['their fix'],
    'the row carries the commits on their side that changed it')
  assert.equal(rows[1].destMember,
    'public boolean ping(Long orgId) {\n    return true;\n}',
    'the row carries our side\'s copy at the destination')
  assert.equal(rows[1].destLine, 4, 'and the window a ported change lands in')
  assert.equal(rows[1].display, 'ping(Long orgId)')
  assert.equal(rows[1].name, 'ping')
  assert.ok(rows[1].theirsMember.includes('orgId > 0'))
  assert.equal(rows[2].display, 'ping(Long orgId, Long serviceId)')
  const decided = moveChangesPayload(prep, { [moveKey(changed)]: { destination: 'defer' } })
  assert.equal(decided[0].destination, 'defer', 'the row carries the effective decision')
})

test('the agent prompt names the member, both copies, and asks for meaning over lines', () => {
  const prep = {
    theirsSources: { 'W.java': 'x\npublic boolean getNext() {\n    return old;\n}\ny' },
  }
  const entry = { ...changed, srcLine: 1, srcLines: 3, baseMember: 'public boolean getNext() {\n    return ancient;\n}' }
  const prompt = agentPromptFor(prep, entry)
  assert.ok(prompt.includes('getNext'), 'the member is named')
  assert.ok(prompt.includes('return ancient;'), 'the base copy is the old code')
  assert.ok(prompt.includes('return old;'), 'the other side\'s copy is the new code')
  assert.ok(prompt.includes('evidence, not a patch'), 'the lines are framed as evidence')
  assert.ok(prompt.includes('MEANS'), 'the instruction asks for meaning')
  assert.ok(prompt.includes('Do not re-add the member'), 'the move is respected')
  assert.equal(agentPromptFor(prep, { kind: 'file', name: null }), null,
    'a file entry has no member to port')
  assert.equal(agentPromptFor(prep, { kind: 'member', name: 'x' }), null,
    'a member with no known copy on either side has nothing to prompt about')
})

test('the ambiguous prompt names the candidates, and a candidate prompt is about that declaration', () => {
  const prompt = agentPromptFor(null, ambiguous)
  assert.ok(prompt.includes('ping(Long orgId), ping(Long orgId, Long serviceId)'),
    'the ambiguity is stated with its candidates')
  const one = agentPromptFor(null, ambiguous, ambiguous.candidates[0])
  assert.ok(one.includes('return true && orgId > 0;'), 'the candidate prompt carries that declaration\'s new code')
  assert.ok(!one.includes('ambiguous'), 'the per-candidate prompt is about the one declaration, not the collision')
})

test('wordDiff shows the characters that changed inside the line, not the line replaced', () => {
  assert.deepEqual(
    wordDiff('GateState gateState = loadGate(record);',
      'GateStateMain gateState = loadGate(record);'),
    [
      { t: 'same', text: 'GateState' },
      { t: 'add', text: 'Main' },
      { t: 'same', text: ' gateState = loadGate(record);' },
    ],
    'a type name gaining a suffix reads as the suffix, on a gray line')
  assert.deepEqual(
    wordDiff('int x = 1;', 'int y = 1;'),
    [
      { t: 'same', text: 'int ' },
      { t: 'del', text: 'x' },
      { t: 'add', text: 'y' },
      { t: 'same', text: ' = 1;' },
    ],
    'a whole-word swap highlights the word')
  assert.equal(
    wordDiff('same line', 'same line').every((seg) => seg.t === 'same'), true,
    'identical lines are one same segment')
})

test('compactOps pairs a deletion against its addition into one changed row', () => {
  const ops = lineDiff(['int x = 1;', 'y = 2;'], ['int y = 1;', 'y = 2;'])
  const compact = compactOps(ops)
  const changed = compact.filter((op) => op.t === 'chg')
  assert.equal(changed.length, 1, 'the del/add pair is one row')
  assert.equal(changed[0].a, 0, 'the old line number rides the row')
  assert.equal(changed[0].b, 0, 'and the new one')
  assert.equal(changed[0].segs.filter((seg) => seg.t !== 'del').map((seg) => seg.text).join(''),
    'int y = 1;', 'the segments\' same+add read as the new line')
  assert.equal(changed[0].segs.filter((seg) => seg.t !== 'add').map((seg) => seg.text).join(''),
    'int x = 1;', 'and same+del as the old line')
  assert.equal(compact.filter((op) => op.t === 'same').length, 1, 'the unchanged line stays one row')
  const unpaired = compactOps(lineDiff(['a', 'b'], ['a']))
  assert.equal(unpaired.filter((op) => op.t === 'del').length, 1,
    'a deletion with nothing to pair keeps its own row')
  assert.deepEqual(compactOps(null), [], 'no ops, no rows')
  const reindent = compactOps(lineDiff(['\tint x = 1;'], ['    int y = 1;']))
  assert.deepEqual(reindent.find((op) => op.t === 'chg').segs,
    [{ t: 'same', text: '    ' }, { t: 'same', text: 'int ' },
      { t: 'del', text: 'x' }, { t: 'add', text: 'y' }, { t: 'same', text: ' = 1;' }],
    'the indentation swap is the move\'s artifact: the row starts on the new side\'s indent')
})

test('the inventory decides each change reading, and its ids are the gallery\'s keys', () => {
  assert.deepEqual(DIFF_RULES.map((rule) => rule.id),
    ['dvc0001', 'dvc0002', 'dvc0003', 'dvc0004', 'dvc0005', 'dvc0006'],
    'the inventory is stable: the gallery and the document name these ids')
  const restructured = lineDiff(['if (flag) {', '    return old;'],
    ['if (flag) {', '    return other;', '    log.queueRetry();'])
  assert.equal(autoRuleFor({ dels: [{ text: 'x' }], adds: [{ text: 'y' }, { text: 'z' }] }).id,
    'dvc0001', 'one line against two is a restructure, not a character change')
  assert.equal(autoRuleFor({
    dels: [{ text: 'if (previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now)) {' }],
    adds: [{ text: 'if (!(state == State.BLOCKED && callbackDue != null)) {' }],
  }).id, 'dvc0002', 'a long condition reads as rows, not as scattered characters')
  assert.equal(autoRuleFor({ dels: [{ text: 'return a && b;' }], adds: [{ text: 'return a && b && c || d;' }] }).id,
    'dvc0003', 'structure added is not a character change')
  assert.equal(autoRuleFor({
    dels: [{ text: 'GateState gateState = loadGate(record);' }],
    adds: [{ text: 'GateStateMain gateState = loadGate(record);' }],
  }).id, 'dvc0005', 'a short edit inside a line is the character change it looks like')
})

test('auto keeps a restructured change as rows and pairs only what the inventory allows', () => {
  const ops = lineDiff(['if (flag) {', '    return old;'],
    ['if (flag) {', '    return other;', '    log.queueRetry();'])
  const rows = diffRows(ops, (run) => autoRuleFor(run).mode === 'word', 'T')
  assert.equal(rows.filter((row) => row.op.t === 'chg').length, 0,
    'the restructure stays as rows: no paired character row')
  const head = rows.find((row) => row.head)
  assert.equal(head.op.t, 'del', 'the ribbon icon heads the change\'s first row')
  assert.equal(head.key, 'T|1', 'the key names the pane and the run\'s head line')
  const paired = diffRows(lineDiff(['int x = 1;'], ['int y = 1;']), () => true, 'T')
  assert.equal(paired[0].op.t, 'chg', 'a short pair is one row when the reading says so')
  const overridden = diffRows(lineDiff(['int x = 1;'], ['int y = 1;']),
    (run, key) => ({ 'T|0': 'line' })[key] !== 'line', 'T')
  assert.equal(overridden.filter((row) => row.op.t === 'chg').length, 0,
    'the per-change override beats the reading on that change alone')
})

test('collapseRows folds unchanged runs and keeps the row meta', () => {
  const ops = []
  for (let k = 0; k < 10; k++) {
    ops.push({ t: 'same', a: k, b: k, text: `line ${k}` })
  }
  ops.push({ t: 'chg', a: 10, b: 10, text: 'x', segs: [] })
  const rows = collapseRows(ops.map((op) => ({ op })), 2)
  assert.equal(rows.filter((row) => row.gap != null).length, 1, 'one gap counts what it hid')
  assert.equal(rows.find((row) => row.gap != null).gap, 6, 'ten lines, two kept at each edge')
  assert.equal(rows.filter((row) => row.op?.t === 'chg').length, 1, 'the changed row survives')
})

test('the block map reads the structure a change resides in, braces outside literals only', () => {
  const { chains } = blockMapOf([
    'public boolean getNext() {',
    '    if (x) {',
    '        return a;',
    '    } else if (y) {',
    '        return b;',
    '    }',
    '    return c;',
    '}',
  ])
  assert.deepEqual(chains[0], ['public boolean getNext()'], 'the member heads the chain')
  assert.deepEqual(chains[2], ['public boolean getNext()', 'if (x)'], 'a line reads inside its if')
  assert.deepEqual(chains[3], ['public boolean getNext()', 'else if (y)'],
    'the else-if branch replaces the if it belongs to, its header starting after the brace')
  assert.deepEqual(chains[6], ['public boolean getNext()'], 'back at the member after the branch closes')
  const wrapped = blockMapOf([
    'public boolean m() {',
    '    while (x) {',
    '        if (p) {',
    '            a;',
    '        } else if (',
    '            b && c) {',
    '            d;',
    '        }',
    '    }',
    '}',
  ])
  assert.deepEqual(wrapped.chains[6], ['public boolean m()', 'while (x)', 'else if'],
    'the wrapped else-if branch heads from the construct start, not from the tail line')
  assert.equal(wrapped.anchorHeaders[4], 'else if',
    'the line opening a wrapped condition anchors on its own construct')
  assert.equal(wrapped.anchorHeaders[5], null, 'the tail line closes the condition: no construct open')
  assert.equal(wrapped.anchorHeaders[3], null, 'a body statement anchors on nothing, reads in its block')
  const withLiterals = blockMapOf([
    'void m() {',
    '    String s = "{ not a block";',
    '    int q = 1; // } not a block',
    '}',
  ])
  assert.equal(withLiterals.chains.length, 4, 'the brace count of the member itself')
  assert.deepEqual(withLiterals.chains[2], ['void m()'],
    'a brace inside a string or a comment opens no block')
  assert.equal(innermostAt(withLiterals.chains, 2), 'void m()',
    'the innermost block is the one that changes read in')
})

test('the ops carry their own sides, and a row knows the line it reads', () => {
  const ops = lineDiff(['a', 'b', 'c'], ['a', 'B', 'c'])
  const sides = opsSides(ops)
  assert.deepEqual(sides.a, ['a', 'b', 'c'], 'the old side reads same and del')
  assert.deepEqual(sides.b, ['a', 'B', 'c'], 'the new side reads same and add')
  const rows = diffRows(ops, () => true, 'T')
  const changed = rows.find((row) => row.op.t === 'chg')
  assert.equal(changed.side, 'b', 'the paired row reads on the new side')
  assert.equal(changed.idx, 1, 'at the line the change landed in')
  const gapOps = []
  for (let k = 0; k < 8; k++) {
    gapOps.push({ t: 'same', a: k, b: k, text: `l${k}` })
  }
  gapOps.push({ t: 'add', a: null, b: 8, text: 'new' })
  const gapped = collapseRows(diffRows(gapOps, () => true, 'T'), 2)
  const gap = gapped.find((row) => row.gap != null)
  assert.equal(gap.first.idx, 2, 'the gap carries the first hidden row: the fold names its block')
})

test('the line reading marks the characters that changed inside a mostly-same pair', () => {
  const rows = diffRows(lineDiff(['a', 'int x = 1;', 'c'], ['a', 'int y = 1;', 'c']), () => false, 'T')
  const del = rows.find((row) => row.op.t === 'del')
  const add = rows.find((row) => row.op.t === 'add')
  assert.deepEqual(del.markSegs, [
    { t: 'same', text: 'int ' }, { t: 'del', text: 'x' }, { t: 'same', text: ' = 1;' },
  ], 'the removed character is marked on the deleted line')
  assert.deepEqual(add.markSegs, [
    { t: 'same', text: 'int ' }, { t: 'add', text: 'y' }, { t: 'same', text: ' = 1;' },
  ], 'the added character is marked on the added line')
  const far = diffRows(lineDiff(['alpha one two three', 'keep'], ['zzz 999 xxx yyy', 'keep']), () => false, 'T')
  assert.equal(far.find((row) => row.op.t === 'del').markSegs, null,
    'a pair that is not mostly the same line marks nothing: a character diff of two different lines is noise')
  const unpaired = diffRows(lineDiff(['gone'], ['a', 'b']), () => false, 'T')
  assert.equal(unpaired.find((row) => row.op.t === 'del').markSegs, null,
    'a run whose pair is not mostly the same marks nothing, even when one side has extra lines')
  const reindented = diffRows(lineDiff(['\tint x = 1;'], ['    int y = 1;']), () => false, 'T')
  assert.deepEqual(reindented.find((row) => row.op.t === 'del').markSegs, [
    { t: 'same', text: '\t' }, { t: 'same', text: 'int ' },
    { t: 'del', text: 'x' }, { t: 'same', text: ' = 1;' },
  ], 'the indentation swap is the move\'s artifact: each side keeps its own indent plain')
  assert.deepEqual(reindented.find((row) => row.op.t === 'add').markSegs, [
    { t: 'same', text: '    ' }, { t: 'same', text: 'int ' },
    { t: 'add', text: 'y' }, { t: 'same', text: ' = 1;' },
  ], 'and the added side marks only its added character')
})

test('dvc0006 reads a wrapped condition that gained one boolean clause as one compact row', () => {
  // The true hunk's shape, anonymized: the condition wrapped over two lines on the new side, the
  // `|| (callbackDue ...)` disjunct untouched below the run.
  const run = {
    dels: [{ text: '\t\t\t\t\t(previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))' }],
    adds: [
      { text: '\t\t\t\t\t(!(state == State.BLOCKED && callbackDue != null)' },
      { text: '\t\t\t\t\t\t\t&& previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))' },
    ],
  }
  assert.equal(autoRuleFor(run).id, 'dvc0006',
    'the breaks are wrapping of one logical line, not a restructure')
  const reWrap = reWrapClause(run)
  assert.equal(reWrap.direction, 'add', 'the new side carries the extra clause')
  assert.equal(reWrap.text,
    '\t\t\t\t\t(!(state == State.BLOCKED && callbackDue != null)'
    + ' && previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))',
    'the display text is the joined condition: no physical break, and the wrap indent joins as a space')
  assert.equal(
    reWrap.segs.some((seg) => seg.t === 'add' && seg.text.includes('State.BLOCKED')),
    true, 'the added clause is the highlight')
  assert.equal(
    reWrap.segs.some((seg) => seg.t === 'same' && seg.text.includes('plusMinutes(retryDelay)')),
    true, 'the preserved condition stays readable around it')
  const rows = diffRows(
    [{ t: 'del', a: 72, b: null, text: run.dels[0].text },
      { t: 'add', a: null, b: 72, text: run.adds[0].text },
      { t: 'add', a: null, b: 73, text: run.adds[1].text }],
    () => true, 'T')
  const chg = rows.filter((row) => row.op.t === 'chg')
  assert.equal(chg.length, 1, 'one logical change is one row, not a paired row plus a leftover')
  assert.equal(rows.filter((row) => row.op.t === 'add').length, 0,
    'the wrapped lines are not leftover rows of their own')
  const restructure = {
    dels: [{ text: 'if (flag) {' }],
    adds: [{ text: 'if (flag) {' }, { text: 'return a;' }],
  }
  assert.equal(autoRuleFor(restructure).id, 'dvc0001',
    'a statement added after the condition is a restructure, not a re-wrap')
  assert.equal(reWrapClause(restructure), null)
})
