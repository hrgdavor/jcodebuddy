# A proposer behind the gate (plan step 4.4)

A conflict this module refuses to decide can be handed to somebody else — a model, a script, a person with a hunch —
whose answer appears as **one more fix path**. It is never the resolution, so it reaches a file only through the same
human decision every other fix path needs.

The boundary is [`DESIGN_NEVER_AUTO_RESOLVED.md`](../DESIGN_NEVER_AUTO_RESOLVED.md): structural, API and
overlapping-body conflicts are **substitutive** — resolving one discards somebody's intention or invents a third that
neither author wrote — so the decision belongs to a person. A proposer exists to inform that decision, not to take it.

## The shape

```java
@FunctionalInterface
public interface ConflictProposer {
    Optional<Proposal> propose(Conflict conflict);
    record Proposal(String resolvedCode, String explanation) { }
}
```

Wired in, optionally, where a resolver is built:

```java
MergeConflictResolver resolver = new MergeConflictResolver.Builder()
    .setBranchName("feature")
    .setHistoryPath(history)
    .setTypeContext(TypeContext.withRuntimeClasspath(sourceRoot))
    .setProposer(myProposer)                 // omit it and nothing changes
    .build();
```

## What happens to an answer

For every conflict the resolver escalates — a conflict no resolver claimed, and one a resolver escalated
(`STRUCTURAL_CHANGE` and `API_INCOMPATIBILITY` always do) — the proposal is:

1. **verified as if it were an automatic answer.** `ResolutionVerifier` only verifies automatic resolutions, because
   review, manual and replayed ones are already in front of a human; a proposal is therefore put through the gate in
   that form and the verdict is read back. This is the same gate every automatic answer passes, not a second one.
2. **attached as a fix path, and nowhere else.** The code path that attaches it cannot reach the resolution, so
   "cannot bypass the gate" is structural rather than a promise — and a test asserts exactly that
   (`ProposerBehindTheGateTest`).
3. **labelled with what the gate said.** A refused proposal is still shown — a reviewer may want to see what was
   suggested and why it was refused — but its description says it was refused and its impact begins `NOT verified`.
   Accepting a refused proposal stays possible *because* a human read it; it is never applied on its own.

A proposer that throws does not disturb the escalation: the fix path says the proposer failed and what it said. An
advisor's failure must not change a decision.

Automatic and already-replayed resolutions are never handed to a proposer — there is nothing to advise about.

## Plugging in a real endpoint

The Java `ConflictProposer` seam itself still accepts any implementation; the JDK's own client is enough for a
caller-supplied proposer, and the shape is the obvious one:

```java
ConflictProposer http = conflict -> {
    String body = """
        {"model": "...", "input": {"base": %s, "ours": %s, "theirs": %s}}"""
        .formatted(json(conflict.getBaseCode()), json(conflict.getBranch1Code()),
            json(conflict.getBranch2Code()));
    HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
        .timeout(Duration.ofSeconds(20))
        .header("content-type", "application/json")
        .header("authorization", "Bearer " + token)     // from the environment, never from this file
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .build();
    try (HttpClient client = HttpClient.newHttpClient()) {
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return parseProposal(response.body());            // Optional.empty() when it declines to answer
    } catch (IOException | InterruptedException failure) {
        throw new IllegalStateException("proposer endpoint failed", failure);   // the resolver reports it
    }
};
```

**Two things to decide before pointing this at a model.** The code under conflict is sent *to that endpoint* — a data
disclosure decision about somebody's source, not a technical detail. And a proposal is untrusted text that will be
shown to a reviewer and copied into a file only by them; treat it as advice from a stranger, which is what the gate
and the fix-path boundary are for.

## Live review page: optional OpenAI-compatible agent bridge

The served review page has an optional, explicit agent path for conflicts with no answer or with a proposal that
needs a second look. It is separate from the Java `ConflictProposer` seam above and uses the same safety shape:
advice only, never a decision.

Configure the review server through environment variables — no credential belongs in a file or in the page:

| Variable                            | Meaning                                                                                       |
| ----------------------------------- | --------------------------------------------------------------------------------------------- |
| `MERGE_AGENT_BASE_URL`              | OpenAI-compatible base URL, e.g. `http://localhost:11434/v1`; `/chat/completions` is appended |
| `MERGE_AGENT_MODEL`                 | model name sent in the Chat Completions body                                                  |
| `MERGE_AGENT_API_KEY`               | optional bearer token; omit for local endpoints                                               |
| `MERGE_AGENT_ENDPOINT`              | optional full `/chat/completions` URL, overriding the base URL                                |
| `MERGE_AGENT_TIMEOUT_MS`            | optional upstream timeout, default 60000                                                      |
| `MERGE_AGENT_CONTEXT_TOKENS`        | model context window, default and minimum 120000; values below are raised to the minimum      |
| `MERGE_AGENT_OUTPUT_RESERVE_TOKENS` | optional output headroom subtracted from the context window, default 3000                     |

`OPENAI_BASE_URL`, `OPENAI_MODEL` and `OPENAI_API_KEY` are accepted as fallbacks when the `MERGE_AGENT_*`
counterpart is absent.

```sh
cd merge-syntax/java/review
MERGE_AGENT_BASE_URL=http://localhost:11434/v1 \
MERGE_AGENT_MODEL=qwen2.5-coder:14b \
bun run src_build/serve.js --report build/review-report.json
```

The server logs whether the bridge is configured at startup (including its context and reserve values) and
exposes only `POST /api/agent`. The page never receives the key. On a served conflict card there are two explicit
buttons:

- **Ask agent to propose** — sends the conflict's base/branch-1/branch-2 texts plus resolution metadata and asks
  for a complete replacement file, explanatory text, concerns and confidence;
- **Verify current code with agent** — sends the current result editor text and asks for `supports`, `concerns`,
  or `uncertain`.

The model must answer one JSON object: `verdict`, `proposedCode` (complete file text, or `null`), `explanation`,
`concerns` and `confidence`. The server validates this contract and returns `503` when not configured, `400` for
an invalid request, `413` when the estimated input exceeds the context budget, or `502` for
upstream/transport/answer errors; the card shows that detail rather than failing silently.

### Single-shot vs multi-turn

The card has a **context** selector with two strategies:

- **single-shot** (default) — one request containing base, branch 1, branch 2, metadata and instructions; no
  conversation state is kept. This is the recommended mode when the whole request fits the context window,
  because it is simpler and directly bounded by the same context check.
- **multi-turn** — the first response also returns the user/assistant message pair. The card then exposes a
  follow-up field and **Follow up** button; each follow-up sends the prior role/content conversation plus the new
  question. The model has a separate follow-up response contract (`reply`, optional complete `proposedCode`,
  `concerns`, `confidence`) and may offer updated code, which still only enables the normal Load/Accept path.
  **Reset conversation** clears the history. Multi-turn follow-ups consume the same context window, and the
  server rejects a turn that would exceed it.

Context fit is checked server-side before any upstream fetch. The estimator is deliberately conservative (three
characters per token plus per-message overhead, since no local tokenizer is assumed): input budget is
`contextTokens - outputReserveTokens`. The default 120000 / 3000 gives a 117000-token input budget. Raise
`MERGE_AGENT_CONTEXT_TOKENS` for larger local models. The request carries
`max_tokens: outputReserveTokens` so the reserve is enforced where the compatible endpoint honors it. The response includes the estimate and budget, and the card
shows the estimated input count after an answer. Exact tokenization depends on the model, so this is a safety
heuristic rather than a tokenizer claim.

An answer is displayed as plain text and is explicitly labelled advisory. **Load agent proposal into result**
copies its code into the existing result editor, but nothing is accepted until the reviewer presses **Accept**;
the normal decision export/recorder path still owns applying it. A `file://` page has no agent buttons and never
attempts a request. The static docs gallery (`exampleMode`, read-only) also shows no agent controls.

Data disclosure is the point to review before enabling this: the three file texts, current result when verifying,
conflict metadata and descriptive fix-path text are sent to the configured endpoint. The prompt marks all source
text as untrusted data, model answers are rendered with `textContent` (never HTML), response fields are
shape validated, and the browser payload excludes `optionCodes` and credentials. Priorities and a local model
remain the caller's choice.

## What is not here yet

The Java `ConflictProposer` seam still ships no built-in endpoint client; the live review page bridge above is
separate and server-side. Agent answers are not stored in the report or in decision exports, and merge-java does
not run a compiler over them — they remain unverified advice until a person accepts them.
