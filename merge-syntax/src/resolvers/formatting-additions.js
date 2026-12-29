import { result, tokenTexts } from './common.js'
import { formattingGaps, sameTokens } from './formatting.js'

function tokenEquals(left, right) {
  return left.type === right.type && left.text === right.text
}

/**
 * Map every theirs token to its base index, or -1 when it is inserted. A null result means the
 * diff has removals or replacements (no full subsequence), which this narrow rule does not claim.
 */
function mapInsertedTokens(baseTokens, theirTokens) {
  const rows = baseTokens.length + 1
  const cols = theirTokens.length + 1
  if (rows * cols > 4_000_000) return null
  const table = Array.from({ length: rows }, () => new Uint32Array(cols))
  for (let i = baseTokens.length - 1; i >= 0; i--) {
    for (let j = theirTokens.length - 1; j >= 0; j--) {
      table[i][j] = tokenEquals(baseTokens[i], theirTokens[j])
        ? table[i + 1][j + 1] + 1
        : Math.max(table[i + 1][j], table[i][j + 1])
    }
  }
  if (table[0][0] !== baseTokens.length) return null

  const mapping = new Array(theirTokens.length).fill(-1)
  let i = 0
  let j = 0
  while (i < baseTokens.length && j < theirTokens.length) {
    if (tokenEquals(baseTokens[i], theirTokens[j])) {
      mapping[j] = i
      i++
      j++
    } else if (table[i + 1][j] >= table[i][j + 1]) {
      i++
    } else {
      j++
    }
  }
  return mapping
}

function insertedRuns(mapping) {
  const runs = []
  let start = -1
  for (let index = 0; index <= mapping.length; index++) {
    if (index < mapping.length && mapping[index] < 0) {
      if (start < 0) start = index
    } else if (start >= 0) {
      runs.push({ start, end: index })
      start = -1
    }
  }
  return runs
}

function unitTokens(document, unit) {
  return document.tokens
    .map((token, index) => ({ token, index }))
    .filter(({ token }) => token.startIndex >= unit.startIndex && token.endIndex <= unit.endIndex)
}

/** A declaration's tokens plus its trailing member separator when the grammar leaves it outside. */
function memberTokens(document, unit) {
  const tokens = unitTokens(document, unit)
  let cursor = tokens.at(-1)?.index + 1
  while (cursor < document.tokens.length && [';', ','].includes(document.tokens[cursor].text)) {
    tokens.push({ token: document.tokens[cursor], index: cursor })
    cursor++
  }
  return tokens
}

function unitIdentity(unit) {
  return `${unit.kind}:${unit.names.join(',')}`
}

function sameTokenTypes(left, right) {
  return left.length === right.length
    && left.every((entry, index) => entry.token.type === right[index].token.type)
}

function lineIndentAt(text, index) {
  const lineStart = text.lastIndexOf('\n', index - 1) + 1
  return /^[ \t]*/.exec(text.slice(lineStart, index))[0]
}

/** Take the token texts of the newly added declaration, but branch 1's internal whitespace. */
function styleAddedUnit(templateDocument, templateTokens, addedTokens) {
  let text = addedTokens[0].token.text
  for (let index = 0; index + 1 < addedTokens.length; index++) {
    const gap = templateDocument.text.slice(
      templateTokens[index].token.endIndex,
      templateTokens[index + 1].token.startIndex,
    )
    text += gap + addedTokens[index + 1].token.text
  }
  return text
}

function styleFromOwnText(document, tokens) {
  let text = tokens[0].token.text
  for (let index = 0; index + 1 < tokens.length; index++) {
    text += document.text.slice(tokens[index].token.endIndex, tokens[index + 1].token.startIndex)
      + tokens[index + 1].token.text
  }
  return text
}

function insertIntoGap(gap, snippet, indent) {
  const lastNewline = gap.lastIndexOf('\n')
  if (lastNewline < 0) return null
  const eol = lastNewline > 0 && gap[lastNewline - 1] === '\r' ? '\r\n' : '\n'
  return gap.slice(0, lastNewline + 1) + indent + snippet + eol + gap.slice(lastNewline + 1)
}

function rebuild(ours, gapIndex, newGap) {
  const gaps = formattingGaps(ours)
  if (!gaps || gapIndex >= gaps.length) return null
  gaps[gapIndex] = newGap
  let text = gaps[0]
  for (let index = 0; index < ours.tokens.length; index++) {
    text += ours.tokens[index].text + gaps[index + 1]
  }
  return text
}

/**
 * Merge a formatting-only branch 1 with a branch 2 that adds exactly one complete declaration.
 *
 * The leaf-token evidence proves what branch 2 adds and where; the AST units prove the inserted
 * token run is a whole declared member, not arbitrary inserted statements. A same-kind,
 * same-token-shape declaration already in branch 1 supplies its internal whitespace, while branch
 * 1's line indentation supplies the new declaration's margin. The candidate is verified again by
 * the caller against branch 2's tokens and syntax tree.
 */
export function resolveFormattingPreservingAddition({ base, ours, theirs }) {
  if (ours.text === base.text) return null
  if (!sameTokens(base, ours) || base.structure !== ours.structure) return null
  if (theirs.text === base.text || theirs.text === ours.text) return null

  const mapping = mapInsertedTokens(base.tokens, theirs.tokens)
  if (!mapping) return null
  const runs = insertedRuns(mapping)
  if (runs.length !== 1) return null
  const run = runs[0]
  const addedTokens = unitTokens(theirs, {
    startIndex: theirs.tokens[run.start].startIndex,
    endIndex: theirs.tokens[run.end - 1].endIndex,
  })
  if (addedTokens.length !== run.end - run.start) return null

  const candidates = theirs.units
    .map((unit) => ({ unit, tokens: memberTokens(theirs, unit) }))
    .filter(({ tokens }) => tokens.length === addedTokens.length
      && tokens[0].index === addedTokens[0].index
      && tokens.at(-1).index === addedTokens.at(-1).index)
  if (candidates.length !== 1) return null
  const addedUnit = candidates[0].unit
  if (base.units.some((unit) => unitIdentity(unit) === unitIdentity(addedUnit))) return null
  if (!addedUnit.names.length) return null

  const templateVariants = ours.units
    .filter((unit) => unit.kind === addedUnit.kind)
    .map((unit) => ({ unit, tokens: memberTokens(ours, unit) }))
    .filter(({ tokens }) => sameTokenTypes(tokens, addedTokens))
  if (!templateVariants.length) return null

  const matchedBefore = mapping.slice(0, run.start).filter((value) => value >= 0).length
  const oursAnchor = matchedBefore > 0 ? ours.tokens[matchedBefore - 1].startIndex : 0
  const template = templateVariants
    .sort((left, right) => Math.abs(left.unit.startIndex - oursAnchor)
      - Math.abs(right.unit.startIndex - oursAnchor))[0]
  const indent = lineIndentAt(ours.text, template.unit.startIndex)
  const snippet = styleAddedUnit(ours, template.tokens, addedTokens)
  const newGap = insertIntoGap(formattingGaps(ours)[matchedBefore], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(ours, matchedBefore, newGap)
  if (text === null) return null

  return result('AUTO', 'FORMATTING_PRESERVING_ADDITION',
    `Branch 1 only reformatted the file; branch 2 added ${addedUnit.kind} `
      + `${addedUnit.names.join(', ')}. Inserted the new declaration into branch 1's formatting `
      + 'using the existing matching-shape declaration as its style template.',
    [
      `branch 1 tokens equal base tokens (${base.tokens.length} leaf tokens)`,
      `branch 2 adds exactly one complete ${addedUnit.kind} declaration: ${addedUnit.names.join(', ')}`,
      `formatting template: branch 1 ${template.unit.kind} ${template.unit.names.join(', ')}`,
    ],
    { text })
}

/**
 * A formatting-only branch 1 is semantically base. Any branch 2 text that still parses is
 * therefore a valid application of the incoming changes on that same code, with no local
 * semantic edit to collide with. Take branch 2's text verbatim: it keeps every incoming change,
 * including changes this engine has no structural rule for. The more specific
 * FORMATTING_PRESERVING_ADDITION candidate above may already have preserved branch 1's layout.
 */
export function resolveIncomingOnFormattingOnly({ base, ours, theirs }) {
  if (ours.text === base.text) return null
  if (!sameTokens(base, ours) || base.structure !== ours.structure) return null
  return result('AUTO', 'INCOMING_ON_FORMATTING_ONLY',
    'Branch 1 differs from base only in whitespace and has the same syntax-tree shape, so it '
      + 'adds no semantic change to conflict with branch 2. Took branch 2\'s text verbatim; '
      + 'this keeps every incoming change. Its formatting is also branch 2\'s.',
    [
      'branch 1 has the same leaf tokens and syntax-tree shape as base',
      'only whitespace differs between base and branch 1',
      'branch 2 therefore applies to the same code with no competing semantic edit',
    ],
    { text: theirs.text })
}

function addedUnitFromRun(document, run) {
  const addedTokens = unitTokens(document, {
    startIndex: document.tokens[run.start].startIndex,
    endIndex: document.tokens[run.end - 1].endIndex,
  })
  if (addedTokens.length !== run.end - run.start) return null
  const candidates = document.units
    .map((unit) => ({ unit, tokens: memberTokens(document, unit) }))
    .filter(({ tokens }) => tokens.length === addedTokens.length
      && tokens[0].index === addedTokens[0].index
      && tokens.at(-1).index === addedTokens.at(-1).index)
  if (candidates.length !== 1) return null
  return { unit: candidates[0].unit, tokens: addedTokens }
}

function simpleQualifiedName(tokens) {
  if (!tokens.length || tokens.length % 2 === 0) return null
  for (let index = 0; index < tokens.length; index++) {
    if (index % 2 === 0) {
      if (!/^[A-Za-z_$][\w$]*$/.test(tokens[index].text)) return null
    } else if (tokens[index].text !== '.') return null
  }
  return tokens.map((token) => token.text).join('')
}

/** Parse the token run a branch inserted as a Java `implements` type list. */
function implementsClause(document, run) {
  const runTokens = document.tokens.slice(run.start, run.end)
  if (runTokens[0]?.text !== 'implements') return null
  const items = []
  let current = []
  for (const token of runTokens.slice(1)) {
    if (token.text === ',') {
      const name = simpleQualifiedName(current)
      if (!name) return null
      items.push({ name, tokens: current })
      current = []
    } else {
      current.push(token)
    }
  }
  const last = simpleQualifiedName(current)
  if (!last) return null
  items.push({ name: last, tokens: current })
  if (new Set(items.map((item) => item.name)).size !== items.length) return null
  return items
}

/**
 * Both branches may create a list parent that base does not have. The first narrow case is an
 * `implements Foo` clause on one side and `implements Bar` on the other, inserted at the same
 * class-header boundary before `{`. The languages that spell it with the literal `implements`
 * keyword are Java, J# (the Java compatibility profile), and TypeScript — JavaScript has no
 * such keyword, so it is deliberately absent. Plain or dotted names only; order is branch 1 then
 * branch 2, duplicates are included once, and the result is a suggestion because member/type
 * order can carry policy meaning.
 */
function resolveNewImplementsClause({ base, ours, theirs, ourRun, theirRun, boundary }) {
  if (!['java', 'jsharp', 'typescript'].includes(base.language)) return null
  if (base.tokens[boundary]?.text !== '{') return null
  const ourItems = implementsClause(ours, ourRun)
  const theirItems = implementsClause(theirs, theirRun)
  if (!ourItems || !theirItems) return null
  const ourNames = new Set(ourItems.map((item) => item.name))
  const missing = theirItems.filter((item) => !ourNames.has(item.name))
  const insertAt = ours.tokens[ourRun.end - 1].endIndex
  const text = missing.length
    ? ours.text.slice(0, insertAt) + ', ' + missing.map((item) => item.name).join(', ')
      + ours.text.slice(insertAt)
    : ours.text
  const expectedTokens = ours.tokens.map((token) => token.text)
  expectedTokens.splice(ourRun.end, 0, ...missing.flatMap((item) =>
    [',', ...item.tokens.map((token) => token.text)]))
  return {
    result: result('SUGGESTION', 'NEW_CONTAINER_UNION',
      'Both branches create the missing `implements` list parent at the same class-header '
        + 'boundary. Merged the plain interface names in branch 1-then-branch 2 order, with no '
        + 'duplicate. The candidate is a suggestion because the list order is retained, not '
        + 'declared semantically irrelevant.',
      [
        `branch 1 adds implements ${ourItems.map((item) => item.name).join(', ')}`,
        `branch 2 adds implements ${theirItems.map((item) => item.name).join(', ')}`,
        `new list parent inserted before the same class-body boundary after ${boundary} base tokens`,
        missing.length
          ? `these branch 2 names were not present on branch 1: ${missing.map((item) => item.name).join(', ')}`
          : 'branch 1 already includes every branch 2 interface name',
      ],
      { text }),
    expectedTokens,
  }
}

/**
 * Member-keyed merge when both branches add a distinct declaration at the same base boundary.
 *
 * Only pure token insertions are accepted: every base token remains, in order, and each side's
 * single inserted run must be exactly one whole declaration unit. Different keys compose in
 * branch 1-then-branch 2 order; a same-kind/same-name addition is a REVIEW. New declarations are
 * styled from an existing same-token-shape declaration in branch 1. The compose order is a
 * configuration choice (config.js `options.order`): 'ours-first' (default) or 'theirs-first'. The
 * `implements`-clause union (NEW_CONTAINER_UNION) inside this rule keeps the fixed branch 1 order.
 */
export function resolveAdditiveDeclarations({ base, ours, theirs }, options = {}) {
  const oursMapping = mapInsertedTokens(base.tokens, ours.tokens)
  const theirsMapping = mapInsertedTokens(base.tokens, theirs.tokens)
  if (!oursMapping || !theirsMapping) return null
  const oursRuns = insertedRuns(oursMapping)
  const theirsRuns = insertedRuns(theirsMapping)
  if (oursRuns.length !== 1 || theirsRuns.length !== 1) return null
  const [ourRun] = oursRuns
  const [theirRun] = theirsRuns
  const oursBoundary = oursMapping.slice(0, ourRun.start).filter((value) => value >= 0).length
  const theirsBoundary = theirsMapping.slice(0, theirRun.start).filter((value) => value >= 0).length
  if (oursBoundary !== theirsBoundary) return null
  const clause = resolveNewImplementsClause({
    base, ours, theirs, ourRun, theirRun, boundary: oursBoundary,
  })
  if (clause) return clause
  const ourAdded = addedUnitFromRun(ours, ourRun)
  const theirAdded = addedUnitFromRun(theirs, theirRun)
  if (!ourAdded || !theirAdded) return null
  if (ourAdded.unit.kind !== theirAdded.unit.kind) return null

  const baseKeys = new Set(base.units.map(unitIdentity))
  const ourKey = unitIdentity(ourAdded.unit)
  const theirKey = unitIdentity(theirAdded.unit)
  if (baseKeys.has(ourKey) || baseKeys.has(theirKey)) return null
  if (ourKey === theirKey) {
    return {
      result: result('REVIEW', 'ADDITIVE_DECLARATIONS',
        `Both branches add the same ${ourAdded.unit.kind} declaration: ${ourAdded.unit.names.join(', ')}. `
          + 'Two declarations with the same member key need a human choice.',
        [`branch 1 adds ${ourKey}`, `branch 2 adds ${theirKey}`]),
      expectedTokens: null,
    }
  }

  // The compose order is a configuration choice (config.js `options.order`): the anchor side's
  // declaration stays in its branch's layout and the other side's declaration is spliced in after
  // it, styled from an anchor-side template of the same shape. The default anchor is branch 1.
  const theirsFirst = (options?.order ?? 'ours-first') === 'theirs-first'
  const anchorDoc = theirsFirst ? theirs : ours
  const anchorMapping = theirsFirst ? theirsMapping : oursMapping
  const anchorAdded = theirsFirst ? theirAdded : ourAdded
  const anchorBoundary = theirsFirst ? theirsBoundary : oursBoundary
  const snippetDoc = theirsFirst ? ours : theirs
  const snippetAdded = theirsFirst ? ourAdded : theirAdded
  const anchorKey = theirsFirst ? theirKey : ourKey
  const snippetKey = theirsFirst ? ourKey : theirKey
  const anchorLabel = theirsFirst ? 'branch 2' : 'branch 1'
  const snippetLabel = theirsFirst ? 'branch 1' : 'branch 2'
  const orderPhrase = theirsFirst ? 'branch 2-then-branch 1' : 'branch 1-then-branch 2'
  const templates = anchorDoc.units
    .filter((unit) => unit.kind === snippetAdded.unit.kind)
    .map((unit) => ({ unit, tokens: memberTokens(anchorDoc, unit) }))
    .filter(({ tokens }) => sameTokenTypes(tokens, snippetAdded.tokens))
  const anchor = anchorBoundary > 0 ? anchorDoc.tokens[anchorBoundary - 1].startIndex : 0
  const template = templates.sort((left, right) =>
    Math.abs(left.unit.startIndex - anchor) - Math.abs(right.unit.startIndex - anchor))[0]
  const attributeFallback = !template && snippetAdded.unit.kind === 'attribute'
  if (!template && !attributeFallback) return null
  const indent = template
    ? lineIndentAt(anchorDoc.text, template.unit.startIndex)
    : lineIndentAt(anchorDoc.text, anchor)
  const snippet = template
    ? styleAddedUnit(anchorDoc, template.tokens, snippetAdded.tokens)
    : styleFromOwnText(snippetDoc, snippetAdded.tokens)
  const nextMatched = anchorMapping.findIndex((baseIndex) => baseIndex >= anchorBoundary)
  const gapIndex = nextMatched >= 0 ? nextMatched : anchorDoc.tokens.length
  const newGap = insertIntoGap(formattingGaps(anchorDoc)[gapIndex], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(anchorDoc, gapIndex, newGap)
  if (text === null) return null

  const anchorTokens = anchorAdded.tokens.map(({ token }) => token.text)
  const snippetTokens = snippetAdded.tokens.map(({ token }) => token.text)
  const expectedTokens = []
  for (let boundary = 0; boundary <= base.tokens.length; boundary++) {
    if (boundary === anchorBoundary) expectedTokens.push(...anchorTokens, ...snippetTokens)
    if (boundary < base.tokens.length) expectedTokens.push(base.tokens[boundary].text)
  }
  return {
    result: result('SUGGESTION', 'ADDITIVE_DECLARATIONS',
      `Both branches add a distinct ${ourAdded.unit.kind} declaration at the same anchor. `
        + `Kept ${anchorKey} from ${anchorLabel} and ${snippetKey} from ${snippetLabel}, `
        + `in ${orderPhrase} order, `
        + (template
          ? `using a same-shape ${anchorLabel} declaration as the style template. `
          : `keeping ${snippetLabel}'s attribute-and-docstring layout because ${anchorLabel} has no same-shape attribute template. `)
        + 'The candidate is a '
        + 'suggestion because member order can be semantically significant.',
      [
        'all base tokens remain in order in both branches',
        `branch 1 adds ${ourKey}`,
        `branch 2 adds ${theirKey}`,
        `candidate order is ${orderPhrase} additions`,
        `insertion boundary after ${anchorBoundary} base tokens`,
        ...(attributeFallback
          ? [`${snippetLabel} attribute-and-docstring layout kept; no matching template in ${anchorLabel}`]
          : []),
      ],
      { text }),
    expectedTokens,
  }
}

function ourRunTokens(document, run) {
  return document.tokens.slice(run.start, run.end).map((token) => token.text)
}

/**
 * The declaration whose tokens are exactly the unmatched sequence, in order. The sequence may
 * skip a token the greedy alignment consumed as a match (the closing-brace ambiguity above);
 * the unit's own tokens are contiguous and are what the insertion carries.
 */
function matchUnitByTokens(document, unmatched) {
  for (const unit of document.units) {
    const tokens = memberTokens(document, unit)
    if (tokens.length !== unmatched.length) continue
    if (tokens.every((entry, index) => entry.token.text === unmatched[index].token.text
      && entry.token.type === unmatched[index].token.type)) {
      return { unit, tokens }
    }
  }
  return null
}

/**
 * The added declaration for the unmatched sequence, tolerating the greedy alignment's boundary
 * consumption at the HEAD of the insertion. The tail case needs no extra machinery: when the
 * declaration's LAST token equals the base token that follows it, the alignment matches that
 * token and leaves the base token unmatched, and the leftover repeats the declaration's last
 * token, so the exact sequence match of matchUnitByTokens already accepts it. The head case is
 * a rotation: when the declaration's FIRST k tokens equal the base tokens that follow the
 * insertion point, the alignment matches them there, and the unmatched sequence carries the
 * declaration's tokens k..n-1 followed by those k base tokens (which equal the declaration's
 * first k). One token of head consumption is the common case (an inserted `int summary()`'s
 * leading `int` against base's `int`); two is real too (a c3 `fn int summary()`'s `fn int`
 * against base's `fn int`), so every rotation is checked, not just one. The declaration's own
 * contiguous memberTokens remain what the insertion carries; a sequence that fits no rotation
 * of any unit matches nothing and declines.
 */
function matchInsertedUnit(document, unmatched) {
  const exact = matchUnitByTokens(document, unmatched)
  if (exact) return exact
  const count = unmatched.length
  if (count < 2) return null
  const same = (left, right) => left.token.text === right.token.text && left.token.type === right.token.type
  for (const unit of document.units) {
    const tokens = memberTokens(document, unit)
    if (tokens.length !== count) continue
    // Rotation by k: the greedy alignment consumed the unit's first k tokens against the base
    // tokens at the insertion boundary (they repeat there), so the unmatched sequence carries
    // the unit's tokens k..n-1 followed by those k base tokens, which equal the unit's first k.
    for (let k = 1; k < count; k++) {
      let headMatches = true
      for (let index = 0; index < count - k; index++) {
        if (!same(tokens[index + k], unmatched[index])) { headMatches = false; break }
      }
      if (!headMatches) continue
      let tailMatches = true
      for (let index = 0; index < k; index++) {
        if (!same(tokens[index], unmatched[count - k + index])) { tailMatches = false; break }
      }
      if (tailMatches) return { unit, tokens }
    }
  }
  return null
}

/**
 * One branch inserts exactly one complete declaration while the other adds nothing semantically.
 *
 * The one-sided-insertion shape of the 2026-12-28 merge (the block's HEAD side empty, DEV inserting one
 * complete method) at file level: the inserting branch is base plus unmatched tokens that are
 * exactly one whole `document.units` declaration's tokens, and that declaration's identity does
 * not exist in base. The untouched branch is token- and shape-identical to base — whitespace may
 * differ, because a formatting-only branch changed no structure here either.
 *
 * The token map proves purity (every base token remains in order on both sides; the unmatched
 * tokens are exactly one declaration's), so the union is the inserting branch's declaration,
 * placed into the untouched branch's gap layout. Unlike ADDITIVE_DECLARATIONS there is no
 * member-order choice — one insertion carries no order ambiguity — and the untouched branch
 * removed nothing (its tokens equal base's), so no removal can be resurrected; the result is
 * AUTO, verified by re-parsing against the expected token sequence.
 *
 * Statement-level insertions are not claimed: units are declarations, and unmatched tokens that
 * are not one whole unit (a body fragment, a stray token) decline to MANUAL. A whitespace-only
 * branch 1 against an incoming addition is claimed earlier by INCOMING_ON_FORMATTING_ONLY, so
 * this rule's untouched-side tolerance for whitespace is the symmetric orientation's answer.
 */
export function resolveOneSidedInsertion({ base, ours, theirs }) {
  for (const [inserting, untouched] of [[theirs, ours], [ours, theirs]]) {
    const claim = oneSidedInsertionClaim(base, inserting, untouched)
    if (claim) return claim
  }
  return null
}

/**
 * One branch inserts exactly one NEW complete declaration while the other branch makes disjoint
 * pure token insertions elsewhere. This is the "fusion" shape classic git merge-file fails on:
 * one side adds a method between two existing ones while the other side adds a parameter to a
 * later method's signature, and the token-level three-way merge fuses the two changes into a
 * conflict whose ours side carries base code the inserting branch never touched.
 *
 * The inserting side's evidence is ONE_SIDED_INSERTION's: the token map proves purity, the
 * unmatched token sequence is exactly one whole declaration unit (matched with
 * matchInsertedUnit, which reuses matchUnitByTokens and adds the head-consumption rotation the
 * fusion shape produces, and never a contiguous run of -1 mappings, which splits the insertion
 * and mis-detects this shape), and base does not have the declaration's identity. The other
 * side only has to be a pure token insertion (no removal, no replacement), and no other-side
 * insertion run may land in the declaration's gap, so the two changes compose.
 *
 * The declaration's boundary is computed at the UNIT level, not by token alignment: the
 * inserting side is base plus one declaration, so the declaration sits immediately before the
 * next base unit, and that unit's first base token index is the boundary. The candidate splices
 * the declaration's own text into the other side's layout at its gap, so the other side's edits
 * survive and the declaration takes the line indentation of the nearest same-kind unit there.
 * The result is AUTO: declaration order is fixed by base (the declaration lands exactly where
 * the inserting branch placed it) and neither change can resurrect or overwrite the other. The
 * caller verifies the candidate by re-parsing it against the expected token sequence.
 */
export function resolveInsertionUnion({ base, ours, theirs }) {
  for (const [inserting, other] of [[ours, theirs], [theirs, ours]]) {
    const claim = insertionUnionClaim(base, inserting, other)
    if (claim) return claim
  }
  return null
}

function insertionUnionClaim(base, inserting, other) {
  // The inserting side must be base plus pure token insertions, and the unmatched tokens must
  // be exactly one complete declaration.
  const insertingMap = mapInsertedTokens(base.tokens, inserting.tokens)
  if (!insertingMap) return null
  const unmatched = []
  for (let index = 0; index < insertingMap.length; index++) {
    if (insertingMap[index] < 0) unmatched.push({ token: inserting.tokens[index], index })
  }
  if (!unmatched.length) return null
  const added = matchInsertedUnit(inserting, unmatched)
  if (!added) return null
  const key = unitIdentity(added.unit)
  if (base.units.some((unit) => unitIdentity(unit) === key)) return null
  if (!added.unit.names.length) return null
  // The union must not duplicate a declaration: base lacks the identity (above), so if the other
  // branch carries it, that branch added it, and merging would keep two members under one name.
  // ADDITIVE_DECLARATIONS treats a same-key addition as a review; this rule declines the shape
  // instead, which falls through to MANUAL - the safe direction for an ambiguous name collision.
  if (other.units.some((unit) => unitIdentity(unit) === key)) return null

  // The inserting side's units must be base's units with exactly the added declaration at d.
  const d = inserting.units.indexOf(added.unit)
  if (d < 0 || inserting.units.length !== base.units.length + 1) return null
  for (let index = 0; index < base.units.length; index++) {
    const expected = index < d ? index : index + 1
    if (unitIdentity(inserting.units[expected]) !== unitIdentity(base.units[index])) return null
  }

  // The other side must be base plus pure token insertions only.
  const otherMap = mapInsertedTokens(base.tokens, other.tokens)
  if (!otherMap) return null

  // The unit-level boundary: the declaration sits immediately before the next base unit, so it
  // is that unit's first base token index (or the end of base when it is the last unit).
  let boundary
  if (d + 1 < inserting.units.length) {
    const nextTokens = unitTokens(base, base.units[d])
    if (!nextTokens.length) return null
    boundary = nextTokens[0].index
  } else {
    boundary = base.tokens.length
  }

  // A union needs an edit on the other side: with no other-side run the shape is the pure
  // one-sided insertion, which ONE_SIDED_INSERTION owns (it runs earlier in the pipeline), and
  // this rule does not claim that degenerate case.
  const runs = insertedRuns(otherMap)
  if (!runs.length) return null

  // Disjointness: no other-side insertion run may land in the same gap as the declaration. The
  // greedy alignment can shift a run's reported boundary by one when a run token repeats the
  // base token at the boundary (the same consumption that rotates the inserting side's
  // sequence), so each run claims the closed base interval between its surrounding matched
  // tokens, and a declaration boundary inside that interval is the same gap: ambiguous,
  // decline. runBoundaries keeps the boundary before each run for the expected-token walk.
  const runBoundaries = runs.map((run) => {
    const prevBase = run.start > 0 ? otherMap[run.start - 1] : -1
    return prevBase >= 0 ? prevBase + 1 : 0
  })
  for (const run of runs) {
    const low = run.start > 0 ? otherMap[run.start - 1] : 0
    const high = run.end < otherMap.length ? otherMap[run.end] : base.tokens.length
    if (boundary >= low && boundary <= high) return null
  }

  // Splice the declaration into the other side's layout at its gap.
  const gaps = formattingGaps(other)
  if (!gaps) return null
  const snippet = styleFromOwnText(inserting, added.tokens)
  const j = boundary < base.tokens.length
    ? otherMap.findIndex((baseIndex) => baseIndex === boundary)
    : -1
  const gapIndex = j >= 0 ? j : other.tokens.length
  // The anchor token's line drives the same-kind template choice, mirroring ONE_SIDED_INSERTION.
  const anchor = j > 0 ? other.tokens[j - 1].startIndex
    : j < 0 && other.tokens.length ? other.tokens[other.tokens.length - 1].startIndex
      : 0
  const template = other.units
    .filter((unit) => unit.kind === added.unit.kind)
    .sort((left, right) => Math.abs(left.startIndex - anchor) - Math.abs(right.startIndex - anchor))[0]
  const indent = template
    ? lineIndentAt(other.text, template.startIndex)
    : lineIndentAt(inserting.text, added.unit.startIndex)
  const newGap = insertIntoGap(gaps[gapIndex], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(other, gapIndex, newGap)
  if (text === null) return null

  // The expected token sequence: base tokens in order, with the declaration at its boundary and
  // each other-side run at its own boundary. The boundaries are disjoint, so at most one
  // insertion source lands at any boundary.
  const expectedTokens = []
  for (let b = 0; b <= base.tokens.length; b++) {
    if (b === boundary) expectedTokens.push(...added.tokens.map(({ token }) => token.text))
    for (let index = 0; index < runs.length; index++) {
      if (runBoundaries[index] === b) {
        expectedTokens.push(...other.tokens.slice(runs[index].start, runs[index].end)
          .map((token) => token.text))
      }
    }
    if (b < base.tokens.length) expectedTokens.push(base.tokens[b].text)
  }
  return {
    result: result('AUTO', 'DISJOINT_INSERTION_UNION',
      `One branch inserted exactly one complete ${added.unit.kind} declaration `
        + `(${added.unit.names.join(', ')}) while the other branch made a disjoint pure `
        + 'insertion edit elsewhere. The declaration is spliced into the other branch\'s layout '
        + 'at its unit-level boundary; the insertion boundaries differ, so the two changes '
        + 'compose without overlap.',
      [
        'all base tokens remain in order in both branches (pure insertion, no removal or replacement)',
        `the inserting branch adds exactly one complete ${added.unit.kind} declaration: ${added.unit.names.join(', ')}`,
        d + 1 < inserting.units.length
          ? `declaration boundary at base token ${boundary}, immediately before the next base declaration`
          : 'declaration appended after the last base declaration',
        `the other branch inserts ${runs.length} token run(s) at base boundary/boundaries ${runBoundaries.join(', ')}, disjoint from the declaration boundary`,
      ],
      { text }),
    expectedTokens,
  }
}

function oneSidedInsertionClaim(base, inserting, untouched) {
  // The untouched side added nothing semantically: same tokens, same tree shape. Whitespace may
  // differ - a formatting-only branch changed no structure here either.
  if (!sameTokens(untouched, base) || untouched.structure !== base.structure) return null

  const mapping = mapInsertedTokens(base.tokens, inserting.tokens)
  if (!mapping) return null
  const unmatched = []
  for (let index = 0; index < mapping.length; index++) {
    if (mapping[index] < 0) unmatched.push({ token: inserting.tokens[index], index })
  }
  if (!unmatched.length) return null
  // The greedy alignment can split one insertion in two when the inserted content ends with a
  // token identical to the base token that follows it - an inserted method's closing brace
  // against the class's closing brace - so the match is the unmatched TOKEN SEQUENCE against a
  // unit's tokens, not a contiguous run. A misalignment leaves a sequence no unit matches.
  const added = matchUnitByTokens(inserting, unmatched)
  if (!added) return null
  const key = unitIdentity(added.unit)
  if (base.units.some((unit) => unitIdentity(unit) === key)) return null
  if (!added.unit.names.length) return null

  const boundary = mapping.slice(0, unmatched[0].index).filter((value) => value >= 0).length
  const anchor = boundary > 0 ? untouched.tokens[boundary - 1].startIndex : 0
  // The anchor token's line is the previous member's BODY line in indentation languages
  // (Python's boundary token is `return 1` inside the method above), so the member-level indent
  // comes from a same-kind unit of the untouched side - the formatting-preserving addition's own
  // template idea - and from the inserting side's unit line when the untouched side has none.
  const template = untouched.units
    .filter((unit) => unit.kind === added.unit.kind)
    .sort((left, right) => Math.abs(left.startIndex - anchor) - Math.abs(right.startIndex - anchor))[0]
  const indent = template
    ? lineIndentAt(untouched.text, template.startIndex)
    : lineIndentAt(inserting.text, added.unit.startIndex)
  const snippet = styleFromOwnText(inserting, added.tokens)
  const gaps = formattingGaps(untouched)
  if (!gaps) return null
  const newGap = insertIntoGap(gaps[boundary], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(untouched, boundary, newGap)
  if (text === null) return null

  const expectedTokens = tokenTexts(base.tokens)
  expectedTokens.splice(boundary, 0, ...added.tokens.map(({ token }) => token.text))
  return {
    result: result('AUTO', 'ONE_SIDED_INSERTION',
      `One branch added nothing here and the other inserted exactly one complete ${added.unit.kind} `
        + `declaration: ${added.unit.names.join(', ')}. The untouched branch is token- and `
        + 'shape-identical to base, so nothing was removed and the union is the inserting '
        + 'branch\'s declaration placed into the untouched branch\'s layout.',
      [
        'all base tokens remain in order in both branches (pure insertion, no removal or replacement)',
        `the inserting branch adds exactly one complete ${added.unit.kind} declaration: ${added.unit.names.join(', ')}`,
        `the untouched branch has the same tokens and syntax-tree shape as base (${base.tokens.length} leaf tokens)`,
        `insertion boundary after ${boundary} base tokens`,
      ],
      { text }),
    expectedTokens,
  }
}

/**
 * The statements whose tokens are exactly the unmatched sequence, in order, as a contiguous run.
 * Mirrors matchUnitByTokens for statements: the greedy alignment can split an insertion, so the
 * match is the unmatched TOKEN SEQUENCE against one or more whole statements' tokens. A
 * misalignment leaves a sequence no statement run matches, and the caller declines.
 */
function matchStatementsByTokens(inserting, unmatched) {
  const want = unmatched.map((entry) => entry.token)
  const statements = (inserting.statements ?? [])
    .map((statement) => ({
      statement,
      tokens: inserting.tokens.filter((token) => token.startIndex >= statement.startIndex
        && token.endIndex <= statement.endIndex),
    }))
    .filter((entry) => entry.tokens.length)
  for (let start = 0; start < statements.length; start++) {
    const run = []
    for (let index = start; index < statements.length; index++) {
      run.push(statements[index])
      const runTokens = run.flatMap((entry) => entry.tokens)
      if (runTokens.length > want.length) break
      if (runTokens.length === want.length
        && runTokens.every((token, tokenIndex) => token.text === want[tokenIndex].text
          && token.type === want[tokenIndex].type)) {
        return {
          statements: run.map((entry) => entry.statement),
          tokens: run.flatMap((entry) => entry.tokens.map((token) => ({ token }))),
        }
      }
    }
  }
  return null
}

// A statement insertion is only claimed inside a method/function/constructor body; a class or
// container body's named children are declarations, which ONE_SIDED_INSERTION already claims.
const EXECUTABLE_BODY_KINDS = new Set(['method', 'function', 'constructor'])

/**
 * True when any matched statement overlaps a documentation range a unit claims. A statement that
 * is documentation (a Python docstring, a leading comment the adapter attaches as a unit doc) is
 * the documentation family's shape: DOCUMENTATION_ATTACHMENT owns its placement and its per-unit
 * three-way policy, including the both-sides disagreement that is a REVIEW. This family declines
 * rather than re-answering it as a plain statement.
 */
function docOwned(inserting, statements) {
  const docs = inserting.units.flatMap((unit) => unit.docs ?? [])
  return statements.some((statement) => docs.some((doc) => doc.startIndex < statement.endIndex
    && statement.startIndex < doc.endIndex))
}

/**
 * One branch inserts one or more complete statements inside a method/function body while the other
 * adds nothing semantically — the STATEMENT_ADD shape of the 2026-12-28 merge (the DispatchModule
 * handlerTable `conf.add` lines) at file level.
 *
 * The token map proves purity (every base token remains in order; the unmatched tokens are exactly
 * one or more whole statements'), and those statements must sit inside an executable body (a
 * method/function/constructor's bodyRange), not a class or container body. The engine's three-way
 * always has the base file, so the "did this statement exist before" tier is native: the map proves
 * nothing was removed, so the union is AUTO. Placement uses the inserting branch's own statement
 * indentation; the candidate is verified by re-parsing against the expected token sequence.
 *
 * Declaration-level insertions are claimed earlier by ONE_SIDED_INSERTION. A fragment (tokens that
 * are not one or more whole statements), a statement a unit claims as documentation (the
 * documentation family owns it), an insertion outside an executable body, or a changed untouched
 * side declines.
 */
export function resolveStatementInsertion({ base, ours, theirs }) {
  for (const [inserting, untouched] of [[theirs, ours], [ours, theirs]]) {
    const claim = statementInsertionClaim(base, inserting, untouched)
    if (claim) return claim
  }
  return null
}

function statementInsertionClaim(base, inserting, untouched) {
  // The untouched side added nothing semantically: same tokens, same tree shape. Whitespace may
  // differ - a formatting-only branch changed no structure here either.
  if (!sameTokens(untouched, base) || untouched.structure !== base.structure) return null

  const mapping = mapInsertedTokens(base.tokens, inserting.tokens)
  if (!mapping) return null
  const unmatched = []
  for (let index = 0; index < mapping.length; index++) {
    if (mapping[index] < 0) unmatched.push({ token: inserting.tokens[index], index })
  }
  if (!unmatched.length) return null

  const matched = matchStatementsByTokens(inserting, unmatched)
  if (!matched) return null
  if (docOwned(inserting, matched.statements)) return null

  // The statements must sit inside an executable body, not a class/container body.
  const start = matched.tokens[0].token.startIndex
  const end = matched.tokens.at(-1).token.endIndex
  const owner = inserting.units.find((unit) => unit.bodyRange
    && start >= unit.bodyRange.startIndex && end <= unit.bodyRange.endIndex
    && EXECUTABLE_BODY_KINDS.has(unit.kind))
  if (!owner) return null

  const boundary = mapping.slice(0, unmatched[0].index).filter((value) => value >= 0).length
  const indent = lineIndentAt(inserting.text, matched.statements[0].startIndex)
  const snippet = styleFromOwnText(inserting, matched.tokens)
  const gaps = formattingGaps(untouched)
  if (!gaps) return null
  const newGap = insertIntoGap(gaps[boundary], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(untouched, boundary, newGap)
  if (text === null) return null

  const expectedTokens = tokenTexts(base.tokens)
  expectedTokens.splice(boundary, 0, ...matched.tokens.map(({ token }) => token.text))
  const kinds = matched.statements.map((statement) => statement.type).join(', ')
  return {
    result: result('AUTO', 'STATEMENT_INSERTION',
      `One branch added nothing here and the other inserted ${matched.statements.length} complete `
        + `statement(s) inside the ${owner.kind} body (${kinds}). The untouched branch is token- and `
        + 'shape-identical to base, so nothing was removed and the union is the inserting '
        + "branch's statements placed into the untouched branch's layout.",
      [
        'all base tokens remain in order in both branches (pure insertion, no removal or replacement)',
        `the inserting branch adds ${matched.statements.length} complete statement(s) inside a ${owner.kind} body`,
        `the untouched branch has the same tokens and syntax-tree shape as base (${base.tokens.length} leaf tokens)`,
        `insertion boundary after ${boundary} base tokens`,
      ],
      { text }),
    expectedTokens,
  }
}

/**
 * The statement-level counterpart of DISJOINT_INSERTION_UNION, for the shape classic git always
 * stops on: BOTH branches insert complete statement(s) inside the same method/function body at the
 * SAME spot, so the two additions collide as an add/add change git cannot place by line number.
 * One side contributing nothing is STATEMENT_INSERTION's shape (it runs earlier); here neither side
 * is untouched, so that rule declines and this one claims the collision.
 *
 * The evidence is the same purity proof on both sides: every base token remains in order on each
 * branch, each branch's unmatched tokens are exactly one contiguous run of one or more whole
 * statements (matched with matchStatementsByTokens), and both runs land at the same base boundary
 * inside one executable body. Nothing was removed, so the union keeps both contributions: branch
 * 1's statements first, then branch 2's, spliced into branch 1's layout at that spot. The verdict
 * is a SUGGESTION, not an AUTO, because the order of two same-spot additions is a choice a
 * compiler-free rule cannot prove harmless - the same honesty ADDITIVE_DECLARATIONS and
 * NEW_CONTAINER_UNION apply to an order-bearing union. The order is a configuration choice
 * (config.js `options.order`): 'ours-first' (the default, branch 1 then branch 2) or 'theirs-first'.
 */
export function resolveStatementUnion({ base, ours, theirs }, options = {}) {
  const oursMap = mapInsertedTokens(base.tokens, ours.tokens)
  const theirsMap = mapInsertedTokens(base.tokens, theirs.tokens)
  if (!oursMap || !theirsMap) return null

  const ourUnmatched = []
  for (let index = 0; index < oursMap.length; index++) {
    if (oursMap[index] < 0) ourUnmatched.push(index)
  }
  const theirUnmatched = []
  for (let index = 0; index < theirsMap.length; index++) {
    if (theirsMap[index] < 0) theirUnmatched.push(index)
  }
  // A side that inserted nothing is the one-sided shape STATEMENT_INSERTION owns; this rule needs
  // both branches to have contributed. Each side's insertion must also be one contiguous run.
  if (!ourUnmatched.length || !theirUnmatched.length) return null
  const contiguous = (indices) => indices.every((value, index) => index === 0
    || value === indices[index - 1] + 1)
  if (!contiguous(ourUnmatched) || !contiguous(theirUnmatched)) return null
  const ourRunStart = ourUnmatched[0]
  const ourRunEnd = ourUnmatched.at(-1) + 1
  const theirRunStart = theirUnmatched[0]
  const theirRunEnd = theirUnmatched.at(-1) + 1

  // The collision: both runs insert after the same base token, so git reads one both-sides region.
  const oursBoundary = oursMap.slice(0, ourRunStart).filter((value) => value >= 0).length
  const theirsBoundary = theirsMap.slice(0, theirRunStart).filter((value) => value >= 0).length
  if (oursBoundary !== theirsBoundary) return null
  const boundary = oursBoundary

  const ourTokens = ourUnmatched.map((index) => ({ token: ours.tokens[index], index }))
  const theirTokens = theirUnmatched.map((index) => ({ token: theirs.tokens[index], index }))
  const oursMatched = matchStatementsByTokens(ours, ourTokens)
  const theirsMatched = matchStatementsByTokens(theirs, theirTokens)
  if (!oursMatched || !theirsMatched) return null
  if (docOwned(ours, oursMatched.statements) || docOwned(theirs, theirsMatched.statements)) return null

  const executableOwner = (document, matched) => {
    const start = matched.tokens[0].token.startIndex
    const end = matched.tokens.at(-1).token.endIndex
    return document.units.find((unit) => unit.bodyRange
      && start >= unit.bodyRange.startIndex && end <= unit.bodyRange.endIndex
      && EXECUTABLE_BODY_KINDS.has(unit.kind)) ?? null
  }
  const owner = executableOwner(ours, oursMatched)
  if (!owner || !executableOwner(theirs, theirsMatched)) return null

  // The union order is a configuration choice (config.js `options.order`): branch 1's statements
  // first by default, or branch 2's first. The layout is the anchor side's text; the other side's
  // statements are spliced in after the anchor run, styled from their own branch.
  const theirsFirst = (options?.order ?? 'ours-first') === 'theirs-first'
  const anchorDoc = theirsFirst ? theirs : ours
  const anchorMatched = theirsFirst ? theirsMatched : oursMatched
  const anchorRunEnd = theirsFirst ? theirRunEnd : ourRunEnd
  const snippetDoc = theirsFirst ? ours : theirs
  const snippetMatched = theirsFirst ? oursMatched : theirsMatched
  const indent = lineIndentAt(anchorDoc.text, anchorMatched.statements[0].startIndex)
  const snippet = styleFromOwnText(snippetDoc, snippetMatched.tokens)
  const gaps = formattingGaps(anchorDoc)
  if (!gaps) return null
  const newGap = insertIntoGap(gaps[anchorRunEnd], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(anchorDoc, anchorRunEnd, newGap)
  if (text === null) return null

  const ourRunTexts = ours.tokens.slice(ourRunStart, ourRunEnd).map((token) => token.text)
  const theirRunTexts = theirs.tokens.slice(theirRunStart, theirRunEnd).map((token) => token.text)
  const firstRunTexts = theirsFirst ? theirRunTexts : ourRunTexts
  const secondRunTexts = theirsFirst ? ourRunTexts : theirRunTexts
  const expectedTokens = []
  for (let index = 0; index <= base.tokens.length; index++) {
    if (index === boundary) expectedTokens.push(...firstRunTexts, ...secondRunTexts)
    if (index < base.tokens.length) expectedTokens.push(base.tokens[index].text)
  }
  const ourKinds = oursMatched.statements.map((statement) => statement.type).join(', ')
  const theirKinds = theirsMatched.statements.map((statement) => statement.type).join(', ')
  const orderLabel = theirsFirst ? 'theirs-first' : 'ours-first'
  const orderPhrase = theirsFirst
    ? 'keeps branch 2\'s statements then branch 1\'s at that spot'
    : 'keeps branch 1\'s statements then branch 2\'s at that spot'
  return {
    result: result('SUGGESTION', 'STATEMENT_UNION',
      `Both branches inserted complete statement(s) at the same spot inside the ${owner.kind} body: `
        + `branch 1 added ${oursMatched.statements.length} (${ourKinds}) and branch 2 added `
        + `${theirsMatched.statements.length} (${theirKinds}). Classic git flags this add/add as a `
        + `both-sides change and stops with markers. The union ${orderPhrase}; the candidate is a `
        + 'suggestion because the order of two same-spot additions can carry meaning.',
      [
        'all base tokens remain in order in both branches (pure insertion, no removal or replacement)',
        `branch 1 inserts ${oursMatched.statements.length} complete statement(s) inside a ${owner.kind} body`,
        `branch 2 inserts ${theirsMatched.statements.length} complete statement(s) inside the same body`,
        `both insertions land at base boundary ${boundary}, the add/add spot git cannot merge`,
        `union order is ${orderLabel} (config option order)`,
      ],
      { text }),
    expectedTokens,
  }
}
