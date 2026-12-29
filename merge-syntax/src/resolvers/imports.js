import { lineEndingAt, result, importMap, sameArray, tokenTexts } from './common.js'

function canonicalOrder(ours, theirs, finalKeys) {
  const byKey = new Map()
  for (const entry of [...ours.imports, ...theirs.imports]) {
    if (finalKeys.has(entry.key) && !byKey.has(entry.key)) byKey.set(entry.key, entry)
  }
  const ordered = []
  for (const entry of ours.imports) {
    if (byKey.has(entry.key) && !ordered.includes(byKey.get(entry.key))) ordered.push(byKey.get(entry.key))
  }
  for (const entry of theirs.imports) {
    const chosen = byKey.get(entry.key)
    if (chosen && !ordered.includes(chosen)) ordered.push(chosen)
  }
  return ordered
}

function bindingCollisions(entries) {
  const byLocal = new Map()
  for (const entry of entries) {
    for (const binding of entry.bindings ?? []) {
      if (!byLocal.has(binding.local)) byLocal.set(binding.local, new Set())
      byLocal.get(binding.local).add(entry.key)
    }
  }
  return [...byLocal].filter(([, keys]) => keys.size > 1)
    .map(([local, keys]) => `${local} -> ${[...keys].join(', ')}`)
}

function bindingKey(binding) {
  return JSON.stringify(binding)
}

function namedImportText(entry, bindings) {
  if (entry.typeOnly || !entry.text.includes('{')) return null
  const open = entry.text.indexOf('{')
  const close = entry.text.lastIndexOf('}')
  if (open < 0 || close < open) return null
  const list = bindings.map((binding) => {
    if (binding.kind !== 'named') return null
    return `${binding.typeOnly ? 'type ' : ''}${binding.imported}`
      + (binding.local === binding.imported ? '' : ` as ${binding.local}`)
  })
  if (list.includes(null)) return null
  return entry.text.slice(0, open + 1) + ' ' + list.join(', ') + ' ' + entry.text.slice(close)
}

/**
 * Union the named specifiers of one import declaration by imported name, not by the whole
 * declaration's text. This is the type-level equivalent of the existing top-level import-set
 * rule: a named import belongs to the reconciled set by the same three-way membership rule.
 * Only a single plain named-import declaration per side is claimed.
 */
function mergeNamedSpecifiers(adapter, base, ours, theirs) {
  if (adapter.importKind !== 'typescript' && adapter.importKind !== 'javascript') return null
  if (base.imports.length !== 1 || ours.imports.length !== 1 || theirs.imports.length !== 1) return null
  const [b, o, t] = [base.imports[0], ours.imports[0], theirs.imports[0]]
  if (b.source !== o.source || o.source !== t.source) return null
  if (b.typeOnly || o.typeOnly || t.typeOnly) return null
  for (const entry of [b, o, t]) {
    if (!entry.bindings.length || entry.bindings.some((binding) => binding.kind !== 'named')) return null
  }

  const ordered = []
  const seen = new Set()
  for (const entry of [b, o, t]) {
    for (const binding of entry.bindings) {
      const key = bindingKey(binding)
      if (!seen.has(key)) {
        seen.add(key)
        ordered.push(binding)
      }
    }
  }
  const has = (entry, binding) => new Set(entry.bindings.map(bindingKey)).has(bindingKey(binding))
  const finalBindings = ordered.filter((binding) => has(b, binding)
    ? has(o, binding) && has(t, binding)
    : has(o, binding) || has(t, binding))
  if (!finalBindings.length) return null

  const localSources = new Map()
  for (const binding of finalBindings) {
    const previous = localSources.get(binding.local)
    if (previous !== undefined && previous !== binding.imported) {
      return result('MANUAL', 'IMPORT_SET_RECONCILIATION',
        'Merged named import specifiers give one local name more than one target. '
          + 'That needs a decision, not a guessed list.',
        [`collision: ${binding.local} -> ${previous}, ${binding.imported}`])
    }
    localSources.set(binding.local, binding.imported)
  }

  const oursBindings = new Set(o.bindings.map(bindingKey))
  const alreadyOurs = finalBindings.length === o.bindings.length
    && finalBindings.every((binding) => oursBindings.has(bindingKey(binding)))
  if (alreadyOurs) return null
  const newText = namedImportText(o, finalBindings)
  if (newText === null) return null
  const canonicalBindings = [...finalBindings]
    .sort((left, right) => JSON.stringify(left).localeCompare(JSON.stringify(right)))
  const expectedKey = JSON.stringify({ source: o.source, typeOnly: false, bindings: canonicalBindings })
  return result('SUGGESTION', 'IMPORT_SET_RECONCILIATION',
    'Merged named import specifiers within the same import declaration by three-way name '
      + 'membership. One declaration is emitted instead of duplicating the import. '
      + 'TypeScript/JavaScript import-order policy keeps this a suggestion.',
    [
      `same module source: ${o.source}`,
      `specifiers: ${finalBindings.map((binding) => binding.local).join(', ')}`,
    ],
    { edits: [{ startIndex: o.startIndex, endIndex: o.endIndex, newText }], expectedImportKeys: [expectedKey] })
}

function importBlockEdit(ours, entries) {
  if (!ours.imports.length) return null
  const sorted = [...ours.imports].sort((left, right) => left.startIndex - right.startIndex)
  for (let index = 1; index < sorted.length; index++) {
    if (ours.text.slice(sorted[index - 1].endIndex, sorted[index].startIndex).trim() !== '') {
      return null
    }
  }
  const eol = lineEndingAt(ours.text, sorted[0].startIndex)
  return {
    startIndex: sorted[0].startIndex,
    endIndex: sorted[sorted.length - 1].endIndex,
    newText: entries.map((entry) => entry.text).join(eol),
  }
}

function importInsertionOffset(adapter, document) {
  const text = document.text
  if (adapter.id === 'java' || adapter.id === 'jsharp') {
    const token = document.tokens.find((entry) => entry.text === 'package')
    if (token) {
      const semicolon = document.tokens.find((entry) => entry.startIndex > token.startIndex && entry.text === ';')
      if (semicolon && semicolon.endIndex <= (document.units[0]?.startIndex ?? text.length)) {
        return semicolon.endIndex
      }
    }
    return 0
  }
  if (adapter.id === 'c3') {
    const token = document.tokens.find((entry) => entry.text === 'module')
    if (token) {
      const semicolon = document.tokens.find((entry) => entry.startIndex > token.startIndex && entry.text === ';')
      if (semicolon) return semicolon.endIndex
    }
    return 0
  }
  const shebangEnd = text.startsWith('#!') ? text.indexOf('\n') + 1 : 0
  if (adapter.id === 'python') {
    const first = document.tokens.find((entry) => entry.startIndex >= shebangEnd
      && !adapter.commentTypes.has(entry.type))
    if (first && first.startIndex === shebangEnd && first.type === 'string') return null
  }
  if (adapter.id === 'typescript' || adapter.id === 'javascript') return shebangEnd
  if (adapter.id === 'python' || adapter.id === 'zig' || adapter.id === 'csharp') return shebangEnd
  return 0
}

function insertedImportBlock(adapter, ours, entries) {
  if (ours.imports.length) return null
  const offset = importInsertionOffset(adapter, ours)
  if (offset === null) return null
  const eol = ours.text.includes('\r\n') ? '\r\n' : '\n'
  const before = ours.text.slice(0, offset)
  const after = ours.text.slice(offset)
  const lead = before.length && !before.endsWith('\n') ? eol : ''
  const trail = after.startsWith('\n') || after.startsWith('\r\n') ? '' : eol
  return {
    startIndex: offset,
    endIndex: offset,
    newText: lead + entries.map((entry) => entry.text).join(eol) + trail,
  }
}

/**
 * Reconcile the import set from three snapshots.
 *
 * The 3-way set rule is: a base import survives only if both sides kept it; an import absent from
 * the base survives if either side added it. A wildcard or conflicting local binding needs name
 * resolution, so it is reported rather than guessed.
 *
 * Java treats import order as compile-time only and allows AUTO. ECMAScript and Python import
 * execution can have side effects, so their same candidate is a SUGGESTION for a person.
 */
export function resolveImports({ adapter, base, ours, theirs }) {
  const baseMap = importMap(base)
  const oursMap = importMap(ours)
  const theirsMap = importMap(theirs)
  const baseKeys = base.imports.map((entry) => entry.key).sort()
  const oursKeys = ours.imports.map((entry) => entry.key).sort()
  const theirsKeys = theirs.imports.map((entry) => entry.key).sort()
  if (sameArray(baseKeys, oursKeys) && sameArray(baseKeys, theirsKeys)) return null
  const specifierMerge = mergeNamedSpecifiers(adapter, base, ours, theirs)
  if (specifierMerge) return specifierMerge
  const allKeys = new Set([...baseMap.keys(), ...oursMap.keys(), ...theirsMap.keys()])
  const finalKeys = new Set(
    [...allKeys].filter((key) => (baseMap.has(key)
      ? oursMap.has(key) && theirsMap.has(key)
      : oursMap.has(key) || theirsMap.has(key))),
  )

  const changed = new Set([...allKeys].filter((key) => {
    const before = baseMap.has(key)
    return before ? !(oursMap.has(key) && theirsMap.has(key))
      : oursMap.has(key) || theirsMap.has(key)
  }))
  const changedWildcards = [...changed].filter((key) => {
    const entry = oursMap.get(key) ?? theirsMap.get(key) ?? baseMap.get(key)
    return entry?.wildcard
  })
  if (changedWildcards.length) {
    return result('REVIEW', 'IMPORT_SET_RECONCILIATION',
      'A wildcard import changed. Its simple-name bindings depend on type/name resolution, '
        + 'so a compiler-free engine must not claim the import set is safe.',
      [`wildcard imports changed: ${changedWildcards.join(', ')}`])
  }

  const finalEntries = canonicalOrder(ours, theirs, finalKeys)
  const collisions = bindingCollisions(finalEntries)
  if (collisions.length) {
    return result('MANUAL', 'IMPORT_SET_RECONCILIATION',
      'The merged import set gives one local name more than one target. That needs a decision, '
        + 'not a guessed order.',
      collisions.map((collision) => `collision: ${collision}`))
  }

  if (sameArray(oursKeys, [...finalKeys].sort())) {
    return result('AUTO', 'IMPORT_SET_RECONCILIATION',
      'Branch 1 already carries the three-way import set: only branch 2 changed the import set '
        + 'and branch 1 is the matching side. Kept branch 1 verbatim.',
      ['branch 1 import keys equal the reconciled set'],
      { expectedImportKeys: [...finalKeys].sort() })
  }

  const inserted = !ours.imports.length
  const edit = inserted
    ? insertedImportBlock(adapter, ours, finalEntries)
    : importBlockEdit(ours, finalEntries)
  if (edit === null) {
    return result('REVIEW', 'IMPORT_SET_RECONCILIATION',
      'The import set can be reconciled, but the import declarations are not contiguous and no '
        + 'safe insertion point for a new import block was found. No text was guessed.',
      ['import declarations are not a contiguous editable block and no safe insertion point exists'])
  }

  const kind = adapter.importOrderIndependent ? 'AUTO' : 'SUGGESTION'
  return result(kind, 'IMPORT_SET_RECONCILIATION',
    (inserted
      ? (adapter.importOrderIndependent
        ? 'Created the first import block for the three-way import set; '
        : 'Created the first import block as a suggestion for the three-way import set; ')
      : '') + (adapter.importOrderIndependent
      ? 'Merged import declarations by three-way set membership; order has no compile-time '
        + 'meaning for this language, and no local binding collides.'
      : 'Merged import declarations by three-way set membership. This language can observe '
        + 'import evaluation order, so the candidate is a suggestion, not an automatic edit.'),
    [
      `kept base imports: ${[...finalKeys].filter((key) => baseMap.has(key) && oursMap.has(key) && theirsMap.has(key)).length}`,
      `added imports: ${[...finalKeys].filter((key) => !baseMap.has(key)).length}`,
      `removed imports: ${[...changed].filter((key) => baseMap.has(key) && !finalKeys.has(key)).length}`,
    ],
    { edits: [edit], expectedImportKeys: [...finalKeys].sort() })
}
