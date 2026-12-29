export { parseDocument } from './parser.js'
export { resolveMerge, enclosingUnit } from './resolve.js'
export {
  planFileIdentities,
  acceptIdentitySuggestion,
  resolveIdentityMerge,
  suggestIdentityCandidates,
  suggestIdentityCandidatesWithStructure,
} from './identity.js'
export { applyEdits, replaceRange } from './edits.js'
export { adapterFor, supportedLanguages } from './adapters/index.js'
export {
  codeTokens,
  codeTokenTexts,
  documentSignatures,
  importKeys,
  tokenTexts,
  unitIdentities,
} from './resolvers/common.js'
