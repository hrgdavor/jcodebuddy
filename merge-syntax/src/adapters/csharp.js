import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  leadingComments,
  span,
} from './common.js'

const COMMENTS = new Set(['comment'])
// A method/constructor body is a `block` node.
const BODY_TYPES = new Set(['block'])

const DECLARATIONS = new Map([
  ['class_declaration', 'class'],
  ['record_declaration', 'record'],
  ['interface_declaration', 'interface'],
  ['struct_declaration', 'struct'],
  ['enum_declaration', 'enum'],
  ['delegate_declaration', 'delegate'],
  ['method_declaration', 'method'],
  ['constructor_declaration', 'constructor'],
  ['property_declaration', 'property'],
  ['event_declaration', 'event'],
  ['field_declaration', 'field'],
  ['enum_member_declaration', 'enum_member'],
])

function namesOf(node, kind) {
  if (kind === 'field' || kind === 'event') {
    const names = node.descendantsOfType('variable_declarator')
      .map((declarator) => declarator.childForFieldName('name')?.text)
      .filter(Boolean)
    if (names.length) return names
  }
  const name = node.childForFieldName('name')?.text
  return name ? [name] : []
}

function unitFor(node, kind, text) {
  const names = namesOf(node, kind)
  if (!names.length) return null
  const docs = leadingComments(node, text, COMMENTS).map((doc) => ({
    ...doc,
    documentation: doc.text.startsWith('///') || doc.text.startsWith('/**'),
    placement: 'leading',
  }))
  const body = node.childForFieldName('body')
  return {
    kind,
    name: names.join(','),
    names,
    signature: collapseWhitespace(text.slice(node.startIndex, body?.startIndex ?? node.endIndex)),
    ...span(node),
    ownedStartIndex: docs.length ? docs[0].startIndex : node.startIndex,
    docs,
    docsPlacement: 'leading',
    bodyRange: body ? span(body) : null,
  }
}

function usingEntry(node, text) {
  const raw = collapseWhitespace(text.slice(node.startIndex, node.endIndex))
  const aliasNode = node.childForFieldName('name')
  const targetNode = node.namedChildren.filter((child) => child !== aliasNode).at(-1)
  const target = targetNode?.text ?? ''
  const isStatic = /^using\s+static\b/.test(raw)
  const isGlobal = /^global\s+using\b/.test(raw) || /^global\s+using\s+static\b/.test(raw)
  const local = aliasNode?.text
    ?? target.replace(/<.*$/, '').split('.').at(-1)
  const bindings = local
    ? [{ local, imported: target, kind: isStatic ? 'static' : 'namespace' }]
    : []
  return {
    key: `${isGlobal ? 'global ' : ''}${isStatic ? 'static ' : ''}using ${target.replace(/\s+/g, '')}`
      + (aliasNode ? ` as ${local}` : ''),
    text: raw,
    ...span(node),
    source: target,
    bindings,
    wildcard: false,
  }
}

/**
 * One field group per method declaration: its return type plus each parameter's type, keyed by
 * syntactic role like the Java adapter. Constructors and indexers have no return type and are
 * skipped, and a method with any untyped parameter is skipped so the slot list stays complete.
 */
function methodFieldGroups(root) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'method_declaration')) {
    const name = node.childForFieldName('name')
    const returnType = node.childForFieldName('returns')
    const parameters = node.childForFieldName('parameters')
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
      kind: 'csharp-method-signature',
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

/**
 * One enum constant list per C# `enum_declaration`: the declaration's name and its members as
 * plain names and spans. A member carrying a value (`NORTH = 1`) or attributes is not a bare
 * name, and a list carrying one is not emitted, so the enum-constant rule declines.
 */
function enumLists(root) {
  const lists = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'enum_declaration')) {
    const name = node.childForFieldName('name')?.text
    const body = node.childForFieldName('body')
    if (!name || !body) continue
    const constants = body.namedChildren.filter((child) => child.type === 'enum_member_declaration')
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

/**
 * Named-entry lists C# can spell: anonymous object creations (`new { theme = 1, density = 2 }`)
 * and object/collection initializers whose entries are plain `name = value` assignments. Keys
 * must be simple identifiers and unique, mirroring the JavaScript object-literal extraction.
 */
function csharpKeyedLists(root) {
  const lists = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'anonymous_object_creation_expression')) {
    const entries = []
    let supported = true
    // Children alternate: identifier, '=', value, ',' — the braces and `new` bracket the pairs.
    for (let index = 0; index < node.children.length; index++) {
      const child = node.children[index]
      if (child.type === 'identifier') {
        const equals = node.children[index + 1]
        const value = node.children[index + 2]
        if (!equals || equals.type !== '=' || !value) {
          supported = false
          break
        }
        entries.push({ key: child.text, startIndex: child.startIndex, endIndex: value.endIndex })
        index += 2
      } else if (child.type === ',') {
        continue
      } else if (child.type !== 'new' && child.type !== '{' && child.type !== '}') {
        supported = false
        break
      }
    }
    if (!supported || !entries.length) continue
    if (new Set(entries.map((entry) => entry.key)).size !== entries.length) continue
    lists.push({ kind: 'anonymous-object-properties', ...span(node), entries })
  }
  for (const node of collectNodes(root, (candidate) => candidate.type === 'initializer_expression')) {
    const children = node.namedChildren
    if (!children.length || !children.every((child) => child.type === 'assignment_expression')) continue
    const entries = []
    for (const assignment of children) {
      const key = assignment.childForFieldName('left')
      const value = assignment.childForFieldName('right')
      if (!key || key.type !== 'identifier' || !value) continue
      entries.push({ key: key.text, ...span(assignment) })
    }
    if (entries.length !== children.length) continue
    if (new Set(entries.map((entry) => entry.key)).size !== entries.length) continue
    lists.push({ kind: 'object-initializer', ...span(node), entries })
  }
  return lists
}

/** C# adapter: using directives, XML-doc comments and ordinary declarations. */
export const csharpAdapter = {
  id: 'csharp',
  grammar: 'csharp',
  extensions: ['.cs'],
  commentTypes: COMMENTS,
  importOrderIndependent: true,
  importKind: 'csharp',
  docsPlacement: 'leading',

  extractImports(root, text) {
    return collectNodes(root, (node) => node.type === 'using_directive')
      .map((node) => usingEntry(node, text))
      .filter((entry) => entry.source !== '')
      .sort((left, right) => left.startIndex - right.startIndex)
  },

  extractUnits(root, text) {
    const units = []
    for (const node of collectNodes(root, (candidate) => DECLARATIONS.has(candidate.type))) {
      const unit = unitFor(node, DECLARATIONS.get(node.type), text)
      if (unit) units.push(unit)
    }
    return units.sort((left, right) => left.ownedStartIndex - right.ownedStartIndex)
  },

  extractStatements(root) {
    return collectBodyStatements(root, BODY_TYPES)
  },

  extractKeyedLists(root) {
    return csharpKeyedLists(root)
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
