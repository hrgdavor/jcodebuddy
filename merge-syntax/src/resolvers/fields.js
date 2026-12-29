import { applyEdits } from '../edits.js'
import { result, sameArray } from './common.js'

function tokenSignature(tokens) {
  return tokens.map((token) => `${token.type}\u0000${token.text}`)
}

function tokensInside(document, range) {
  return document.tokens.filter((token) => token.startIndex >= range.startIndex
    && token.endIndex <= range.endIndex)
}

function skeleton(document, group) {
  return tokenSignature(document.tokens.filter((token) => !group.slots.some((slot) =>
    token.startIndex >= slot.startIndex && token.endIndex <= slot.endIndex)))
}

function slotMap(group) {
  const map = new Map()
  for (const slot of group.slots) {
    if (map.has(slot.key)) return null
    map.set(slot.key, slot)
  }
  return map
}

/**
 * Merge independent edits to named grammar fields of one method declaration. The only
 * adapter that currently supplies field groups is Java's grammar (also used by the J#
 * compatibility profile): return type plus each formal parameter's type. Token evidence
 * outside those fields must be equal; the same field changed differently is REVIEW.
 */
export function resolveGrammarFields({ base, ours, theirs }) {
  const baseGroups = base.fieldGroups ?? []
  const oursGroups = ours.fieldGroups ?? []
  const theirsGroups = theirs.fieldGroups ?? []
  if (baseGroups.length !== 1 || oursGroups.length !== 1 || theirsGroups.length !== 1) return null
  const [baseGroup] = baseGroups
  const [oursGroup] = oursGroups
  const [theirsGroup] = theirsGroups
  if (baseGroup.kind !== oursGroup.kind || baseGroup.kind !== theirsGroup.kind) return null
  const baseKeys = baseGroup.slots.map((slot) => slot.key)
  const oursKeys = oursGroup.slots.map((slot) => slot.key)
  const theirsKeys = theirsGroup.slots.map((slot) => slot.key)
  if (!sameArray(baseKeys, oursKeys) || !sameArray(baseKeys, theirsKeys)) return null
  const baseSkeleton = skeleton(base, baseGroup)
  if (!sameArray(baseSkeleton, skeleton(ours, oursGroup))
    || !sameArray(baseSkeleton, skeleton(theirs, theirsGroup))) return null

  const baseMap = slotMap(baseGroup)
  const oursMap = slotMap(oursGroup)
  const theirsMap = slotMap(theirsGroup)
  if (!baseMap || !oursMap || !theirsMap) return null

  const chosen = new Map()
  const changedSlots = []
  for (const key of baseKeys) {
    const b = tokenSignature(tokensInside(base, baseMap.get(key)))
    const o = tokenSignature(tokensInside(ours, oursMap.get(key)))
    const t = tokenSignature(tokensInside(theirs, theirsMap.get(key)))
    if (!sameArray(b, o) || !sameArray(b, t)) changedSlots.push(baseMap.get(key).label)
    if (sameArray(o, t)) chosen.set(key, ours)
    else if (sameArray(o, b)) chosen.set(key, theirs)
    else if (sameArray(t, b)) chosen.set(key, ours)
    else {
      return {
        result: result('REVIEW', 'GRAMMAR_FIELD_MERGE',
          `Both branches change the same grammar field (${baseMap.get(key).label}) differently. `
            + 'The field range is known structurally, but its desired text is a human choice.',
          [
            `same grammar field: ${baseMap.get(key).label}`,
            'both sides differ from base and from each other inside that field range',
          ]),
        expectedTokens: null,
      }
    }
  }
  if (!changedSlots.length) return null

  const oursSlots = [...oursGroup.slots].sort((left, right) => left.startIndex - right.startIndex)
  const edits = []
  const expectedTokens = []
  let tokenIndex = 0
  for (const oursSlot of oursSlots) {
    while (tokenIndex < ours.tokens.length && ours.tokens[tokenIndex].startIndex < oursSlot.startIndex) {
      expectedTokens.push(ours.tokens[tokenIndex].text)
      tokenIndex++
    }
    while (tokenIndex < ours.tokens.length && ours.tokens[tokenIndex].startIndex < oursSlot.endIndex) {
      tokenIndex++
    }
    const chosenDocument = chosen.get(oursSlot.key)
    const sourceSlot = chosenDocument === ours
      ? oursSlot
      : theirsGroup.slots.find((slot) => slot.key === oursSlot.key)
    expectedTokens.push(...tokensInside(chosenDocument, sourceSlot).map((token) => token.text))
    if (chosenDocument !== ours) {
      edits.push({
        startIndex: oursSlot.startIndex,
        endIndex: oursSlot.endIndex,
        newText: chosenDocument.text.slice(sourceSlot.startIndex, sourceSlot.endIndex),
      })
    }
  }
  while (tokenIndex < ours.tokens.length) expectedTokens.push(ours.tokens[tokenIndex++].text)
  const text = applyEdits(ours.text, edits)

  return {
    result: result('SUGGESTION', 'GRAMMAR_FIELD_MERGE',
      'Both branches change different grammar fields of one method declaration. Merged the '
        + 'structurally identified return-type and parameter-type fields from the side that changed '
        + 'each field. The candidate is a suggestion because a changed method signature can affect '
        + 'overload selection even when its syntax fields are disjoint.',
      [
        `method declaration: ${oursGroup.name}`,
        `changed fields: ${changedSlots.join(', ')}`,
        'tokens outside the identified field ranges are equal on base, branch 1 and branch 2',
        'fields were matched by syntactic role (return type / parameter position type), not by text value',
      ],
      { edits, text }),
    expectedTokens,
  }
}
