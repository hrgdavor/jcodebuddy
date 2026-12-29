/**
 * Browser-side client for the review server's optional OpenAI-compatible agent bridge.
 *
 * The page never sees an API key and never calls a model endpoint directly. It posts one
 * explicit conflict request to `serve.js`, which owns the configured endpoint. The answer is
 * advice shown on the card; loading it into the result editor is another explicit click and
 * accepting it is still the normal reviewer decision. Nothing in this module changes a
 * branch or a decision.
 */

export const AGENT_ENDPOINT = '/api/agent'

const textOf = (value) => (typeof value === 'string' ? value : '')

function regionOf(value) {
  if (!value || typeof value !== 'object') return null
  const startLine = Number(value.startLine)
  const endLine = Number(value.endLine)
  return Number.isFinite(startLine) && Number.isFinite(endLine)
    ? { startLine, endLine }
    : null
}

/**
 * Build the small, explicit payload the server sends to the configured model endpoint.
 * It includes the three conflict sides and enough resolution metadata to judge a proposal;
 * it deliberately excludes the report, credentials, file system paths beyond `filePath`,
 * and every `optionCodes` payload.
 */
export function buildAgentPayload({
  mode,
  strategy = 'single-shot',
  filePath,
  resolution,
  conflict,
  currentCode,
}) {
  if (mode !== 'propose' && mode !== 'verify') {
    throw new TypeError(`unknown agent mode: ${mode}`)
  }
  if (strategy !== 'single-shot' && strategy !== 'multi-turn') {
    throw new TypeError(`unknown agent strategy: ${strategy}`)
  }
  const sides = conflict?.sides ?? resolution?.sides ?? {}
  const suggestion = resolution?.suggestion && typeof resolution.suggestion === 'object'
    ? {
      provenance: textOf(resolution.suggestion.provenance),
      confidence: textOf(resolution.suggestion.confidence),
      verification: textOf(resolution.suggestion.verification),
      verificationDetail: textOf(resolution.suggestion.verificationDetail),
      explanation: textOf(resolution.suggestion.explanation),
    }
    : null
  const fixPaths = (resolution?.fixPaths ?? []).slice(0, 20).map((fixPath) => ({
    description: textOf(fixPath.description),
    options: Array.isArray(fixPath.options)
      ? fixPath.options.filter((option) => typeof option === 'string').slice(0, 40)
      : [],
    recommended: typeof fixPath.recommended === 'string' ? fixPath.recommended : null,
    justification: textOf(fixPath.justification),
    impact: textOf(fixPath.impact),
  }))
  const payload = {
    mode,
    strategy,
    filePath: textOf(filePath),
    conflict: {
      type: textOf(conflict?.type ?? resolution?.type),
      description: textOf(conflict?.description),
      shape: textOf(conflict?.shape),
      region: regionOf(conflict?.region ?? resolution?.region),
    },
    resolution: {
      kind: textOf(resolution?.kind),
      strategy: textOf(resolution?.strategy),
      verification: textOf(resolution?.verification),
      explanation: textOf(resolution?.explanation),
      fixPaths,
      existingSuggestion: suggestion,
    },
    sides: {
      base: textOf(sides.base),
      branch1: textOf(sides.branch1),
      branch2: textOf(sides.branch2),
    },
  }
  if (mode === 'verify') payload.currentCode = textOf(currentCode)
  return payload
}

/** One follow-up turn over an existing multi-turn conversation. The history contains no secrets. */
export function buildFollowUpPayload(conversation, followUp) {
  if (!Array.isArray(conversation) || !conversation.length) {
    throw new TypeError('a follow-up needs an existing multi-turn conversation')
  }
  const question = textOf(followUp).trim()
  if (!question) throw new TypeError('the follow-up question is empty')
  return {
    kind: 'follow-up',
    conversation: conversation.map(({ role, content }) => ({ role, content })),
    followUp: question,
  }
}

/**
 * Post one explicit request to the review server. As with the other served-only actions, a
 * `file://` page says there is no server and never attempts a network request.
 */
export async function askAgent(payload, {
  location = globalThis.location,
  fetchImpl = globalThis.fetch,
} = {}) {
  const served = location?.protocol === 'http:' || location?.protocol === 'https:'
  if (!served) {
    return { ok: false, detail: 'the page is a file: there is no review server to ask for an agent proposal' }
  }
  try {
    const response = await fetchImpl(AGENT_ENDPOINT, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(payload),
    })
    const raw = await response.text()
    let body = null
    try {
      body = JSON.parse(raw)
    } catch {
      // The failure below reports the status and raw response instead of pretending it was JSON.
    }
    if (response.ok && body?.ok && body.answer) {
      return {
        ok: true,
        answer: { ...body.answer, ...(body.model ? { model: body.model } : {}) },
        ...(body.conversation ? { conversation: body.conversation } : {}),
        ...(body.context ? { context: body.context } : {}),
      }
    }
    const detail = body?.detail || raw.trim() || `the server returned HTTP ${response.status}`
    return { ok: false, detail: `the agent request was refused (HTTP ${response.status}): ${detail}` }
  } catch (failure) {
    return { ok: false, detail: `could not reach the review server (${failure.message})` }
  }
}

const VERDICT_LABEL = {
  propose: 'proposed a resolution',
  decline: 'declined to propose a resolution',
  supports: 'supports the current code',
  concerns: 'has concerns about the current code',
  uncertain: 'is uncertain about the current code',
}

/** The plain-text summary shown on the card. Model text is displayed as text, never as HTML. */
export function formatAgentAnswer(answer) {
  if (!answer || typeof answer !== 'object') return ''
  const lines = []
  const confidence = textOf(answer.confidence) || 'unknown'
  const verdict = textOf(answer.verdict) || 'unknown'
  lines.push(`Agent ${VERDICT_LABEL[verdict] ?? verdict}`
    + ` — confidence ${confidence}${answer.model ? ` · model ${answer.model}` : ''}`)
  if (textOf(answer.explanation)) lines.push(answer.explanation)
  if (Array.isArray(answer.concerns) && answer.concerns.length) {
    lines.push('Concerns:')
    for (const concern of answer.concerns) lines.push(`• ${concern}`)
  }
  if (typeof answer.proposedCode === 'string' && answer.proposedCode.length) {
    lines.push(`Agent supplied ${answer.proposedCode.length} characters of proposed replacement code. `
      + 'Use “Load agent proposal into result” to inspect it in the editor; nothing is applied automatically.')
  }
  return lines.join('\n')
}

/** Render the readable part of a multi-turn history; the initial large JSON request is omitted. */
export function formatAgentTranscript(conversation) {
  if (!Array.isArray(conversation) || conversation.length <= 2) return ''
  const lines = []
  for (let index = 2; index < conversation.length; index++) {
    const message = conversation[index]
    if (message?.role === 'user') {
      lines.push(`Reviewer: ${textOf(message.content)}`)
    } else if (message?.role === 'assistant') {
      let reply = textOf(message.content)
      try {
        const parsed = JSON.parse(reply)
        reply = textOf(parsed.reply) || textOf(parsed.explanation) || reply
      } catch {
        // Keep the raw assistant text as the fallback.
      }
      lines.push(`Agent: ${reply}`)
    }
  }
  return lines.join('\n\n')
}
