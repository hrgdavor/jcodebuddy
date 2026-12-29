import { applyEdits } from '../edits.js'
import { result, sameArray } from './common.js'

function outermostLists(document) {
  const lists = document.keyedLists ?? []
  return lists.filter((list) => !lists.some((other) => other !== list
    && other.entries.some((entry) => list.startIndex >= entry.startIndex
      && list.endIndex <= entry.endIndex)))
}

function tokenSignature(tokens) {
  return tokens.map((token) => `${token.type}\u0000${token.text}`)
}

function tokensInside(document, entry) {
  return document.tokens.filter((token) => token.startIndex >= entry.startIndex
    && token.endIndex <= entry.endIndex)
}

function skeleton(document, list) {
  const entryRanges = list.entries.map((entry) => ({
    startIndex: entry.startIndex,
    endIndex: entry.endIndex,
  }))
  return tokenSignature(document.tokens.filter((token) => !entryRanges.some((range) =>
    token.startIndex >= range.startIndex && token.endIndex <= range.endIndex)))
}

function entriesByKey(list) {
  const map = new Map()
  for (const entry of list.entries) {
    if (map.has(entry.key)) return null
    map.set(entry.key, entry)
  }
  return map
}

/**
 * Three-way merge of existing named entries in one object literal or keyword-only argument
 * list. Entries are keyed by their syntactic property/keyword name, never by literal value
 * or body similarity. Entry value text may change on either branch; two different edits to
 * the same key are REVIEW. Adding/removing keys, reordering them, nested lists, and any
 * change outside the named entries are outside this first slice.
 */
export function resolveKeyedEntries({ base, ours, theirs }) {
  const baseLists = outermostLists(base)
  const oursLists = outermostLists(ours)
  const theirsLists = outermostLists(theirs)
  if (baseLists.length !== 1 || oursLists.length !== 1 || theirsLists.length !== 1) return null
  const [baseList] = baseLists
  const [oursList] = oursLists
  const [theirsList] = theirsLists
  if (baseList.kind !== oursList.kind || baseList.kind !== theirsList.kind) return null

  const baseKeys = baseList.entries.map((entry) => entry.key)
  const oursKeys = oursList.entries.map((entry) => entry.key)
  const theirsKeys = theirsList.entries.map((entry) => entry.key)
  if (!sameArray(baseKeys, oursKeys) || !sameArray(baseKeys, theirsKeys)) return null

  const baseSkeleton = skeleton(base, baseList)
  if (!sameArray(baseSkeleton, skeleton(ours, oursList))
    || !sameArray(baseSkeleton, skeleton(theirs, theirsList))) return null

  const baseMap = entriesByKey(baseList)
  const oursMap = entriesByKey(oursList)
  const theirsMap = entriesByKey(theirsList)
  if (!baseMap || !oursMap || !theirsMap) return null

  const chosen = new Map()
  let changed = false
  for (const key of baseKeys) {
    const b = tokenSignature(tokensInside(base, baseMap.get(key)))
    const o = tokenSignature(tokensInside(ours, oursMap.get(key)))
    const t = tokenSignature(tokensInside(theirs, theirsMap.get(key)))
    if (!sameArray(b, o) || !sameArray(b, t)) changed = true
    if (sameArray(o, t)) chosen.set(key, ours)
    else if (sameArray(o, b)) chosen.set(key, theirs)
    else if (sameArray(t, b)) chosen.set(key, ours)
    else {
      return {
        result: result('REVIEW', 'KEYED_ENTRY_MERGE',
          `Both branches change the named entry \`${key}\` differently. The entry is known by its `
            + 'syntactic property/keyword name; its desired value is a human choice.',
          [
            `same key: ${key}`,
            'the entry was matched by key name, not by equal literal value or body similarity',
            'both sides differ from base and from each other',
          ]),
        expectedTokens: null,
      }
    }
  }
  if (!changed) return null

  const edits = []
  const expectedTokens = []
  let tokenIndex = 0
  for (const oursEntry of oursList.entries) {
    while (tokenIndex < ours.tokens.length && ours.tokens[tokenIndex].startIndex < oursEntry.startIndex) {
      expectedTokens.push(ours.tokens[tokenIndex].text)
      tokenIndex++
    }
    while (tokenIndex < ours.tokens.length && ours.tokens[tokenIndex].startIndex < oursEntry.endIndex) {
      tokenIndex++
    }
    const key = oursEntry.key
    const chosenDocument = chosen.get(key)
    const sourceEntry = chosenDocument === ours
      ? oursEntry
      : entriesByKey(theirsList).get(key)
    expectedTokens.push(...tokensInside(chosenDocument, sourceEntry).map((token) => token.text))
    if (chosenDocument !== ours) {
      edits.push({
        startIndex: oursEntry.startIndex,
        endIndex: oursEntry.endIndex,
        newText: chosenDocument.text.slice(sourceEntry.startIndex, sourceEntry.endIndex),
      })
    }
  }
  while (tokenIndex < ours.tokens.length) expectedTokens.push(ours.tokens[tokenIndex++].text)
  const text = applyEdits(ours.text, edits)

  return {
    result: result('SUGGESTION', 'KEYED_ENTRY_MERGE',
      'Merged edits to different named entries in one object literal / keyword-only argument '
        + 'list. Entries were matched only by their syntactic property or keyword name, never by '
        + 'equal literal value or body similarity; the other entry order stayed branch 1\'s.',
      [
        `named keys kept in order: ${oursKeys.join(', ')}`,
        `${edits.length} entry value edit(s) taken from the side that changed that key`,
        `${oursList.kind} entries compared by key name, not by value`,
        'syntax tokens outside the named entries are equal on base, branch 1 and branch 2',
      ],
      { edits, text }),
    expectedTokens,
  }
}
