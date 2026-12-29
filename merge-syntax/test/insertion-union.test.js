#!/usr/bin/env bun
/**
 * DISJOINT_INSERTION_UNION: one branch inserts exactly one new complete declaration while the
 * other branch makes disjoint pure token insertions elsewhere - the "fusion" shape classic
 * git merge-file fails on. The reference case is the 2026-12-29 Report merge: one side inserts
 * `summary()` between `body()` and `footer()` while the other side adds a parameter to
 * `footer`'s signature. git merge-file exits 1 and fuses the two changes (the ours side even
 * carries `int footer() {`, base code the inserting branch never touched); this rule resolves
 * the shape structurally to the union of base + the declaration + the disjoint edit.
 *
 * The mechanism is compiler-free: the token map proves purity on both sides, the declaration
 * unit proves the inserting side added exactly one complete member, the boundary is computed at
 * the unit level (never by slicing a run of -1 mappings, which splits the insertion when the
 * declaration starts with a token base repeats), and the re-parse verification checks the
 * candidate against the expected token sequence. The declines pin the narrow slice: a removal
 * or a replacement on the other side, two changes in the same gap, two declarations on the
 * inserting side, a name base already has, and the pure one-sided shape ONE_SIDED_INSERTION
 * owns.
 *
 * Run from `merge-syntax`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'

import { parseDocument, resolveMerge } from '../src/index.js'
import { resolveInsertionUnion } from '../src/resolvers/formatting-additions.js'

const BASE = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int footer() {\n    return 3;\n  }\n}\n'
const OURS = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int summary() {\n    return 4;\n  }\n\n  int footer() {\n    return 3;\n  }\n}\n'
const THEIRS = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int footer(int version) {\n    return 3;\n  }\n}\n'
// The union: base + summary() + footer's new signature. The declaration sits in the other
// branch's layout, separated from `footer` by one line break - the insertIntoGap convention
// ONE_SIDED_INSERTION's candidates follow too.
const UNION = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int summary() {\n    return 4;\n  }\n  int footer(int version) {\n    return 3;\n  }\n}\n'

async function documents(base = BASE, ours = OURS, theirs = THEIRS) {
  return {
    base: await parseDocument('java', base),
    ours: await parseDocument('java', ours),
    theirs: await parseDocument('java', theirs),
  }
}

test('the fusion case resolves to the union of the declaration and the disjoint edit', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: OURS, theirs: THEIRS })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DISJOINT_INSERTION_UNION')
  assert.equal(result.text, UNION)
  assert.ok(result.text.includes('summary()'), 'the union carries the inserted declaration')
  assert.ok(result.text.includes('footer(int version)'), 'the union carries the parameter insertion')
  assert.equal((await parseDocument('java', result.text)).ok, true, 'the union re-parses')
  assert.ok(result.evidence.some((line) => line.includes('pure insertion')),
    `the evidence names the purity proof: ${JSON.stringify(result.evidence)}`)
})

test('the shape is symmetric: the other branch may be the inserting side', async () => {
  const result = await resolveMerge({ language: 'java', base: BASE, ours: THEIRS, theirs: OURS })

  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'DISJOINT_INSERTION_UNION')
  assert.equal(result.text, UNION)
})

test('a removal on the other side is not a pure insertion and declines', async () => {
  const removed = BASE.replace('    return 3;\n', '')
  assert.equal(await resolveInsertionUnion(await documents(BASE, OURS, removed)), null)
  const result = await resolveMerge({ language: 'java', base: BASE, ours: OURS, theirs: removed })
  assert.equal(result.kind, 'MANUAL')
})

test('a replacement on the other side is not a pure insertion and declines', async () => {
  const replaced = BASE.replace('return 3;', 'return 30;')
  assert.equal(await resolveInsertionUnion(await documents(BASE, OURS, replaced)), null)
  const result = await resolveMerge({ language: 'java', base: BASE, ours: OURS, theirs: replaced })
  assert.equal(result.kind, 'MANUAL')
})

test('both sides inserting at the same boundary is the same gap and declines', async () => {
  // Both branches insert a declaration immediately before `footer`: the declaration boundary and
  // the other side's run boundary are the same gap, so the order between them is not decided.
  const sameGap = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int note() {\n    return 5;\n  }\n\n  int footer() {\n    return 3;\n  }\n}\n'
  assert.equal(await resolveInsertionUnion(await documents(BASE, OURS, sameGap)), null)
  assert.equal(await resolveInsertionUnion(await documents(BASE, sameGap, OURS)), null)
})

test('the inserting side adding two declarations is not one declaration and declines', async () => {
  const twoDecls = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int summary() {\n    return 4;\n  }\n\n  int note() {\n    return 5;\n  }\n\n  int footer() {\n    return 3;\n  }\n}\n'
  assert.equal(await resolveInsertionUnion(await documents(BASE, twoDecls, THEIRS)), null)
  const result = await resolveMerge({ language: 'java', base: BASE, ours: twoDecls, theirs: THEIRS })
  assert.equal(result.kind, 'MANUAL')
})

test('a declaration whose identity exists in base is not an insertion and declines', async () => {
  const dupName = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int footer() {\n    return 3;\n  }\n\n  int header() {\n    return 9;\n  }\n}\n'
  assert.equal(await resolveInsertionUnion(await documents(BASE, dupName, THEIRS)), null)
  const result = await resolveMerge({ language: 'java', base: BASE, ours: dupName, theirs: THEIRS })
  assert.equal(result.kind, 'MANUAL')
})

test('the other branch adding the same declaration name is a collision and declines', async () => {
  // Both branches add a member named `summary` at different anchors. The union would carry two
  // declarations under one name, so the rule declines instead of auto-merging a duplicate.
  const sameName = 'class Report {\n  int header() {\n    return 1;\n  }\n\n  int body() {\n    return 2;\n  }\n\n  int footer() {\n    return 3;\n  }\n\n  int summary() {\n    return 9;\n  }\n}\n'
  assert.equal(await resolveInsertionUnion(await documents(BASE, OURS, sameName)), null)
  const result = await resolveMerge({ language: 'java', base: BASE, ours: OURS, theirs: sameName })
  assert.equal(result.kind, 'MANUAL')
})

test('the pure one-sided shape stays ONE_SIDED_INSERTION and is not stolen', async () => {
  // The untouched side is byte-identical to base: there is no other-side edit to union with, so
  // the new rule declines, and the pipeline still reports the one-sided family's claim. The
  // canPing/canPong shape is the family's reference case: its alignment misfires at the tail,
  // which the family's exact sequence match already tolerates.
  const base = 'class A {\n  int canPing() {\n    return 1;\n  }\n}\n'
  const insert = 'class A {\n  int canPing() {\n    return 1;\n  }\n\n  int canPong() {\n    return 2;\n  }\n}\n'
  const docs = await documents(base, base, insert)
  assert.equal(await resolveInsertionUnion(docs), null, 'the union rule declines the pure shape')
  const result = await resolveMerge({ language: 'java', base, ours: base, theirs: insert })
  assert.equal(result.kind, 'AUTO', result.explanation)
  assert.equal(result.strategy, 'ONE_SIDED_INSERTION')
})