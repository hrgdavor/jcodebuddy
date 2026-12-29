#!/usr/bin/env bun
/**
 * Browser-side agent bridge: payload shape, served-only POST and plain-text rendering.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  AGENT_ENDPOINT,
  askAgent,
  buildAgentPayload,
  buildFollowUpPayload,
  formatAgentAnswer,
  formatAgentTranscript,
} from '../src/agent.js'

const conflict = {
  type: 'STRUCTURAL_CHANGE',
  description: 'Both branches changed the same declaration',
  shape: 'CONFLICT',
  region: { startLine: 3, endLine: 7 },
  sides: { base: 'base text', branch1: 'ours text', branch2: 'theirs text' },
}
const fixPath = {
  description: 'Take one side',
  options: ['Apply branch 1', 'Apply branch 2'],
  recommended: 'Apply branch 1',
  justification: 'keeps branch 1',
  impact: 'drops branch 2',
  suggestedCode: 'HUGE OPTION CODE SHOULD NOT LEAVE THE PAGE',
  optionCodes: { 'Apply branch 1': 'HUGE OPTION CODE SHOULD NOT LEAVE THE PAGE' },
}
const manualResolution = {
  type: 'STRUCTURAL_CHANGE',
  kind: 'MANUAL',
  strategy: 'MANUAL',
  verification: 'NOT_RUN',
  explanation: 'a reviewer must choose',
  fixPaths: [fixPath],
}

test('buildAgentPayload sends sides and descriptive metadata but not option code blobs', () => {
  const payload = buildAgentPayload({
    mode: 'propose',
    filePath: 'src/A.java',
    resolution: manualResolution,
    conflict,
    currentCode: 'not sent in propose mode',
  })

  assert.equal(payload.mode, 'propose')
  assert.equal(payload.strategy, 'single-shot')
  assert.equal(payload.filePath, 'src/A.java')
  assert.deepEqual(payload.sides, conflict.sides)
  assert.equal(payload.conflict.description, conflict.description)
  assert.equal(payload.resolution.explanation, 'a reviewer must choose')
  assert.deepEqual(payload.resolution.fixPaths, [{
    description: fixPath.description,
    options: fixPath.options,
    recommended: fixPath.recommended,
    justification: fixPath.justification,
    impact: fixPath.impact,
  }])
  assert.equal('currentCode' in payload, false)
  assert.equal(JSON.stringify(payload).includes('HUGE OPTION CODE'), false)
})

test('verify payload carries currentCode and suggestion metadata but not suggestion code', () => {
  const resolution = {
    ...manualResolution,
    kind: 'SUGGESTION',
    suggestion: {
      code: 'a code blob that is already in the editor',
      provenance: 'MethodBodyChange',
      confidence: 'PLAUSIBLE',
      verification: 'FAILED',
      verificationDetail: 'did not compile',
      explanation: 'combined both bodies',
    },
  }
  const payload = buildAgentPayload({
    mode: 'verify',
    filePath: 'src/A.java',
    resolution,
    conflict,
    currentCode: 'reviewer-edited current result',
  })

  assert.equal(payload.mode, 'verify')
  assert.equal(payload.currentCode, 'reviewer-edited current result')
  assert.deepEqual(payload.resolution.existingSuggestion, {
    provenance: 'MethodBodyChange',
    confidence: 'PLAUSIBLE',
    verification: 'FAILED',
    verificationDetail: 'did not compile',
    explanation: 'combined both bodies',
  })
  assert.equal(JSON.stringify(payload).includes('a code blob that is already in the editor'), false)
})

test('buildAgentPayload rejects an unknown mode', () => {
  assert.throws(() => buildAgentPayload({ mode: 'apply', resolution: manualResolution, conflict }),
    /unknown agent mode/)
})

test('buildAgentPayload records the chosen multi-turn strategy', () => {
  const payload = buildAgentPayload({
    mode: 'propose',
    strategy: 'multi-turn',
    resolution: manualResolution,
    conflict,
  })
  assert.equal(payload.strategy, 'multi-turn')
  assert.throws(() => buildAgentPayload({
    mode: 'propose', strategy: 'continuous', resolution: manualResolution, conflict,
  }), /unknown agent strategy/)
})

test('buildFollowUpPayload copies only role/content history and a trimmed question', () => {
  const conversation = [
    { role: 'user', content: '{"mode":"propose"}' },
    { role: 'assistant', content: '{"verdict":"propose"}' },
  ]
  const payload = buildFollowUpPayload(conversation, '  Why both fields?  ')
  assert.equal(payload.kind, 'follow-up')
  assert.equal(payload.followUp, 'Why both fields?')
  assert.deepEqual(payload.conversation, conversation)
  assert.notEqual(payload.conversation, conversation)
  assert.throws(() => buildFollowUpPayload([], 'question'), /existing multi-turn/)
  assert.throws(() => buildFollowUpPayload(conversation, '   '), /question is empty/)
})

test('askAgent POSTs the payload to /api/agent and returns the included model label', async () => {
  const calls = []
  const payload = { mode: 'propose', sides: { base: 'a', branch1: 'b', branch2: 'c' } }
  const result = await askAgent(payload, {
    location: { protocol: 'http:' },
    fetchImpl: async (url, init) => {
      calls.push({ url, init })
      return {
        ok: true,
        status: 200,
        text: async () => JSON.stringify({
          ok: true,
          model: 'test-model',
          answer: { verdict: 'propose', proposedCode: 'resolved', explanation: 'why', concerns: [], confidence: 'high' },
        }),
      }
    },
  })

  assert.equal(result.ok, true)
  assert.equal(result.answer.proposedCode, 'resolved')
  assert.equal(result.answer.model, 'test-model')
  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, AGENT_ENDPOINT)
  assert.equal(calls[0].init.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].init.body), payload)
})

test('askAgent preserves multi-turn history and context usage from the server', async () => {
  const conversation = [
    { role: 'user', content: '{}' },
    { role: 'assistant', content: '{}' },
  ]
  const result = await askAgent({ kind: 'follow-up', conversation, followUp: 'why?' }, {
    location: { protocol: 'http:' },
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      text: async () => JSON.stringify({
        ok: true,
        model: 'm',
        answer: { kind: 'follow-up', reply: 'because', proposedCode: null, concerns: [], confidence: 'low' },
        conversation: [...conversation, { role: 'user', content: 'why?' }, { role: 'assistant', content: '{}' }],
        context: { estimatedInputTokens: 100, inputBudgetTokens: 117000, contextTokens: 120000, outputReserveTokens: 3000 },
      }),
    }),
  })
  assert.equal(result.ok, true)
  assert.equal(result.answer.reply, 'because')
  assert.equal(result.conversation.length, 4)
  assert.equal(result.context.inputBudgetTokens, 117000)
})

test('a file:// page never attempts to reach an agent endpoint', async () => {
  const result = await askAgent({ mode: 'propose' }, {
    location: { protocol: 'file:' },
    fetchImpl: () => {
      throw new Error('must not be called')
    },
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /no review server/)
})

test('a server-side refusal is reported with its actionable detail', async () => {
  const result = await askAgent({ mode: 'propose' }, {
    location: { protocol: 'http:' },
    fetchImpl: async () => ({
      ok: false,
      status: 503,
      text: async () => JSON.stringify({ ok: false, error: 'agent-not-configured', detail: 'set the environment first' }),
    }),
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /HTTP 503/)
  assert.match(result.detail, /set the environment first/)
})

test('formatAgentAnswer gives a plain-text verdict summary, concerns and a load hint', () => {
  const answer = {
    verdict: 'concerns',
    explanation: 'The result drops branch 2',
    concerns: ['missing import', 'unused variable'],
    proposedCode: 'class A {}',
    confidence: 'medium',
    model: 'm',
  }
  const text = formatAgentAnswer(answer)

  assert.match(text, /has concerns about the current code/)
  assert.match(text, /confidence medium/)
  assert.match(text, /The result drops branch 2/)
  assert.match(text, /• missing import/)
  assert.ok(text.includes(`${answer.proposedCode.length} characters of proposed replacement code`))
  assert.match(text, /nothing is applied automatically/)
  assert.equal(formatAgentAnswer(null), '')
})

test('formatAgentTranscript skips the large initial prompt and renders follow-up turns', () => {
  const conversation = [
    { role: 'user', content: '{"huge":"initial request"}' },
    { role: 'assistant', content: '{"verdict":"propose"}' },
    { role: 'user', content: 'Why both fields?' },
    { role: 'assistant', content: JSON.stringify({ reply: 'They are independent.' }) },
  ]
  const text = formatAgentTranscript(conversation)
  assert.match(text, /Reviewer: Why both fields\?/)
  assert.match(text, /Agent: They are independent\./)
  assert.equal(text.includes('initial request'), false)
  assert.equal(formatAgentTranscript(conversation.slice(0, 2)), '')
})

test('AGENT_ENDPOINT matches the constant serve.js declares', () => {
  const serve = readFileSync(new URL('./serve.js', import.meta.url), 'utf8')
  const declared = serve.match(/const AGENT_ENDPOINT = '([^']+)'/)
  assert.ok(declared, 'serve.js must declare the agent endpoint for this test to compare')
  assert.equal(declared[1], AGENT_ENDPOINT)
})
