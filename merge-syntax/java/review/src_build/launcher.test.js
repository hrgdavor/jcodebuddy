import { test } from 'bun:test'
import assert from 'node:assert/strict'
import { analyzePayload, launcherPrefill, postAnalysisHref } from '../src/launcher.js'

test('the folder travels trimmed, and an empty classpath file is absent rather than empty', () => {
  assert.deepEqual(analyzePayload('  D:/wrk/sync/git/sample-repo  ', ''), {
    folder: 'D:/wrk/sync/git/sample-repo',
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
  assert.deepEqual(analyzePayload('', ' D:/wrk/sync/git/sample-repo/classpath-lock.txt '), {
    folder: '',
    classpathFile: 'D:/wrk/sync/git/sample-repo/classpath-lock.txt',
  })
})

test('the URL prefill carries both targets trimmed, and blanks stay null', () => {
  assert.deepEqual(launcherPrefill('?view=init&folder=D:/wrk/_DEV/nexios-server&classpathFile=D:/wrk/_DEV/nexios-server/classpath-lock.txt'), {
    folder: 'D:/wrk/_DEV/nexios-server',
    classpathFile: 'D:/wrk/_DEV/nexios-server/classpath-lock.txt',
  })
  assert.deepEqual(launcherPrefill('?folder=%20%20repo%20%20'), { folder: 'repo', classpathFile: null })
  assert.deepEqual(launcherPrefill('?folder=   '), { folder: null, classpathFile: null })
  assert.deepEqual(launcherPrefill(''), { folder: null, classpathFile: null })
  assert.deepEqual(launcherPrefill(undefined), { folder: null, classpathFile: null })
})

test('the post-analysis href is the bare path: the query the set opened on never rides along', () => {
  // A `view=init` (or any query) in the location is exactly what made a successful analysis look
  // like it did nothing: reloading it landed back on the launcher instead of the fresh report.
  assert.equal(postAnalysisHref({ pathname: '/' }), '/')
  assert.equal(postAnalysisHref({ pathname: '/review.html' }), '/review.html')
  assert.equal(postAnalysisHref({}), '/')
  assert.equal(postAnalysisHref(undefined), '/')
  assert.equal(postAnalysisHref({ pathname: 'relative' }), '/')
})
