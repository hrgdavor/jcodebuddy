#!/usr/bin/env bun
/**
 * The decision payload the page exports, tested without a DOM (plan step 4.3).
 *
 * This is one half of the page <-> recorder contract: these are the keys `DecisionRecorder` reads and verifies
 * (`signature` against the conflict it builds from `type`/`branch1`/`branch2`). The other half lives in
 * `DecisionRecorderTest`, which records a payload of exactly this shape and asserts the next merge replays it.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import {
  MANUAL_MARKER,
  SCHEMA_VERSION,
  acceptAllResolved,
  buildDecisions,
  decisionFor,
  decisionKey,
  fileNameFor,
  codeForOption,
  fixPathOptions,
  hasProposedAnswer,
  proposalProvenanceFor,
  isActionable,
  isBulkAcceptable,
  isResolved,
  mergeAccepted,
  proposedCodeFor,
  suggestionOf,
  toJson,
} from '../src/decisions.js'

/** A resolution shaped the way the report writes one, with the fix paths 4.3 acts on. */
const resolution = {
  type: 'API_INCOMPATIBILITY',
  kind: 'MANUAL',
  signature: 'api_incompatibility-abc123',
  resolvedCode: 'void process(CharSequence id) {\n}',
  sides: { base: 'base code', branch1: 'branch 1 code', branch2: 'branch 2 code' },
  fixPaths: [
    { description: 'keep both overloads', options: ['process(String)'], recommended: 'process(String)' },
    { description: 'rename one', options: ['processById(String)', 'process(CharSequence)'], recommended: 'processById(String)' },
  ],
}

/** A report file whose v2 bindings are derived from an already positional test fixture. */
const boundResolutions = (resolutions) => resolutions.map((resolution, index) => ({
  ...resolution,
  conflictIndex: index,
  conflictSignature: resolutions[index].signature,
}))

const fileWithResolutions = (filePath, resolutions) => ({
  filePath,
  conflicts: resolutions.map((resolution) => ({
    type: resolution.type,
    signature: resolution.signature,
    sides: resolution.sides ?? {},
  })),
  resolutions: boundResolutions(resolutions),
})

test('the payload carries every key the recorder reads', () => {
  const document = buildDecisions({
    branchName: 'feature-payments',
    accepted: [
      {
        filePath: 'src/main/java/com/example/demo/OrderService.java',
        resolution,
        conflict: {
          type: resolution.type,
          signature: resolution.signature,
          sides: resolution.sides,
        },
        resolvedCode: 'void process(CharSequence id) {\n}',
        explanation: 'reviewer chose process(CharSequence)',
      },
    ],
  })

  assert.equal(document.schemaVersion, SCHEMA_VERSION)
  assert.equal(document.branchName, 'feature-payments')
  assert.equal(document.decisions.length, 1)

  const decision = document.decisions[0]
  for (const key of [
    'signature',
    'type',
    'filePath',
    'base',
    'branch1',
    'branch2',
    'resolvedCode',
    'explanation',
  ]) {
    assert.ok(key in decision, `the recorder reads ${key}`)
  }
  // The sides are what the recorder hashes to verify the page's key, so they must be the report's own text.
  assert.equal(decision.signature, 'api_incompatibility-abc123')
  assert.equal(decision.base, 'base code')
  assert.equal(decision.branch1, 'branch 1 code')
  assert.equal(decision.branch2, 'branch 2 code')
  assert.equal(decision.resolvedCode, 'void process(CharSequence id) {\n}')
  assert.equal(decision.explanation, 'reviewer chose process(CharSequence)')
  assert.equal(decision.type, 'API_INCOMPATIBILITY')
})

test('the export is JSON the recorder can parse, and its name identifies the branch', () => {
  const document = buildDecisions({ branchName: 'feature/payments', accepted: [] })

  assert.equal(JSON.parse(toJson(document)).branchName, 'feature/payments')
  assert.equal(JSON.parse(toJson(document)).decisions.length, 0)
  assert.equal(fileNameFor('feature/payments'), 'decisions-feature-payments.json')
  assert.equal(fileNameFor(''), 'decisions-branch.json')
})

test('the moves decisions ride the export additively, and empty stays absent', () => {
  const withMoves = buildDecisions({
    branchName: 'b',
    accepted: [],
    moveDecisions: [{
      kind: 'member', name: 'getNext', from: 'A.java', to: 'B.java',
      status: 'UNRESOLVABLE', theirChangeRanges: 1, confirmed: false, destination: 'hand',
    }],
  })

  assert.equal(withMoves.schemaVersion, SCHEMA_VERSION, 'additive: the version does not move')
  assert.equal(withMoves.moveDecisions.length, 1)
  assert.equal(withMoves.moveDecisions[0].destination, 'hand')
  assert.equal(JSON.parse(toJson(withMoves)).moveDecisions[0].confirmed, false)

  // No moves at all - no preparation run, or a triage pass that chose nothing - leaves the key
  // out: an empty list would claim a decision document the moves view never filled.
  assert.ok(!('moveDecisions' in buildDecisions({ branchName: 'b', accepted: [] })))
  assert.ok(!('moveDecisions' in buildDecisions({ branchName: 'b', accepted: [], moveDecisions: [] })))
})

test('a resolution with no sides still produces a payload, with empty sides', () => {
  const decision = buildDecisions({
    branchName: 'b',
    accepted: [{
      filePath: 'A.java',
      resolution: { type: 'IMPORT_ADD', kind: 'AUTO' },
      conflict: { type: 'IMPORT_ADD', signature: 'import_add-empty', sides: {} },
      resolvedCode: '',
      explanation: '',
    }],
  }).decisions[0]

  assert.equal(decision.base, '')
  assert.equal(decision.branch1, '')
  assert.equal(decision.branch2, '')
})

test('what a reviewer can act on', () => {
  assert.ok(isActionable({ kind: 'MANUAL' }), 'a manual resolution is the point of the action display')
  assert.ok(isActionable({ kind: 'REVIEW' }))
  assert.ok(
    isActionable({ kind: 'AUTO', fixPaths: [{ options: ['keep'] }] }),
    'an automatic resolution offering fix paths can still be decided against',
  )
  assert.ok(!isActionable({ kind: 'AUTO' }), 'and one that offers nothing is not a decision to make')
  assert.equal(fixPathOptions(resolution).length, 3, 'every option of every fix path is offered')
  assert.equal(fixPathOptions(resolution)[0].fixPath.description, 'keep both overloads')
})

test('what "Apply all resolved" accepts, and what it refuses to decide for you', () => {
  assert.ok(isResolved({ resolvedCode: 'void process() {}' }))
  assert.ok(!isResolved({ resolvedCode: '' }), 'an empty result is not an answer')
  assert.ok(!isResolved({ resolvedCode: '   \n ' }), 'nor is whitespace')
  assert.ok(!isResolved({ resolvedCode: MANUAL_MARKER }), 'the engine refusing is not an answer')
  assert.ok(!isResolved({}), 'nor is a resolution with no result at all')

  const accepted = acceptAllResolved([
    fileWithResolutions('src/main/java/com/example/demo/OrderService.java', [
      { type: 'IMPORT_ADD', kind: 'AUTO', signature: 's1', resolvedCode: 'import java.util.List;' },
      { type: 'STRUCTURAL_CHANGE', kind: 'MANUAL', signature: 's2', resolvedCode: MANUAL_MARKER },
      { type: 'API_INCOMPATIBILITY', kind: 'MANUAL', signature: 's3', resolvedCode: '' },
    ]),
  ])

  assert.equal(accepted.length, 1, 'only the resolution that HAS an answer')
  assert.equal(accepted[0].resolvedCode, 'import java.util.List;')
  assert.match(accepted[0].explanation, /AUTO/)
})

test('a decision made by hand survives "Apply all resolved"', () => {
  const mine = {
    filePath: 'A.java',
    resolution: { type: 'IMPORT_ADD', kind: 'AUTO', signature: 's1', resolvedCode: 'import a;' },
    resolvedCode: 'import a; // edited by hand',
    explanation: 'reviewer chose the recommended fix path',
  }
  const bulk = acceptAllResolved([
    fileWithResolutions('A.java', [
      { type: 'IMPORT_ADD', kind: 'AUTO', signature: 's1', resolvedCode: 'import a;' },
      { type: 'COMMENT_ADD', kind: 'AUTO', signature: 's2', resolvedCode: '// b' },
    ]),
  ])

  const merged = mergeAccepted([mine], bulk)

  assert.equal(merged.length, 2, 'the bulk action adds, it does not replace')
  assert.equal(
    merged.find((entry) => entry.resolution.signature === 's1').resolvedCode,
    'import a; // edited by hand',
    'the more specific, hand-made decision must win',
  )
  assert.equal(merged.find((entry) => entry.resolution.signature === 's2').resolvedCode, '// b')
  const keys = merged.map((entry) => decisionKey(entry.filePath, entry.resolution))
  assert.equal(new Set(keys).size, keys.length, 'one decision per conflict, never two')
})

test('a decision is keyed on the CONFLICT, not on a replayed resolution', () => {
  // The replay that fooled the real run: the resolution holds the recorded decision's sides, while the conflict
  // holds its own. Keying on the resolution named a signature the incoming conflict did not have, so two decision
  // files existed for one block and the replay kept using the older one.
  const conflict = {
    type: 'COMMENT_ADD',
    description: 'Both branches added comments',
    signature: 'comment_add-1c2f',
    sides: { base: 'base', branch1: 'branch one', branch2: 'branch two' },
  }
  const replayed = {
    type: 'COMMENT_ADD',
    kind: 'DEFERRED',
    strategy: 'STICKY_REPLAY',
    signature: 'comment_add-6e34',
    resolvedCode: 'the recorded answer',
    sides: { base: 'base', branch1: 'the recorded answer', branch2: 'the recorded answer' },
  }

  const decision = buildDecisions({
    branchName: 'feature',
    accepted: [
      {
        filePath: 'PaymentProcessor.java',
        resolution: replayed,
        conflict,
        resolvedCode: 'branch one',
        explanation: 'reviewer took branch one',
      },
    ],
  }).decisions[0]

  assert.equal(decision.signature, 'comment_add-1c2f', "the key the store holds decisions under is the conflict's")
  assert.equal(decision.branch1, 'branch one', "and the sides the recorder hashes are the conflict's too")
  assert.equal(decision.branch2, 'branch two')
  assert.equal(decision.description, 'Both branches added comments')
  assert.equal(decision.resolvedCode, 'branch one', "the accepted code is still the reviewer's choice")

  // A replayed resolution and the raw conflict it answers are ONE decision, not two.
  assert.equal(
    decisionKey('PaymentProcessor.java', replayed, conflict),
    decisionKey('PaymentProcessor.java', { signature: 'comment_add-1c2f' }, conflict),
  )
  // Without the conflict it falls back to the resolution - exactly the different key that caused the bug.
  assert.notEqual(
    decisionKey('PaymentProcessor.java', replayed, conflict),
    decisionKey('PaymentProcessor.java', replayed),
  )
})

test('acceptAllResolved pairs each resolution with its conflict', () => {
  const accepted = acceptAllResolved([
    {
      filePath: 'A.java',
      conflicts: [
        { type: 'IMPORT_ADD', signature: 'import_add-aaaa', sides: { base: 'b', branch1: 'one', branch2: 'two' } },
        {
          type: 'STRUCTURAL_CHANGE',
          signature: 'structural_change-bbbb',
          sides: { base: 'b', branch1: 'x', branch2: 'y' },
        },
      ],
      resolutions: boundResolutions([
        { type: 'IMPORT_ADD', kind: 'AUTO', signature: 'import_add-aaaa', resolvedCode: 'import a;' },
        {
          type: 'STRUCTURAL_CHANGE',
          kind: 'MANUAL',
          signature: 'structural_change-bbbb',
          resolvedCode: MANUAL_MARKER,
        },
      ]),
    },
  ])

  assert.equal(accepted.length, 1, 'only the resolution with an answer')
  assert.equal(accepted[0].conflict.signature, 'import_add-aaaa', 'paired with the conflict it answers')
  assert.equal(accepted[0].conflict.sides.branch1, 'one')
})

test('a fix path that carries code prefills the choice that applies it', () => {
  // How a proposal reaches the editor (plan step 4.4): the fix path carries the code, so accepting it is a
  // decision rather than a transcription. The fix paths that only describe a direction carry none.
  const resolution = {
    fixPaths: [
      { description: 'Take branch 1', options: ['apply branch 1'] },
      {
        description: 'Use the proposed answer',
        options: ['Accept the proposed answer'],
        suggestedCode: 'void renamed() {\n}',
      },
    ],
  }

  assert.equal(codeForOption(resolution, 'Accept the proposed answer'), 'void renamed() {\n}')
  assert.equal(codeForOption(resolution, 'apply branch 1'), '')
  assert.equal(codeForOption(resolution, 'not an option'), '')
  assert.equal(codeForOption({}, 'anything'), '')
})

test('a fix path option code prefills the editor even with no proposal on the path', () => {
  // A3: "Apply branch 1" is branch 1's text, "Keep the union of members" is the deduplicated union —
  // derivable on a MANUAL resolution that carries no suggestedCode at all. Before optionCodes these
  // options prefilled nothing and the reviewer copied a side out of a <pre> block by hand.
  const resolution = {
    kind: 'MANUAL',
    fixPaths: [
      {
        description: 'Take one side\'s structure as-is',
        options: ['Apply branch 1', 'Apply branch 2'],
        optionCodes: { 'Apply branch 1': 'ours\n', 'Apply branch 2': 'theirs\n' },
      },
      {
        description: 'Combine both structures',
        options: ['Merge member by member', 'Keep the union of members'],
        optionCodes: { 'Keep the union of members': 'ours\ntheirs-extra\n' },
      },
    ],
  }

  assert.equal(codeForOption(resolution, 'Apply branch 1'), 'ours\n')
  assert.equal(codeForOption(resolution, 'Apply branch 2'), 'theirs\n')
  assert.equal(codeForOption(resolution, 'Keep the union of members'), 'ours\ntheirs-extra\n')
  // An option whose answer the reviewer writes carries no entry — '' says so honestly.
  assert.equal(codeForOption(resolution, 'Merge member by member'), '')
  // A path with neither option codes nor a suggestion still prefills nothing.
  assert.equal(codeForOption({ fixPaths: [{ options: ['Rewrite'] }] }, 'Rewrite'), '')
})

/** A resolution carrying a suggestion, shaped the way step 4.15's report writes one. */
const suggested = {
  type: 'METHOD_BODY_CHANGE',
  kind: 'SUGGESTION',
  signature: 'method_body_change-def456',
  // Empty on purpose: the text lives in the suggestion, so a field other code reads as "the applicable answer"
  // cannot hold code the tool is forbidden to apply.
  resolvedCode: '',
  sides: { base: 'run();', branch1: 'audit();', branch2: 'charge();' },
  suggestion: {
    code: 'audit();\ncharge();',
    explanation: 'The two statements do not interact, so both can run.',
    provenance: 'MethodBodyChange',
    analysisLevel: 'TEXT_LOCAL',
    confidence: 'PLAUSIBLE',
    verification: 'PASSED',
    verificationDetail: '',
    warnings: [],
  },
}

test('a suggestion is an answer offered, and bulk accept never takes one', () => {
  // The negative half is the assertion that matters: "apply all resolved" applies AUTO resolutions only, because
  // accepting a suggestion is a judgement about code a person has read (SUGGESTIONS.md § 5 rule 1).
  assert.ok(!isBulkAcceptable(suggested), 'a suggestion is never bulk-accepted')
  assert.ok(isBulkAcceptable({ kind: 'AUTO', resolvedCode: 'import a;' }), 'an AUTO answer still is')
  assert.ok(
    !isBulkAcceptable({ kind: 'REVIEW', resolvedCode: 'import a;' }),
    'and a REVIEW is the tool asking for a nod, not answering',
  )

  const accepted = acceptAllResolved([
    fileWithResolutions('A.java', [
      { type: 'IMPORT_ADD', kind: 'AUTO', signature: 's1', resolvedCode: 'import a;' },
      suggested,
    ]),
  ])

  assert.equal(accepted.length, 1, 'bulk accept takes the automatic answer and skips the suggestion')
  assert.equal(accepted[0].resolvedCode, 'import a;')
})

test('the proposed result is the suggestion, and the page can read its basis', () => {
  assert.equal(proposedCodeFor(suggested), 'audit();\ncharge();')
  assert.equal(proposedCodeFor({ resolvedCode: 'plain' }), 'plain', 'and falls back to the resolution')
  assert.equal(proposedCodeFor({}), '')
  assert.equal(suggestionOf(suggested).provenance, 'MethodBodyChange')
  assert.equal(suggestionOf({}), null)
  assert.equal(suggestionOf(null), null)
})

test('the manual marker never prefills the editor (U2)', () => {
  // The engine's manual marker is the ABSENCE of an answer. It used to prefill the manual card's
  // editor, so a reviewer who pressed Accept exported "<<< MERGE-JAVA: MANUAL RESOLUTION
  // REQUIRED >>>" as the resolution (observed 2026-12-24, real merge). The editor must be empty
  // and the accept refused instead.
  const manual = {
    kind: 'MANUAL',
    resolvedCode: '<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>',
  }
  assert.equal(proposedCodeFor(manual), '', 'the marker is not an answer')
  assert.equal(isResolved(manual), false, 'and isResolved agrees')
  // A marker buried inside real code is still the absence of a decision — the page's accept guard
  // reads the same rule (index.jsx refuses any code containing it).
  assert.equal(proposedCodeFor({ resolvedCode: 'int x = 1;\n<<< MERGE-JAVA: MANUAL RESOLUTION REQUIRED >>>' }), '')
})

test('cross-block effects ride with the decision the reviewer accepted', () => {
  // A renumbered role sequence targets its sibling count block; the effect is what the reviewer
  // accepted alongside the code, so it travels with the decision and the replay re-values the
  // sibling when the carrying decision is applied (ResolutionEffect on the Java side).
  const effects = [
    { target: 'TaskRole', description: 'RIGHT_DELTA ordinal 67 -> 66', newCode: null, targetRegion: null },
    { target: 'TaskRole', description: 'COUNT = 67', newCode: 'private static final int COUNT = 67;', targetRegion: { startLine: 3, endLine: 3 } },
  ]
  const roleResolution = {
    type: 'CONSTANT_ADD',
    kind: 'REVIEW',
    signature: 'constant_add-coupled',
    resolvedCode: 'static final int COUNT = 67;',
    sides: { base: 'int COUNT = 60;', branch1: 'int COUNT = 76;', branch2: 'int COUNT = 69;' },
    effects,
  }
  const conflict = { type: 'CONSTANT_ADD', signature: 'constant_add-coupled', sides: roleResolution.sides }

  const decision = decisionFor('TaskRole.java', roleResolution, { resolvedCode: 'static final int COUNT = 67;' }, conflict)

  assert.equal(decision.effects.length, 2)
  assert.equal(decision.effects[1].newCode, 'private static final int COUNT = 67;')
  assert.equal(decision.effects[1].targetRegion.endLine, 3)
  // A resolution with no effects carries an empty list, not undefined — the recorder reads a list.
  const plain = decisionFor('A.java', { type: 'X', signature: 'x-1' }, { resolvedCode: 'a;' }, { signature: 'x-1', sides: {} })
  assert.deepEqual(plain.effects, [])
})

test('an accepted-but-edited decision drops the effects it can no longer carry', () => {
  // The effect was computed from the answer the tool offered. A reviewer who edits that answer has
  // no offered answer left for the effect to ride on, so the export carries no effects and the block
  // an effect names stays the reviewer's to decide. Mirrors MergeFileTool.appliedAnswerIsTheComputedOne.
  const effects = [
    { target: 'TaskRole', description: 'COUNT = 67', newCode: 'private static final int COUNT = 67;', targetRegion: { startLine: 3, endLine: 3 } },
  ]
  const roleResolution = {
    type: 'CONSTANT_ADD',
    kind: 'REVIEW',
    signature: 'constant_add-coupled',
    resolvedCode: 'static final int COUNT = 67;',
    sides: { base: 'int COUNT = 60;', branch1: 'int COUNT = 76;', branch2: 'int COUNT = 69;' },
    effects,
  }
  const conflict = { type: 'CONSTANT_ADD', signature: 'constant_add-coupled', sides: roleResolution.sides }

  const edited = decisionFor('TaskRole.java', roleResolution, { resolvedCode: 'static final int COUNT = 80;' }, conflict)
  assert.deepEqual(edited.effects, [], 'the edit died with the offered answer the effect rode on')

  // A suggestion's offered code is the suggestion, not the empty resolvedCode.
  const suggested = {
    type: 'CONSTANT_ADD',
    kind: 'SUGGESTION',
    signature: 'constant_add-suggested',
    resolvedCode: '',
    sides: roleResolution.sides,
    suggestion: { code: 'static final int COUNT = 67;' },
    effects,
  }
  const suggestedConflict = { type: 'CONSTANT_ADD', signature: 'constant_add-suggested', sides: roleResolution.sides }
  const acceptedSuggestion = decisionFor('TaskRole.java', suggested, { resolvedCode: 'static final int COUNT = 67;' }, suggestedConflict)
  assert.equal(acceptedSuggestion.effects.length, 1, 'accepting the offered suggestion keeps its effect')
  const editedSuggestion = decisionFor('TaskRole.java', suggested, { resolvedCode: 'static final int COUNT = 80;' }, suggestedConflict)
  assert.deepEqual(editedSuggestion.effects, [], 'editing the suggestion drops it')
})

test('a fix path is labelled with the provenance of the answer it carries, matched by code', () => {
  // Observed on a real merge (2026-12-28, SampleService): the resolver's merge and the repository's
  // structure-script proposal are two channel entries, and the fix path carrying the script's code
  // read as if it offered the resolver's. The code is the identity of the proposal, so matching it
  // is what keeps the two computed answers from being conflated in the option list.
  const twoAnswers = {
    type: 'CONSTANT_ADD',
    kind: 'SUGGESTION',
    signature: 'constant_add-coupled',
    resolvedCode: '',
    sides: { base: 'b', branch1: 'o', branch2: 't' },
    suggestion: { code: 'resolver-merge', provenance: 'ConstantAdd', verification: 'PASSED' },
    suggestions: [
      { code: 'resolver-merge', provenance: 'ConstantAdd', verification: 'PASSED' },
      { code: 'script-merge', provenance: 'proposer', verification: 'PASSED' },
    ],
    fixPaths: [
      { options: ['Accept the proposed answer'], suggestedCode: 'script-merge', description: 'Use the proposed answer' },
      { options: ['Keep both'], description: 'Resolve constants defined differently on each branch' },
    ],
  }
  const scriptPath = twoAnswers.fixPaths[0]
  const structuralPath = twoAnswers.fixPaths[1]
  assert.equal(proposalProvenanceFor(twoAnswers, scriptPath), 'proposer',
    'the path carrying the script code says the script, not the resolver')
  assert.equal(proposalProvenanceFor(twoAnswers, { options: ['x'], suggestedCode: 'resolver-merge' }), 'ConstantAdd')
  assert.equal(proposalProvenanceFor(twoAnswers, structuralPath), null,
    'a path carrying no proposal has no provenance to name')
})

test('a computed answer is the solution the card recommends', () => {
  // The page builds its option list around this: with a suggestion the computed answer is the
  // first, default, recommended option and the structural paths are labelled worse beside it.
  // Without one (a manual resolution, an applied automatic one) there is nothing to recommend.
  assert.ok(hasProposedAnswer({ suggestion: { code: 'a;', provenance: 'ConstantAdd' } }))
  assert.ok(!hasProposedAnswer({ suggestion: { code: '   ', provenance: 'ConstantAdd' } }),
    'a blank answer is not a solution')
  assert.ok(!hasProposedAnswer({ suggestion: null }), 'no channel entry, nothing to recommend')
  assert.ok(!hasProposedAnswer({}), 'and no suggestion at all')
})
