/**
 * Small helpers shared by language adapters. Everything here reads a tree-sitter node but
 * returns plain ranges and strings, so the rest of the engine does not depend on a grammar.
 */

export function collectNodes(root, predicate) {
  const out = []
  const visit = (node) => {
    if (predicate(node)) out.push(node)
    for (const child of node.children) visit(child)
  }
  visit(root)
  return out
}

/**
 * Statement ranges inside every body-like node. A statement is a direct named child of a
 * block / statement_block / compound_stmt node; nested blocks contribute their own statements,
 * so a resolver can match an insertion anywhere inside a body. Ranges only - the resolver
 * compares tokens, never grammar nodes. Which bodies are executable (method/function/
 * constructor) is the resolver's call, made against unit kind and bodyRange.
 */
export function collectBodyStatements(root, bodyTypes) {
  const out = []
  const visit = (node) => {
    if (bodyTypes.has(node.type)) {
      for (const child of node.namedChildren) out.push({ ...span(child), type: child.type })
    }
    for (const child of node.children) visit(child)
  }
  visit(root)
  return out.sort((left, right) => left.startIndex - right.startIndex)
}

export function walkNamed(node, visit) {
  visit(node)
  for (const child of node.namedChildren) walkNamed(child, visit)
}

/** Ranges use JavaScript string indices: web-tree-sitter 0.27 reports those in Node.startIndex. */
export function span(node) {
  return { startIndex: node.startIndex, endIndex: node.endIndex }
}

/** A documentation range with the raw text a renderer can display. */
export function rangeOf(node, text, extra = {}) {
  return {
    startIndex: node.startIndex,
    endIndex: node.endIndex,
    text: text.slice(node.startIndex, node.endIndex),
    ...extra,
  }
}

function newlineCount(value) {
  let count = 0
  for (const character of value) if (character === '\n') count++
  return count
}

/**
 * The comments directly preceding a declaration. A single line break and indentation may
 * separate a comment from the declaration; a blank line or any real token detaches it.
 * That is the conservative attachment rule shared by Java and ECMAScript adapters.
 */
export function leadingComments(node, text, commentTypes) {
  const comments = []
  let boundary = node.startIndex
  let previous = node.previousSibling
  while (previous && commentTypes.has(previous.type)) {
    const gap = text.slice(previous.endIndex, boundary)
    if (gap.trim() !== '' || newlineCount(gap) > 1) break
    comments.unshift(rangeOf(previous, text))
    boundary = previous.startIndex
    previous = previous.previousSibling
  }
  return comments
}

export function collapseWhitespace(text) {
  return text.trim().replace(/\s+/g, ' ')
}

export function isInside(index, ranges) {
  return ranges.some((range) => index >= range.startIndex && index < range.endIndex)
}

export function allDocs(units) {
  return units.flatMap((unit) => unit.docs)
}

export function allUnitRanges(units) {
  return units.map((unit) => ({
    startIndex: unit.ownedStartIndex,
    endIndex: unit.endIndex,
  }))
}

export function formatBinding(binding) {
  return JSON.stringify(binding)
}
