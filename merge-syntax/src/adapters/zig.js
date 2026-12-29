import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  leadingComments,
  span,
} from './common.js'

const COMMENTS = new Set(['comment', 'doc_comment'])
// A function body is a `block` node.
const BODY_TYPES = new Set(['block'])
const DECLARATIONS = new Map([
  ['function_declaration', 'function'],
  ['container_field', 'field'],
  ['variable_declaration', 'variable'],
])

function isImportVariable(node) {
  const builtin = node.namedChildren.find((child) => child.type === 'builtin_function')
  if (!builtin) return false
  return builtin.descendantsOfType('builtin_identifier').some((id) => id.text === '@import')
}

function importEntry(node, text) {
  const builtin = node.namedChildren.find((child) => child.type === 'builtin_function')
  const sourceNode = builtin?.descendantsOfType('string')[0]
  const localNode = node.namedChildren.find((child) => child.type === 'identifier')
  if (!sourceNode || !localNode) return null
  const source = sourceNode.text.slice(1, -1)
  const local = localNode.text
  return {
    key: `@import:${source}:${local}`,
    text: collapseWhitespace(text.slice(node.startIndex, node.endIndex)),
    ...span(node),
    source,
    wildcard: false,
    bindings: [{ local, imported: source, kind: 'module' }],
  }
}

function unitFor(node, kind, text) {
  let nameNode = node.childForFieldName('name')
  if (kind === 'variable') {
    nameNode = node.namedChildren.find((child) => child.type === 'identifier')
  }
  if (!nameNode) return null
  const docs = leadingComments(node, text, COMMENTS).map((doc) => ({
    ...doc,
    documentation: doc.text.startsWith('///') || doc.text.startsWith('//!'),
    placement: 'leading',
  }))
  let body = node.childForFieldName('body')
  if (!body && kind === 'variable') {
    body = node.namedChildren.find((child) =>
      child.type === 'struct_declaration' || child.type === 'enum_declaration'
        || child.type === 'union_declaration')
  }
  return {
    kind: kind === 'variable' && body ? 'type' : kind,
    name: nameNode.text,
    names: [nameNode.text],
    signature: collapseWhitespace(text.slice(node.startIndex, body?.startIndex ?? node.endIndex)),
    ...span(node),
    ownedStartIndex: docs.length ? docs[0].startIndex : node.startIndex,
    docs,
    docsPlacement: 'leading',
    bodyRange: body ? span(body) : null,
  }
}

/**
 * One field group per function: its return type plus each parameter's type, keyed by syntactic
 * role like the Java adapter. Zig's return type is the `type` field and its parameters live in
 * an unfielded `parameters` child; a function with any untyped parameter is skipped.
 */
function functionFieldGroups(root) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'function_declaration')) {
    const name = node.childForFieldName('name')
    const returnType = node.childForFieldName('type')
    const parameters = node.namedChildren.find((child) => child.type === 'parameters')
    if (!name || !returnType || !parameters) continue
    const slots = [{
      key: 'return-type',
      label: `return type of ${name.text}`,
      ...span(returnType),
    }]
    let supported = true
    let parameterIndex = 0
    for (const parameter of parameters.namedChildren) {
      const type = parameter.childForFieldName('type')
      if (!type) {
        supported = false
        break
      }
      parameterIndex++
      slots.push({
        key: `parameter-type:${parameterIndex}`,
        label: `parameter ${parameterIndex} type of ${name.text}`,
        ...span(type),
      })
    }
    if (!supported) continue
    groups.push({
      kind: 'zig-function-signature',
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

/**
 * One enum constant list per Zig `enum_declaration`. Zig enum declarations are anonymous members
 * of a `const Name = enum { ... }` variable, so the list takes the owner variable's identifier
 * as its name; a field carrying a value (`red = 1`) is not a bare name and declines the list.
 */
function enumLists(root) {
  const lists = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'enum_declaration')) {
    const owner = node.parent?.type === 'variable_declaration' ? node.parent : null
    const name = owner?.namedChildren.find((child) => child.type === 'identifier')?.text
      ?? node.childForFieldName('name')?.text
    if (!name) continue
    const constants = node.namedChildren.filter((child) => child.type === 'container_field')
    if (!constants.length) continue
    if (!constants.every((child) => child.namedChildren.length === 1
      && child.namedChildren[0].type === 'identifier')) continue
    lists.push({
      kind: 'enum',
      name,
      ...span(node),
      bodyRange: span(node),
      constants: constants.map((child) => ({
        name: child.namedChildren[0].text,
        ...span(child),
      })),
    })
  }
  return lists
}

/**
 * Named-entry lists Zig can spell: struct initializers (`Options{ .theme = 1 }`) and anonymous
 * struct initializers (`.{ .theme = 1 }`). Each entry is a `.field = value` assignment; the key
 * is the field identifier and must be unique, mirroring the JavaScript object-literal rule.
 */
function structKeyedLists(root) {
  return collectNodes(root, (node) => node.type === 'struct_initializer'
    || node.type === 'anonymous_struct_initializer')
    .map((node) => {
      const list = node.namedChildren.find((child) => child.type === 'initializer_list')
      if (!list) return null
      const entries = []
      for (const child of list.namedChildren) {
        if (child.type !== 'assignment_expression') return null
        const field = child.namedChildren.find((candidate) => candidate.type === 'field_expression')
        const key = field?.namedChildren.find((candidate) => candidate.type === 'identifier')
        if (!field || !key) return null
        entries.push({ key: key.text, ...span(child) })
      }
      if (!entries.length) return null
      if (new Set(entries.map((entry) => entry.key)).size !== entries.length) return null
      return { kind: 'struct-fields', ...span(node), entries }
    })
    .filter(Boolean)
}

/** Zig adapter: @import variables, comments/doc comments and declaration nodes. */
export const zigAdapter = {
  id: 'zig',
  grammar: 'zig',
  extensions: ['.zig'],
  commentTypes: COMMENTS,
  importOrderIndependent: false,
  importKind: 'zig',
  docsPlacement: 'leading',

  extractImports(root, text) {
    return collectNodes(root, (node) => node.type === 'variable_declaration' && isImportVariable(node))
      .map((node) => importEntry(node, text))
      .filter(Boolean)
      .sort((left, right) => left.startIndex - right.startIndex)
  },

  extractUnits(root, text) {
    const units = []
    for (const node of collectNodes(root, (candidate) => DECLARATIONS.has(candidate.type))) {
      if (isImportVariable(node)) continue
      // Top-level const/var declarations can hold types and values; local declarations
      // inside a function belong to that function, not to a new top-level unit.
      if (node.type === 'variable_declaration' && node.parent?.type !== 'source_file') continue
      const unit = unitFor(node, DECLARATIONS.get(node.type), text)
      if (unit) units.push(unit)
    }
      return units.sort((left, right) => left.ownedStartIndex - right.ownedStartIndex)
  },

  extractStatements(root) {
    return collectBodyStatements(root, BODY_TYPES)
  },

  extractKeyedLists(root) {
    return structKeyedLists(root)
  },

  extractFieldGroups(root) {
    return functionFieldGroups(root)
  },

  extractEnumLists(root, text) {
    return enumLists(root)
  },

  docText(unit) {
    return unit.docs.map((doc) => doc.text).join('\n')
  },
}
