/**
 * The executable example catalog — a LOADER over the committed example tree.
 *
 * The tree is the source of truth (the ask of 2026-12-29: one folder per merge scenario, a
 * subfolder per language, the main metadata in the scenario folder):
 *
 *   examples/cases/mccNNNN/metadata.json   the main metadata: code, scenario, family, label, languages
 *   examples/cases/mccNNNN/<lang>/base.txt    the three merge inputs
 *   examples/cases/mccNNNN/<lang>/ours.txt
 *   examples/cases/mccNNNN/<lang>/theirs.txt
 *   examples/cases/mccNNNN/<lang>/example.json the language's expected outcome and its folded-in checks
 *   examples/cases/mccNNNN/<lang>/variants/<slug>/  the case's further variants: the same three
 *     inputs and example.json shape as the language folder itself. A variant is the same scenario
 *     under a different merge shape - a fold carrying the raw term instead of a named clause, a
 *     conflict wider than the rule claims - so it shares the scenario key, the mcc code and the
 *     language's contract test file, and carries its own id, fixtures and expected outcome.
 *
 * This module walks that tree and re-exposes the catalog exactly as before — EXAMPLES, the named
 * per-family exports, the scenario/code/tag machinery — so tests and the generated docs consume
 * the same objects and are still not allowed to hand-copy a result. The named family exports are
 * filters over EXAMPLES by scenario key: one merge, one identity, however it is spelled.
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'

const CASES_DIR = join(import.meta.dirname, 'cases')

export const LANGUAGE_NAMES = {
  java: 'Java',
  javascript: 'JavaScript',
  typescript: 'TypeScript',
  python: 'Python',
  csharp: 'C#',
  c3: 'C3',
  zig: 'Zig',
  jsharp: 'J#',
}

const EXTENSIONS = {
  java: 'java',
  javascript: 'js',
  typescript: 'ts',
  python: 'py',
  csharp: 'cs',
  c3: 'c3',
  zig: 'zig',
  jsharp: 'jsl',
}

/**
 * The stable file path under which a generated live-UI report exposes this example: the tree's
 * own identity — scenario folder, language subfolder, variant subfolder when there is one — so a
 * report key names where the merge lives on disk.
 */
export function liveFilePathFor(example) {
  const code = codeForExample(example) ?? mergeScenarioKey(example)
  const variantSegment = example.variant ? `/variants/${example.variant}` : ''
  return `examples/${code}/${example.language}${variantSegment}/example.${EXTENSIONS[example.language] ?? 'txt'}`
}

function loadExamples() {
  // Folder names are zero-padded mcc codes, so lexical order IS first-appearance order.
  const codes = readdirSync(CASES_DIR).filter((name) => /^mcc\d{4}$/.test(name)).sort()
  const loaded = []
  for (const code of codes) {
    const meta = JSON.parse(readFileSync(join(CASES_DIR, code, 'metadata.json'), 'utf8'))
    // The git-failure companion (where the tree carries one): the same merge shape with both
    // branches on the same region, so classic git genuinely conflicts there. It is a scenario-level
    // fact, so every language variant of the scenario carries it, whichever folder found it.
    let companion = null
    for (const language of meta.languages) {
      const gitSpecPath = join(CASES_DIR, code, language, 'git-expected.json')
      if (!existsSync(gitSpecPath)) continue
      const spec = JSON.parse(readFileSync(gitSpecPath, 'utf8'))
      const gitDir = join(CASES_DIR, code, language)
      companion = {
        language: spec.language,
        base: readFileSync(join(gitDir, 'git-base.txt'), 'utf8'),
        ours: readFileSync(join(gitDir, 'git-ours.txt'), 'utf8'),
        theirs: readFileSync(join(gitDir, 'git-theirs.txt'), 'utf8'),
        expectedKind: spec.expectedKind,
        expectedStrategy: spec.expectedStrategy,
        note: spec.note ?? '',
      }
      if (spec.expectedText !== undefined) companion.expectedText = spec.expectedText
      break
    }
    for (const language of meta.languages) {
      const langDir = join(CASES_DIR, code, language)
      // The language folder's own fixtures are the case's first variant; `variants/<slug>/`
      // folders beside them are the rest. A variant without a variants folder is the only
      // example, exactly as the catalog was before variants existed.
      const variantsDir = join(langDir, 'variants')
      const variantDirs = existsSync(variantsDir)
        ? readdirSync(variantsDir)
          .filter((name) => !name.startsWith('.') && existsSync(join(variantsDir, name, 'example.json')))
          .sort()
          .map((slug) => join(variantsDir, slug))
        : []
      for (const dir of [langDir, ...variantDirs]) {
        const variant = dir === langDir ? null : dir.slice(variantsDir.length + 1)
        const spec = JSON.parse(readFileSync(join(dir, 'example.json'), 'utf8'))
        const example = {
          id: spec.id,
          scenario: meta.scenario,
          variant,
          variantLabel: spec.variantLabel ?? null,
          family: meta.family,
          familyLabel: meta.familyLabel,
          title: spec.title,
          language,
          base: readFileSync(join(dir, 'base.txt'), 'utf8'),
          ours: readFileSync(join(dir, 'ours.txt'), 'utf8'),
          theirs: readFileSync(join(dir, 'theirs.txt'), 'utf8'),
          expectedKind: spec.expectedKind,
          expectedStrategy: spec.expectedStrategy,
          testFile: `test/${code}/${language}.test.js`,
          testName: spec.testName,
        }
        if (spec.expectedText !== undefined) example.expectedText = spec.expectedText
        if (spec.expectedDocs !== undefined) example.expectedDocs = spec.expectedDocs
        if (spec.contains !== undefined) example.contains = spec.contains
        if (spec.gitNote !== undefined) example.gitNote = spec.gitNote
        if (companion) example.gitCompanion = companion
        loaded.push(example)
      }
    }
  }
  return loaded
}

export const EXAMPLES = loadExamples()

/**
 * The merge scenario an example belongs to. The loader states it from the case's metadata.json -
 * the scenario is the folder's declared identity, and a variant shares it whatever its id spells.
 * For an example loaded without that field, the id with a trailing language token stripped is the
 * fallback. The reference code is per SCENARIO, not per language and not per variant: the same
 * merge spelled in another language, or under a variant shape, is the same merge and carries the
 * same code (the ask of 2026-12-29: one code per merge, not one per spelling of it).
 *
 * @param {object} example one EXAMPLES entry
 * @returns {string} the scenario key
 */
export function mergeScenarioKey(example) {
  if (typeof example.scenario === 'string' && example.scenario.length > 0) {
    return example.scenario
  }
  const id = example.id
  const language = example.language ?? ''
  return language.length > 0 && id.endsWith(`-${language}`)
    ? id.slice(0, -(language.length + 1))
    : id
}

const scenarioCodes = new Map()
for (const example of EXAMPLES) {
  const scenario = mergeScenarioKey(example)
  if (!scenarioCodes.has(scenario)) {
    scenarioCodes.set(scenario, `mcc${String(scenarioCodes.size + 1).padStart(4, '0')}`)
  }
  example.code = scenarioCodes.get(scenario)
}

/**
 * The reference code of an example's merge scenario: mccNNNN in catalog first-appearance order,
 * shared by every language variant of the same merge, so a search for the code finds the whole
 * merge at once. The mapping is pinned by test/case-codes.test.js: an edit that renumbers a
 * scenario fails that test instead of silently breaking the references people searched by.
 *
 * @param {object} example one EXAMPLES entry
 * @returns {string|null} the code, or null for anything outside the catalog
 */
export function codeForExample(example) {
  return example && typeof example === 'object'
    ? scenarioCodes.get(mergeScenarioKey(example)) ?? null
    : null
}

/**
 * The resolver strategies the catalog exercises, each with the PURPOSE it exists for: what the
 * rule reconciles and why a compiler-free rule can claim it. The gallery renders this beside
 * every result — a resolver without a stated purpose is just a badge — and the codes are stable
 * identities the way the mcc and mct codes are.
 */
export const STRATEGY_PURPOSE = {
  FORMATTING_EQUIVALENT: {
    purpose: 'Recognises that one side only reformatted, and preserves the other side\'s semantic change instead of raising a conflict.',
  },
  INCOMING_ON_FORMATTING_ONLY: {
    purpose: 'When one side reformatted and the other changed meaning, keeps the semantic change and lets the reformat go.',
  },
  FORMATTING_PRESERVING_ADDITION: {
    purpose: 'Applies the incoming addition on top of a local reformat without losing either side\'s intent.',
  },
  ADDITIVE_DECLARATIONS: {
    purpose: 'Composes declarations each side added where neither touched the same base line.',
  },
  ONE_SIDED_INSERTION: {
    purpose: 'Takes an insertion as-is when exactly one side changed anything.',
  },
  DISJOINT_INSERTION_UNION: {
    purpose: 'Composes a declaration one branch inserted with the other branch\'s disjoint edit, so an insertion that lands next to a nearby change still merges instead of conflicting.',
  },
  STATEMENT_INSERTION: {
    purpose: 'Accepts a statement one side inserted into a body the other side left alone.',
  },
  STATEMENT_UNION: {
    purpose: 'Composes statements both branches inserted at the same spot in one body, keeping branch 1\'s then branch 2\'s, so an add/add git stops on still merges.',
  },
  NEW_CONTAINER_UNION: {
    purpose: 'Unions a newly introduced container or implements list, keeping branch 1\'s order and adding only what branch 2 contributes. '
      + 'The literal `implements` keyword exists only in java, jsharp and typescript - javascript has no such keyword, and c# and c3 spell '
      + 'the parent list as a colon inheritance, python as base classes, zig has no implements syntax - so the union is claimed where the '
      + 'keyword exists, and the J# telling carries its own scenario (mcc0009) beside the java/typescript one (mcc0008).',
  },
  ENUM_CONSTANT_UNION: {
    purpose: 'Unions the constants two branches added to one enum, keeping branch 1\'s list style and each name once.',
  },
  REFACTORED_CONDITION_ADDITION: {
    purpose: 'Folds the incoming condition term into the declaration the local refactor named the atoms after, so an addition on a refactored condition merges instead of conflicting.',
  },
  KEYED_ENTRY_MERGE: {
    purpose: 'Merges keyed map entries by key rather than by line position, so two sides adding different keys compose.',
  },
  GRAMMAR_FIELD_MERGE: {
    purpose: 'Merges class grammar fields (return type plus parameter) as one unit rather than as conflicting lines.',
  },
  DOCUMENTATION_ATTACHMENT: {
    purpose: 'Attaches a documentation change to the unit it documents, so doc edits merge with the code they describe.',
  },
  IMPORT_SET_RECONCILIATION: {
    purpose: 'Reconciles import sets by unioning both sides\' imports instead of picking one side\'s list.',
  },
  NO_COMPILER_FREE_RULE: {
    purpose: 'The boundary: no compiler-free rule claims this merge, so it stays for a human rather than a guess.',
  },
  PARSE_ERROR: {
    purpose: 'The input does not parse, so no rule can run — the resolver reports the failure instead of guessing at text.',
  },
}

/**
 * The merge-shape tags: stable three-digit codes (mct001, mct002, …) each with a SHORT NAME and
 * a DESCRIPTION for hover info. They exist for stability across translation and text refinement:
 * a title or label reworded in another language moves, the code does not, so references and
 * searches keep resolving to the same merge shape. Display is deliberately minimal — the codes
 * ride the card footer and the JSON, the descriptions ride the hover — the point is the identity,
 * not the chip.
 *
 * Tags are DEFINED BY ID: each names the id substrings it claims, and they overlap on purpose.
 * An example carries every tag whose pattern matches its id, because the merge scenarios overlap
 * (the ask of 2026-12-29): a merge that is both a reformat and an addition carries both codes,
 * and the taxonomy never forces the one-or-the-other choice the mcc scenario code makes.
 */
export const MERGE_TAGS = [
  {
    code: 'mct001',
    name: 'reformat',
    description: 'Whitespace or layout changed; the semantic change is elsewhere or none.',
    idPatterns: ['formatting'],
  },
  {
    code: 'mct002',
    name: 'incoming',
    description: 'The incoming side changed after a local reformat of the same region.',
    idPatterns: ['incoming'],
  },
  {
    code: 'mct003',
    name: 'addition',
    description: 'One side adds members, declarations or statements the other side does not carry.',
    idPatterns: ['additive', 'insertion', 'add-', 'enum', 'addition'],
  },
  {
    code: 'mct004',
    name: 'one-sided',
    description: 'Exactly one side of the merge changed anything.',
    idPatterns: ['one-sided'],
  },
  {
    code: 'mct005',
    name: 'documentation',
    description: 'Documentation or doc comments are part of the conflicted text.',
    idPatterns: ['doc'],
  },
  {
    code: 'mct006',
    name: 'imports',
    description: 'Import or include declarations are part of the conflicted text.',
    idPatterns: ['import'],
  },
  {
    code: 'mct007',
    name: 'keyed-entry',
    description: 'Keyed map entries are the conflicted shape.',
    idPatterns: ['keyed'],
  },
  {
    code: 'mct008',
    name: 'grammar-field',
    description: 'Class grammar fields (return type plus parameter) are the conflicted shape.',
    idPatterns: ['grammar'],
  },
  {
    code: 'mct009',
    name: 'new-container',
    description: 'A newly introduced container or interface implementation is the conflicted shape.',
    idPatterns: ['new-container'],
  },
  {
    code: 'mct010',
    name: 'refusal',
    description: 'The resolver boundary: the merge is claimed by no rule and stays for a human.',
    idPatterns: ['refusal'],
  },
  {
    code: 'mct011',
    name: 'research-gap',
    description: 'A known resolver gap kept as an executable example of the boundary.',
    idPatterns: ['research-gap'],
  },
  {
    code: 'mct012',
    name: 'python',
    description: 'The Python attribute or indentation shape, across whatever family it lands in.',
    // Deliberately NOT the bare 'python': a language variant's id suffix is a language, not a
    // shape — 'additive-declarations-python' is the addition family spelled in Python, and the
    // shape tag belongs to the attribute/indent families that name the shape themselves.
    idPatterns: ['python-attribute', 'python-indent'],
  },
]

const tagByCode = new Map(MERGE_TAGS.map((tag) => [tag.code, tag]))

// Every example carries EVERY tag whose id pattern matches its id: the scenarios overlap, and a
// tag set that forced one code per example would hide exactly the overlaps the ask names.
for (const example of EXAMPLES) {
  example.tags = MERGE_TAGS
    .filter((tag) => tag.idPatterns.some((pattern) => example.id.includes(pattern)))
    .map((tag) => tag.code)
}

/**
 * The tag definition a code names, for hover info: short name plus description.
 *
 * @param {string} code an mctNNN code
 * @returns {{code: string, name: string, description: string}|undefined} the declaration
 */
export function mergeTag(code) {
  return tagByCode.get(code)
}

// The named per-family exports the tests and tooling import: filters over EXAMPLES by the
// scenario keys each family owns. One merge, one identity — however it is spelled.
const byScenarios = (keys) => {
  const wanted = new Set(keys)
  return EXAMPLES.filter((example) => wanted.has(mergeScenarioKey(example)))
}

export const formattingExamples = byScenarios(['formatting'])
export const formattingEdgeExamples = byScenarios(['formatting-disjoint'])
export const formattingIncomingExamples = byScenarios(['formatting-incoming'])
export const formattingAdditionExamples = byScenarios(['formatting-add'])
export const additiveDeclarationExamples = byScenarios(['additive-declarations'])
export const oneSidedInsertionExamples = byScenarios(['one-sided-insertion'])
export const statementInsertionExamples = byScenarios(['statement-insertion'])
export const newContainerExamples = byScenarios(['new-container-implements'])
export const keyedEntryExamples = byScenarios(['keyed-entry'])
export const grammarFieldExamples = byScenarios(['grammar-field-return-and-parameter', 'grammar-field-jsharp-return-and-parameter'])
export const documentationExamples = byScenarios(['documentation'])
export const pythonAttributeAdditionExamples = byScenarios(['additive-declarations-python-attributes'])
export const importExamples = byScenarios(['imports'])
export const importSpecifierExamples = byScenarios(['import-specifiers'])
export const firstImportExamples = byScenarios(['first-import'])
export const refusalExamples = byScenarios([
  'refusal-doc-conflict',
  'refusal-import-collision',
  'refusal-keyed-entry-conflict',
  'refusal-grammar-field-conflict',
  'refusal-python-indent',
  'refusal-parse-error',
  'refusal-unhandled-code',
])
export const researchGapExamples = byScenarios([
  'research-gap-add-imports-and-classes',
  'research-gap-same-line-edits',
  'research-gap-rename-and-body-edit',
  'research-gap-rename-and-new-caller',
  'research-gap-add-next-to-modify',
])
export const classicGitExamples = byScenarios(['classic-git-both-add-imports', 'classic-git-formatting-vs-change'])
