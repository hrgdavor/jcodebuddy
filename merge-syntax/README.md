# merge-syntax

A compiler-free, JavaScript implementation of structural merge resolution. It uses
tree-sitter concrete syntax trees to answer questions such as:

- where a function, method, field, class, or statement block starts and ends;
- which Javadoc/JSDoc or Python docstring belongs to which declaration;
- what an import declares, including local aliases and wildcard imports;
- whether two sides differ only in whitespace or formatting.

The engine here deliberately has no Java compiler, classpath, or runtime type model. The
toolbox's compiler-backed add-on is [`java/`](java/README.md): it moved into this project on
2026-12-28 from the separate root-level `merge-java` project, and is an add-on to the merge
tooling toolbox for extra certainty and for the cases that need a compiler. The two engines
are independent — this one does not call into the add-on.

## Documentation

- [Resolver inventory](docs/RESOLVER_INVENTORY.md) — every currently promised case,
  with its decision rule, worked example, and covering test.
- [Language coverage](docs/LANGUAGE_COVERAGE.md) — which resolver family claims which
  language, with an example and a test per supported language.
- [Declared file identity](docs/FILE_IDENTITY.md) — validated manifest mapping for
  renames/moves, `resolveMerge` hand-off, and the conversion boundary.
- [Expansion proposal](docs/EXPANSION_PROPOSAL.md) — the proposed file-identity layer
  for moves, renames and conversions, followed by the next support cases and test plan.
- [Java resolver portability](docs/JAVA_RESOLVER_PORTABILITY.md) — which compiler-backed Java
  add-on resolvers the compiler-free engine can answer, which are compiler-gated, and which are
  policy/workflow rather than a missing capability.
- [Generated UI gallery](docs/site/index.html) — a self-contained, publishable page
  whose cards are produced by executing the real resolver on each example fixture;
  examples are grouped in one section per family with tabs per language, and the
  header default language is remembered in `localStorage`. Every card has an
  **Open live UI** button for the actual review app.

## Status

This is the first useful slice, not a full replacement for the Java engine:

Implemented:

- WASM tree-sitter grammar loading for Java, TypeScript, JavaScript, Python, C#, C3
  and Zig, plus an explicitly compatibility-only J# profile;
- a neutral document model with UTF-16 string offsets, tokens, declaration units,
  import bindings, own/body ranges, and parse-error diagnostics;
- declared file identity for same-language rename/move triples through
  `planFileIdentities` and `resolveIdentityMerge`; cross-language declarations return
  `REVIEW / LANGUAGE_CONVERSION`; `suggestIdentityCandidates` offers exact-content move
  suggestions without applying them; an explicit `javascript-to-typescript-docs-v1`
  bridge merges documentation-only changes across that conversion;
  `suggestIdentityCandidatesWithStructure` adds async ranked structure/symbol/path-hint
  move suggestions; `acceptIdentitySuggestion` explicitly turns a chosen suggestion into
  manifest JSON with acceptance provenance;
- leading documentation attachment for Java/J#/C#/TypeScript/JavaScript/C3/Zig and
  Python docstring ownership (class/function and attribute docstrings) plus three-way
  docstring merging;
- `FORMATTING_EQUIVALENT` / `IDENTICAL_SIDES` automatic resolution: a three-way
  whitespace merge that takes an incoming reformat where branch 1 matched base,
  composes changes on different base lines, and returns `REVIEW` when both branches
  reformat the same section. It never applies when incoming adds distinct code tokens;
- `INCOMING_ON_FORMATTING_ONLY`: if branch 1 equals base except for whitespace and its
  syntax-tree shape is unchanged, branch 2's parsed text is accepted verbatim. Any
  incoming change is then applied to the same semantic base as branch 1, so no incoming
  change is refused merely because branch 1 was reformatted;
- `ADDITIVE_DECLARATIONS`: both branches append one distinct declaration at the same
  base anchor; a `SUGGESTION` candidate composes branch 1's declaration then branch 2's
  (member order can matter). A same-kind/same-name addition is `REVIEW`;
- `ONE_SIDED_INSERTION`: one branch is token- and shape-identical to base (whitespace may
  differ) while the other inserts exactly one complete declaration; the insertion travels
  into the untouched branch's layout as `AUTO` — one insertion carries no member-order
  choice. Body fragments, identities base already carries, and a changed untouched side
  decline to `MANUAL`;
- `STATEMENT_INSERTION`: one branch is token- and shape-identical to base while the other
  inserts one or more complete statements inside a method/function body; the statements
  travel into the untouched branch's body as `AUTO`. The token map proves purity and the
  statement ranges prove completeness; fragments, insertions outside an executable body,
  and both-sides statement edits (body composition) decline;
- `NEW_CONTAINER_UNION`: both branches introduce a missing Java/J# `implements` list
  before the same class-body boundary; plain or dotted interface names are unioned in
  branch 1-then-branch 2 order without duplicates, as a `SUGGESTION`;
- `KEYED_ENTRY_MERGE`: two branches edit different existing entries of one JavaScript /
  TypeScript object literal or keyword-only Python call; entries are matched only by
  property/keyword name, never by equal literal value, and a same-key conflict is
  `REVIEW`;
- `GRAMMAR_FIELD_MERGE`: both branches change different fields of one Java/J# method
  declaration (return type, or a parameter type at a known position); each field comes
  from the side that changed it, and a same-field conflict is `REVIEW`;
- `FORMATTING_PRESERVING_ADDITION`: branch 1 is whitespace-only from base while branch 2
  adds exactly one complete declaration; the declaration is inserted in branch 1's
  formatting (with a same-shape branch 1 declaration as the style template) and the
  candidate is verified against branch 2's tokens and syntax tree;
- Javadoc/JSDoc `DOCUMENTATION_ATTACHMENT` three-way merge for leading comments;
- `IMPORT_SET_RECONCILIATION` three-way import-set merge, automatic for Java/J#/C#
  and a suggestion for the other supported languages; a single JS/TS named import
  also unions per-specifier instead of duplicating the declaration, and the first
  import block is inserted at a grammar anchor when branch 1 has none;
- composition of documentation and import edits, followed by re-parse verification;
- byte-span edits that preserve untouched leading blank lines, indentation, trailing
  spaces and CRLF line endings for inserted documentation/import lines (layout tests);
- a Java anchor gate over three complete three-way fixtures from the Java add-on (`java/`),
  including the one-sided method insertion the compiler-free engine claims as
  `ONE_SIDED_INSERTION`.

Not implemented yet:

- filesystem manifest storage and UI acceptance workflows (explicit
  `acceptIdentitySuggestion` to manifest JSON exists), Git-rename evidence, and
  conversion bridges beyond the single documentation-only JavaScript → TypeScript bridge;
- additive declarations with multiple insertions per side or at different anchors;
- new-container merging beyond Java/J# plain `implements` lists (no generic type lists,
  existing-list edits, C# base lists, or interface `extends` lists);
- adding, removing, renaming or reordering named object properties/keyword arguments;
  quoted/computed keys, mixed positional arguments, nested or multiple keyed lists, and
  keyed entries in other languages;
- grammar-field composition beyond one eligible Java/J# method declaration (no
  constructor, varargs, annotated parameter, method rename, or other language yet);
- formatting-preserving composition beyond the one-declaration/template shape — those
  incoming changes are accepted verbatim based on branch 2's formatting by
  `INCOMING_ON_FORMATTING_ONLY`;
- general block-edit composition or rewrites of control flow;
- `try`/`catch`, condition, or structural wrapper resolution;
- renaming of a symbol through references;
- any claim that needs type resolution, overload resolution, inheritance, or wildcard
  name resolution.

Those gaps are reported as `MANUAL` or `REVIEW`; they are not silently guessed.

## Run

Requires Bun (the tests use `bun test`):

```sh
cd merge-syntax
bun install
bun test
bun run scripts/java-anchor.js
bun run docs:build
```

`bun run docs:build` runs every example in `examples/cases.js` through
`resolveMerge`, verifies the expected result against the catalog, and writes:

- `docs/site/index.html` — one self-contained page with live result badges, strategy,
  explanation, evidence, the three inputs and the candidate text. Each family is one
  section with a tab per language that has examples there (several Java examples share
  the Java tab). A header **Default language** selector sets the tab for every section
  that supports it, falls back to the first available language elsewhere, and is stored
  in browser `localStorage` (a tab click changes only its section). All behavior is
  inline JavaScript; there are no external assets or fonts;
- `docs/site/examples.json` — the same catalog plus the actual result objects, for
  consumers that want to build another presentation.
- `docs/site/live/index.html` — the real Java add-on review app bundle (its jsx6
  three-pane editor UI), built in explicit read-only example mode with one
  deep-linkable file per example;
- `docs/site/live/report.json` — the generated report that page renders. Every file
  and its sides come from this catalog, and its outcome fields come from the same
  `resolveMerge` result as the gallery card; it is marked `exampleMode: true` and is
  not a Java add-on run.

The `Open live UI` link opens `live/index.html?file=<example file>` and lands directly
on that example's detail view: ours | result | theirs. The app's layouts, renderer,
dimming, alignment and jump controls work as usual; accept, reject, block actions and
export are deliberately absent, so no docs example can be recorded as a Java add-on
decision. Building this page uses the review package's existing jsx6 setup
(`bun install` in `java/review` and the repo `.jsx6` checkout described in
its README); the docs build passes its own `--generated-dir`, leaving the normal review
page's generated report untouched.

`bun run docs:check` is part of `bun run check`: it rebuilds the gallery and the live
review page in a scratch directory and fails when any committed artifact is stale. To
publish, deploy the contents of
`merge-syntax/docs/site/` to any static host (`.nojekyll` is emitted for GitHub Pages).
Both the gallery and its live pages need no server, build at view time, or network
request.

The grammar runtime is portable WASM:

- `web-tree-sitter` 0.27.3 — MIT;
- `@vscode/tree-sitter-wasm` 0.3.1 — MIT, including the Java, TypeScript, JavaScript
  and Python grammar files plus C#;
- vendored official C3 0.13.2 and Zig 1.1.2 WASM releases; their MIT licences and
  provenance are beside them under `vendor/grammars/`.

J# has no maintained upstream tree-sitter grammar. `jsharp` is a deliberate
compatibility profile over the Java grammar and adapter; it is tested for Java-shaped
syntax, not as proof of J# language conformance.

No native tree-sitter binding, Maven, JDK, or compiler is loaded by the engine.

## API

```js
import { parseDocument, resolveMerge, enclosingUnit } from './src/index.js'

const document = await parseDocument('java', source)
document.ok             // false when the tree-sitter root has ERROR/MISSING nodes
document.errors         // parse error records, as data
document.units          // declarations with docs, signatures, ranges and bodyRange
document.imports        // canonical import bindings and ranges
document.tokens         // leaf tokens, including comments, in source order
document.structure      // tree shape + leaf text, with inter-token whitespace absent

const result = await resolveMerge({ language: 'java', base, ours, theirs })
result.kind             // AUTO | SUGGESTION | REVIEW | MANUAL | UNSUPPORTED
result.strategy         // e.g. DOCUMENTATION_ATTACHMENT+IMPORT_SET_RECONCILIATION
result.text             // full candidate only for AUTO or SUGGESTION
result.edits            // range edits against `ours`
result.evidence         // facts the answer relied on
result.diagnostics      // parse or verification failures
```

### Per-merge configuration

`resolveMerge` also accepts an optional `config` registry plus an optional `mcc` or
`scenario` scope, so one merge scenario can be tuned without touching the rules. A config
entry sets three knobs — `enabled` (turn a rule off), `options` (its defaults, currently
the union `order`: `ours-first` or `theirs-first`), and `verdict` (relabel the result) —
and may be keyed by the stable mcc code, the scenario key, or the resolver strategy name.
Precedence is `defaults` < `strategies` < `scenarios` < `mcc`.

```js
const result = await resolveMerge({
  language: 'java', base, ours, theirs,
  config: {
    // branch 2's statements first for this one scenario
    mcc: { mcc0007: { options: { order: 'theirs-first' } } },
    // relabel the statement-union verdict everywhere, unless a scenario overrides it
    strategies: { STATEMENT_UNION: { verdict: 'AUTO' } },
  },
  mcc: 'mcc0007',
})
```

mcc codes are append-only (pinned by `test/case-codes.test.js`), so an mcc key is durable.
A disabled rule is skipped and the merge falls through to the next one; a verdict override
relabels the result without recomputing the merge. The schema, precedence and validation
live in `src/config.js` (`normalizeConfig`, `configFor`, `strategyEnabled`,
`strategyOptions`, `applyVerdictConfig`); `test/config.test.js` pins the behaviour.

### Document units

A unit is a declaration known to its language adapter. Its important fields are:

```js
{
  kind: 'method' | 'field' | 'class' | 'function' | 'interface' | ...,
  name, names, signature,
  startIndex, endIndex, ownedStartIndex,
  docs: [{ startIndex, endIndex, text, documentation, placement }],
  docsPlacement: 'leading' | 'inside',
  bodyRange: { startIndex, endIndex } | null
}
```

`ownedStartIndex` includes leading documentation (for example Javadoc) in the
declaration's ownership. `bodyRange` is the function/class body node, not a brace
guess. `enclosingUnit(document, offset)` returns the narrowest declaration containing
an offset.

The offsets are JavaScript string indices in the tested web-tree-sitter runtime. That
matches `String.prototype.slice`; treating them as UTF-8 byte offsets breaks source
containing non-ASCII identifiers, strings, or comments. A dedicated test pins that
contract.

### Language adapters

Adapters own grammar details; the core never switches on a node type or language id:

| Adapter    | Declaration docs                                | Import identity                                          | Import auto                                         |
| ---------- | ----------------------------------------------- | -------------------------------------------------------- | --------------------------------------------------- |
| Java       | contiguous leading comments, Javadoc flagged    | qualified target, static flag, wildcard                  | yes when order-insensitive and no binding collision |
| J#         | Java compatibility profile                      | same Java import shape                                   | yes (compatibility profile)                         |
| C#         | leading XML-doc comments                        | using target, static/global/alias flags                  | yes when no binding collision                       |
| TypeScript | contiguous leading JSDoc/comments               | module source plus default/namespace/named/type bindings | suggestion only                                     |
| JavaScript | same leading-comment rule                       | same import clause shape                                 | suggestion only                                     |
| Python     | first string statement in a class/function body | import/from statement with aliases                       | suggestion only                                     |
| C3         | leading block/doc comments                      | module import path                                       | suggestion only                                     |
| Zig        | leading `///` doc comments                      | `@import` variable plus local name                       | suggestion only                                     |

Imports in ECMAScript, Python, C3 and Zig can have observable evaluation order or side
effects, so their generic set candidate is intentionally not `AUTO`. Java, J# and C#
using/import directives are compile-time namespace operations, which is why the same
resolver can be automatic there.

## Resolution rules

1. **Parse first.** Every side must have no tree-sitter `ERROR` or `MISSING` node.
   Tree-sitter is error-tolerant; a returned tree is not proof the source is valid.
2. **Identical/formatting equivalence.** When base, branch 1 and branch 2 have the same
   leaf-token stream and syntax-tree shape, whitespace is merged three ways: an
   incoming formatting change wins where branch 1 still matches base, branch 1's
   formatting stays where branch 2 still matches base, and edits on different base
   lines compose. If both branches reformat the same base line, the result is `REVIEW`.
   The returned text is assembled from exact existing bytes plus the selected gaps;
   nothing is reprinted from the tree.
3. **Formatting-preserving addition.** Branch 1 may be whitespace-only from base while
   branch 2 adds one complete declaration. A token subsequence map must show all base
   tokens and exactly one inserted run; the run must be one declaration unit from
   branch 2's AST. Branch 1's matching-shape declaration supplies the style template.
   The candidate is reparsed and must match branch 2's token sequence and syntax tree.
4. **Incoming changes over a formatting-only branch 1.** If branch 1 equals base except
   for whitespace and the addition candidate did not apply, take branch 2's parsed text
   verbatim as `INCOMING_ON_FORMATTING_ONLY`. Branch 1 carries no semantic edit to
   conflict with, so this covers any incoming parsed change.
5. **Additive declarations.** When both branches add one whole declaration at the same
   base anchor, with distinct member keys and only pure insertions, compose a
   branch-1-then-branch-2 `SUGGESTION / ADDITIVE_DECLARATIONS` candidate. A same-key
   addition is `REVIEW`.
6. **One-sided insertion.** When one branch is token- and shape-identical to base and the
   other inserts exactly one whole declaration whose identity base does not carry, place
   that declaration into the untouched branch's layout as `AUTO / ONE_SIDED_INSERTION`.
   The token map proves purity; statement-level fragments and changed untouched sides
   decline.
7. **Statement insertion.** When one branch is token- and shape-identical to base and the
   other inserts one or more whole statements inside a method/function body, place those
   statements into the untouched branch's body as `AUTO / STATEMENT_INSERTION`. The token
   map proves purity and the body's statement ranges prove completeness; insertions
   outside an executable body and both-sides statement edits decline.
8. **Only syntax-owned differences reach structural resolvers.** Code outside imports
   and attached docs must be token-identical across the three documents.
9. **Documentation stays with its declaration.** Units are matched by their ordered
   kind/name identity. Per unit, branch 1, branch 2, and base docs are compared with a
   three-way rule. A change on both sides to the same doc is `REVIEW`.
10. **Imports merge as a set.** A base import survives only if both sides kept it; a new
   import survives if either side added it. A wildcard change is `REVIEW`. Two targets
   binding the same local name are `MANUAL`.
11. **Candidate verification.** Result edits must not overlap. The candidate is parsed
    again; it must be clean, preserve core code tokens, produce the claimed import set,
    and keep docs on the claimed unit sequence before the result is returned.

The engine applies range edits to branch 1. It does not pretty-print or regenerate
source.

## `NO_COMPILER_FREE_RULE` is scoped to this engine

This result means no rule in merge-syntax can safely decide the change; it does not mean no
solver exists. The toolbox's Java add-on ([`java/`](java/README.md)) is not
compiler-free: it has compiler-backed, type-aware resolvers that use `javac` through
OpenRewrite and a classpath for some Java conflicts (for example type-change widening and
overload comparisons). The add-on was not consulted for a `merge-syntax` result; the
result makes no claim about whether that engine would accept or reject the same input.

## Java anchor

`scripts/java-anchor.js` loads complete base/ours/theirs files from
`java/src/test/resources/fixtures/`:

- `import-add-remove-same` must be `AUTO` (`IMPORT_SET_RECONCILIATION`): branch 1 is
  unchanged, branch 2 removes one import.
- `import-add-both` must be `REVIEW` (`DOCUMENTATION_ATTACHMENT`): both branches
  independently rewrite the class Javadoc, so the compiler-free engine must not choose
  between those texts even though the import sets could otherwise reconcile.
- `one-side-method-insert` must be `AUTO` (`ONE_SIDED_INSERTION`): ours is identical to
  base, theirs inserts one complete method, and the insertion travels verbatim. This is
  the one-sided-insertion shape the Java add-on answers as `ONE_SIDE_ADD`.

Those are anchors, not "Java is the oracle" assertions. A future differential harness
should record safety disagreements, missed coverage, and agreement separately; a Java
`AUTO` choice does not by itself prove a compiler-free answer is safe.

## Design notes

- **No AST reprinting.** Tree-sitter returns ranges, not a canonical source form.
  Editing existing bytes is the only way to preserve user formatting.
- **No regex structural decisions.** Node kinds and fields provide block/import/doc
  ownership. Text inspection is used for canonical import keys, whitespace checks, and
  exact evidence, not brace counting.
- **No source hashes.** This slice keeps no cache or persisted decision store, so it
  needs no content identity. If a cache is added later, follow the repository's WyHash
  rule.
- **Explicit adapters.** `src/adapters/index.js` is the complete registry; adding a
  language means adding a grammar file, adapter, and tests, not hidden discovery.

## Files

```
src/adapters/          Java/J#, C#, TypeScript/JavaScript, Python, C3 and Zig profiles
src/parser.js          WASM parser loading and plain document extraction
src/edits.js           non-overlapping range edits
src/resolvers/         formatting, documentation, imports, shared evidence helpers
src/resolve.js         ordered resolver pipeline and re-parse verification
src/config.js          per-mcc configuration: enable/disable, defaults, verdict overrides
src/java-anchor.js     Java fixture anchor runner
scripts/java-anchor.js CLI for the anchor gate
test/                  parser, adapter, resolver and anchor tests
vendor/grammars/       official C3/Zig WASM, licences and provenance
```
