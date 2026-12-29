import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  leadingComments,
  span,
} from './common.js'

const COMMENTS = new Set(['comment'])
// ECMAScript/TypeScript method and function bodies are `statement_block` nodes.
const BODY_TYPES = new Set(['statement_block'])

// Callable declarations whose signature carries grammar-field slots. Only TypeScript annotates
// return and parameter types, so in the JavaScript grammar these nodes simply have no `type`
// field and no `return_type`, and no group is produced — the grammar-field merge is a TypeScript
// capability, not an engine gap, and JavaScript stays out of it for that reason.
const FIELD_METHOD_TYPES = new Set([
  'method_definition',
  'method_signature',
  'function_declaration',
  'function_signature',
  'generator_function_declaration',
])

/**
 * One field group per annotated callable: its return type plus each parameter's type, keyed by
 * syntactic role exactly like the Java adapter. A declaration is skipped when it has no return
 * annotation or any parameter lacks one, so the slot list is always the full role set.
 */
function methodFieldGroups(root, id) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => FIELD_METHOD_TYPES.has(candidate.type))) {
    const name = node.childForFieldName('name')
    const returnType = node.childForFieldName('return_type')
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
      kind: `${id}-method-signature`,
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

function objectKeyedLists(root) {
  return collectNodes(root, (node) => node.type === 'object')
    .map((node) => {
      const children = node.namedChildren
      if (!children.length || !children.every((child) => child.type === 'pair')) return null
      const entries = []
      for (const pair of children) {
        const key = pair.childForFieldName('key')
        const value = pair.childForFieldName('value')
        if (!key || !value || key.type !== 'property_identifier') return null
        entries.push({ key: key.text, ...span(pair) })
      }
      if (new Set(entries.map((entry) => entry.key)).size !== entries.length) return null
      return { kind: 'object-properties', ...span(node), entries }
    })
    .filter(Boolean)
}

function unquote(text) {
  return text.length >= 2 ? text.slice(1, -1) : text
}

function importBindings(statement) {
  const bindings = []
  const clause = statement.namedChildren.find((child) => child.type === 'import_clause')
  if (!clause) return bindings

  for (const child of clause.namedChildren) {
    if (child.type === 'identifier') {
      bindings.push({ kind: 'default', imported: 'default', local: child.text, typeOnly: false })
      continue
    }
    if (child.type === 'namespace_import') {
      const local = child.descendantsOfType('identifier').at(-1)?.text
      if (local) bindings.push({ kind: 'namespace', imported: '*', local, typeOnly: false })
      continue
    }
    if (child.type === 'named_imports') {
      for (const specifier of child.namedChildren) {
        if (specifier.type !== 'import_specifier') continue
        const imported = specifier.childForFieldName('name')?.text
        if (!imported) continue
        const local = specifier.childForFieldName('alias')?.text ?? imported
        bindings.push({
          kind: 'named',
          imported,
          local,
          typeOnly: specifier.children.some((part) => part.type === 'type'),
        })
      }
    }
  }
  return bindings
}

function importEntry(statement, text) {
  const sourceNode = statement.childForFieldName('source')
  if (!sourceNode) return null
  const typeOnly = statement.children.some((child) => child.type === 'type')
  const source = unquote(sourceNode.text)
  const bindings = importBindings(statement)
  const canonicalBindings = bindings
    .map((binding) => ({ ...binding, typeOnly: typeOnly || binding.typeOnly }))
    .sort((left, right) => JSON.stringify(left).localeCompare(JSON.stringify(right)))
  return {
    key: JSON.stringify({
      source,
      typeOnly,
      bindings: canonicalBindings,
    }),
    text: text.slice(statement.startIndex, statement.endIndex).trim(),
    ...span(statement),
    source,
    typeOnly,
    bindings: canonicalBindings,
    wildcard: false,
  }
}

/**
 * One enum constant list per TypeScript `enum_declaration`: the declaration's name and its
 * members as plain names and spans. A member spelled `enum_assignment` (`NORTH = 1`) carries a
 * value and is not a bare name, so a list carrying one is not emitted and the enum-constant
 * rule declines. The JavaScript grammar has no enum node, so it simply finds no lists.
 */
function enumLists(root) {
  const lists = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'enum_declaration')) {
    const name = node.childForFieldName('name')?.text
    const body = node.childForFieldName('body')
    if (!name || !body) continue
    const constants = body.namedChildren.filter((child) =>
      child.type === 'enum_assignment' || child.type === 'property_identifier')
    if (!constants.length) continue
    if (!constants.every((child) => child.type === 'property_identifier')) continue
    lists.push({
      kind: 'enum',
      name,
      ...span(node),
      bodyRange: span(body),
      constants: constants.map((child) => ({ name: child.text, ...span(child) })),
    })
  }
  return lists
}

/**
 * ECMAScript and TypeScript share the shape of declarations and imports in these grammars.
 * Import order remains observable through module evaluation, so the adapter never calls an
 * import union automatically safe.
 */
export function makeScriptAdapter(id, grammar) {
  const declarations = new Map([
    ['class_declaration', 'class'],
    ['abstract_class_declaration', 'class'],
    ['interface_declaration', 'interface'],
    ['type_alias_declaration', 'type_alias'],
    ['enum_declaration', 'enum'],
    ['function_declaration', 'function'],
    ['generator_function_declaration', 'function'],
    ['function_signature', 'function'],
    ['method_definition', 'method'],
    ['method_signature', 'method'],
    ['public_field_definition', 'field'],
    ['field_definition', 'field'],
    ['required_parameter', 'parameter'],
    ['optional_parameter', 'parameter'],
  ])

  return {
    id,
    grammar,
    extensions: id === 'typescript' ? ['.ts', '.mts', '.cts'] : ['.js', '.mjs', '.cjs'],
    commentTypes: COMMENTS,
    importOrderIndependent: false,
    importKind: id,
    docsPlacement: 'leading',

    extractImports(root, text) {
      return collectNodes(root, (node) => node.type === 'import_statement')
        .map((node) => importEntry(node, text))
        .filter(Boolean)
        .sort((left, right) => left.startIndex - right.startIndex)
    },

    extractUnits(root, text) {
      const units = []
      for (const node of collectNodes(root, (candidate) => declarations.has(candidate.type))) {
        const nameNode = node.childForFieldName('name') ?? node.childForFieldName('property')
        if (!nameNode) continue
        const docs = leadingComments(node, text, COMMENTS).map((doc) => ({
          ...doc,
          documentation: doc.text.startsWith('/**'),
          placement: 'leading',
        }))
        const body = node.childForFieldName('body')
        const signatureEnd = body ? body.startIndex : node.endIndex
        units.push({
          kind: declarations.get(node.type),
          name: nameNode.text,
          names: [nameNode.text],
          signature: collapseWhitespace(text.slice(node.startIndex, signatureEnd)),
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

    extractKeyedLists(root) {
      return objectKeyedLists(root)
    },

    extractFieldGroups(root) {
      return methodFieldGroups(root, id)
    },

    extractEnumLists(root, text) {
      return enumLists(root)
    },

    docText(unit) {
      return unit.docs.map((doc) => doc.text).join('\n')
    },
  }
}

export const typescriptAdapter = makeScriptAdapter('typescript', 'typescript')
export const javascriptAdapter = makeScriptAdapter('javascript', 'javascript')
