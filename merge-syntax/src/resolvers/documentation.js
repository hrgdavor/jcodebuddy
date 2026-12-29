import { lineEndingAt, result, sameArray, unitIdentities } from './common.js'

function sameDocList(left, right) {
  return left.length === right.length
    && left.every((doc, index) => doc.text === right[index].text)
}

function docsOf(document) {
  return document.units.map((unit) => unit.docs)
}

function declarationLabel(unit) {
  return `${unit.kind} ${unit.names.join(', ')}`
}

/**
 * Three-way merge of leading documentation, keyed to the declaration that owns it.
 *
 * The code outside docs and imports must already be identical on all three sides. The unit list
 * must also have the same kind/name sequence, so documentation cannot drift to a different
 * member through an index change.
 */
export function resolveDocumentation({ adapter, base, ours, theirs }) {
  if (adapter.docsPlacement !== 'leading' && adapter.docsPlacement !== 'inside') return null
  if (!sameArray(unitIdentities(base), unitIdentities(ours))
    || !sameArray(unitIdentities(base), unitIdentities(theirs))) return null

  const baseDocs = docsOf(base)
  const oursDocs = docsOf(ours)
  const theirsDocs = docsOf(theirs)
  const chosen = []
  const sources = []

  for (let index = 0; index < ours.units.length; index++) {
    const b = baseDocs[index]
    const o = oursDocs[index]
    const t = theirsDocs[index]
    let pick
    let source
    if (sameDocList(o, t)) {
      pick = o
      source = ours
    } else if (sameDocList(o, b)) {
      pick = t
      source = theirs
    } else if (sameDocList(t, b)) {
      pick = o
      source = ours
    } else {
      return result('REVIEW', 'DOCUMENTATION_ATTACHMENT',
        `Documentation for ${declarationLabel(ours.units[index])} changed differently on both `
          + 'sides. The attachment is known, but the desired text is a human choice.',
        [`both sides changed ${declarationLabel(ours.units[index])} documentation`])
    }
    chosen.push(pick)
    sources.push(source)
  }

  const edits = []
  for (let index = 0; index < ours.units.length; index++) {
    if (sameDocList(chosen[index], oursDocs[index])) continue
    const target = ours.units[index]
    const source = sources[index]
    const sourceUnit = source.units[index]
    if (adapter.docsPlacement === 'inside') {
      const sourceDoc = sourceUnit.docs[0]
      if (chosen[index].length === 0) {
        const doc = oursDocs[index][0]
        if (!doc) continue
        edits.push({ startIndex: doc.startIndex, endIndex: doc.endIndex, newText: '' })
      } else if (!oursDocs[index].length) {
        const lineStart = source.text.lastIndexOf('\n', sourceDoc.startIndex - 1) + 1
        const indent = /^[ \t]*/.exec(source.text.slice(lineStart, sourceDoc.startIndex))[0]
        const eol = lineEndingAt(ours.text, target.startIndex)
        if (Number.isInteger(target.docInsertAt)) {
          edits.push({
            startIndex: target.docInsertAt,
            endIndex: target.docInsertAt,
            newText: `${eol}${indent}${sourceDoc.text}`,
          })
          continue
        }
        edits.push({
          startIndex: target.bodyRange.startIndex,
          endIndex: target.bodyRange.startIndex,
          newText: `${sourceDoc.text}${eol}${indent}`,
        })
      } else {
        edits.push({
          startIndex: oursDocs[index][0].startIndex,
          endIndex: oursDocs[index][0].endIndex,
          newText: sourceDoc.text,
        })
      }
      continue
    }
    if (sameDocList(chosen[index], sourceUnit.docs)) {
      if (chosen[index].length === 0) {
        edits.push({
          startIndex: oursDocs[index][0].startIndex,
          endIndex: target.startIndex,
          newText: '',
        })
      } else {
        edits.push({
          startIndex: oursDocs[index].length ? oursDocs[index][0].startIndex : target.startIndex,
          endIndex: oursDocs[index].length ? target.startIndex : target.startIndex,
          newText: source.text.slice(sourceUnit.docs[0].startIndex, sourceUnit.startIndex),
        })
      }
    }
  }

  if (!edits.length) {
    const differsFromBase = chosen.some((docs, index) => !sameDocList(docs, baseDocs[index]))
    if (!differsFromBase) return null
    return result('AUTO', 'DOCUMENTATION_ATTACHMENT',
      'Branch 1 already carries the resolved documentation: branch 2 has no competing change '
        + 'for any declaration. Kept branch 1 verbatim.',
      ['branch 1 documentation equals the three-way result'],
      { expectedDocs: chosen.map((docs) => docs.map((doc) => doc.text)) })
  }
  return result('AUTO', 'DOCUMENTATION_ATTACHMENT',
    (adapter.docsPlacement === 'inside'
      ? 'Merged Python docstrings per declaration. Each docstring stayed inside its owning '
        + 'class/function body; untouched code tokens are equal on all sides.'
      : 'Merged leading documentation per declaration. Each comment stayed attached to the same '
        + 'kind/name unit; untouched code tokens are equal on all sides.'),
    [
      `${edits.length} documentation placement change(s), keyed by declaration identity`,
      `unit sequence: ${unitIdentities(ours).join(' | ')}`,
    ],
    {
      edits,
      expectedDocs: chosen.map((docs) => docs.map((doc) => doc.text)),
    })
}
