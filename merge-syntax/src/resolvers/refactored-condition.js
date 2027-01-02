/**
 * The structural fold: one branch refactored an if-condition into named variables, the other
 * branch added one boolean conjunct to the same condition as the base carried it.
 *
 * Line-wise the two branches no longer share a single line of the condition, so every line-based
 * reader - git included - flags the region or takes one side and loses the other. Read as
 * structure the conflict is small: the added conjunct belongs next to the atoms it qualifies, and
 * the local refactor gave those atoms a name. The rule folds the term into the declaration the
 * refactor named the disjunct's atoms after - as `&& !name` when the refactor named the negated
 * clause too, else as the term's own text - and leaves the local if lines exactly as they are.
 *
 * The shape this rule claims, and nothing wider: the other side's change to the file is confined
 * to one if-site's condition lines; the other side's condition and the base's have the same
 * disjuncts with exactly one disjunct differing by exactly one added conjunct; and in our side
 * exactly one boolean declaration carries the base's conjuncts of that disjunct. Anything else -
 * a term added to two disjuncts, a change outside the condition, a removed or restructured
 * conjunct, a slot the refactor left inline or split - returns null and the engine's line-wise
 * verdict stands. The scan is textual and says so in its own comments: a brace inside a literal
 * would be read as structure, the same mistake a reader of the raw lines makes.
 *
 * The textual vocabulary is java's: the declaration keyword `boolean` and the operators
 * `&&`/`||`/`!`. The other seven languages carry the same scenario in their own spelling
 * (const/bool declarations, and/or, python's if-elif), and there the rule finds no declaration
 * to fold into - those fixtures measure MANUAL, the boundary the rule honestly claims. The AST
 * parsers sit right beside this file (the vendored tree-sitter grammars), so a structural twin
 * of this rule is a recorded future comparison: which of the two is suited as the tester is
 * something to measure, not to assume. Until then the current approach stays, and the per-
 * language fixtures pin what it decides in every language.
 */
import { replaceRange } from '../edits.js'
import { result } from './common.js'

const STRATEGY = 'REFACTORED_CONDITION_ADDITION'

/** A single-line boolean declaration, or the first line of one whose expression runs on. */
const DECLARATION = /^\s*(?:final\s+)?boolean\s+(\w+)\s*=\s*(.*)$/

/** Whitespace collapsed to single spaces and trimmed: two readings of one expression, one text. */
const normalize = (text) => text.replace(/\s+/g, ' ').trim()

/** One if-site: the condition's lines in one side's text, and the line the block's brace opens on. */
function ifSites(lines) {
  const starts = []
  let offset = 0
  for (const line of lines) {
    starts.push(offset)
    offset += line.length + 1
  }
  const all = lines.join('\n')
  const lineOf = (at) => {
    let line = 0
    while (line + 1 < lines.length && starts[line + 1] <= at) line++
    return line
  }
  const out = []
  let inBlockComment = false
  for (let at = 0; at < all.length; at++) {
    const c = all[at]
    if (inBlockComment) {
      if (c === '*' && all[at + 1] === '/') {
        inBlockComment = false
        at++
      }
      continue
    }
    if (c === '/' && all[at + 1] === '/') {
      while (at < all.length && all[at] !== '\n') at++
      continue
    }
    if (c === '/' && all[at + 1] === '*') {
      inBlockComment = true
      at++
      continue
    }
    if (c === '"' || c === '\'') {
      at = skipLiteral(all, at)
      continue
    }
    if (c !== 'i' || all[at + 1] !== 'f' || (at > 0 && isWord(all[at - 1]))) continue
    let open = at + 2
    while (open < all.length && /\s/.test(all[open])) open++
    if (all[open] !== '(') continue
    const close = matchingParen(all, open)
    if (close < 0) continue
    const brace = braceAfter(all, close + 1)
    if (brace < 0) continue
    out.push({ startLine: lineOf(open), braceLine: lineOf(brace), condition: all.slice(open + 1, close) })
    at = brace
  }
  return out
}

function isWord(c) {
  return /[A-Za-z0-9_$]/.test(c)
}

function skipLiteral(text, at) {
  const quote = text[at]
  at++
  while (at < text.length && text[at] !== quote) {
    if (text[at] === '\\') at++
    at++
  }
  return at
}

/** The position of the parenthesis matching the one at `open`, or -1 when none closes. */
function matchingParen(text, open) {
  let depth = 0
  let inBlockComment = false
  for (let at = open; at < text.length; at++) {
    const c = text[at]
    if (inBlockComment) {
      if (c === '*' && text[at + 1] === '/') {
        inBlockComment = false
        at++
      }
      continue
    }
    if (c === '/' && text[at + 1] === '*') {
      inBlockComment = true
      at++
      continue
    }
    if (c === '/' && text[at + 1] === '/') {
      while (at < text.length && text[at] !== '\n') at++
      continue
    }
    if (c === '"' || c === '\'') {
      at = skipLiteral(text, at)
      continue
    }
    if (c === '(') depth++
    else if (c === ')') {
      depth--
      if (depth === 0) return at
    }
  }
  return -1
}

/** The line the block's brace opens on after `from`, skipping whitespace and comments, or -1. */
function braceAfter(text, from) {
  let inBlockComment = false
  for (let at = from; at < text.length; at++) {
    const c = text[at]
    if (inBlockComment) {
      if (c === '*' && text[at + 1] === '/') {
        inBlockComment = false
        at++
      }
      continue
    }
    if (c === '/' && text[at + 1] === '*') {
      inBlockComment = true
      at++
      continue
    }
    if (c === '/' && text[at + 1] === '/') {
      while (at < text.length && text[at] !== '\n') at++
      continue
    }
    if (/\s/.test(c)) continue
    return c === '{' ? at : -1
  }
  return -1
}

/**
 * The pieces `op` separates at nesting depth zero, literals and comments skipped: an operator
 * inside parentheses joins one piece, not two.
 */
function splitTop(text, op) {
  const out = []
  let depth = 0
  let inBlockComment = false
  let start = 0
  for (let at = 0; at < text.length; at++) {
    const c = text[at]
    if (inBlockComment) {
      if (c === '*' && text[at + 1] === '/') {
        inBlockComment = false
        at++
      }
      continue
    }
    if (c === '/' && text[at + 1] === '*') {
      inBlockComment = true
      at++
      continue
    }
    if (c === '/' && text[at + 1] === '/') {
      while (at < text.length && text[at] !== '\n') at++
      continue
    }
    if (c === '"' || c === '\'') {
      at = skipLiteral(text, at)
      continue
    }
    if (c === '(') depth++
    else if (c === ')') depth--
    else if (depth === 0 && text.startsWith(op, at)) {
      out.push(text.slice(start, at))
      at += op.length - 1
      start = at + 1
    }
  }
  out.push(text.slice(start))
  return out
}

/** The text inside one layer of parentheses when the whole string is wrapped in them, repeated. */
function unwrap(text) {
  let current = normalize(text)
  while (current.startsWith('(') && matchingParen(current, 0) === current.length - 1) {
    current = normalize(current.slice(1, -1))
  }
  return current
}

/** One disjunct's conjuncts: its wrapping parentheses unwrapped first, then split on top-level `&&`. */
const conjuncts = (disjunct) =>
  splitTop(unwrap(disjunct), '&&').map((conjunct) => normalize(unwrap(conjunct)))

/** The condition's disjuncts, each read as the conjuncts it joins with `&&`. */
const slots = (condition) => splitTop(condition, '||').map((disjunct) => conjuncts(disjunct))

/** The text inside a term's negation (`!(a && b)` reads as `a && b`), or null. */
function negatedInner(term) {
  const text = normalize(term)
  if (!text.startsWith('!(')) return null
  const close = matchingParen(text, 1)
  return close === text.length - 1 ? text.slice(2, close) : null
}

/**
 * The index whose removal turns the other side's conjunct list into the base's, or -1 when the
 * difference is not exactly one added conjunct. `&&` is commutative, so the added term may sit
 * anywhere in the conjunction.
 */
function removedIndex(baseConjuncts, theirsConjuncts) {
  if (theirsConjuncts.length !== baseConjuncts.length + 1) return -1
  for (let at = 0; at < theirsConjuncts.length; at++) {
    const without = [...theirsConjuncts]
    without.splice(at, 1)
    if (sameList(without, baseConjuncts)) return at
  }
  return -1
}

const sameList = (left, right) =>
  left.length === right.length && left.every((value, index) => value === right[index])

/** Whether the other side's change to the text sits wholly inside the site's condition lines. */
function confinedTo(site, baseLines, theirsLines) {
  for (let i = 0; i < site.startLine; i++) {
    if (baseLines[i] !== theirsLines[i]) return false
  }
  const tail = baseLines.length - site.braceLine - 1
  if (theirsLines.length < site.braceLine + 1 + tail) return false
  for (let i = 0; i < tail; i++) {
    if (baseLines[baseLines.length - tail + i] !== theirsLines[theirsLines.length - tail + i]) {
      return false
    }
  }
  return true
}

/**
 * Our side's boolean declarations: name, expression conjuncts, and the offset of the semicolon
 * that ends the expression - where the fold lands.
 */
function declarations(lines) {
  const starts = []
  let offset = 0
  for (const line of lines) {
    starts.push(offset)
    offset += line.length + 1
  }
  const out = []
  for (let at = 0; at < lines.length; at++) {
    const start = DECLARATION.exec(lines[at])
    if (!start) continue
    let expression = start[2]
    let endLine = at
    while (!expression.trim().endsWith(';') && endLine + 1 < lines.length) {
      endLine++
      expression += ' ' + lines[endLine].trim()
    }
    if (!expression.trim().endsWith(';')) continue
    const semicolon = lines[endLine].lastIndexOf(';')
    out.push({
      name: start[1],
      conjuncts: conjuncts(expression.trim().slice(0, -1)),
      insertIndex: starts[endLine] + semicolon,
    })
  }
  return out
}

/**
 * The fold candidate, or null when the three sides are not this shape.
 *
 * @param {object} context `{ base, ours, theirs }`: the three parsed documents
 * @returns an object with `text` and `edits`, or null
 */
export function resolveRefactoredCondition({ base, ours, theirs }) {
  const baseLines = base.text.split('\n')
  const theirsLines = theirs.text.split('\n')
  const oursLines = ours.text.split('\n')
  const baseSites = ifSites(baseLines)
  const theirsSites = ifSites(theirsLines)
  if (!baseSites.length || baseSites.length !== theirsSites.length) return null

  let changedSite = -1
  let changedSlot = -1
  let addedTerm = null
  for (let i = 0; i < baseSites.length; i++) {
    const baseSlots = slots(baseSites[i].condition)
    const theirsSlots = slots(theirsSites[i].condition)
    if (baseSlots.length !== theirsSlots.length) return null
    for (let k = 0; k < baseSlots.length; k++) {
      if (sameList(baseSlots[k], theirsSlots[k])) continue
      if (changedSite !== -1) return null // two sites or two disjuncts changed
      const at = removedIndex(baseSlots[k], theirsSlots[k])
      if (at < 0) return null // not one added conjunct
      changedSite = i
      changedSlot = k
      addedTerm = theirsSlots[k][at]
    }
  }
  if (changedSite === -1) return null
  const site = baseSites[changedSite]
  if (!confinedTo(site, baseLines, theirsLines)) return null

  const decls = declarations(oursLines)
  const slotConjuncts = slots(site.condition)[changedSlot]
  const owners = decls.filter((decl) => sameList(decl.conjuncts, slotConjuncts))
  if (owners.length !== 1) return null // the refactor left the slot inline or split it
  const owner = owners[0]

  const inner = negatedInner(addedTerm)
  let reference = addedTerm
  if (inner !== null) {
    const innerConjuncts = conjuncts(inner)
    const named = decls.find((decl) => sameList(decl.conjuncts, innerConjuncts))
    if (named) reference = '!' + named.name
  } else {
    const named = decls.find((decl) => sameList(decl.conjuncts, [addedTerm]))
    if (named) reference = named.name
  }

  const edit = replaceRange(owner.insertIndex, owner.insertIndex, ` && ${reference}`)
  const text = ours.text.slice(0, owner.insertIndex) + ` && ${reference}`
    + ours.text.slice(owner.insertIndex)
  return result('SUGGESTION', STRATEGY,
    'Branch 1 refactored the condition into named variables; branch 2 added one conjunct to the '
      + `same condition as the base carried it. Folded the added term into the declaration branch 1 `
      + `named the atoms after, as \`${reference}\`; branch 1's if lines stay as branch 1 wrote them.`,
    [
      `the other side's change is confined to one condition: ${site.condition.slice(0, 60).trim()}...`,
      `the added conjunct is ${addedTerm}`,
      `branch 1 names the disjunct's atoms as ${owner.name}`,
    ],
    { text, edits: [edit] })
}