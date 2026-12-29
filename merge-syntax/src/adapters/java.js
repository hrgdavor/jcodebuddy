import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  leadingComments,
  rangeOf,
  span,
} from './common.js'

const COMMENTS = new Set(['line_comment', 'block_comment'])
// A method/constructor body is a `block`; a class body is a `class_body`, so only `block`
// nodes contribute statements. J# reuses this adapter and grammar.
const BODY_TYPES = new Set(['block'])

const DECLARATIONS = new Map([
  ['class_declaration', 'class'],
  ['interface_declaration', 'interface'],
  ['enum_declaration', 'enum'],
  ['record_declaration', 'record'],
  ['annotation_type_declaration', 'annotation_type'],
  ['method_declaration', 'method'],
  ['constructor_declaration', 'constructor'],
  ['field_declaration', 'field'],
  ['enum_constant', 'enum_constant'],
])

function declaredNames(node, kind) {
  if (kind === 'field') {
    const names = node.namedChildren
      .filter((child) => child.type === 'variable_declarator')
      .map((child) => child.childForFieldName('name')?.text)
      .filter(Boolean)
    if (names.length) return names
  }
  const name = node.childForFieldName('name')?.text
  if (name) return [name]
  // A malformed construct must not become a fake declaration in a resolver's evidence.
  return []
}

function unitFor(node, kind, text) {
  const names = declaredNames(node, kind)
  if (!names.length) return null
  const docs = leadingComments(node, text, COMMENTS).map((doc) => ({
    ...doc,
    documentation: doc.text.startsWith('/**'),
    placement: 'leading',
  }))
  const body = node.childForFieldName('body')
  const signatureEnd = body ? body.startIndex : node.endIndex
  return {
    kind,
    name: names.join(','),
    names,
    signature: collapseWhitespace(text.slice(node.startIndex, signatureEnd)),
    ...span(node),
    ownedStartIndex: docs.length ? docs[0].startIndex : node.startIndex,
    docs,
    docsPlacement: 'leading',
    bodyRange: body ? span(body) : null,
  }
}

function importEntry(node, text) {
  const targetNode = node.namedChildren.find(
    (child) => child.type === 'scoped_identifier' || child.type === 'identifier',
  )
  if (!targetNode) return null
  const wildcard = node.namedChildren.some((child) => child.type === 'asterisk')
  const target = targetNode.text + (wildcard ? '.*' : '')
  const isStatic = node.children.some((child) => child.type === 'static')
  const bindings = wildcard
    ? []
    : [{ local: target.slice(target.lastIndexOf('.') + 1), imported: target, kind: 'type' }]
  return {
    key: `${isStatic ? 'static ' : ''}${target}`,
    text: text.slice(node.startIndex, node.endIndex).trim(),
    ...span(node),
    wildcard,
    static: isStatic,
    bindings,
  }
}

function methodFieldGroups(root) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'method_declaration')) {
    const returnType = node.childForFieldName('type')
    const name = node.childForFieldName('name')
    const parameters = node.childForFieldName('parameters')
    if (!returnType || !name || !parameters) continue
    const slots = [{
      key: 'return-type',
      label: `return type of ${name.text}`,
      ...span(returnType),
    }]
    let parameterIndex = 0
    let supported = true
    for (const parameter of parameters.namedChildren) {
      if (parameter.type !== 'formal_parameter') {
        supported = false
        break
      }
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
      kind: 'java-method-signature',
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

/**
 * One enum constant list per `enum_declaration`: the declaration's name and its constants as
 * plain names and spans. Only bare constants qualify — a constant carrying constructor arguments
 * (`NORTH(1)`) or a doc comment is not a bare name, and a list carrying one is not emitted, so
 * the enum-constant rule declines rather than guessing at argument text. J# reuses this list.
 */
function enumLists(root) {
  const lists = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'enum_declaration')) {
    const name = node.childForFieldName('name')?.text
    const body = node.childForFieldName('body')
    if (!name || !body) continue
    const constants = body.namedChildren.filter((child) => child.type === 'enum_constant')
    if (!constants.length) continue
    if (!constants.every((child) => child.namedChildren.length === 1
      && child.namedChildren[0].type === 'identifier')) continue
    lists.push({
      kind: 'enum',
      name,
      ...span(node),
      bodyRange: span(body),
      constants: constants.map((child) => ({
        name: child.namedChildren[0].text,
        ...span(child),
      })),
    })
  }
  return lists
}

/** Java adapter: imports are declaration statements, Javadoc is a leading block comment. */
export const javaAdapter = {
  id: 'java',
  grammar: 'java',
  extensions: ['.java'],
  commentTypes: COMMENTS,
  importOrderIndependent: true,
  importKind: 'import',
  docsPlacement: 'leading',

  extractImports(root, text) {
    return collectNodes(root, (node) => node.type === 'import_declaration')
      .map((node) => importEntry(node, text))
      .filter(Boolean)
      .sort((left, right) => left.startIndex - right.startIndex)
  },

  extractUnits(root, text) {
    const units = []
    collectNodes(root, (node) => DECLARATIONS.has(node.type)).forEach((node) => {
      const unit = unitFor(node, DECLARATIONS.get(node.type), text)
      if (unit) units.push(unit)
    })
    return units.sort((left, right) => left.ownedStartIndex - right.ownedStartIndex)
  },

  extractStatements(root) {
    return collectBodyStatements(root, BODY_TYPES)
  },

  extractFieldGroups(root) {
    return methodFieldGroups(root)
  },

  extractEnumLists(root, text) {
    return enumLists(root)
  },

  docText(unit) {
    return unit.docs.map((doc) => doc.text).join('\n')
  },
}

/**
 * J# is Microsoft's discontinued Java-syntax language for .NET. No maintained tree-sitter
 * J# grammar exists; this profile deliberately reuses the Java grammar and adapter so
 * basic class/import/Javadoc structure can be checked without claiming J# language
 * conformance. The compatibility status is part of the adapter id and is documented in
 * docs/RESOLVER_INVENTORY.md.
 */
export const jsharpAdapter = {
  ...javaAdapter,
  id: 'jsharp',
  grammar: 'java',
  importKind: 'jsharp',
  extensions: ['.jsl'],
}
