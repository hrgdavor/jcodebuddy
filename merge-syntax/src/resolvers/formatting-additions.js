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
 * styled from an existing same-token-shape declaration in branch 1.
 */
export function resolveAdditiveDeclarations({ base, ours, theirs }) {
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

  const templates = ours.units
    .filter((unit) => unit.kind === theirAdded.unit.kind)
    .map((unit) => ({ unit, tokens: memberTokens(ours, unit) }))
    .filter(({ tokens }) => sameTokenTypes(tokens, theirAdded.tokens))
  const anchor = oursBoundary > 0 ? ours.tokens[oursBoundary - 1].startIndex : 0
  const template = templates.sort((left, right) =>
    Math.abs(left.unit.startIndex - anchor) - Math.abs(right.unit.startIndex - anchor))[0]
  const attributeFallback = !template && theirAdded.unit.kind === 'attribute'
  if (!template && !attributeFallback) return null
  const indent = template
    ? lineIndentAt(ours.text, template.unit.startIndex)
    : lineIndentAt(ours.text, anchor)
  const snippet = template
    ? styleAddedUnit(ours, template.tokens, theirAdded.tokens)
    : styleFromOwnText(theirs, theirAdded.tokens)
  const nextMatched = oursMapping.findIndex((baseIndex) => baseIndex >= oursBoundary)
  const gapIndex = nextMatched >= 0 ? nextMatched : ours.tokens.length
  const newGap = insertIntoGap(formattingGaps(ours)[gapIndex], snippet, indent)
  if (newGap === null) return null
  const text = rebuild(ours, gapIndex, newGap)
  if (text === null) return null

  const expectedTokens = []
  for (let boundary = 0; boundary <= base.tokens.length; boundary++) {
    if (boundary === oursBoundary) expectedTokens.push(...ourRunTokens(ours, ourRun))
    if (boundary === theirsBoundary) expectedTokens.push(...theirAdded.tokens.map(({ token }) => token.text))
    if (boundary < base.tokens.length) expectedTokens.push(base.tokens[boundary].text)
  }
  return {
    result: result('SUGGESTION', 'ADDITIVE_DECLARATIONS',
      `Both branches add a distinct ${ourAdded.unit.kind} declaration at the same anchor. `
        + `Kept ${ourKey} from branch 1 and ${theirKey} from branch 2, in branch 1-then-branch 2 order, `
        + (template
          ? 'using a same-shape branch 1 declaration as the style template. '
          : 'keeping branch 2\'s attribute-and-docstring layout because branch 1 has no same-shape attribute template. ')
        + 'The candidate is a '
        + 'suggestion because member order can be semantically significant.',
      [
        'all base tokens remain in order in both branches',
        `branch 1 adds ${ourKey}`,
        `branch 2 adds ${theirKey}`,
        'candidate order is branch 1 additions then branch 2 additions',
        `insertion boundary after ${oursBoundary} base tokens`,
        ...(attributeFallback ? ['branch 2 attribute-and-docstring layout kept; no matching template in branch 1'] : []),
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
