import { applyEdits } from './edits.js'
import { adapterFor } from './adapters/index.js'
import { parseDocument } from './parser.js'
import { codeTokenTexts, sameArray, tokenTexts } from './resolvers/common.js'
import { resolveDocumentation } from './resolvers/documentation.js'
import { resolveFormatting } from './resolvers/formatting.js'
import {
  resolveAdditiveDeclarations,
  resolveFormattingPreservingAddition,
  resolveIncomingOnFormattingOnly,
  resolveOneSidedInsertion,
  resolveInsertionUnion,
  resolveStatementInsertion,
  resolveStatementUnion,
} from './resolvers/formatting-additions.js'
import { resolveImports } from './resolvers/imports.js'
import { resolveKeyedEntries } from './resolvers/keyed.js'
import { resolveGrammarFields } from './resolvers/fields.js'
import { resolveEnumConstants } from './resolvers/enum-constants.js'
import { resolveRefactoredCondition } from './resolvers/refactored-condition.js'
import {
  applyVerdictConfig,
  normalizeConfig,
  strategyEnabled,
  strategyOptions,
} from './config.js'

const COMPILER_FREE_SCOPE_NOTE = ' NO_COMPILER_FREE_RULE is scoped to this compiler-free engine: '
  + 'it does not mean no solver exists. The Java add-on module (merge-syntax/java) has '
  + 'compiler-backed type-aware resolvers for some conflicts (javac via OpenRewrite, with a '
  + 'classpath); it was not consulted here.'

function failure(kind, strategy, explanation, evidence = [], diagnostics = []) {
  return {
    language: null,
    kind,
    strategy,
    text: null,
    edits: [],
    explanation,
    evidence,
    diagnostics,
  }
}

function parseDiagnostics(documents) {
  const lines = []
  for (const [name, document] of Object.entries(documents)) {
    for (const error of document.errors) {
      lines.push(`${name} ${error.type} at ${error.startIndex}: ${JSON.stringify(error.text)}`)
    }
  }
  return lines
}

function docTextArrays(document) {
  return document.units.map((unit) => unit.docs.map((doc) => doc.text))
}

async function verifyCandidate(context, claims, text) {
  const parsed = await parseDocument(context.language, text)
  const diagnostics = []
  if (!parsed.ok) {
    diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    return diagnostics
  }
  if (!sameArray(codeTokenTexts(parsed), codeTokenTexts(context.ours))) {
    diagnostics.push('verification: code outside imports and attached documentation changed')
  }
  for (const claim of claims) {
    if (claim.expectedStructure !== undefined && parsed.structure !== claim.expectedStructure) {
      diagnostics.push('verification: merged formatting changed the agreed syntax-tree shape')
    }
    if (claim.expectedImportKeys) {
      const actual = parsed.imports.map((entry) => entry.key).sort()
      if (!sameArray(actual, [...claim.expectedImportKeys].sort())) {
        diagnostics.push('verification: merged import set does not equal the claimed set')
      }
    }
    if (claim.expectedDocs) {
      const actual = docTextArrays(parsed)
      if (JSON.stringify(actual) !== JSON.stringify(claim.expectedDocs)) {
        diagnostics.push('verification: documentation is not attached to the claimed declarations')
      }
    }
  }
  return diagnostics
}

/**
 * Compiler-free three-way resolution.
 *
 * Every rule must return an explicit claim. AUTO/Suggestion claims carry range edits on branch 1;
 * blocking claims stop the result. A candidate is parsed again and checked before it is returned.
 *
 * @returns a plain result object; `text` is present only for an AUTO or SUGGESTION candidate.
 */
async function resolveMergeCore({ language, base, ours, theirs, config, scenario, mcc }) {
  const cfg = normalizeConfig(config)
  const scope = { mcc, scenario }
  const ruleEnabled = (strategy) => strategyEnabled(cfg, scope, strategy)
  const ruleOptions = (strategy) => strategyOptions(cfg, scope, strategy)
  const adapter = adapterFor(language)
  let documents
  try {
    documents = {
      base: await parseDocument(language, base),
      ours: await parseDocument(language, ours),
      theirs: await parseDocument(language, theirs),
    }
  } catch (error) {
    return { ...failure('UNSUPPORTED', 'PARSE_ERROR', String(error?.message ?? error)), language }
  }
  if (!documents.base.ok || !documents.ours.ok || !documents.theirs.ok) {
    return {
      ...failure('UNSUPPORTED', 'PARSE_ERROR',
        'At least one side has a tree-sitter parse error or missing token. '
          + 'A permissive parse is not evidence for an automatic merge.',
        [],
        parseDiagnostics(documents)),
      language,
    }
  }

  const context = { language, adapter, ...documents }
  const formatting = ruleEnabled('FORMATTING_EQUIVALENT') ? resolveFormatting(context) : null
  if (formatting) {
    if (formatting.kind === 'AUTO' && typeof formatting.text === 'string') {
      const diagnostics = await verifyCandidate(
        context,
        [{ expectedStructure: documents.ours.structure }],
        formatting.text,
      )
      if (diagnostics.length) {
        return {
          language,
          ...failure(
            'REVIEW',
            'VERIFICATION_FAILED',
            'A formatting merge candidate was produced, then rejected by the syntax re-parse verification.',
            formatting.evidence,
            diagnostics,
          ),
        }
      }
    }
    return { language, ...formatting }
  }

  const addition = ruleEnabled('FORMATTING_PRESERVING_ADDITION')
    ? resolveFormattingPreservingAddition(context) : null
  if (addition) {
    const parsed = await parseDocument(language, addition.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), tokenTexts(documents.theirs.tokens))) {
      diagnostics.push('verification: the addition does not preserve branch 2 tokens in order')
    }
    if (parsed.structure !== documents.theirs.structure) {
      diagnostics.push('verification: the added declaration does not match branch 2 syntax tree')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A formatting-preserving addition candidate was produced, then rejected by the syntax re-parse verification.',
          addition.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...addition }
  }

  const incoming = ruleEnabled('INCOMING_ON_FORMATTING_ONLY')
    ? resolveIncomingOnFormattingOnly(context) : null
  if (incoming) return { language, ...incoming }

  // Enum constants: one enum's constant list, the branches adding distinct bare constants. This
  // rule runs BEFORE additive declarations on purpose: both branches adding the SAME constant is
  // a clean union here, while ADDITIVE_DECLARATIONS would call it a review; and the comma that
  // introduces an added constant is not a whole declaration unit, so additive declines these
  // shapes anyway — this is the rule that claims them.
  const enums = ruleEnabled('ENUM_CONSTANT_UNION') ? resolveEnumConstants(context) : null
  if (enums) {
    if (!['AUTO', 'SUGGESTION'].includes(enums.result.kind) || enums.expectedTokens === null) {
      return { language, ...enums.result }
    }
    const parsed = await parseDocument(language, enums.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), enums.expectedTokens)) {
      diagnostics.push('verification: enum-constant merge does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure('REVIEW', 'VERIFICATION_FAILED',
          'An enum-constant merge candidate was produced, then rejected by the syntax re-parse verification.',
          enums.result.evidence,
          diagnostics),
      }
    }
    return { language, ...enums.result }
  }

  const additive = ruleEnabled('ADDITIVE_DECLARATIONS')
    ? resolveAdditiveDeclarations(context, ruleOptions('ADDITIVE_DECLARATIONS')) : null
  if (additive) {
    if (!['AUTO', 'SUGGESTION'].includes(additive.result.kind) || additive.expectedTokens === null) {
      return { language, ...additive.result }
    }
    const parsed = await parseDocument(language, additive.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), additive.expectedTokens)) {
      diagnostics.push('verification: additive declarations do not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'An additive declaration candidate was produced, then rejected by the syntax re-parse verification.',
          additive.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...additive.result }
  }

  const oneSided = ruleEnabled('ONE_SIDED_INSERTION') ? resolveOneSidedInsertion(context) : null
  if (oneSided) {
    if (oneSided.expectedTokens === null) {
      return { language, ...oneSided.result }
    }
    const parsed = await parseDocument(language, oneSided.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), oneSided.expectedTokens)) {
      diagnostics.push('verification: the one-sided insertion does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A one-sided insertion candidate was produced, then rejected by the syntax re-parse verification.',
          oneSided.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...oneSided.result }
  }

  const insertionUnion = ruleEnabled('DISJOINT_INSERTION_UNION')
    ? resolveInsertionUnion(context) : null
  if (insertionUnion) {
    if (insertionUnion.expectedTokens === null) {
      return { language, ...insertionUnion.result }
    }
    const parsed = await parseDocument(language, insertionUnion.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), insertionUnion.expectedTokens)) {
      diagnostics.push('verification: the insertion union does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'An insertion-union candidate was produced, then rejected by the syntax re-parse verification.',
          insertionUnion.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...insertionUnion.result }
  }

  const statement = ruleEnabled('STATEMENT_INSERTION')
    ? resolveStatementInsertion(context) : null
  if (statement) {
    if (statement.expectedTokens === null) {
      return { language, ...statement.result }
    }
    const parsed = await parseDocument(language, statement.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), statement.expectedTokens)) {
      diagnostics.push('verification: the statement insertion does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A statement insertion candidate was produced, then rejected by the syntax re-parse verification.',
          statement.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...statement.result }
  }

  const statementUnion = ruleEnabled('STATEMENT_UNION')
    ? resolveStatementUnion(context, ruleOptions('STATEMENT_UNION')) : null
  if (statementUnion) {
    if (statementUnion.expectedTokens === null) {
      return { language, ...statementUnion.result }
    }
    const parsed = await parseDocument(language, statementUnion.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), statementUnion.expectedTokens)) {
      diagnostics.push('verification: the statement union does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A statement-union candidate was produced, then rejected by the syntax re-parse verification.',
          statementUnion.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...statementUnion.result }
  }

  const keyed = ruleEnabled('KEYED_ENTRY_MERGE') ? resolveKeyedEntries(context) : null
  if (keyed) {
    if (!['AUTO', 'SUGGESTION'].includes(keyed.result.kind) || keyed.expectedTokens === null) {
      return { language, ...keyed.result }
    }
    const parsed = await parseDocument(language, keyed.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), keyed.expectedTokens)) {
      diagnostics.push('verification: named-entry merge does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A named-entry merge candidate was produced, then rejected by the syntax re-parse verification.',
          keyed.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...keyed.result }
  }

  const fields = ruleEnabled('GRAMMAR_FIELD_MERGE') ? resolveGrammarFields(context) : null
  if (fields) {
    if (!['AUTO', 'SUGGESTION'].includes(fields.result.kind) || fields.expectedTokens === null) {
      return { language, ...fields.result }
    }
    const parsed = await parseDocument(language, fields.result.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    }
    if (!sameArray(tokenTexts(parsed.tokens), fields.expectedTokens)) {
      diagnostics.push('verification: grammar-field merge does not preserve the expected token sequence')
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure(
          'REVIEW',
          'VERIFICATION_FAILED',
          'A grammar-field merge candidate was produced, then rejected by the syntax re-parse verification.',
          fields.result.evidence,
          diagnostics,
        ),
      }
    }
    return { language, ...fields.result }
  }

  // Refactored condition: one branch named the condition's atoms in declarations, the other
  // added a conjunct to the condition as the base carried it. The rule runs before the core-token
  // gate on purpose: the refactored side's core tokens differ from the base's by design, and the
  // fold is exactly the change the gate would otherwise refuse to see.
  const refactored = ruleEnabled('REFACTORED_CONDITION_ADDITION')
    ? resolveRefactoredCondition(context) : null
  if (refactored) {
    const parsed = await parseDocument(language, refactored.text)
    const diagnostics = []
    if (!parsed.ok) {
      diagnostics.push(...parsed.errors.map((error) => `${error.type} at ${error.startIndex}`))
    } else {
      // The structure check does not apply to this rule: folding a conjunct into an expression
      // necessarily adds a node to the tree. What must hold instead: the fold amended exactly one
      // line of our side, and no other.
      const oursLines = documents.ours.text.split('\n')
      const mergedLines = refactored.text.split('\n')
      const differing = oursLines
        .map((line, index) => (line === mergedLines[index] ? null : index))
        .filter((index) => index !== null)
      if (mergedLines.length !== oursLines.length || differing.length !== 1) {
        diagnostics.push('verification: the fold amended one declaration line, and no other')
      }
    }
    if (diagnostics.length) {
      return {
        language,
        ...failure('REVIEW', 'VERIFICATION_FAILED',
          'A refactored-condition fold was produced, then rejected by the verification.',
          refactored.evidence, diagnostics),
      }
    }
    return { language, ...refactored }
  }

  const coreEqual = sameArray(codeTokenTexts(documents.base), codeTokenTexts(documents.ours))
    && sameArray(codeTokenTexts(documents.base), codeTokenTexts(documents.theirs))
  if (!coreEqual) {
    return {
      language,
      kind: 'MANUAL',
      strategy: 'NO_COMPILER_FREE_RULE',
      text: null,
      edits: [],
      explanation: 'Code outside imports and attached documentation differs across the three '
        + 'sides. No structural rule in this engine claimed that change.'
        + COMPILER_FREE_SCOPE_NOTE,
      evidence: ['core token streams differ'],
      diagnostics: [],
    }
  }

  const claims = [
    ruleEnabled('DOCUMENTATION_ATTACHMENT') ? resolveDocumentation(context) : null,
    ruleEnabled('IMPORT_SET_RECONCILIATION') ? resolveImports(context) : null,
  ].filter(Boolean)
  if (!claims.length) {
    return {
      language,
      kind: 'MANUAL',
      strategy: 'NO_COMPILER_FREE_RULE',
      text: null,
      edits: [],
      explanation: 'No safe compiler-free resolver claimed this difference. It may be unsupported '
        + 'syntax, an unattached comment, or a semantic decision.'
        + COMPILER_FREE_SCOPE_NOTE,
      evidence: ['all syntax trees parsed; no resolver returned a candidate'],
      diagnostics: [],
    }
  }

  const blocking = claims.filter((claim) => claim.kind === 'REVIEW' || claim.kind === 'MANUAL')
  if (blocking.length) {
    const kind = blocking.some((claim) => claim.kind === 'MANUAL') ? 'MANUAL' : 'REVIEW'
    return {
      language,
      kind,
      strategy: blocking.map((claim) => claim.strategy).join('+'),
      text: null,
      edits: [],
      explanation: blocking.map((claim) => claim.explanation).join(' '),
      evidence: blocking.flatMap((claim) => claim.evidence),
      diagnostics: blocking.flatMap((claim) => claim.diagnostics),
    }
  }

  const edits = claims.flatMap((claim) => claim.edits)
  let text
  try {
    text = applyEdits(ours, edits)
  } catch (error) {
    return {
      language,
      kind: 'REVIEW',
      strategy: 'EDIT_COMPOSITION_FAILED',
      text: null,
      edits: [],
      explanation: `Resolver edits overlap or are invalid: ${error.message}`,
      evidence: claims.map((claim) => claim.strategy),
      diagnostics: [],
    }
  }

  const diagnostics = await verifyCandidate(context, claims, text)
  if (diagnostics.length) {
    return {
      language,
      kind: 'REVIEW',
      strategy: 'VERIFICATION_FAILED',
      text: null,
      edits: [],
      explanation: 'A candidate was produced, then rejected by the syntax re-parse verification.',
      evidence: claims.map((claim) => claim.strategy),
      diagnostics,
    }
  }

  const kind = claims.some((claim) => claim.kind === 'SUGGESTION') ? 'SUGGESTION' : 'AUTO'
  return {
    language,
    kind,
    strategy: claims.map((claim) => claim.strategy).join('+'),
    text,
    edits,
    explanation: claims.map((claim) => claim.explanation).join(' '),
    evidence: claims.flatMap((claim) => claim.evidence),
    diagnostics: [],
  }
}

/**
 * Compiler-free three-way resolution, with optional per-merge configuration.
 *
 * `config` is a registry from src/config.js (defaults/strategies/scenarios/mcc levels); `mcc` or
 * `scenario` optionally scopes it to one merge scenario. A disabled strategy is skipped and the
 * merge falls through to the next rule; a configured verdict relabels the result without
 * recomputing the merge. Without `config` the behaviour is exactly the engine default.
 *
 * @param {object} options `{ language, base, ours, theirs, config?, scenario?, mcc? }`
 * @returns a plain result object; `text` is present only for an AUTO or SUGGESTION candidate.
 */
export async function resolveMerge({ language, base, ours, theirs, config, scenario, mcc }) {
  const result = await resolveMergeCore({ language, base, ours, theirs, config, scenario, mcc })
  return applyVerdictConfig(normalizeConfig(config), { mcc, scenario }, result)
}

/** The narrowest declaration unit containing a string offset (UTF-16 code units). */
export function enclosingUnit(document, offset) {
  const containing = document.units
    .filter((unit) => offset >= unit.ownedStartIndex && offset <= unit.endIndex)
    .sort((left, right) => (left.endIndex - left.ownedStartIndex) - (right.endIndex - right.ownedStartIndex))
  return containing[0] ?? null
}
