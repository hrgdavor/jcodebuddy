import { applyEdits } from '../edits.js'
import { result } from './common.js'

function constantNames(list) {
  return list.constants.map((constant) => constant.name)
}

/**
 * The names this side inserted into base's constant list, in order, or null when the side is not
 * a pure insertion: every base name remains, in order, and no name repeats.
 */
function insertedNames(baseNames, sideNames) {
  const baseSet = new Set(baseNames)
  const inserted = []
  let index = 0
  for (const name of sideNames) {
    if (index < baseNames.length && name === baseNames[index]) {
      index++
      continue
    }
    if (baseSet.has(name)) return null
    inserted.push(name)
  }
  return index === baseNames.length ? inserted : null
}

/** True when the inserted names occupy the list's tail, in order: an append, not a middle insertion. */
function appendedAtEnd(sideNames, inserted) {
  const tail = sideNames.slice(sideNames.length - inserted.length)
  return tail.length === inserted.length && tail.every((name, index) => name === inserted[index])
}

function lineIndentAt(text, index) {
  const lineStart = text.lastIndexOf('\n', index - 1) + 1
  return /^[ \t]*/.exec(text.slice(lineStart, index))[0]
}

/**
 * Three-way merge of one enum's constant list when the branches add distinct bare constants.
 *
 * The slice is narrow on purpose: one enum declaration per side, the same name on all three,
 * every constant a bare identifier (the adapters decline a list carrying a valued or
 * argument-carrying constant), and each side a pure insertion into base's list. The list style
 * (one constant per line vs single line) and the indent come from branch 1, and the terminator
 * after the last constant - the `;` a Java enum body carries, or a trailing comma - stays where
 * it sits.
 *
 * Positions decide the merged order. A side that added nothing keeps base's order, so a one-sided
 * insertion - even in the middle - keeps the position the changing side wrote. When BOTH branches
 * added, each insertion must sit at the list's tail: the union is then branch 1's list followed by
 * branch 2's additions (each name once), and two middle insertions on different branches are a
 * position choice no rule should make, so the rule declines them.
 *
 * The kind carries the ordinal truth. Both branches adding means the two additions' relative
 * order is a branch-1-then-branch-2 choice (SUGGESTION, like NEW_CONTAINER_UNION), and a
 * one-sided insertion that does not sit at the list end shifts the ordinals of the constants after
 * it (SUGGESTION). A one-sided append at the end preserves every existing constant's order and is
 * AUTO. The caller re-parses the candidate against the expected token sequence.
 */
export function resolveEnumConstants({ base, ours, theirs }) {
  const sideLists = [base, ours, theirs].map((document) => document.enumLists ?? [])
  if (sideLists.some((side) => side.length !== 1)) return null
  const [baseList] = sideLists[0]
  const [ourList] = sideLists[1]
  const [theirList] = sideLists[2]
  if (baseList.name !== ourList.name || baseList.name !== theirList.name) return null
  const baseNames = constantNames(baseList)
  if (!baseNames.length) return null
  const ourNames = constantNames(ourList)
  const theirNames = constantNames(theirList)
  const ourAdded = insertedNames(baseNames, ourNames)
  const theirAdded = insertedNames(baseNames, theirNames)
  if (!ourAdded || !theirAdded) return null
  if (!ourAdded.length && !theirAdded.length) return null

  const ourAppend = !ourAdded.length || appendedAtEnd(ourNames, ourAdded)
  const theirAppend = !theirAdded.length || appendedAtEnd(theirNames, theirAdded)
  if (ourAdded.length && theirAdded.length && !(ourAppend && theirAppend)) return null

  let mergedNames
  if (!ourAdded.length) mergedNames = [...theirNames]
  else if (!theirAdded.length) mergedNames = [...ourNames]
  else {
    // Both branches appended: branch 1's full list, then branch 2's additions that branch 1 did
    // not already add - a constant both branches appended sits in ourNames once and is kept once.
    const ourNameSet = new Set(ourNames)
    mergedNames = [...ourNames, ...theirAdded.filter((name) => !ourNameSet.has(name))]
  }

  const firstConstant = ourList.constants[0]
  const lastConstant = ourList.constants.at(-1)
  const bodyText = ours.text.slice(ourList.bodyRange.startIndex, ourList.bodyRange.endIndex)
  const multiline = bodyText.includes('\n')
  // The style source is the second constant when the list has one - its line carries the list's
  // indent even when the first constant shares the opening brace's line.
  const styleSource = ourList.constants[1] ?? ourList.constants[0]
  const indent = lineIndentAt(ours.text, styleSource.startIndex)
  const separator = multiline ? `,\n${indent}` : ', '
  const text = applyEdits(ours.text, [{
    startIndex: firstConstant.startIndex,
    endIndex: lastConstant.endIndex,
    newText: mergedNames.join(separator),
  }])

  const expectedTokens = []
  for (const token of ours.tokens) {
    if (token.startIndex < firstConstant.startIndex) expectedTokens.push(token.text)
  }
  mergedNames.forEach((name, index) => {
    if (index) expectedTokens.push(',')
    expectedTokens.push(name)
  })
  for (const token of ours.tokens) {
    if (token.startIndex >= lastConstant.endIndex) expectedTokens.push(token.text)
  }

  const bothAdded = ourAdded.length > 0 && theirAdded.length > 0
  const appendSafe = !bothAdded
    && ((ourAdded.length === 0 || ourAppend) && (theirAdded.length === 0 || theirAppend))
  const kind = bothAdded || !appendSafe ? 'SUGGESTION' : 'AUTO'
  const shared = theirAdded.filter((name) => ourAdded.includes(name))
  const orderNote = bothAdded
    ? 'base order, then branch 1, then branch 2 (both branches appended)'
    : ourAdded.length
      ? "branch 1's order kept; branch 2 added nothing"
      : "branch 2's order kept, its insertion in place; branch 1 added nothing"

  return {
    result: result(kind, 'ENUM_CONSTANT_UNION',
      `The branches add constants to the one enum \`${baseList.name}\`: branch 1 adds `
        + `${ourAdded.length ? ourAdded.join(', ') : 'nothing'}, branch 2 adds `
        + `${theirAdded.length ? theirAdded.join(', ') : 'nothing'}. Merged the union in `
        + `${orderNote}, keeping branch 1's list style`
        + `${multiline ? ' (one constant per line)' : ' (single line)'} and leaving the `
        + 'terminator after the last constant untouched. '
        + (kind === 'SUGGESTION'
          ? 'The candidate is a suggestion because constant order can carry ordinal meaning.'
          : 'Every existing constant keeps its order, so the append is safe to accept.'),
      [
        `one enum per side: ${baseList.name}`,
        `base constants in order: ${baseNames.join(', ')}`,
        `branch 1 adds ${ourAdded.length ? ourAdded.join(', ') : 'nothing'}`,
        `branch 2 adds ${theirAdded.length ? theirAdded.join(', ') : 'nothing'}`,
        `merged order: ${orderNote}`
          + `${shared.length ? ` (shared ${shared.join(', ')} kept once)` : ''}`,
        `list style from branch 1: ${multiline ? 'one constant per line' : 'single line'}`,
        'every constant is a bare identifier; a valued or argument-carrying constant declines',
        'the terminator after the last constant is untouched where it sits',
      ],
      { text }),
    expectedTokens,
  }
}