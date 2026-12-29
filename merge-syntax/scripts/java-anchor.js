#!/usr/bin/env bun
import { runJavaAnchor } from '../src/java-anchor.js'

const results = await runJavaAnchor()
let failed = 0
for (const { fixture, result, problems } of results) {
  console.log(`${problems.length ? 'DRIFT' : 'ok   '} ${fixture}: ${result.kind} / ${result.strategy}`)
  for (const problem of problems) console.log(`      ${problem}`)
  failed += problems.length ? 1 : 0
}
console.log(`${results.length} Java anchors, ${failed} drift(s)`)
process.exitCode = failed ? 1 : 0
