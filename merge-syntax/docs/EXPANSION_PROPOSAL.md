# Expansion proposal — file identity first, then more structural cases

> Status: **partly implemented, 2026-12-26**. The declared same-language identity slice
> is implemented in [`src/identity.js`](../src/identity.js) and documented in
> [`FILE_IDENTITY.md`](FILE_IDENTITY.md): manifest validation, declared rename/move
> mapping, `resolveMerge` hand-off, `unresolved` reporting, and a `REVIEW` boundary for
> declared conversions. The first additive-declaration slice (`ADDITIVE_DECLARATIONS`,
> a suggestion for one distinct declaration added by each side at the same anchor) is
> also implemented across all eight languages. Further move inference tiers, further
> conversion bridges and the remaining sections below are still proposal only. The first
> opt-in documentation-only JavaScript → TypeScript bridge is implemented. It builds on the current
> [resolver inventory](RESOLVER_INVENTORY.md).
>
> A separate, focused analysis of which compiler-backed Java add-on resolvers the compiler-free
> engine can answer lives in [JAVA_RESOLVER_PORTABILITY.md](JAVA_RESOLVER_PORTABILITY.md); the
> portable families it identifies (comment insertion, statement insertion, body composition,
> primitive widening, and others) are the concrete next resolver cases referred to by §9 below.
>
> Identity inference now has ranked evidence tiers: `suggestIdentityCandidates` returns
> unique exact-content (line-ending-normalized) move suggestions, and the async
> `suggestIdentityCandidatesWithStructure` adds `IDENTITY_STRUCTURE` (same declaration-unit
> sequence and token-type shape), `IDENTITY_SYMBOLS` (high declaration-name overlap), and
> last-resort `IDENTITY_PATH` (same file stem) hints. The first matching tier wins; ties
> are reported ambiguous and no move is ever applied. `acceptIdentitySuggestion` performs
> the explicit manifest-acceptance step with provenance; filesystem persistence and a UI
> workflow remain proposal only.

## 1. The next useful direction

The engine currently resolves one logical file when all three versions still have the
same path. That is a severe limit: a branch that moves a file, renames it, or converts it
to another language takes it outside all the structural rules before they can run.

This is not an edge case for long-lived branches. The same refactor may be present on all
branches, may have been combined with a local edit, or may have happened only on one
branch while the other branch changed the old path. Git's rename heuristics are a useful
default, not a complete identity model. An explicit user declaration is needed when:

- the file moved and changed enough that similarity detection misses it;
- both branches renamed the file differently;
- the extension/language changed (conversion);
- a generated or formatted file lost the surface similarity Git uses;
- a branch renamed a file and another branch kept editing its old path.

The important shift is to separate **file identity** from **content resolution**:

```text
physical paths on three sides
        -> logical file identities
        -> one base / ours / theirs content triple
        -> existing compiler-free resolver
        -> a content result and the path action that puts it somewhere
```

Identity is a precondition for the current resolvers, not another syntax heuristic
squeezed into them. It should therefore be the next layer built.

## 2. What exists now

Current strengths that this proposal should reuse, not duplicate:

- language adapters know declarations, attached docs, import bindings, and body ranges;
- `resolveMerge` returns explicit `AUTO` / `SUGGESTION` / `REVIEW` / `MANUAL` /
  `UNSUPPORTED` outcomes with evidence and verification;
- edits use branch 1's ranges and are reparsed after application;
- the [resolver inventory](RESOLVER_INVENTORY.md) states exactly which cases are promised.

Current gap: `resolveMerge({ language, base, ours, theirs })` receives only three texts.
It does not know a path, a language per side, or whether one side's text came from a file
with another name. A caller cannot tell it “this is the same file after a move”.

## 3. Vocabulary

- **logical file** — one artifact being merged, such as the order service type. Its id is
  only for correlation and reporting; it is not a Java class name or a filesystem path.
- **version** — one side's file for that logical file: a path plus a language id.
- **identity declaration** — a person's statement that several physical versions are the
  same logical file. It does not assert that any merge of their contents is safe.
- **move** — path changes directory or location.
- **rename** — the basename changes.
- **conversion** — the supported language/format changes; the tree grammars differ.
- **target** — where the resolved result should be written. It must be explicit when the
  sides do not converge on one new path.

`moved`, `renamed`, and `converted` are computed facets, not mutually exclusive kinds.
“Moved to a new package” can also change the file's basename.

## 4. Proposed identity input

A per-merge manifest is the escape hatch the user actually asked for. It is data, not
hidden configuration. A user can say “the system cannot recognise this; these three paths
are the same artifact”.

```json5
{
  schemaVersion: 1,
  artifacts: [
    {
      id: "orderservice",
      declared: true,
      note: "OrderService moved to the domain package on ours",
      sides: {
        base:   { path: "src/main/java/com/acme/order/OrderService.java", language: "java" },
        ours:   { path: "src/main/java/com/acme/domain/OrderService.java", language: "java" },
        theirs: { path: "src/main/java/com/acme/order/OrderService.java", language: "java" }
      },
      target: {
        path: "src/main/java/com/acme/domain/OrderService.java",
        language: "java"
      }
    }
  ]
}
```

The same shape covers a rename with no language change. A conversion declares separate
languages, and therefore explicitly enters the conversion boundary described in §7:

```json5
{
  id: "orderservice",
  declared: true,
  sides: {
    base:   { path: "src/main/java/com/acme/OrderService.java", language: "java" },
    ours:   { path: "src/main/kotlin/com/acme/OrderService.kt", language: "kotlin" },
    theirs: { path: "src/main/java/com/acme/OrderService.java", language: "java" }
  },
  target: {
    path: "src/main/kotlin/com/acme/OrderService.kt",
    language: "kotlin"
  }
}
```

The sketch is intentionally small. It does not say “perform the conversion” or “take
ours”; it only says which contents belong to the same logical file and where a result
would go.

### Validation before any content work

The identity layer should decline malformed input loudly rather than silently discard a
side:

- normalise separators, reject absolute paths and paths escaping the repository root;
- every declared path must exist in the side snapshot, unless its absence is explicitly
  part of a deletion case;
- a physical path may belong to only one logical file per side; overlap is an error;
- `target` must be one of the declared result paths or an explicitly chosen new path, and
  must carry a language;
- a conversion needs a language for every version; extension guessing is not enough;
- reject duplicate ids, circular mappings, and duplicate target paths;
- a stale or invalid declaration is a visible diagnostic, never a silent no-op.

`declared` is provenance, not a confidence score. It says “consider these as one logical
file”. The existing parse and content-safety rules still decide whether a content result
can be `AUTO`.

## 5. What a move unlocks

### Example A — rename on one side, an edit on the other

```text
base     src/acme/Order.java
ours     src/domain/Order.java       (renamed, adds import java.math.BigDecimal)
theirs   src/acme/Order.java         (unchanged path, adds Javadoc to a field)
```

Today Git frames this as a delete/add versus a modification, and a path-based tool cannot
pass all three contents to the structural resolver. With the identity declaration, the
engine feeds the three versions to `resolveMerge`. The import and documentation claims
can compose exactly as they do for a stationary file. The result belongs at
`src/domain/Order.java`; removing the old path is a separate, explicit path action.

### Example B — both branches move the file

```text
base     src/acme/Order.java
ours     src/domain/Order.java       (rename + import change)
theirs   src/domain/Order.java       (rename + documentation change)
```

The two new paths agree. The base path anchors the diff. The content resolver returns
`AUTO / IMPORT_SET_RECONCILIATION+DOCUMENTATION_ATTACHMENT`; the surrounding rename itself
is preserved. If both branches went to different new paths, the result is `REVIEW` until
the user chooses `target`; the engine must not select a directory by convention.

### Example C — the file is deleted on one branch and edited on another

```text
base     src/acme/Order.java
ours     (deleted)
theirs   src/acme/Order.java         (non-trivial edit)
```

The identity layer can now associate the two facts, but the correct answer is still a
review: deletion versus a real edit is a decision, not an import union. A deletion against
an unchanged other side may be permitted by a separate policy; the engine must state
which case it recognised before proposing a path action.

### Example D — conversion

```text
base     Order.java
ours     Order.kt                    (converted, with further edits)
theirs   Order.java                  (small bug fix)
```

Identity says these are one artifact. It does not make a Java syntax tree comparable with
a Kotlin syntax tree. The proposal treats this as a **conversion bridge** feature (§7),
not as a reason for the generic seed to pretend the parse trees are the same language.

## 6. Recognising moves without a declaration

The detector should help, but never silently convert a guess into a fact. Candidate
matching runs only over physical paths that are missing/deleted on one side and new/added
on another, plus path changes that Git already reported as a rename. It should use
independent evidence levels:

| Evidence              | Example                                                                                      | Suggested use                                                                             |
| --------------------- | -------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------- |
| `IDENTITY_DECLARED`   | manifest names the base/ours/theirs versions                                                 | Accept the identity hypothesis; content safety still applies                              |
| `IDENTITY_EXACT`      | deleted and added content are identical (line endings normalised)                            | Strong candidate; may be auto only under an explicit “accept inferred exact moves” policy |
| `IDENTITY_STRUCTURE`  | same language, same declaration-unit sequence and token shape after whitespace normalisation | Strong candidate; still a suggestion by default                                           |
| `IDENTITY_SYMBOLS`    | high overlap of qualified-looking declaration names/signatures, source changed enough to lose exact similarity | Suggestion only; never sufficient for `AUTO`                            |
| `IDENTITY_PATH`       | same stem ignoring extension, or an old directory prefix replaced by one new prefix          | Weak hint only                                                                            |
| `IDENTITY_GIT_RENAME` | VCS reported rename similarity                                                               | Corroborating evidence, not proof of intent                                               |

The policy should be:

1. Prefer the user declaration for a path. Never let a heuristic override it silently.
2. For an unclaimed move candidate, return all tied candidates with their evidence. Do not
   choose the first one.
3. Allow automatic inferred identity only for `IDENTITY_EXACT` (and potentially
   `IDENTITY_STRUCTURE`) when there is one unambiguous candidate and the caller enabled
   it. Otherwise require a user declaration.
4. Never infer from basename, extension, or Git's rename score alone that an `AUTO`
   content merge is safe.
5. Normalise names only for comparison; preserve the exact chosen target path and case.
6. A copied file is not a rename. One old path becoming two new paths, or two old paths
   becoming one, is outside the first version; report both candidates and require a
   separate plan.

An inferred candidate should be surfaced as a question the user can accept, for example
“`Order.java` disappeared and `Order.kt` appeared; same 12 declarations and Javadoc
structure. Treat as the same logical file?” Once accepted, it becomes a declaration with
its provenance recorded. Acceptance must not silently become a permanent policy file;
persisting it should be a separate explicit act.

### What “could not recognise” means in the UI/API

The API must return an explicit unresolved-identity result with both sides and candidate
evidence. It should not return the generic “no structural resolver claimed this code
change”. A user needs a way to fill the gap: supply a mapping, pick one candidate, or
declare two files unrelated. The CLI should have the same fallback as the API, such as
`--identity-map <file>`; rejecting an invalid map is better than silently falling back
to path-only behaviour.

## 7. Conversion bridge — do not mix it into the generic seed

Conversion is a different merge problem. A Java `method_declaration` and a Kotlin
`function_declaration` are different grammars; comparing their raw node kinds or token
streams has no meaning.

The first version of identity support should do the safe part only:

- accept the declared identity and report it;
- parse each version with its own grammar;
- verify each side has no grammar errors;
- return `REVIEW` (or an explicit `UNSUPPORTED_CONVERSION`) when the languages differ;
- still expose a unified report saying that a move/rename/conversion materialised the
  logical file.

A later bridge needs an explicit per-pair capability, not general tree-sitter magic:

```js
{
  from: 'java',
  to: 'kotlin',
  declarationId(node) -> string | null,   // e.g. class#method(signature)
  anchorFor(unit) -> ...,
  replay(change, targetDocument) -> { edits, evidence } | block
}
```

Candidate conversion rules should start with the smallest reversible facts:

- documentation changes attached to a uniquely identified declaration;
- a uniquely identified added/removed declaration when the target language has no
  equivalent-syntax ambiguity;
- a contiguous inserted statement with an unambiguous statement anchor;
- never overload resolution, exception semantic changes, property/field access mapping,
  nullability, visibility, or anything requiring type inference unless a converter-specific
  proof says it is safe.

Even a bridge result should normally be `SUGGESTION` or `REVIEW` at first, because the
conversion itself is not being verified by a compiler. The bridge is an explicit opt-in
adapter, recorded in the report; it is not a reason to lower the same evidence standard
for ordinary same-language merges.

Implemented first bridge: `javascript-to-typescript-docs-v1`. An artifact opts in with that
`conversionBridge` id, target `typescript`, and only JavaScript/TypeScript versions. All
three texts parse with the TypeScript grammar; text outside whole owned-documentation
lines must be byte-identical; documentation merges per declaration identity. The result is
`SUGGESTION / LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE` with the bridge id recorded, or
`REVIEW` for code changes or conflicting docs. It does not convert syntax, imports, types,
or add/remove declarations.

## 8. Proposed API shape

The pure content function stays what it is. A layer above it should own paths:

```js
const plan = planFileIdentities({
  // physical changes supplied by the caller/VCS
  base: [{ path: '...', language: 'java' }],
  ours: [{ path: '...', language: 'java' }],
  theirs: [{ path: '...', language: 'java' }],
  declared: manifest.artifacts,
  accept: 'declared-only' // or an explicit inferred-policy
})

// plan.artifacts: matched triples, target, evidence, unresolved candidates
// plan.unresolved: missing sides and ambiguous identity candidates
```

Then, for each matched artifact with three versions and the same language:

```js
const result = await resolveMerge({
  language: artifact.language,
  base: artifact.base.text,
  ours: artifact.ours.text,
  theirs: artifact.theirs.text,
})
```

The output should include:

- `identity`: `{ id, evidence, declared, versions, target }`;
- the usual content `kind/strategy/text/evidence`;
- `pathActions`: for example `replace target`, `delete old path`, or `no path change`;
- unresolved candidates in a separate list, so an ambiguous move never disappears;
- a check that two artifacts never claim the same target, and no result escapes the root.

The first implementation should require a caller-provided file list; it need not read
Git itself. That keeps the engine usable in a CLI, a VCS wrapper, or a review UI over
any provider. A future Git adapter can supply candidate paths and rename flags.

## 9. Prioritised expansion beyond identity

File identity is the first recommendation because it unlocks existing rules. The next
cases should be chosen to add independent, testable value rather than to make the engine
look more general:

| Priority | Case family                                            | Why it is next                                                               | Proposed disposition                                                                   |
| -------- | ------------------------------------------------------ | ---------------------------------------------------------------------------- | -------------------------------------------------------------------------------------- |
| 1        | Explicit file identity, same-language move/rename      | Turns many Git delete/add conflicts back into ordinary three-way comparisons | Declared mapping; content rules decide `AUTO`/review                                   |
| 2        | Exact/structure move detection with user confirmation  | Covers the common case without requiring a manifest every time               | Suggestion by default; optional exact-only acceptance                                  |
| 3        | Additive declarations in an existing container         | Current units already know declaration names and bodies                      | `AUTO` only for unique, non-colliding names and independent bodies; otherwise `REVIEW` |
| 4        | Import block creation / per-specifier import merge     | Removes the two explicit `REVIEW` holes in the import table                  | Generic set rule plus adapter rendering; keep language policies                        |
| 5        | Python docstrings and one-sided documentation deletion | The ownership is already extracted; only the edit rule is missing            | Same docs rule after an adapter placement policy                                       |
| 6        | Block-local edit hints                                 | Users asked “where is the function/block”; anchors now exist                 | Start as `SUGGESTION` / `REVIEW`; do not auto-compose semantic changes                 |
| 7        | Conversion bridge for one language pair                | High value but needs conversion-specific evidence and grammar pairing        | Opt-in adapter, initially `REVIEW`; new language pair requires its own tests           |

Deliberately last: control-flow rewrites, rename-through-references, inheritance/type
resolution, macro/preprocessor evaluation. Those are not missing plumbing; they need
semantic proof the current engine explicitly does not have.

## 10. Acceptance cases to add with the identity layer

These should become manifest-driven tests, not ad-hoc in-memory strings:

1. **Declared move, one side:** base/old, ours/new, theirs/old; content rules resolve a
   docs/import edit and the target is new.
2. **Both sides move to the same path:** content merges; rename itself preserved.
3. **Both sides move to different paths:** `REVIEW` with both candidate targets until an
   explicit target is supplied.
4. **Declared rename plus unrelated add:** only the declared pair is associated; the
   unrelated new file is not absorbed.
5. **Unmapped delete/add with strong structural similarity:** a suggestion is returned;
   no automatic content result without a policy/confirmation.
6. **Two equally good candidates:** both listed, no pick.
7. **Copied file, not moved:** one source to two destinations is left unassociated.
8. **Delete versus edited logical file:** `REVIEW`; no content overwrite of the deletion.
9. **Delete versus unchanged other side:** deletion path action only under a documented
   policy; no content candidate.
10. **Invalid manifest:** missing path/language, duplicate path or target, path escape,
    stale entry: each is a named diagnostic and no resolution is attempted.
11. **Conversion declared:** same-language content rules do not run; `REVIEW` or
    `UNSUPPORTED_CONVERSION` with both grammars parsed successfully if possible.
12. **Converted names with case-only difference:** paths preserve exact case; comparison
    normalisation never changes the target spelling.
13. **Cross-language conversion bridge:** documentation-only change maps to one target
    declaration; result is a suggestion, not auto; missing anchor becomes review.
14. **Anchor regression:** the two existing Java anchor fixtures still pass unchanged.

A useful neutral fixture directory would be:

```text
test/identity/<case>/
  manifest.json     sides, language(s), target, expected result
  base/…             exact bytes as the caller sees them
  ours/…
  theirs/…
  expected/…         optional exact result when the case claims AUTO/SUGGESTION
```

The runner can compare result kind, result target path, and exact text; conversion cases
also assert the bridge id. The manifest is shared test data, not hidden behaviour.

## 11. Suggested work breakdown

1. **I0 — identity contract and validation.** Define the artifact/manifest shape, path
   normalization, evidence vocabulary, unresolved/ambiguous result shape. No resolver
   changes yet.
2. **I1 — declared same-language identity.** Group three versions, call existing
   `resolveMerge`, produce target/path actions. Add manifest fixtures and exact output
   assertions. No automatic move detection.
3. **I2 — inferred candidate suggestions.** Add exact content, structural token/symbol
   matching and path-only hints as ranked candidates. All four tiers are implemented in
   `suggestIdentityCandidatesWithStructure`; only exactly-one-candidate cases can
   be offered for acceptance; nothing becomes `AUTO` by default.
4. **I3 — policy and UX.** A caller can accept a candidate, persist or discard the mapping
   explicitly, and see why a mapping was suggested. Keep provenance in the report.
   Implemented pure acceptance into manifest JSON (`acceptIdentitySuggestion`) with
   accepted evidence/note; filesystem policy and UI stay caller-owned.
5. **D1 — additive declaration resolver.** Extend units with a container path and sibling
   anchors; implement the conservative rule from §9.
6. **D2 — import follow-through.** Add insertion for a missing import block and
   per-specifier merging through adapter renderers.
7. **C1 — one conversion bridge.** Pick Java → Kotlin or plain JavaScript → TypeScript,
   implement only declaration-anchored docs/small unambiguous additions, and gate every
   result as suggestion/review. Implemented for the documentation-only JavaScript →
   TypeScript direction (`javascript-to-typescript-docs-v1`).

The first two work packages are small enough to finish before adding another generic
resolver. That order preserves the current safety properties and makes the current
successful resolvers usable in a much larger class of real merges.

## 12. Open questions for the maintainer

1. Is the identity manifest a **per-merge** input (my recommendation) or a checked-in
   project policy? I would not persist ad-hoc rename hints by default.
2. Should exact-content move detection be opt-in automatic, or always a suggestion?
3. May a user-declared conversion return `REVIEW` with a conversion plan before any
   automatic conversion bridge exists?
4. Which first conversion pair matters most: Java ↔ Kotlin, JavaScript ↔ TypeScript, or
   a same-semantics grammar migration such as Java 8 → Java 17 style?
5. Should target-path choice for “both sides renamed differently” always be explicit, or
   may the caller choose a deterministic policy such as ours? My recommendation is
   explicit first, because the wrong path can create a duplicate artifact even if the
   content merge is correct.

Answers to these five determine the manifest shape before it becomes a compatibility
contract.

## 13. External evidence (StackOverflow, checked 2026-12-26)

A subagent searched StackOverflow through the Stack Exchange API because the direct
HTML endpoint returned Cloudflare 403. No tree-sitter-specific or C3/Zig/J#-specific
thread was found. The directly useful threads were:

- [Q16192488 — Replacing several nodes in the same tree using SyntaxNode.ReplaceNode](https://stackoverflow.com/questions/16192488/replacing-several-nodes-in-the-same-tree-using-syntaxnode-replacenode)
  and its accepted [answer](https://stackoverflow.com/a/16192617): build the member
  triples by syntax key and batch all old→new node edits; sequential replacements
  invalidate old node identities. This supports member-keyed merging, not positional
  pairing.
- [Q59731570 — smarter merge conflict algorithms](https://stackoverflow.com/questions/59731570/are-smarter-merge-conflict-algorithms-available-for-git):
  anchor-first matching (for example method declarations) and narrower-than-line
  comparison are useful ideas, but the answers treat heuristics such as patience as aids,
  not proof.
- [Q1816939 — Java-aware merge command](https://stackoverflow.com/questions/1816939/java-aware-merge-command):
  imports are a common example for structured merging, but naive canonicalisation can
  reorder statements in languages where import order or side effects are observable.
- [Q5519244 — downsides of enabling git rerere](https://stackoverflow.com/questions/5519244/are-there-any-downsides-to-enabling-git-rerere):
  remembered resolutions can be stale or wrong. If replay is ever added, it should be a
  suggestion keyed by exact context, with an explicit forget route.
- [Q46182123 — keep all additions from both sides](https://stackoverflow.com/questions/46182123/how-to-resolve-a-git-conflict-by-keeping-all-additions-from-both-sides):
  generic union is unsafe for structured files. Only complete sibling declarations with
  distinct, non-colliding keys can be candidates, with a parse check.
- [Q79072115 — Git aware of moved files at merge time](https://stackoverflow.com/questions/79072115/make-git-aware-of-moved-files-at-time-of-a-merge-conflict):
  Git detects renames by similarity, not by the `git mv` operation; mixed move/edit often
  defeats detection. This is why declared identity is a first-class input.

These are references, not dependencies. The implementation follows the narrow parts:
declared identity and a first member-keyed additive-declaration rule now exist;
anchor-first matching, import block insertion, remembered resolutions and inferred moves
remain under the priorities in §9 and require their own acceptance tests. The original research report also noted
that [Q861995](https://stackoverflow.com/questions/861995/is-it-possible-for-git-merge-to-ignore-line-ending-differences)
and related whitespace threads back this engine's existing rule that a normalized view
is evidence only and must never be written back as the result.

## 14. Repository evidence — merge-tool tests

A second research pass read the test fixtures and assertions in open-source merge tools.
The most relevant cases were:

- Mergiraf `tests/data/java/working/class_fields/` ([Base](https://codeberg.org/mergiraf/mergiraf/src/commit/182be8d02cd5d4d11f5070c6360546770981b0cb/tests/data/java/working/class_fields/Base.java),
  [Expected](https://codeberg.org/mergiraf/mergiraf/src/commit/182be8d02cd5d4d11f5070c6360546770981b0cb/tests/data/java/working/class_fields/Expected.java)):
  the two sides append different fields; the expected result has both. The sibling
  Python and TypeScript fixtures use methods/classes. This is the origin of the
  `ADDITIVE_DECLARATIONS` suggestion; same-key additions remain a conflict.
- Mergiraf `add_imports_and_classes`: both sides add an import and a top-level type.
  The expected import order is base order then branch 1 then branch 2, not a sort. The
  upstream Java fixture was fetched and is now a tracked `MANUAL` boundary
  (`research-gap-add-imports-and-classes`): current additive declarations accept one
  inserted declaration run per side, so an import run plus a class run is not composed.
- Mergiraf `simple_independent_changes_on_same_line`: the earlier research note
  described separate condition operands. The fixture reachable at commit
  [`69c523cb...`](https://codeberg.org/mergiraf/mergiraf/src/commit/69c523cb9a65944f2ea47297a0f295f94d2c618c/examples/scala/working/simple_independent_changes_on_same_line/Base.scala)
  is Scala and changes a method name on one side and a parameter name/use on the other.
  This repository has no Scala adapter; the tracked case `research-gap-same-line-edits`
  (whose Java variant is the explicit analogue) stays `MANUAL`
  because method-name/parameter-name ranges are not grammar-field slots.
- Git `t/t6403-merge-file.sh` L554–L615 compares Myers and histogram alignment for a
  replaced function next to a new function and an edit to its neighbour; histogram
  succeeds where Myers produces a wrong conflict. This supports declaration-key
  alignment but is a heuristic, not a proof.
- Mercurial `tests/test-merge-relaxed-block-sync.t` deliberately conflicts adjacent
  add/add at the same boundary while allowing add/modify and remove/modify cases. The
  conservative order for our additive suggestion follows that lesson.
- Spork `both_modified/move_if/Expected.java` expects an extract-method move plus an
  edit to the moved block to merge. Move detection is valuable but high-risk.
- Subversion `merge_tests.py` `merge_ignore_whitespace` expects local whitespace plus
  the remote-added line; Git `t/t6432-merge-recursive-space-options.sh` shows the
  policy nuances. This backs the existing formatting families; our generic
  `INCOMING_ON_FORMATTING_ONLY` currently takes branch 2's formatting as documented.

No GNU diff3 fixture asserts a merged output (its tests cover the report format), and
no thread or fixture specific to C3/Zig/J# was found. The repository tests are examples
to judge feasibility; they are not copied into this repository as fixtures.

## 15. Follow-up issue research (2026-12-26)

- [Mergiraf #831](https://codeberg.org/mergiraf/mergiraf/issues/831): both sides add
  different names to the same TypeScript import; a second duplicate import is wrong.
  Implemented for one plain named-import declaration per side in TypeScript and
  JavaScript as a suggestion (`import-specifiers-typescript`,
  `import-specifiers-javascript`). Clause-level `import type` semantics remain open
  ([#573](https://codeberg.org/mergiraf/mergiraf/issues/573)).
- [Mergiraf #613](https://codeberg.org/mergiraf/mergiraf/issues/613): both sides create a
  list parent (`implements Foo`, `implements Bar`) that is absent from base. Implemented
  as `NEW_CONTAINER_UNION` for Java/J#/TypeScript plain or dotted `implements` names at
  the same class-header boundary (`new-container-implements`,
  `new-container-jsharp-implements`). The result is a suggestion that keeps branch-1
  order and appends only missing branch-2 names; generic type lists, existing-list edits,
  interface `extends`, and other container kinds remain open.
- [Mergiraf #829](https://codeberg.org/mergiraf/mergiraf/issues/829) and
  [#868](https://codeberg.org/mergiraf/mergiraf/issues/868): matching by literal value
  or body can assign an edit to the wrong property/argument. Partly implemented as
  `KEYED_ENTRY_MERGE` for existing identifier-keyed object properties in JavaScript /
  TypeScript, existing keyword-only arguments in Python, C# anonymous objects and Zig
  struct initializers. Entries are matched by key
  name; two different edits to the same key return `REVIEW`. Adding, removing or
  reordering entries remains unclaimed, so #829's extra `fallbackTheme` entry yields
  `MANUAL` rather than the wrong value-based merge, and #868's mixed nested call remains
  outside this slice.
- [Mergiraf #589](https://codeberg.org/mergiraf/mergiraf/issues/589): Python attribute
  docstrings are bare string-literal siblings after an assignment and must be bundled
  with the attribute. Implemented ownership for existing attributes: the Python adapter
  emits an `attribute` unit with its immediately following bare string as owned docs,
  and documentation insert/replace/delete works per attribute. When both branches add
  distinct attributes with docstrings, `ADDITIVE_DECLARATIONS` merges them; if branch 1
  has no same-shape attribute template (`bar = None` vs `baz = 14`), it keeps branch 2's
  attribute-and-docstring layout for the added unit.
- [LWN, Mergiraf](https://lwn.net/Articles/1042355/): independent edits inside one
  declaration (return type vs parameter type) can be combined at grammar-field
  granularity. Implemented as `GRAMMAR_FIELD_MERGE` for one Java/J# method declaration:
  its return type and formal-parameter types are adapter-exposed `fieldGroups` slots,
  distinct changed fields compose, and a same-field conflict is `REVIEW`. This first
  slice does not claim constructors, varargs, a second method declaration, method/parameter
  renames, or other languages.
- [Mergiraf #407](https://codeberg.org/mergiraf/mergiraf/issues/407) and
  [#695](https://codeberg.org/mergiraf/mergiraf/issues/695): preserve untouched leading
  whitespace and avoid extra newlines while combining edits. Implemented preservation
  for all span edits and line-ending-aware insertions (reconciled import blocks, first
  imports, Python docstrings/attribute docstrings). `test/layout.test.js` checks LF/CRLF
  equivalence across nine families, leading blank lines, trailing spaces, and the #695
  Python import sequence (no leading newline). The external Rust #407 fixture itself is
  not runnable because Rust is not an adapter.
- [git_weirdness](https://github.com/marcbrooker/git_weirdness): repeated tokens can make
  a clean merge violate insertion-count bounds. Add a fuzz/soundness test.
- [GumTree #212](https://github.com/GumTreeDiff/gumtree/issues/212): leaf-height imports
  must be anchor-eligible in tree matching.

## 16. Testability follow-up (2026-12-26)

After the implementation rounds, the remaining research findings were re-checked as
possible test inputs. All new examples and tests are in
[`test/research-followups.test.js`](../test/research-followups.test.js); the five
unclaimed ones are refusal-family gallery cases under ids beginning
`research-gap-`.

| Finding                                            | Testable input                                                   | Current and future result                                                            |
| -------------------------------------------------- | ---------------------------------------------------------------- | ------------------------------------------------------------------------------------ |
| Mergiraf `add_imports_and_classes`                 | Exact upstream Java Base/Left/Right/Expected fetched             | Current `MANUAL`: one side has an import run and a class run; additive composition only handles one inserted declaration run per side. Future target is both imports then Foo, Bar, Baz. |
| Mergiraf `simple_independent_changes_on_same_line` | Current upstream is Scala; Java analogue added                   | Current `MANUAL`: only return/parameter **types** are field slots, not method-name or parameter-name/use edits. Future target is `void baz(String newname)` with updated use. |
| SemanticMerge false-rename report                  | Minimal Java analogue added                                      | Current `MANUAL`: no rename propagation is attempted. The analogue keeps the existing self-call and changes an unrelated body value, so a future rename rule must not rename unrelated call text. |
| LWN dangling-caller comment                        | Minimal Java example added                                       | Current `MANUAL`: a method rename plus a new caller of the old name needs reference/name resolution; no candidate is guessed. |
| Mercurial relaxed-block-sync                       | Add-next-to-modify Java example added                            | Current `MANUAL`: `ADDITIVE_DECLARATIONS` requires pure insertion; adding a field while the other branch changes an existing field is not claimed. |
| GumTree #212                                       | One-sided first-import insertion test added                      | Positive: leaf-height import entries are extracted and anchor-eligible; insertion returns `AUTO / IMPORT_SET_RECONCILIATION`. |
| git_weirdness repeated-token alignment             | Needs a generic sequence aligner                                 | Not directly testable here: the engine does not use a generic line-sequence merge. No production code path corresponds to the counterexample. |
| Heddle #68/#114                                    | No Base/Left/Right/Expected supplied in the report               | No faithful executable test possible without inventing the missing scenario.         |
| Spork `move_if` / Mergiraf move-and-modify         | Upstream files exist but are large and require relocation replay | Remain untested integration-level gaps; no small faithful reproduction was produced. |

The boundary tests deliberately assert `MANUAL / NO_COMPILER_FREE_RULE` and `text: null`, not
the future desired merge. They are acceptance fixtures for a later rule, not a claim that
the rule exists today.
