import { askAgent, buildAgentPayload, buildFollowUpPayload, formatAgentAnswer, formatAgentTranscript } from '../agent.js'
import { MANUAL_MARKER } from '../decisions.js'
import { getBlockCode, setBlockCode } from '../codeEditor.js'
import { clearBlocked, setUi, uiOf } from '../store.js'

/**
 * Explicit, served-only agent controls for one conflict. The button posts the three sides and
 * resolution metadata to the review server, which owns the optional OpenAI-compatible
 * endpoint. The answer is rendered as plain text advice; loading its proposed code into the
 * result editor is a separate click and accepting it is still the ordinary human decision.
 *
 * State lives in `cardUi` (store.js) by `stateKey` so a rebuild preserves an answer, and every DOM
 * write is imperative for the subscription-leak reason explained at `cardUi` there.
 */
export function AgentActions(props) {
  const { stateKey, filePath, resolution, conflict, codeOf } = props
  const refs = {
    busy: false,
    status: null,
    answer: null,
    load: null,
    propose: null,
    verify: null,
    strategy: null,
    followUpBox: null,
    followUpInput: null,
    followUpButton: null,
    conversation: null,
  }
  const strategyOf = () => refs.strategy?.value
    ?? uiOf(stateKey, 'agentStrategy', 'single-shot')
  const paintStatus = () => {
    if (!refs.status) return
    refs.status.textContent = uiOf(stateKey, 'agentStatus', '')
    refs.status.dataset.tone = uiOf(stateKey, 'agentTone', '')
  }
  const paintAnswer = () => {
    const answer = uiOf(stateKey, 'agentAnswer', null)
    if (refs.answer) refs.answer.textContent = answer ? formatAgentAnswer(answer) : ''
    if (refs.load) refs.load.disabled = !answer?.proposedCode
  }
  const paintConversation = () => {
    const conversation = uiOf(stateKey, 'agentConversation', [])
    if (refs.conversation) refs.conversation.textContent = formatAgentTranscript(conversation)
    const ready = strategyOf() === 'multi-turn' && conversation.length >= 2
    if (refs.followUpBox) refs.followUpBox.style.display = ready ? '' : 'none'
    if (refs.followUpButton) refs.followUpButton.disabled = !ready || refs.busy
  }
  const paint = () => {
    paintStatus()
    paintAnswer()
    paintConversation()
  }
  const setStatus = (text, tone = '') => {
    setUi(stateKey, 'agentStatus', text)
    setUi(stateKey, 'agentTone', tone)
    paintStatus()
  }
  const setButtonsBusy = (busy) => {
    refs.busy = busy
    if (refs.propose) refs.propose.disabled = busy
    if (refs.verify) refs.verify.disabled = busy
    if (refs.strategy) refs.strategy.disabled = busy
    paintConversation()
  }
  const request = async (mode) => {
    if (refs.busy) return
    const strategy = strategyOf()
    const currentCode = getBlockCode(stateKey) ?? codeOf()
    if (mode === 'verify' && (!currentCode.trim() || currentCode.includes(MANUAL_MARKER))) {
      setStatus('there is no proposed result to verify yet — ask the agent to propose first, '
        + 'or write the result in the editor.', 'error')
      return
    }
    setButtonsBusy(true)
    setStatus(mode === 'propose'
      ? 'asking the configured agent for a proposal…'
      : 'asking the configured agent to verify the current result…', 'busy')
    let result
    try {
      result = await askAgent(buildAgentPayload({
        mode,
        strategy,
        filePath,
        resolution,
        conflict,
        currentCode: mode === 'verify' ? currentCode : undefined,
      }))
    } finally {
      setButtonsBusy(false)
    }
    if (!result.ok) {
      setStatus(result.detail, 'error')
      return
    }
    setUi(stateKey, 'agentAnswer', result.answer)
    setUi(stateKey, 'agentConversation', result.conversation ?? [])
    setUi(stateKey, 'agentLoaded', false)
    const usage = result.context
      ? ` · estimated input ${result.context.estimatedInputTokens}/${result.context.inputBudgetTokens} tokens`
      : ''
    setStatus(`agent answer received${usage} — advisory only; nothing was changed or accepted.`, 'done')
    paint()
  }
  const followUp = async () => {
    if (refs.busy) return
    const conversation = uiOf(stateKey, 'agentConversation', [])
    if (!conversation.length) {
      setStatus('ask a multi-turn question first; there is no conversation to continue yet.', 'error')
      return
    }
    const question = (refs.followUpInput?.value ?? '').trim()
    if (!question) {
      setStatus('type a follow-up question first.', 'error')
      return
    }
    setButtonsBusy(true)
    setStatus('asking the configured agent a follow-up…', 'busy')
    let result
    try {
      result = await askAgent(buildFollowUpPayload(conversation, question))
    } finally {
      setButtonsBusy(false)
    }
    if (!result.ok) {
      setStatus(result.detail, 'error')
      return
    }
    setUi(stateKey, 'agentConversation', result.conversation ?? conversation)
    const previous = uiOf(stateKey, 'agentAnswer', null)
    if (previous && result.answer?.proposedCode) {
      setUi(stateKey, 'agentAnswer', { ...previous, proposedCode: result.answer.proposedCode })
    }
    if (refs.followUpInput) refs.followUpInput.value = ''
    const usage = result.context
      ? ` · estimated input ${result.context.estimatedInputTokens}/${result.context.inputBudgetTokens} tokens`
      : ''
    setStatus(`follow-up answer received${usage} — still advisory only; nothing was applied.`, 'done')
    paint()
  }
  const resetConversation = () => {
    setUi(stateKey, 'agentConversation', [])
    if (refs.followUpInput) refs.followUpInput.value = ''
    setStatus('multi-turn conversation cleared — the next request starts a new agent context.', 'done')
    paint()
  }
  const load = () => {
    const answer = uiOf(stateKey, 'agentAnswer', null)
    if (!answer?.proposedCode) {
      setStatus('there is no agent-proposed code to load yet.', 'error')
      return
    }
    setUi(stateKey, 'code', answer.proposedCode)
    setBlockCode(stateKey, answer.proposedCode)
    setUi(stateKey, 'agentLoaded', true)
    clearBlocked(stateKey)
    setStatus('agent proposal loaded into the result editor — review it, then press Accept '
      + 'only if you agree. Nothing was applied automatically.', 'done')
    paint()
  }
  return (
    // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a prop
    // and puts it on its own root; `?? true` keeps an unconditional use visible.
    <div class="agentactions" x-if={props['x-if'] ?? true}>
      <div class="agentbuttons">
        <label class="agentstrategy">
          context
          <select
            onchange={(event) => {
              setUi(stateKey, 'agentStrategy', event.target.value)
              paintConversation()
            }}
            oncreate={(el) => {
              refs.strategy = el
              el.value = uiOf(stateKey, 'agentStrategy', 'single-shot')
            }}
          >
            <option value="single-shot">single shot</option>
            <option value="multi-turn">multi-turn</option>
          </select>
        </label>
        <button
          type="button"
          onclick={() => request('propose')}
          oncreate={(el) => {
            refs.propose = el
          }}
        >
          Ask agent to propose
        </button>
        <button
          type="button"
          onclick={() => request('verify')}
          oncreate={(el) => {
            refs.verify = el
          }}
        >
          Verify current code with agent
        </button>
        <button
          type="button"
          onclick={load}
          oncreate={(el) => {
            refs.load = el
            paintAnswer()
          }}
        >
          Load agent proposal into result
        </button>
      </div>
      <div
        class="agentfollowup"
        style="display:none"
        oncreate={(el) => {
          refs.followUpBox = el
          paintConversation()
        }}
      >
        <input
          type="text"
          placeholder="Ask a follow-up about this conflict…"
          oncreate={(el) => {
            refs.followUpInput = el
          }}
        />
        <button
          type="button"
          onclick={followUp}
          oncreate={(el) => {
            refs.followUpButton = el
            paintConversation()
          }}
        >
          Follow up
        </button>
        <button type="button" onclick={resetConversation}>Reset conversation</button>
      </div>
      <div
        class="note agentconversation"
        oncreate={(el) => {
          refs.conversation = el
          paintConversation()
        }}
      />
      <div
        class="note agentstatus"
        oncreate={(el) => {
          refs.status = el
          paintStatus()
        }}
      />
      <div
        class="note agentanswer"
        oncreate={(el) => {
          refs.answer = el
          paintAnswer()
        }}
      />
      <div class="note agenthint">
        Optional OpenAI-compatible agent: sends base, branch 1, branch 2 and the current result
        to the endpoint configured on the review server. Single shot is simplest; multi-turn keeps
        the conversation for follow-ups. Oversized input is refused against the server's context
        budget. It is advice only — merge-java does not verify or accept it automatically.
      </div>
    </div>
  )
}
