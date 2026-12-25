import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { analyzePayload } from '../src/launcher.js'

test('the folder travels trimmed, and an empty classpath file is absent rather than empty', () => {
  assert.deepEqual(analyzePayload('  D:/wrk/sync/git/nexios-server  ', ''), {
    folder: 'D:/wrk/sync/git/nexios-server',
  })
  assert.deepEqual(analyzePayload('repo', '   '), { folder: 'repo' })
  assert.deepEqual(analyzePayload('repo', undefined), { folder: 'repo' })
})

test('a given classpath file travels with the folder, trimmed', () => {
  assert.deepEqual(analyzePayload('repo', ' D:/x/target/cp.txt '), {
    folder: 'repo',
    classpathFile: 'D:/x/target/cp.txt',
  })
})

test('a missing folder and a missing classpath file are refused in words the status line can show', () => {
  assert.throws(() => analyzePayload('', ''), /give the folder to review/)
  assert.throws(() => analyzePayload('   ', undefined), /give the folder to review/)
  assert.throws(() => analyzePayload(null, null), /give the folder to review/)
})

test('a classpath file alone travels without a folder: the server reviews the file\'s directory', () => {
  assert.deepEqual(analyzePayload('', ' D:/wrk/sync/git/nexios-server/classpath-lock.txt '), {
    folder: '',
    classpathFile: 'D:/wrk/sync/git/nexios-server/classpath-lock.txt',
  })
})
