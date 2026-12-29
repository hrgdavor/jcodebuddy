import { isInside, allDocs } from '../adapters/common.js'

export function sameArray(left, right) {
  return left.length === right.length && left.every((value, index) => value === right[index])
}

export function tokenTexts(tokens) {
  return tokens.map((token) => token.text)
}

/** The line ending of the line containing `index`, with LF as the fallback. */
export function lineEndingAt(text, index = 0) {
  const newline = text.indexOf('\n', Math.max(0, index))
  return newline > 0 && text[newline - 1] === '\r' ? '\r\n' : '\n'
}

/** Tokens outside import declarations and attached documentation, in source order. */
export function codeTokens(document) {
  const ignored = [
    ...document.imports.map((entry) => ({ startIndex: entry.startIndex, endIndex: entry.endIndex })),
    ...allDocs(document.units).map((doc) => ({ startIndex: doc.startIndex, endIndex: doc.endIndex })),
  ]
  return document.tokens.filter((token) => !isInside(token.startIndex, ignored))
}

export function codeTokenTexts(document) {
  return tokenTexts(codeTokens(document))
}

export function unitIdentities(document) {
  return document.units.map((unit) => `${unit.kind}:${unit.names.join(',')}`)
}

export function documentSignatures(document) {
  return document.units.map((unit) => JSON.stringify(unit.docs.map((doc) => doc.text)))
}

export function importKeys(document) {
  return document.imports.map((entry) => entry.key).sort()
}

export function importMap(document) {
  return new Map(document.imports.map((entry) => [entry.key, entry]))
}

export function diffMap(changes) {
  return changes.length ? changes.join('; ') : 'none'
}

export function result(kind, strategy, explanation, evidence, fields = {}) {
  return {
    kind,
    strategy,
    explanation,
    evidence,
    text: null,
    edits: [],
    diagnostics: [],
    ...fields,
  }
}
