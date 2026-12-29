import { javaAdapter } from './java.js'
import { csharpAdapter } from './csharp.js'
import { c3Adapter } from './c3.js'
import { zigAdapter } from './zig.js'
import { jsharpAdapter } from './java.js'
import { javascriptAdapter, typescriptAdapter } from './script.js'
import { pythonAdapter } from './python.js'

const ADAPTERS = new Map([
  ['java', javaAdapter],
  ['typescript', typescriptAdapter],
  ['javascript', javascriptAdapter],
  ['python', pythonAdapter],
  ['csharp', csharpAdapter],
  ['c3', c3Adapter],
  ['zig', zigAdapter],
  ['jsharp', jsharpAdapter],
])

export function adapterFor(language) {
  const adapter = ADAPTERS.get(language)
  if (!adapter) {
    throw new Error(`unsupported merge-syntax language '${language}' (known: ${[...ADAPTERS.keys()].join(', ')})`)
  }
  return adapter
}

export function supportedLanguages() {
  return [...ADAPTERS.keys()]
}

export {
  javaAdapter,
  typescriptAdapter,
  javascriptAdapter,
  pythonAdapter,
  csharpAdapter,
  c3Adapter,
  zigAdapter,
  jsharpAdapter,
}
