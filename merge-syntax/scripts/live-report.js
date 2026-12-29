/**
 * Adapt the merge-syntax example catalog to the report model the review UI renders.
 *
 * The adapter is deliberately lossless where the two models overlap: the three inputs, the
 * resolver kind and strategy, explanation, evidence, diagnostics, and candidate text are copied
 * from the real resolveMerge result. Merge-syntax has no Java add-on conflict pipeline, so the
 * report carries exampleMode: true: the review app uses that to hide its accept/export actions
 * and render the example read-only. It is never a Java add-on run and never produced by one.
 */

import { liveFilePathFor } from '../examples/cases.js'

function lineCount(text) {
  const normalized = String(text ?? '').replace(/\r\n?/g, '\n')
  if (!normalized) return 0
  const lines = normalized.split('\n')
  return lines.at(-1) === '' ? lines.length - 1 : lines.length
}

function regionFor(example) {
  const lines = Math.max(
    1,
    lineCount(example.base),
    lineCount(example.ours),
    lineCount(example.theirs),
  )
  return { startLine: 1, endLine: lines }
}

function countByKind(results) {
  const counts = {}
  for (const result of results) counts[result.kind] = (counts[result.kind] ?? 0) + 1
  return counts
}

/**
 * Build one report with one file per example. The review app can already deep-link a file with
 * `?file=`, so this gives every example its own real app view without copying the app for each.
 */
export function buildLiveReport(examples, results) {
  if (examples.length !== results.length) {
    throw new Error(`example/result count mismatch: ${examples.length} vs ${results.length}`)
  }

  const files = examples.map((example, index) => {
    const result = results[index]
    const filePath = liveFilePathFor(example)
    const signature = `merge-syntax-example-v1:${example.id}`
    const region = regionFor(example)
    const sides = {
      base: example.base,
      branch1: example.ours,
      branch2: example.theirs,
    }
    const suggestion = result.kind === 'SUGGESTION'
      ? {
          code: result.text,
          explanation: result.explanation,
          provenance: 'merge-syntax',
          confidence: 'PLAUSIBLE',
          analysisLevel: 'SYNTAX_TREE',
          verification: 'NOT_RUN',
          verificationDetail: 'merge-syntax is compiler-free; its kind is SUGGESTION',
        }
      : null

    return {
      filePath,
      // The gallery card this example renders as. The review app's example-mode back link reads it
      // so "← docs" hash-navigates home to THIS example's card instead of the gallery top: the
      // gallery reveals the card's language tab and scrolls to it (docs.js revealHash).
      docsAnchor: example.id,
      // The reference code of the merge scenario, shared by the language variants: the live
      // report is searched by it the same way the gallery is. The tags ride beside it — the
      // shape identity that survives translation and rewording.
      mergeCode: example.code ?? null,
      mergeTags: example.tags ?? [],
      branchName: 'merge-syntax-examples',
      clean: false,
      leftoverBlocks: [],
      whitespacePolicy: 'PRESERVE',
      summary: `${filePath}: ${result.kind} / ${result.strategy}`,
      sources: {
        base: example.base,
        ours: example.ours,
        theirs: example.theirs,
      },
      changes: [],
      autoMergeGuard: { checked: false, violations: [] },
      conflicts: [
        {
          type: result.strategy,
          description: result.explanation,
          shape: 'CONFLICT',
          region,
          signature,
          sides,
          handling: 'CONFLICT',
        },
      ],
      resolutions: [
        {
          conflictIndex: 0,
          conflictSignature: signature,
          type: result.strategy,
          kind: result.kind,
          strategy: result.strategy,
          language: example.language,
          analysisLevel: 'SYNTAX_TREE',
          region,
          independentlyApplicable: result.kind === 'AUTO',
          sticky: false,
          explanation: result.explanation,
          warnings: [],
          resolvedCode: result.kind === 'AUTO' ? (result.text ?? '') : '',
          signature,
          sides,
          whitespacePolicy: 'PRESERVE',
          suggestion,
          suggestions: [],
          fixPaths: [],
          evidence: result.evidence ?? [],
          diagnostics: result.diagnostics ?? [],
        },
      ],
    }
  })

  const byKind = countByKind(results)
  const counts = Object.fromEntries(
    ['AUTO', 'SUGGESTION', 'REVIEW', 'MANUAL', 'UNSUPPORTED'].map((kind) => [kind, byKind[kind] ?? 0]),
  )
  return {
    schemaVersion: 2,
    exampleMode: true,
    reportTitle: 'merge-syntax resolver examples — live review UI',
  description: 'Read-only examples. Every result is produced by resolveMerge; no Java add-on run is claimed.',
    docsHref: '../index.html',
    summary: {
      files: files.length,
      cleanFiles: 0,
      conflicts: files.length,
      autoResolutions: counts.AUTO,
      applicableResolutions: counts.AUTO,
      reviewResolutions: counts.REVIEW,
      manualResolutions: counts.MANUAL,
      suggestionResolutions: counts.SUGGESTION,
      unsupportedResolutions: counts.UNSUPPORTED,
      replayedDecisions: 0,
      unappliedReplays: 0,
      leftoverBlocks: 0,
      autoMergeGuardViolations: 0,
      attentionFiles: results.filter((result) => result.kind !== 'AUTO').length,
      dryRun: true,
      fullyResolved: false,
    },
    files,
  }
}
