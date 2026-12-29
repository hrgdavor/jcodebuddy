import {
  collapseWhitespace,
  collectBodyStatements,
  collectNodes,
  span,
} from './common.js'

// Python uses `block` for both class and function bodies; the resolver distinguishes them by
// unit kind and bodyRange, so this collects from every `block`.
const BODY_TYPES = new Set(['block'])

function nameOf(node) {
  return node.childForFieldName('name')?.text
}

function docString(node, text) {
  const body = node.childForFieldName('body')
  const first = body?.namedChildren?.[0]
  if (!first || first.type !== 'expression_statement') return null
  const value = first.namedChildren[0]
  if (!value || value.type !== 'string') return null
  return {
    ...span(value),
    text: text.slice(value.startIndex, value.endIndex),
    documentation: true,
    placement: 'inside',
  }
}

function attributeDoc(block, index, text) {
  const statement = block.namedChildren[index]
  const next = block.namedChildren[index + 1]
  if (!statement || !next || next.type !== 'expression_statement') return null
  const value = next.namedChildren[0]
  if (!value || value.type !== 'string') return null
  const gap = text.slice(statement.endIndex, value.startIndex)
  if (!/^[ \t]*\r?\n[ \t]*$/.test(gap)) return null
  return {
    ...span(value),
    text: text.slice(value.startIndex, value.endIndex),
    documentation: true,
    placement: 'inside',
  }
}

function attributeUnits(node, text) {
  const block = node.childForFieldName('body')
  if (!block) return []
  const units = []
  for (let index = 0; index < block.namedChildren.length; index++) {
    const statement = block.namedChildren[index]
    if (statement.type !== 'expression_statement') continue
    const assignment = statement.namedChildren[0]
    if (!assignment || assignment.type !== 'assignment') continue
    const left = assignment.childForFieldName('left')
    if (!left || left.type !== 'identifier') continue
    const doc = attributeDoc(block, index, text)
    const newline = text.indexOf('\n', assignment.endIndex)
    const lineEnd = newline < 0 ? text.length
      : (newline > 0 && text[newline - 1] === '\r' ? newline - 1 : newline)
    units.push({
      kind: 'attribute',
      name: left.text,
      names: [left.text],
      signature: collapseWhitespace(text.slice(statement.startIndex, assignment.endIndex)),
      startIndex: statement.startIndex,
      endIndex: doc ? doc.endIndex : statement.endIndex,
      ownedStartIndex: statement.startIndex,
      docs: doc ? [doc] : [],
      docsPlacement: 'inside',
      bodyRange: null,
      docInsertAt: lineEnd,
    })
  }
  return units
}

function canonicalImport(text) {
  return text.trim().replace(/\s+/g, ' ')
}

/**
 * One field group per annotated function: its return annotation plus each parameter's type,
 * keyed by syntactic role like the Java adapter. A definition is skipped when it has no return
 * annotation or any parameter lacks a type (including `self`, splats, and defaults), so the
 * slot list is always the full role set and never a partial signature.
 */
function functionFieldGroups(root) {
  const groups = []
  for (const node of collectNodes(root, (candidate) => candidate.type === 'function_definition')) {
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
      kind: 'python-function-signature',
      name: name.text,
      ...span(node),
      slots,
    })
  }
  return groups
}

function importBindings(node) {
  if (node.type === 'import_statement') {
    return node.namedChildren
      .filter((child) => child.type === 'dotted_name' || child.type === 'aliased_import')
      .map((child) => {
        if (child.type === 'dotted_name') {
          const imported = child.text
          return { kind: 'module', imported, local: imported.split('.').at(-1), typeOnly: false }
        }
        const parts = child.text.split(/\s+as\s+/)
        return {
          kind: 'module',
          imported: parts[0].trim(),
          local: (parts[1] ?? parts[0]).trim(),
          typeOnly: false,
        }
      })
  }
  if (node.type !== 'import_from_statement') return []
  const module = node.childForFieldName('module_name')?.text ?? ''
  if (node.descendantsOfType('wildcard_import').length) {
    return [{ kind: 'namespace', imported: `${module}.*`, local: `${module}.*`, typeOnly: false }]
  }
  return node.namedChildren
    .filter((child) => child.type === 'dotted_name' || child.type === 'aliased_import')
    .filter((child) => child.text !== module)
    .map((child) => {
      if (child.type === 'dotted_name') {
        return { kind: 'named', imported: `${module}.${child.text}`, local: child.text, typeOnly: false }
      }
      const parts = child.text.split(/\s+as\s+/)
      const importedName = parts[0].trim()
      return {
        kind: 'named',
        imported: `${module}.${importedName}`,
        local: (parts[1] ?? importedName).trim(),
        typeOnly: false,
      }
    })
}

function importEntry(node, text) {
  return {
    key: canonicalImport(text.slice(node.startIndex, node.endIndex)),
    text: text.slice(node.startIndex, node.endIndex).trim(),
    ...span(node),
    source: node.childForFieldName('module_name')?.text ?? null,
    bindings: importBindings(node),
    wildcard: node.descendantsOfType('wildcard_import').length > 0,
  }
}

/** Python adapter: import statements, defs/classes, and docstrings inside a body. */
export const pythonAdapter = {
  id: 'python',
  grammar: 'python',
  extensions: ['.py'],
  commentTypes: new Set(['comment']),
  importOrderIndependent: false,
  importKind: 'python',
  docsPlacement: 'inside',

  extractImports(root, text) {
    return collectNodes(root, (node) => node.type === 'import_statement'
      || node.type === 'import_from_statement')
      .map((node) => importEntry(node, text))
      .filter(Boolean)
      .sort((left, right) => left.startIndex - right.startIndex)
  },

  extractUnits(root, text) {
    const units = []
    for (const node of collectNodes(root, (candidate) => candidate.type === 'class_definition'
      || candidate.type === 'function_definition')) {
      const name = nameOf(node)
      if (!name) continue
      const docs = docString(node, text)
      units.push({
        kind: node.type === 'class_definition' ? 'class' : 'function',
        name,
        names: [name],
        signature: collapseWhitespace(text.slice(node.startIndex, node.childForFieldName('body')?.startIndex ?? node.endIndex)),
        ...span(node),
        ownedStartIndex: node.startIndex,
        docs: docs ? [docs] : [],
        docsPlacement: 'inside',
        bodyRange: node.childForFieldName('body') ? span(node.childForFieldName('body')) : null,
      })
      if (node.type === 'class_definition') units.push(...attributeUnits(node, text))
    }
    return units.sort((left, right) => left.startIndex - right.startIndex)
  },

  extractStatements(root) {
    return collectBodyStatements(root, BODY_TYPES)
  },

  extractKeyedLists(root) {
    return collectNodes(root, (node) => node.type === 'argument_list')
      .map((node) => {
        const children = node.namedChildren
        if (!children.length || !children.every((child) => child.type === 'keyword_argument')) return null
        const entries = []
        for (const argument of children) {
          const name = argument.childForFieldName('name')
          const value = argument.childForFieldName('value')
          if (!name || !value || name.type !== 'identifier') return null
          entries.push({ key: name.text, ...span(argument) })
        }
        if (new Set(entries.map((entry) => entry.key)).size !== entries.length) return null
        return { kind: 'keyword-arguments', ...span(node), entries }
      })
      .filter(Boolean)
  },

  extractFieldGroups(root) {
    return functionFieldGroups(root)
  },

  docText(unit) {
    return unit.docs.map((doc) => doc.text).join('\n')
  },
}
