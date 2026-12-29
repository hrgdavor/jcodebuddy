import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'

import { resolveMerge } from './resolve.js'

const fixtures = fileURLToPath(new URL('../java/src/test/resources/fixtures/', import.meta.url))

/**
 * Inputs come from the Java add-on's own complete three-way fixtures
 * (`java/src/test/resources/fixtures/`). This is deliberately a
 * differential anchor, not a claim that the Java resolver is ground truth: one fixture is a
 * clean import-only change, one rewrites the class Javadoc differently on both sides, and one is
 * a one-sided method insertion (ours identical to base) - the one-sided-insertion shape the compiler-free
 * engine claims as ONE_SIDED_INSERTION and the Java add-on answers as ONE_SIDE_ADD.
 */
export const JAVA_ANCHOR_CASES = [
  {
    fixture: 'import-add-remove-same',
    expectedKind: 'AUTO',
    contains: ['class PaymentProcessor', 'import java.util.List;'],
    excludes: ['import java.util.Set;'],
  },
  {
    fixture: 'import-add-both',
    expectedKind: 'REVIEW',
    excludes: ['import java.time.Instant;'],
  },
  {
    fixture: 'one-side-method-insert',
    file: 'SampleService.java.txt',
    expectedKind: 'AUTO',
    contains: ['class SampleService', 'public boolean canPong()'],
  },
]

export async function runJavaAnchor() {
  const results = []
  for (const anchor of JAVA_ANCHOR_CASES) {
    const root = join(fixtures, anchor.fixture)
    const file = anchor.file ?? 'PaymentProcessor.java.txt'
    const [base, ours, theirs] = await Promise.all([
      readFile(join(root, 'base', file), 'utf8'),
      readFile(join(root, 'ours', file), 'utf8'),
      readFile(join(root, 'theirs', file), 'utf8'),
    ])
    const result = await resolveMerge({ language: 'java', base, ours, theirs })
    const problems = []
    if (result.kind !== anchor.expectedKind) {
      problems.push(`kind ${result.kind} != ${anchor.expectedKind}`)
    }
    for (const text of anchor.contains ?? []) {
      if (!result.text?.includes(text)) problems.push(`missing ${JSON.stringify(text)} in result text`)
    }
    for (const text of anchor.excludes ?? []) {
      if (result.text?.includes(text)) problems.push(`unexpected ${JSON.stringify(text)} in result text`)
    }
    results.push({ fixture: anchor.fixture, result, problems })
  }
  return results
}
