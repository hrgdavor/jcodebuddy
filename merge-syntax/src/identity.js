import { adapterFor, supportedLanguages } from './adapters/index.js'
import { applyEdits } from './edits.js'
import { parseDocument } from './parser.js'
import { resolveMerge } from './resolve.js'
import { resolveDocumentation } from './resolvers/documentation.js'

/**
 * The identity layer owns paths, not syntax. This first slice accepts an explicit manifest,
 * validates it, and feeds the matching three contents through resolveMerge. It does not infer
 * moves from content and it never touches the filesystem.
 */

function normalizePath(value) {
  if (typeof value !== 'string' || value.trim() === '') return { error: 'path is empty' }
  const slashed = value.replace(/\\/g, '/')
  if (slashed.startsWith('/') || /^[A-Za-z]:/.test(slashed)) {
    return { error: 'path is absolute' }
  }
  const parts = []
  for (const segment of slashed.split('/')) {
    if (!segment || segment === '.') continue
    if (segment === '..') {
      if (!parts.length) return { error: 'path escapes the repository root' }
      parts.pop()
    } else {
      if (segment.includes('\0')) return { error: 'path contains a null byte' }
      parts.push(segment)
    }
  }
  if (!parts.length) return { error: 'path is empty after normalization' }
  return { path: parts.join('/') }
}

function diagnostic(code, message, extra = {}) {
  return { code, message, ...extra }
}

function snapshotMap(side, snapshot, diagnostics) {
  const map = new Map()
  if (!Array.isArray(snapshot)) {
    diagnostics.push(diagnostic('INVALID_SNAPSHOT', `${side} snapshot must be an array`))
    return map
  }
  for (const record of snapshot) {
    if (!record || typeof record !== 'object' || typeof record.text !== 'string'
      || typeof record.language !== 'string') {
      diagnostics.push(diagnostic('INVALID_FILE', `${side} file needs path, language and text`))
      continue
    }
    const normalized = normalizePath(record.path)
    if (normalized.error) {
      diagnostics.push(diagnostic('INVALID_PATH', `${side} ${JSON.stringify(record.path)}: ${normalized.error}`))
      continue
    }
    if (map.has(normalized.path)) {
      diagnostics.push(diagnostic('DUPLICATE_SIDE_PATH', `${side} has duplicate path ${normalized.path}`))
      continue
    }
    map.set(normalized.path, { ...record, path: normalized.path })
  }
  return map
}

/**
 * Validate the declared identity manifest against the side snapshots and return matched logical
 * artifacts. Invalid input returns ok:false with named diagnostics; no content resolution runs.
 */
export function planFileIdentities({ manifest, snapshots } = {}) {
  const diagnostics = []
  if (!manifest || manifest.schemaVersion !== 1 || !Array.isArray(manifest.artifacts)) {
    return {
      ok: false,
      diagnostics: [diagnostic('INVALID_MANIFEST', 'manifest needs schemaVersion 1 and an artifacts array')],
      artifacts: [],
      unresolved: null,
    }
  }
  if (!snapshots || typeof snapshots !== 'object') {
    return {
      ok: false,
      diagnostics: [diagnostic('INVALID_SNAPSHOT', 'snapshots must have base, ours and theirs arrays')],
      artifacts: [],
      unresolved: null,
    }
  }

  const files = {
    base: snapshotMap('base', snapshots.base, diagnostics),
    ours: snapshotMap('ours', snapshots.ours, diagnostics),
    theirs: snapshotMap('theirs', snapshots.theirs, diagnostics),
  }
  const ids = new Set()
  const claimed = { base: new Map(), ours: new Map(), theirs: new Map() }
  const targets = new Set()
  const artifacts = []

  for (const raw of manifest.artifacts) {
    if (!raw || typeof raw !== 'object' || typeof raw.id !== 'string' || !raw.id.trim()) {
      diagnostics.push(diagnostic('INVALID_ARTIFACT', 'artifact needs a non-empty id'))
      continue
    }
    if (ids.has(raw.id)) diagnostics.push(diagnostic('DUPLICATE_ID', `duplicate artifact id ${raw.id}`, { id: raw.id }))
    ids.add(raw.id)
    if (!raw.sides || typeof raw.sides !== 'object') {
      diagnostics.push(diagnostic('INVALID_ARTIFACT', `artifact ${raw.id} needs base, ours and theirs sides`, { id: raw.id }))
      continue
    }
    if (!raw.target || typeof raw.target !== 'object') {
      diagnostics.push(diagnostic('INVALID_TARGET', `artifact ${raw.id} needs a target path and language`, { id: raw.id }))
    }
    const targetPath = raw.target ? normalizePath(raw.target.path) : { error: 'target path missing' }
    if (targetPath.error) {
      diagnostics.push(diagnostic('INVALID_TARGET_PATH', `artifact ${raw.id}: ${targetPath.error}`, { id: raw.id }))
    } else if (targets.has(targetPath.path)) {
      diagnostics.push(diagnostic('DUPLICATE_TARGET', `duplicate target ${targetPath.path}`, { id: raw.id }))
    } else {
      targets.add(targetPath.path)
    }
    if (raw.target && (typeof raw.target.language !== 'string' || !raw.target.language.trim())) {
      diagnostics.push(diagnostic('INVALID_TARGET_LANGUAGE', `artifact ${raw.id} target needs a language`, { id: raw.id }))
    }

    const versions = {}
    let valid = true
    for (const side of ['base', 'ours', 'theirs']) {
      const declaredSide = raw.sides[side]
      if (!declaredSide || typeof declaredSide !== 'object') {
        diagnostics.push(diagnostic('MISSING_SIDE', `artifact ${raw.id} is missing ${side}`, { id: raw.id }))
        valid = false
        continue
      }
      const normalized = normalizePath(declaredSide.path)
      if (normalized.error) {
        diagnostics.push(diagnostic('INVALID_PATH', `artifact ${raw.id} ${side}: ${normalized.error}`, { id: raw.id }))
        valid = false
        continue
      }
      if (typeof declaredSide.language !== 'string' || !declaredSide.language.trim()) {
        diagnostics.push(diagnostic('MISSING_LANGUAGE', `artifact ${raw.id} ${side} has no language`, { id: raw.id }))
        valid = false
        continue
      }
      if (claimed[side].has(normalized.path)) {
        diagnostics.push(diagnostic('DUPLICATE_SIDE_PATH',
          `${side} path ${normalized.path} is declared by ${claimed[side].get(normalized.path)} and ${raw.id}`,
          { id: raw.id }))
        valid = false
      } else {
        claimed[side].set(normalized.path, raw.id)
      }
      const file = files[side].get(normalized.path)
      if (!file) {
        diagnostics.push(diagnostic('MISSING_SIDE_FILE',
          `${side} snapshot has no ${normalized.path} for artifact ${raw.id}`, { id: raw.id }))
        valid = false
        continue
      }
      if (file.language !== declaredSide.language) {
        diagnostics.push(diagnostic('LANGUAGE_MISMATCH',
          `${side} ${normalized.path} is declared ${declaredSide.language} but supplied as ${file.language}`,
          { id: raw.id }))
        valid = false
      }
      versions[side] = { path: normalized.path, language: declaredSide.language, text: file.text }
    }
    if (valid && targetPath.path && typeof raw.target?.language === 'string') {
      const acceptedEvidence = Array.isArray(raw.acceptedFrom?.evidence)
        ? [...new Set(raw.acceptedFrom.evidence.filter((value) => typeof value === 'string'))]
        : []
      const acceptedFrom = acceptedEvidence.length
        ? {
          evidence: acceptedEvidence,
          note: typeof raw.acceptedFrom.note === 'string' ? raw.acceptedFrom.note : '',
        }
        : null
      artifacts.push({
        id: raw.id,
        declared: true,
        evidence: [...new Set(['IDENTITY_DECLARED', ...acceptedEvidence])],
        versions,
        target: { path: targetPath.path, language: raw.target.language },
        conversionBridge: typeof raw.conversionBridge === 'string' ? raw.conversionBridge : undefined,
        ...(acceptedFrom ? { acceptedFrom } : {}),
      })
    }
  }

  const unresolved = {}
  for (const side of ['base', 'ours', 'theirs']) {
    unresolved[side] = [...files[side].keys()].filter((path) => !claimed[side].has(path)).sort()
  }
  return { ok: diagnostics.length === 0, diagnostics, artifacts, unresolved }
}

function conversionReview(artifact) {
  const languages = new Set([
    ...Object.values(artifact.versions).map((version) => version.language),
    artifact.target.language,
  ])
  return {
    kind: 'REVIEW',
    strategy: 'LANGUAGE_CONVERSION',
    text: null,
    edits: [],
    explanation: 'The declared versions use different languages ('
      + [...languages].join(', ') + '). File identity does not make their syntax trees comparable; '
      + 'no matching explicit conversion bridge was requested for this artifact.',
    evidence: ['declared identity spans multiple languages'],
    diagnostics: [],
  }
}

const DOCUMENTATION_CONVERSION_BRIDGES = new Map([
  ['javascript-to-typescript-docs-v1', {
    id: 'javascript-to-typescript-docs-v1',
    from: 'javascript',
    to: 'typescript',
    grammar: 'typescript',
    capability: 'documentation',
  }],
])

function conversionBridgeReview(artifact, bridge, explanation, evidence = [], diagnostics = []) {
  return {
    kind: 'REVIEW',
    strategy: 'LANGUAGE_CONVERSION',
    text: null,
    edits: [],
    explanation,
    evidence: [
      `explicit conversion bridge: ${bridge.id}`,
      ...evidence,
    ],
    diagnostics,
    bridge: {
      id: bridge.id,
      from: bridge.from,
      to: bridge.to,
      capability: bridge.capability,
    },
  }
}

function textWithoutDocumentation(document) {
  const text = document.text
  const ranges = document.units
    .flatMap((unit) => unit.docs)
    .map((doc) => ({ startIndex: doc.startIndex, endIndex: doc.endIndex }))
    .sort((left, right) => left.startIndex - right.startIndex)
  let remaining = ''
  let cursor = 0
  for (const range of ranges) {
    if (range.startIndex < cursor) continue
    const lineStart = text.lastIndexOf('\n', range.startIndex - 1) + 1
    const newline = text.indexOf('\n', range.endIndex)
    const lineEnd = newline < 0 ? text.length : newline
    const before = text.slice(lineStart, range.startIndex)
    const after = text.slice(range.endIndex, lineEnd)
    if (before.trim() === '' && after.trim() === '') {
      remaining += text.slice(cursor, lineStart)
      cursor = newline < 0 ? text.length : newline + 1
    } else {
      remaining += text.slice(cursor, range.startIndex)
      cursor = range.endIndex
    }
  }
  return remaining + text.slice(cursor)
}

/**
 * Opt-in, documentation-only conversion bridge. It never converts syntax: all three versions
 * must parse with the target grammar, and their raw text outside owned documentation ranges
 * must be byte-identical. Documentation is then merged by declaration identity and every
 * candidate is downgraded to SUGGESTION.
 */
async function resolveDocumentationConversionBridge(artifact, bridge) {
  const languages = Object.values(artifact.versions).map((version) => version.language)
  if (artifact.target.language !== bridge.to
    || languages.some((language) => language !== bridge.from && language !== bridge.to)) {
    return conversionBridgeReview(artifact, bridge,
      'The explicit conversion bridge targets '
        + `${bridge.from} -> ${bridge.to}, but this artifact declares other languages.`,
      ['bridge language pair did not match the artifact languages'])
  }
  const parsed = {}
  const diagnostics = []
  for (const [side, version] of Object.entries(artifact.versions)) {
    const document = await parseDocument(bridge.grammar, version.text)
    parsed[side] = document
    if (!document.ok) {
      diagnostics.push(...document.errors.map((error) =>
        `${side} ${version.path}: ${error.type} at ${error.startIndex}`))
    }
  }
  if (diagnostics.length) {
    return conversionBridgeReview(artifact, bridge,
      'The explicit conversion bridge could not parse every version with the target grammar; '
        + 'nothing was converted or merged.', ['bridge grammar parse failed'], diagnostics)
  }
  if (textWithoutDocumentation(parsed.base) !== textWithoutDocumentation(parsed.ours)
    || textWithoutDocumentation(parsed.base) !== textWithoutDocumentation(parsed.theirs)) {
    return conversionBridgeReview(artifact, bridge,
      'The explicit conversion bridge maps documentation-only changes; text outside the owned '
        + 'documentation ranges differs between the versions, so this bridge did not claim it.',
      ['non-documentation text is not identical across the three versions'])
  }

  const documentation = resolveDocumentation({
    adapter: adapterFor(bridge.grammar),
    base: parsed.base,
    ours: parsed.ours,
    theirs: parsed.theirs,
  })
  const bridgeInfo = {
    id: bridge.id,
    from: bridge.from,
    to: bridge.to,
    capability: bridge.capability,
  }
  if (!documentation) {
    return conversionBridgeReview(artifact, bridge,
      'The explicit conversion bridge parsed the target grammar and found identical text '
        + 'outside documentation, but no documentation-only change to carry.',
      ['no documentation attachment claim was produced'])
  }
  if (documentation.kind === 'REVIEW') {
    return {
      ...documentation,
      strategy: 'LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE',
      explanation: 'Explicit conversion bridge: ' + documentation.explanation,
      evidence: [`explicit conversion bridge: ${bridge.id}`, ...documentation.evidence],
      bridge: bridgeInfo,
    }
  }
  const text = applyEdits(parsed.ours.text, documentation.edits)
  const candidate = await parseDocument(bridge.grammar, text)
  const candidateDiagnostics = candidate.ok
    ? []
    : candidate.errors.map((error) => `bridge candidate: ${error.type} at ${error.startIndex}`)
  if (candidate.ok && documentation.expectedDocs
    && JSON.stringify(candidate.units.map((unit) => unit.docs.map((doc) => doc.text)))
      !== JSON.stringify(documentation.expectedDocs)) {
    candidateDiagnostics.push('bridge candidate: documentation is not attached to the expected declarations')
  }
  if (candidate.ok && textWithoutDocumentation(candidate) !== textWithoutDocumentation(parsed.base)) {
    candidateDiagnostics.push('bridge candidate: documentation edit changed text outside owned docs')
  }
  if (candidateDiagnostics.length) {
    return conversionBridgeReview(artifact, bridge,
      'The explicit conversion bridge produced a documentation candidate, then verification rejected it.',
      ['bridge documentation candidate verification failed'], candidateDiagnostics)
  }
  return {
    ...documentation,
    kind: 'SUGGESTION',
    strategy: 'LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE',
    explanation: 'Explicit conversion bridge parsed every version with the TypeScript grammar, '
      + 'found byte-identical text outside attached documentation, and mapped the documentation '
      + 'changes by declaration identity. ' + documentation.explanation
      + ' The candidate is a suggestion because the language conversion itself is not compiler-verified.',
    evidence: [
      `explicit conversion bridge: ${bridge.id}`,
      'all three versions parse with the target grammar',
      'raw text outside owned documentation ranges is identical on all three versions',
      ...documentation.evidence,
    ],
    text,
    edits: documentation.edits,
    bridge: bridgeInfo,
  }
}

async function conversionParseDiagnostics(artifact) {
  const diagnostics = []
  for (const [side, version] of Object.entries(artifact.versions)) {
    if (!supportedLanguages().includes(version.language)) continue
    const parsed = await parseDocument(version.language, version.text)
    if (!parsed.ok) diagnostics.push(`${side} ${version.path} does not parse as ${version.language}`)
  }
  return diagnostics
}

function pathActionsFor(artifact, result) {
  if (result.kind !== 'AUTO' && result.kind !== 'SUGGESTION') return []
  const actions = [{ action: 'write', path: artifact.target.path }]
  const deleted = new Set()
  for (const version of Object.values(artifact.versions)) {
    if (version.path !== artifact.target.path && !deleted.has(version.path)) {
      deleted.add(version.path)
      actions.push({ action: 'delete', path: version.path })
    }
  }
  return actions
}

/**
 * Resolve declared same-language identities through resolveMerge and report path actions.
 * Conversions are reported as REVIEW until an explicit bridge exists. A malformed manifest
 * returns the plan diagnostics and no result; no file is read or written.
 */
export async function resolveIdentityMerge(input) {
  const plan = planFileIdentities(input)
  if (!plan.ok) return plan
  const artifacts = []
  for (const artifact of plan.artifacts) {
    const languages = new Set(Object.values(artifact.versions).map((version) => version.language))
    let merge
    if (languages.size !== 1 || [...languages][0] !== artifact.target.language) {
      const bridge = artifact.conversionBridge
        ? DOCUMENTATION_CONVERSION_BRIDGES.get(artifact.conversionBridge)
        : null
      if (bridge) {
        merge = await resolveDocumentationConversionBridge(artifact, bridge)
      } else {
        merge = conversionReview(artifact)
        if (artifact.conversionBridge) {
          merge.explanation += ` Requested bridge ${artifact.conversionBridge} is not registered.`
          merge.evidence.push(`unknown conversion bridge: ${artifact.conversionBridge}`)
        }
        const diagnostics = await conversionParseDiagnostics(artifact)
        if (diagnostics.length) merge.diagnostics = diagnostics
      }
    } else {
      const language = [...languages][0]
      merge = await resolveMerge({
        language,
        base: artifact.versions.base.text,
        ours: artifact.versions.ours.text,
        theirs: artifact.versions.theirs.text,
      })
    }
    artifacts.push({
      id: artifact.id,
      identity: {
        id: artifact.id,
        declared: artifact.declared,
        evidence: artifact.evidence,
        versions: artifact.versions,
        target: artifact.target,
        ...(artifact.conversionBridge ? { conversionBridge: artifact.conversionBridge } : {}),
        ...(artifact.acceptedFrom ? { acceptedFrom: artifact.acceptedFrom } : {}),
      },
      result: merge,
      pathActions: pathActionsFor(artifact, merge),
    })
  }
  return { ok: true, diagnostics: [], artifacts, unresolved: plan.unresolved }
}

function normalizeIdentityText(text) {
  return text.replace(/\r\n?/g, '\n')
}

/**
 * Turn an advisory identity suggestion into an explicit manifest artifact. This is the only
 * function that crosses from inference into declared identity; it writes no file and performs
 * no merge. The caller supplies the stable artifact id and may serialize the resulting manifest.
 */
export function acceptIdentitySuggestion(suggestion, { id } = {}) {
  if (typeof id !== 'string' || !id.trim()) {
    throw new TypeError('acceptIdentitySuggestion needs a non-empty artifact id')
  }
  const evidence = Array.isArray(suggestion?.evidence)
    ? [...new Set(suggestion.evidence.filter((value) =>
      ['IDENTITY_EXACT', 'IDENTITY_STRUCTURE', 'IDENTITY_SYMBOLS', 'IDENTITY_PATH'].includes(value)))]
    : []
  if (!evidence.length) throw new TypeError('suggestion needs identity inference evidence')
  const sides = {}
  for (const side of ['base', 'ours', 'theirs']) {
    const source = suggestion.sides?.[side]
    if (!source || typeof source.path !== 'string' || typeof source.language !== 'string') {
      throw new TypeError(`suggestion is missing the ${side} path/language`)
    }
    const path = normalizePath(source.path)
    if (path.error) throw new TypeError(`suggestion ${side} path: ${path.error}`)
    sides[side] = { path: path.path, language: source.language }
  }
  if (!suggestion.target || typeof suggestion.target.path !== 'string'
    || typeof suggestion.target.language !== 'string') {
    throw new TypeError('suggestion is missing target path/language')
  }
  const target = normalizePath(suggestion.target.path)
  if (target.error) throw new TypeError(`suggestion target path: ${target.error}`)
  return {
    id,
    sides,
    target: { path: target.path, language: suggestion.target.language },
    acceptedFrom: {
      evidence,
      note: typeof suggestion.note === 'string' ? suggestion.note : '',
    },
  }
}

/**
 * Offer (never apply) exact-content identity candidates for unclaimed files. This is the first
 * inference tier from the proposal: a base path missing on one side and exactly one same-language
 * new path on that side with byte-identical content after line-ending normalization, while the
 * other side still has the old path. The caller decides whether to feed the suggestion back as a
 * declared artifact. No matcher here can change a merge result on its own.
 */
export function suggestIdentityCandidates({ manifest, snapshots }) {
  const plan = planFileIdentities({ manifest, snapshots })
  if (!plan.ok) return { ok: false, diagnostics: plan.diagnostics, suggestions: [] }
  const maps = {}
  for (const side of ['base', 'ours', 'theirs']) {
    maps[side] = new Map()
    for (const record of snapshots[side]) {
      const normalized = normalizePath(record.path)
      if (!normalized.error) maps[side].set(normalized.path, record)
    }
  }
  const baseUnresolved = plan.unresolved.base
  const suggestions = []
  const ambiguous = []

  for (const movedSide of ['ours', 'theirs']) {
    const keptSide = movedSide === 'ours' ? 'theirs' : 'ours'
    for (const oldPath of baseUnresolved) {
      const old = maps.base.get(oldPath)
      if (maps[movedSide].has(oldPath)) continue
      const kept = maps[keptSide].get(oldPath)
      if (!kept) continue
      const matches = plan.unresolved[movedSide].filter((newPath) => {
        if (newPath === oldPath || maps.base.has(newPath)) return false
        const candidate = maps[movedSide].get(newPath)
        return candidate.language === old.language
          && normalizeIdentityText(candidate.text) === normalizeIdentityText(old.text)
      })
      if (matches.length > 1) {
        ambiguous.push({ side: movedSide, from: oldPath, candidates: matches })
      } else if (matches.length === 1) {
        const newPath = matches[0]
        suggestions.push({
          evidence: ['IDENTITY_EXACT'],
          language: old.language,
          sides: {
            base: { path: oldPath, language: old.language },
            ours: { path: movedSide === 'ours' ? newPath : oldPath, language: old.language },
            theirs: { path: movedSide === 'theirs' ? newPath : oldPath, language: old.language },
          },
          target: { path: newPath, language: old.language },
          note: `exact normalized content; ${movedSide} path changed from ${oldPath} to ${newPath}`,
        })
      }
    }
  }
  return { ok: true, diagnostics: [], suggestions, ambiguous }
}

function identityUnitSequence(document) {
  return document.units.map((unit) => `${unit.kind}:${unit.names.join(',')}`).join('\u0001')
}

function identityTokenTypeSequence(document) {
  return document.tokens.map((token) => token.type).join('\u0000')
}

async function cachedIdentityDocument(language, text, cache) {
  const key = `${language}\u0000${text}`
  if (!cache.has(key)) cache.set(key, parseDocument(language, text))
  return await cache.get(key)
}

async function structurallySame(language, oldText, newText, cache) {
  if (!supportedLanguages().includes(language)) return false
  const parsed = {
    old: await cachedIdentityDocument(language, oldText, cache),
    new: await cachedIdentityDocument(language, newText, cache),
  }
  if (!parsed.old.ok || !parsed.new.ok) return false
  if (!parsed.old.units.length || !parsed.new.units.length) return false
  if (identityUnitSequence(parsed.old) !== identityUnitSequence(parsed.new)) return false
  return identityTokenTypeSequence(parsed.old) === identityTokenTypeSequence(parsed.new)
}

function declarationSymbols(document) {
  return new Set(document.units.map((unit) => `${unit.kind}:${unit.names.join(',')}`))
}

async function symbolsOverlap(language, oldText, newText, cache) {
  if (!supportedLanguages().includes(language)) return false
  const oldDocument = await cachedIdentityDocument(language, oldText, cache)
  const newDocument = await cachedIdentityDocument(language, newText, cache)
  if (!oldDocument.ok || !newDocument.ok) return false
  const oldSymbols = declarationSymbols(oldDocument)
  const newSymbols = declarationSymbols(newDocument)
  if (!oldSymbols.size || !newSymbols.size) return false
  const common = [...oldSymbols].filter((symbol) => newSymbols.has(symbol)).length
  const union = new Set([...oldSymbols, ...newSymbols]).size
  if (common >= 2 && common / union >= 0.5) return true
  return oldSymbols.size === 1 && newSymbols.size === 1 && common === 1
}

function pathStem(path) {
  const base = path.slice(path.lastIndexOf('/') + 1)
  const dot = base.lastIndexOf('.')
  return dot > 0 ? base.slice(0, dot) : base
}

function pathHint(oldPath, newPath) {
  return pathStem(oldPath) === pathStem(newPath) ? 'same file stem ignoring extension' : null
}

/**
 * Offer one stronger tier of advisory identity candidates: when exact content does not match
 * but the moved file has the same declaration-unit sequence and the same token-type shape
 * (whitespace is absent from tokens), report `IDENTITY_STRUCTURE`. Weaker tiers then use
 * declaration-name overlap (`IDENTITY_SYMBOLS`) or a same path stem ignoring extension
 * (`IDENTITY_PATH`). Stronger evidence wins; more than one match is listed in `ambiguous`; no
 * candidate is ever applied to a merge by this function.
 */
export async function suggestIdentityCandidatesWithStructure({ manifest, snapshots }) {
  const plan = planFileIdentities({ manifest, snapshots })
  if (!plan.ok) return { ok: false, diagnostics: plan.diagnostics, suggestions: [], ambiguous: [] }
  const maps = {}
  for (const side of ['base', 'ours', 'theirs']) {
    maps[side] = new Map()
    for (const record of snapshots[side]) {
      const normalized = normalizePath(record.path)
      if (!normalized.error) maps[side].set(normalized.path, record)
    }
  }
  const suggestions = []
  const ambiguous = []
  const documentCache = new Map()

  for (const movedSide of ['ours', 'theirs']) {
    const keptSide = movedSide === 'ours' ? 'theirs' : 'ours'
    for (const oldPath of plan.unresolved.base) {
      const old = maps.base.get(oldPath)
      if (maps[movedSide].has(oldPath)) continue
      if (!maps[keptSide].get(oldPath)) continue
      const candidates = plan.unresolved[movedSide].filter((newPath) => {
        if (newPath === oldPath || maps.base.has(newPath)) return false
        return maps[movedSide].get(newPath).language === old.language
      })
      const exact = candidates.filter((newPath) =>
        normalizeIdentityText(maps[movedSide].get(newPath).text)
          === normalizeIdentityText(old.text))
      let matches
      let evidence
      if (exact.length) {
        matches = exact
        evidence = 'IDENTITY_EXACT'
      } else {
        matches = []
        for (const newPath of candidates) {
          if (await structurallySame(
            old.language, old.text, maps[movedSide].get(newPath).text, documentCache,
          )) matches.push(newPath)
        }
        evidence = 'IDENTITY_STRUCTURE'
        if (!matches.length) {
          for (const newPath of candidates) {
            if (await symbolsOverlap(
              old.language, old.text, maps[movedSide].get(newPath).text, documentCache,
            )) matches.push(newPath)
          }
          evidence = 'IDENTITY_SYMBOLS'
        }
        if (!matches.length) {
          matches = candidates.filter((newPath) => pathHint(oldPath, newPath))
          evidence = 'IDENTITY_PATH'
        }
      }
      if (matches.length > 1) {
        ambiguous.push({
          side: movedSide, from: oldPath, candidates: matches,
          evidence: [evidence],
        })
      } else if (matches.length === 1) {
        const newPath = matches[0]
        suggestions.push({
          evidence: [evidence],
          language: old.language,
          sides: {
            base: { path: oldPath, language: old.language },
            ours: { path: movedSide === 'ours' ? newPath : oldPath, language: old.language },
            theirs: { path: movedSide === 'theirs' ? newPath : oldPath, language: old.language },
          },
          target: { path: newPath, language: old.language },
          note: evidence === 'IDENTITY_EXACT'
            ? `exact normalized content; ${movedSide} path changed from ${oldPath} to ${newPath}`
            : evidence === 'IDENTITY_STRUCTURE'
              ? `same declaration-unit sequence and whitespace-independent token-type shape; ${movedSide} path changed from ${oldPath} to ${newPath}. Advisory only; no move was applied.`
              : evidence === 'IDENTITY_SYMBOLS'
                ? `high declaration-symbol overlap across the content change; ${movedSide} path changed from ${oldPath} to ${newPath}. Advisory only; no move was applied.`
                : `${pathHint(oldPath, newPath)}; ${movedSide} path changed from ${oldPath} to ${newPath}. Weak hint only; no move was applied.`,
        })
      }
    }
  }
  return { ok: true, diagnostics: [], suggestions, ambiguous }
}
