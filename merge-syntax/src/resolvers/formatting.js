import { result } from './common.js'

/**
 * The whitespace before, between, and after the leaf tokens. With the same token stream in all
 * three versions these gaps are the only thing a formatting change can touch.
 */
export function formattingGaps(document) {
  const gaps = []
  let cursor = 0
  for (const token of document.tokens) {
    if (token.startIndex < cursor) return null
    gaps.push(document.text.slice(cursor, token.startIndex))
    cursor = token.endIndex
  }
  gaps.push(document.text.slice(cursor))
  return gaps
}

export function sameTokens(left, right) {
  return left.tokens.length === right.tokens.length
    && left.tokens.every((token, index) => token.text === right.tokens[index].text)
}

function gapLabel(index, tokens) {
  if (index === 0) return 'leading whitespace'
  if (index === tokens.length) return 'trailing whitespace'
  return `whitespace after ${JSON.stringify(tokens[index - 1].text.slice(0, 30))}`
}

/**
 * The base line whose formatting a gap belongs to. A newline gap is the indentation or blank
 * lines before the next token, so it belongs to that next token's base line; a gap inside one
 * line belongs to that line. Two branches editing different gaps on the same base line still
 * touch the same section and need a reviewer.
 */
function gapOwnerLine(tokens, index) {
  if (!tokens.length) return 1
  if (index === 0) return tokens[0].startLine
  const previous = tokens[index - 1]
  const next = tokens[index]
  return next && next.startLine > previous.startLine ? next.startLine : previous.startLine
}

/**
 * Three-way formatting merge when base, branch 1, and branch 2 have the same leaf-token stream
 * and syntax-tree shape. A branch's gap bytes win where the other branch left that gap at base,
 * and changes on different base lines compose. Changes to the same base line need a reviewer.
 */
export function resolveFormatting({ base, ours, theirs }) {
  if (ours.text === theirs.text) {
    return result('AUTO', 'IDENTICAL_SIDES',
      'Both sides are byte-identical; either is the merge result.',
      ['ours.text == theirs.text'],
      { text: ours.text })
  }

  // Formatting equivalence is a three-way claim. If any side has a different syntax tree or
  // code tokens, another resolver (or the manual boundary) owns the difference.
  if (base.structure !== ours.structure || ours.structure !== theirs.structure) return null
  if (!sameTokens(base, ours) || !sameTokens(base, theirs)) return null

  const baseGaps = formattingGaps(base)
  const ourGaps = formattingGaps(ours)
  const theirGaps = formattingGaps(theirs)
  if (!baseGaps || !ourGaps || !theirGaps) return null
  if (baseGaps.length !== ourGaps.length || baseGaps.length !== theirGaps.length) return null

  const chosen = []
  const conflictGaps = []
  const ourLines = new Set()
  const theirLines = new Set()
  let keptOurs = 0
  let tookTheirs = 0
  let bothChangedSame = 0
  for (let index = 0; index < baseGaps.length; index++) {
    const baseGap = baseGaps[index]
    const ourGap = ourGaps[index]
    const theirGap = theirGaps[index]
    if (ourGap === theirGap) {
      chosen.push(ourGap)
      if (ourGap !== baseGap) bothChangedSame++
    } else if (ourGap === baseGap) {
      chosen.push(theirGap)
      tookTheirs++
      theirLines.add(gapOwnerLine(base.tokens, index))
    } else if (theirGap === baseGap) {
      chosen.push(ourGap)
      keptOurs++
      ourLines.add(gapOwnerLine(base.tokens, index))
    } else {
      conflictGaps.push(index)
      chosen.push(ourGap)
      ourLines.add(gapOwnerLine(base.tokens, index))
      theirLines.add(gapOwnerLine(base.tokens, index))
    }
  }

  const evidence = ['token streams and syntax-tree shapes compare equal in base, branch 1 and branch 2']
  const overlappingLines = [...ourLines].filter((line) => theirLines.has(line)).sort((left, right) => left - right)
  if (overlappingLines.length) {
    evidence.push(`both branches changed formatting on base line(s): ${overlappingLines.join(', ')}`)
    return result('REVIEW', 'FORMATTING_EQUIVALENT',
      'Both branches reformatted the same section differently (base line(s) '
        + `${overlappingLines.join(', ')}). The code tokens and syntax-tree shape are identical, `
        + 'so a person only needs to choose the desired formatting.',
      evidence,
      {
        text: null,
        diagnostics: conflictGaps.map((index) => `${gapLabel(index, ours.tokens)} changed differently from base`),
      })
  }

  evidence.push(
    `kept branch 1 formatting in ${keptOurs} gap(s)`,
    `took branch 2 formatting in ${tookTheirs} gap(s)`,
    `${bothChangedSame} gap(s) changed identically on both branches`,
  )
  let text = chosen[0] ?? ''
  for (let index = 0; index < ours.tokens.length; index++) {
    text += ours.tokens[index].text + chosen[index + 1]
  }
  return result('AUTO', 'FORMATTING_EQUIVALENT',
    'Merged the whitespace-only changes gap by gap against base. Took branch 2\'s exact formatting '
      + 'where branch 1 still matched base, and kept branch 1\'s where branch 2 still matched base. '
      + 'No code token was changed or reprinted.',
    evidence,
    { text })
}
