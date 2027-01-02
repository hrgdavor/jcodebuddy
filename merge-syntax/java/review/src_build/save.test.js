#!/usr/bin/env bun
/**
 * How the page delivers its decisions (plan step 4.13, deliverable 3): **POST when served, download when it is
 * a file**.
 *
 * The property that matters most here is the one about the *standalone* document: opened from `file://` it must
 * still be able to export, because the server is an enhancement and never the thing that makes the tool work
 * (AGENTS.md § 2). The second is that a failed POST is **reported** — a reviewer told nothing would believe a
 * branch carries decisions it does not.
 *
 * Run from `merge-syntax/java/review`: `bun test`.
 */
import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import {
  ANALYZE_ENDPOINT,
  APPLY_ENDPOINT,
  DECISIONS_ENDPOINT,
  MERGE_PREP_ENDPOINT,
  applyDecisions,
  downloadDecisions,
  isServed,
  saveDecisions,
  startReview,
  runMergePrep,
} from '../src/save.js'

const FILE_URL = { protocol: 'file:' }
const HTTP_URL = { protocol: 'http:' }

/** A document walker that records what the download did to it. */
function fakeDocument() {
  const clicked = []
  return {
    clicked,
    createElement(tag) {
      return {
        tag,
        set href(value) {
          this._href = value
        },
        get href() {
          return this._href
        },
        download: '',
        click() {
          clicked.push({ tag, download: this.download })
        },
      }
    },
  }
}

test('a file:// document is not served, and an http one is', () => {
  assert.equal(isServed(FILE_URL), false)
  assert.equal(isServed(HTTP_URL), true)
  assert.equal(isServed({ protocol: 'https:' }), true)
  assert.equal(isServed(undefined), false, 'a document with no location is not served')
})

test('a file:// page still downloads its decisions — the standalone path is untouched', async () => {
  const doc = fakeDocument()
  const blobUrls = []
  const originalCreate = URL.createObjectURL
  const originalRevoke = URL.revokeObjectURL
  URL.createObjectURL = () => {
    const url = `blob:test-${blobUrls.length}`
    blobUrls.push(url)
    return url
  }
  URL.revokeObjectURL = () => {}
  try {
    const result = await saveDecisions({ schemaVersion: 1, decisions: [] }, {
      location: FILE_URL,
      document: doc,
      fileName: 'decisions-feature.json',
      fetchImpl: () => {
        throw new Error('a file:// page must not try to reach a server')
      },
    })

    assert.equal(result.transport, 'download')
    assert.equal(result.ok, true)
    assert.equal(doc.clicked.length, 1, 'the anchor was clicked once')
    assert.equal(doc.clicked[0].download, 'decisions-feature.json')
    assert.equal(blobUrls.length, 1)
  } finally {
    URL.createObjectURL = originalCreate
    URL.revokeObjectURL = originalRevoke
  }
})

test('a served page POSTs the identical payload, and reports success', async () => {
  const calls = []
  const result = await saveDecisions({ schemaVersion: 1, decisions: [{ signature: 'a' }] }, {
    location: HTTP_URL,
    document: fakeDocument(),
    fetchImpl: async (url, init) => {
      calls.push({ url, init })
      return { ok: true, status: 200, text: async () => '1 decision(s) recorded\n' }
    },
  })

  assert.equal(result.transport, 'post')
  assert.equal(result.ok, true)
  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, DECISIONS_ENDPOINT)
  assert.equal(calls[0].init.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].init.body), { schemaVersion: 1, decisions: [{ signature: 'a' }] },
    'the server receives what the download would have contained')
})

test('a refused POST is reported, not swallowed', async () => {
  const result = await saveDecisions({ schemaVersion: 1, decisions: [] }, {
    location: HTTP_URL,
    document: fakeDocument(),
    fetchImpl: async () => ({ ok: false, status: 400, text: async () => 'not a decisions document' }),
  })

  assert.equal(result.transport, 'post')
  assert.equal(result.ok, false)
  assert.match(result.detail, /refused/)
  assert.match(result.detail, /400/)
  assert.match(result.detail, /not a decisions document/)
})

test('a server that cannot be reached says so, and points at the download that still works', async () => {
  const result = await saveDecisions({ schemaVersion: 1, decisions: [] }, {
    location: HTTP_URL,
    document: fakeDocument(),
    fetchImpl: async () => {
      throw new Error('connection refused')
    },
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /could not reach the server/)
  assert.match(result.detail, /download still works/)
})

test('the endpoint constant matches what serve.js exposes', () => {
  // Two files name this path — the page that posts to it and the server that answers — so a test reads the
  // server's source and compares, rather than trusting that the two were edited together.
  const serve = readFileSync(new URL('../src_build/serve.js', import.meta.url), 'utf8')
  const declared = serve.match(/const DECISIONS_ENDPOINT = '([^']+)'/)
  assert.ok(declared, 'serve.js must declare the endpoint for this test to compare')
  assert.equal(declared[1], DECISIONS_ENDPOINT)
  const analyzeDeclared = serve.match(/const ANALYZE_ENDPOINT = '([^']+)'/)
  assert.ok(analyzeDeclared, 'serve.js must declare the analyze endpoint for this test to compare')
  assert.equal(analyzeDeclared[1], ANALYZE_ENDPOINT)
  const applyDeclared = serve.match(/const APPLY_ENDPOINT = '([^']+)'/)
  assert.ok(applyDeclared, 'serve.js must declare the apply endpoint for this test to compare')
  assert.equal(applyDeclared[1], APPLY_ENDPOINT)
  const prepDeclared = serve.match(/const MERGE_PREP_ENDPOINT = '([^']+)'/)
  assert.ok(prepDeclared, 'serve.js must declare the merge-prep endpoint for this test to compare')
  assert.equal(prepDeclared[1], MERGE_PREP_ENDPOINT)
})

test('startReview POSTs the payload to the analyze endpoint, and reports success', async () => {
  const calls = []
  const result = await startReview({ folder: 'D:/wrk/sync/git/sample-repo' }, {
    location: HTTP_URL,
    fetchImpl: async (url, init) => {
      calls.push({ url, init })
      return { ok: true, status: 200, text: async () => 'analyzed 5 file(s)\n' }
    },
  })

  assert.equal(result.ok, true)
  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, ANALYZE_ENDPOINT)
  assert.equal(calls[0].init.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].init.body), { folder: 'D:/wrk/sync/git/sample-repo' })
  assert.match(result.detail, /analyzed 5 file/)
})

test('a refused analyze is reported, not swallowed', async () => {
  const result = await startReview({ folder: 'D:/nope' }, {
    location: HTTP_URL,
    fetchImpl: async () => ({ ok: false, status: 400, text: async () => 'the folder does not exist' }),
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /refused/)
  assert.match(result.detail, /400/)
  assert.match(result.detail, /the folder does not exist/)
})

test('a file:// page says there is no server, and never tries to reach one', async () => {
  const result = await startReview({ folder: 'repo' }, {
    location: FILE_URL,
    fetchImpl: async () => {
      throw new Error('a file:// page must not try to reach a server')
    },
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /no server/)
})

test('runMergePrep POSTs the refs and shows the wrapper\'s own output', async () => {
  const calls = []
  const result = await runMergePrep({ theirs: 'DEV' }, {
    location: HTTP_URL,
    fetchImpl: async (url, init) => {
      calls.push({ url, init })
      return {
        ok: true,
        status: 200,
        text: async () => JSON.stringify({
          ok: true,
          detail: 'prepared 54 move(s) from .jcodebuddy/merge-moves.json\n  PREPARED member ping\n',
        }),
      }
    },
  })

  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, MERGE_PREP_ENDPOINT)
  assert.equal(calls[0].init.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].init.body), { theirs: 'DEV' })
  assert.equal(result.ok, true)
  assert.match(result.detail, /prepared 54 move/)
})

test('a refused preparation is reported with the server\'s words, not swallowed', async () => {
  // The wrapper's state gate is the commonest refusal: the undo is the reviewer's step, and a
  // merge still in progress (or a dirty tree) is the reviewer's to fix, in the wrapper's words.
  const result = await runMergePrep({ theirs: 'DEV' }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: false,
      status: 400,
      text: async () => JSON.stringify({
        ok: false,
        detail: 'a merge is in progress: undo it first (git merge --abort), then run this again',
      }),
    }),
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /a merge is in progress/)
})

test('the server\'s needTheirs marker rides through so the page can ask for the ref', async () => {
  // After the human's undo nothing in the repository discovers the ref being merged in, so the
  // server answers with a question instead of a refusal - and the marker must survive the trip,
  // or the page shows a refusal the reviewer cannot act on.
  const result = await runMergePrep({ theirs: '' }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: false,
      status: 400,
      text: async () => JSON.stringify({
        ok: false,
        needTheirs: true,
        detail: 'the ref being merged in is not known: nothing in the repository discovers it '
          + 'after an undo, so it has to be named',
      }),
    }),
  })

  assert.equal(result.ok, false)
  assert.equal(result.needTheirs, true)
  assert.match(result.detail, /has to be named/)
})

test('a successful preparation carries no needTheirs marker', async () => {
  const result = await runMergePrep({ theirs: 'DEV' }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      text: async () => JSON.stringify({ ok: true, detail: 'prepared 1 move(s)' }),
    }),
  })

  assert.equal(result.ok, true)
  assert.equal(result.needTheirs, false, 'the marker is a question, never a success side effect')
})

test('a file:// page names the command instead of pretending to run it', async () => {
  const result = await runMergePrep({ theirs: 'DEV' }, {
    location: FILE_URL,
    fetchImpl: async () => {
      throw new Error('a file:// page must not try to reach a server')
    },
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /merge-prep\.js/)
})

test('applyDecisions POSTs the payload and shows the server\'s per-file outcomes', async () => {
  const calls = []
  const payload = {
    schemaVersion: 1,
    branchName: 'feature-x',
    decisions: [{ filePath: 'src/A.java', signature: 'comment_add-1' }],
  }
  const result = await applyDecisions(payload, {
    location: HTTP_URL,
    fetchImpl: async (url, init) => {
      calls.push({ url, init })
      return {
        ok: true,
        status: 200,
        text: async () => JSON.stringify({
          ok: true,
          results: [
            { filePath: 'src/A.java', ok: true, detail: 'wrote 1 block(s)' },
          ],
        }),
      }
    },
  })

  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, APPLY_ENDPOINT)
  assert.equal(calls[0].init.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].init.body), payload)
  assert.equal(result.ok, true)
  assert.equal(result.detail, 'src/A.java: wrote 1 block(s)')
})

test('applyDecisions shows the server\'s rebuild list beside the outcomes', async () => {
  const result = await applyDecisions({
    schemaVersion: 1,
    decisions: [
      { filePath: 'src/A.java', signature: 'comment_add-1' },
      { filePath: 'src/generated/Gen.java', signature: 'comment_add-2' },
    ],
  }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      text: async () => JSON.stringify({
        ok: true,
        results: [
          { filePath: 'src/A.java', ok: true, detail: 'wrote 1 block(s)' },
          { filePath: 'src/generated/Gen.java', ok: true, generated: true, detail: 'generated - skipped; rebuild it after the merge' },
        ],
        rebuild: ['src/generated/Gen.java'],
        regenerate: [{ set: 'generated', command: 'mvnd -f modules_parent/pom.xml compile -Pgenerate-code' }],
      }),
    }),
  })

  assert.equal(result.ok, true)
  assert.match(result.detail, /src\/A\.java: wrote 1 block\(s\)/)
  assert.match(result.detail, /rebuild after the merge: src\/generated\/Gen\.java/)
  assert.match(result.detail, /regenerate after the merge: generated: mvnd -f modules_parent\/pom\.xml compile -Pgenerate-code$/)
})

test('applyDecisions shows a compare-only skip for what it never writes', async () => {
  const result = await applyDecisions({
    schemaVersion: 1,
    decisions: [{ filePath: 'doc/Guide.java', signature: 'comment_add-3' }],
  }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: true,
      status: 200,
      text: async () => JSON.stringify({
        ok: true,
        results: [
          { filePath: 'doc/Guide.java', ok: true, compareOnly: true, detail: 'compare-only - skipped; it stays for review, update it by hand' },
        ],
        rebuild: [],
        regenerate: [],
      }),
    }),
  })

  assert.equal(result.ok, true)
  assert.match(result.detail, /compare-only - skipped; it stays for review, update it by hand$/)
})

test('a refused apply is reported, not swallowed', async () => {
  const result = await applyDecisions({ schemaVersion: 1, decisions: [] }, {
    location: HTTP_URL,
    fetchImpl: async () => ({
      ok: false,
      status: 400,
      text: async () => 'the repository to apply to is unknown',
    }),
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /refused/)
  assert.match(result.detail, /400/)
  assert.match(result.detail, /repository to apply to is unknown/)
})

test('a file:// page says there is no server to apply on, and names the command flow', async () => {
  const result = await applyDecisions({ schemaVersion: 1, decisions: [] }, {
    location: FILE_URL,
    fetchImpl: async () => {
      throw new Error('a file:// page must not try to reach a server')
    },
  })

  assert.equal(result.ok, false)
  assert.match(result.detail, /the page is a file/)
  assert.match(result.detail, /--apply-decisions/)
})

test('downloadDecisions sets the file name it was given', () => {
  const doc = fakeDocument()
  const originalCreate = URL.createObjectURL
  const originalRevoke = URL.revokeObjectURL
  URL.createObjectURL = () => 'blob:test'
  URL.revokeObjectURL = () => {}
  try {
    downloadDecisions({ schemaVersion: 1, decisions: [] }, { document: doc, fileName: 'x.json' })
    assert.equal(doc.clicked[0].download, 'x.json')
  } finally {
    URL.createObjectURL = originalCreate
    URL.revokeObjectURL = originalRevoke
  }
})
