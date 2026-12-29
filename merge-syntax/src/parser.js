import { Parser, Language } from 'web-tree-sitter'
import { createRequire } from 'node:module'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { adapterFor } from './adapters/index.js'

const require = createRequire(import.meta.url)
const wasmRoot = join(dirname(require.resolve('@vscode/tree-sitter-wasm/package.json')), 'wasm')

const vendorRoot = fileURLToPath(new URL('../vendor/grammars/', import.meta.url))
const GRAMMARS = new Map([
  ['java', join(wasmRoot, 'tree-sitter-java.wasm')],
  ['typescript', join(wasmRoot, 'tree-sitter-typescript.wasm')],
  ['javascript', join(wasmRoot, 'tree-sitter-javascript.wasm')],
  ['python', join(wasmRoot, 'tree-sitter-python.wasm')],
  ['csharp', join(wasmRoot, 'tree-sitter-c-sharp.wasm')],
  // C3 and Zig publish official prebuilt WASM in their GitHub releases; see vendor/grammars.
  ['c3', join(vendorRoot, 'tree-sitter-c3.wasm')],
  ['zig', join(vendorRoot, 'tree-sitter-zig.wasm')],
  // J# has no maintained tree-sitter grammar. This is an explicit compatibility
  // profile over the Java grammar, not a claim of a native J# parser.
  ['jsharp', join(wasmRoot, 'tree-sitter-java.wasm')],
])

let initPromise
const parsers = new Map()

async function parserFor(language) {
  let parser = parsers.get(language)
  if (parser) return parser
  initPromise ??= Parser.init()
  await initPromise
  const grammarFile = GRAMMARS.get(language)
  if (!grammarFile) throw new Error(`no tree-sitter grammar configured for '${language}'`)
  const grammar = await Language.load(grammarFile)
  parser = new Parser()
  parser.setLanguage(grammar)
  parsers.set(language, parser)
  return parser
}

function collectErrors(root) {
  const errors = []
  const visit = (node) => {
    if (node.isError || node.isMissing) {
      errors.push({
        type: node.isMissing ? 'MISSING' : 'ERROR',
        startIndex: node.startIndex,
        endIndex: node.endIndex,
        text: node.text,
      })
    }
    for (const child of node.children) visit(child)
  }
  visit(root)
  return errors
}

function collectLeafTokens(root, text) {
  const tokens = []
  const visit = (node) => {
    if (node.childCount === 0) {
      const tokenText = text.slice(node.startIndex, node.endIndex)
      if (tokenText.trim() !== '') {
        tokens.push({
          type: node.type,
          text: tokenText,
          startIndex: node.startIndex,
          endIndex: node.endIndex,
          startLine: node.startPosition.row + 1,
        })
      }
      return
    }
    for (const child of node.children) visit(child)
  }
  visit(root)
  return tokens
}

function collectStructure(node, text) {
  if (node.childCount === 0) {
    const value = text.slice(node.startIndex, node.endIndex)
    return value.trim() === '' ? '' : JSON.stringify(value)
  }
  const children = []
  for (const child of node.children) {
    const shape = collectStructure(child, text)
    if (shape) children.push(shape)
  }
  return `(${node.type} ${children.join(' ')})`
}

/**
 * Parse one text with a tree-sitter language adapter and return only plain data.
 *
 * Offsets are JavaScript string indices (UTF-16 code units), matching web-tree-sitter 0.27's
 * observed Node.startIndex behaviour. This matters for non-ASCII source: a `Buffer` byte offset
 * would splice the wrong text. The tests pin that Unicode offset contract.
 */
export async function parseDocument(language, text) {
  if (typeof text !== 'string') throw new TypeError('parseDocument text must be a string')
  const adapter = adapterFor(language)
  const parser = await parserFor(language)
  const tree = parser.parse(text)
  if (!tree) throw new Error(`tree-sitter could not parse a ${language} document`)
  const root = tree.rootNode
  const errors = collectErrors(root)
  const document = {
    language,
    text,
    ok: !root.hasError && errors.length === 0,
    errors,
    tokens: collectLeafTokens(root, text),
    // A parenthesized tree shape. Whitespace between tokens is absent, while indentation
    // that changes Python's tree (or a line break that changes JavaScript ASI) remains.
    structure: collectStructure(root, text),
    imports: adapter.extractImports(root, text),
    units: adapter.extractUnits(root, text),
    // Optional, adapter-owned named entries (object properties, keyword arguments). They
    // are plain ranges and names, like units, so resolvers never see grammar nodes.
    keyedLists: adapter.extractKeyedLists ? adapter.extractKeyedLists(root, text) : [],
    // Optional adapter-owned enum constant lists (one declaration's members as plain names and
    // spans), so the enum-constant rule never sees grammar nodes either.
    enumLists: adapter.extractEnumLists ? adapter.extractEnumLists(root, text) : [],
    // Optional grammar-field ranges inside one declaration (for example a Java method's
    // return type and parameter types). Values are always plain data, never tree nodes.
    fieldGroups: adapter.extractFieldGroups ? adapter.extractFieldGroups(root, text) : [],
    // Optional top-level statement ranges inside body-like nodes, for statement-level rules.
    // Plain ranges only; resolvers compare tokens, never grammar nodes.
    statements: adapter.extractStatements ? adapter.extractStatements(root, text) : [],
  }
  tree.delete()
  return document
}
