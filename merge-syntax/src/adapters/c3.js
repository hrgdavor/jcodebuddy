import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  leadingComments,
  span,
} from './common.js'

const COMMENTS = new Set(['block_comment', 'line_comment', 'doc_comment'])
// A C3 function body is a `compound_stmt` node.
const BODY_TYPES = new Set(['compound_stmt'])

const DECLARATIONS = new Map([
  ['func_definition', 'function'],
  ['func_declaration', 'function'],
  ['struct_declaration', 'struct'],
  ['enum_declaration', 'enum'],
  ['interface_declaration', 'interface'],
  ['typedef_declaration', 'typedef'],
  ['bitstruct_declaration', 'struct'],
  ['macro_declaration', 'macro'],
])

function nameOf(node, kind) {
  if (kind === 'function') {
    const header = node.namedChildren.find((child) => child.type === 'func_header')
    return header?.childForFieldName('name')?.text ?? node.childForFieldName('name')?.text
  }
  return node.childForFieldName('name')?.text ?? node.childForFieldName('type')?.text
}

/**
 * One enum constant list per C3 `enum_declaration`: the declaration's name and its constants as
 * plain names and spans. A constant carrying an initializer (`NORTH = 1`) or attributes is not a
 * bare name, and a list carrying one is not emitted, so the enum-constant rule declines. Note the
 * grammar's type-name rule: an enum name must hold at least one lowercase letter (`Color`, not
 * `C` or `D` alone).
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
      && child.namedChildren[0].type === 'const_ident')) continue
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
 * One field group per function: its return type plus each parameter's type, keyed by syntactic
 * role like the Java adapter. The return type is the `type` child of the func_header (C3 gives
 * it no field name). A function with any untyped parameter is skipped so slots stay complete.
 */
function functionFieldGroups(root) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'func_definition'
    || candidate.type === 'func_declaration')) {
    const header = node.namedChildren.find((child) => child.type === 'func_header')
    const name = header?.childForFieldName('name')
    const returnType = header?.namedChildren.find((child) => child.type === 'type')
    const parameters = node.namedChildren.find((child) => child.type === 'func_param_list')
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
      kind: 'c3-function-signature',
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

function importEntry(node, text) {
  const raw = collapseWhitespace(text.slice(node.startIndex, node.endIndex))
  const pathNode = node.namedChildren.find((child) => child.type === 'import_path')
  const target = (pathNode?.text ?? raw.replace(/^import\s+/, '').replace(/;$/, '')).trim()
  return {
    key: collapseWhitespace(target),
    text: raw,
    ...span(node),
    source: target,
    wildcard: target.endsWith('::*') || target.endsWith('.*'),
    bindings: target.endsWith('::*') || target.endsWith('.*')
      ? []
      : [{ local: target.split('::').at(-1), imported: target, kind: 'module' }],
  }
}

/** C3 adapter: module imports, leading doc comments and declaration nodes. */
export const c3Adapter = {
  id: 'c3',
  grammar: 'c3',
  extensions: ['.c3'],
  commentTypes: COMMENTS,
  importOrderIndependent: false,
  importKind: 'c3',
  docsPlacement: 'leading',

  extractImports(root, text) {
    return collectNodes(root, (node) => node.type === 'import_declaration')
      .map((node) => importEntry(node, text))
      .sort((left, right) => left.startIndex - right.startIndex)
  },

  extractUnits(root, text) {
    const units = []
    for (const node of collectNodes(root, (candidate) => DECLARATIONS.has(candidate.type))) {
      const kind = DECLARATIONS.get(node.type)
      const name = nameOf(node, kind)
      if (!name) continue
      const docs = leadingComments(node, text, COMMENTS).map((doc) => ({
        ...doc,
        documentation: doc.type === 'doc_comment' || doc.text.startsWith('/**'),
        placement: 'leading',
      }))
      const body = node.childForFieldName('body')
      units.push({
        kind,
        name,
        names: [name],
        signature: collapseWhitespace(text.slice(node.startIndex, body?.startIndex ?? node.endIndex)),
        ...span(node),
        ownedStartIndex: docs.length ? docs[0].startIndex : node.startIndex,
        docs,
        docsPlacement: 'leading',
        bodyRange: body ? span(body) : null,
      })
    }
      return units.sort((left, right) => left.ownedStartIndex - right.ownedStartIndex)
  },

  extractStatements(root) {
    return collectBodyStatements(root, BODY_TYPES)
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
