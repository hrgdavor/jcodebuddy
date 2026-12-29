# Java add-on resolver portability — what the compiler-free engine can and cannot answer

> Status: **analysis + implementation plan, 2026-12-28.** This revisits every resolver in the
> compiler-backed Java add-on ([`java/`](../java/README.md)) and judges, one by one, whether the
> **compiler-free `merge-syntax` engine** (tree-sitter, Bun, no JVM, no classpath) can answer the
> same shape. It separates three things the analysis must keep apart:
>
> 1. **Portable** — the decision rests only on syntax (tokens, tree shape, statement/declaration
>    units, names, keys, grammar fields, comments). The engine can answer it, or can with a
>    bounded, named engine change.
> 2. **Compiler-gated** — the decision *is* a type question (resolved signatures, assignability,
>    widening of reference types). No syntax-only rule can carry it without guessing.
> 3. **Not a compiler question** — the refusal is policy ("a rename is a choice, not a fact") or
>    workflow (sticky decisions, orchestration). These are never automated anywhere, and porting
>    them is meaningless.
>
> The engine resolves **one logical file** from three parses (`base`, `ours`, `theirs`). The Java
> add-on resolves a **conflict block**. So a Java resolver's block-level shape maps to a file-level
> engine family, not one-to-one — the same way `ONE_SIDE_ADD` (block) already maps to
> `ONE_SIDED_INSERTION` (file). Viability is judged per language: a family is viable for a language
> only when that language's grammar exposes the structure the rule needs **and** a test exercises it.

## What the compiler actually buys (and only this)

Reading every resolver's gate, the Java add-on leans on a compiler for exactly three things:

| Compiler capability           | Used by                                                                                   | Syntax-only substitute                                                              |
| ----------------------------- | ----------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------- |
| **Resolved-type comparison** — `List<String>` and `java.util.List<java.lang.String>` as one signature; assignability; widening | `OVERLOAD_ADD` (AUTO tier), `TYPE_CHANGE` (reference tier), `MEMBER_ADD` (signature tier) | none that is safe — a token comparison is a *different opinion*, which the resolvers themselves forbid |
| **javac-grade parse**         | every resolver, as its parser                                                             | tree-sitter already provides the shape; this is not load-bearing for any *decision* |
| **Project / call-site model** | `PARAM_ADD` safety net                                                                    | and notably `ParamAddCallSites` does its caller sweep **by name, without a classpath** — so even this is not a compiler feature, it is a repo walk the single-file engine does not do |

Everything else a resolver decides — statement completeness, declaration identity, member keys,
comment presence, grammar-field values, annotation sets — is pure syntax the engine's adapters
already expose (`units`, `tokens`, `structure`, `imports`, `keyedLists`, `fieldGroups`,
`commentTypes`). One structural advantage the engine has over the add-on: its three-way pipeline
**always has the base file**, so the base-evidence tiering the add-on had to smuggle in as a stage-1
entry (`STATEMENT_ADD`, `ONE_SIDE_ADD`) is native here.

## Part A — portable to compiler-free

Each row: the Java resolver, what it decides, the file-level engine shape, viable languages, and the
engine change it needs. **Status** says what exists today.

### A1. Comment insertion / union — `COMMENT_ADD`

- **Java decides:** both branches added comments/documentation at one spot; comments carry no
  semantics, so the union is always safe (`Handling.AUTO`, `TEXT_LOCAL`).
- **Engine shape:** both branches insert comment tokens at the same boundary (or one branch does and
  the other is base). Comments are tokens whose type is in the adapter's `commentTypes`; the token map
  proves purity; the union keeps both sides' comments in order. Distinct from
  `DOCUMENTATION_ATTACHMENT`, which owns comments *attached* to a declaration — this family owns
  free-floating ones.
- **Viable languages:** all eight — every grammar has line/block comments.
- **Engine change:** a new family reusing `mapInsertedTokens` / boundary / `insertIntoGap` / `rebuild`;
  match the unmatched token sequence against comment tokens instead of a declaration unit.
- **Status:** ⚠️ **partly covered, policy decision needed — not implemented.** The one-sided case is
  already `AUTO`: a comment inserted above a declaration attaches to it and `DOCUMENTATION_ATTACHMENT`
  returns it (`TEXT_LOCAL`). The both-sides case is the gap, and it collides with the engine's
  established docs policy — `DOCUMENTATION_ATTACHMENT` treats "both branches changed the same member's
  documentation" as `REVIEW` (a real disagreement about the member's doc), while the add-on's
  `COMMENT_ADD` treats it as an additive union (`AUTO`). Reconciling the two is a design decision, not
  a port: either free-floating comments (never attached to a declaration) get their own union family,
  or the docs policy is revisited. Until then this stays where it is.

### A2. Statement-level one-sided insertion — `STATEMENT_ADD` shape

- **Java decides:** one branch inserted whole statements (not a whole member) at a spot the other left
  alone; parse-only completeness (whole statements in a body), base-evidence tiering. `Handling.AUTO`.
- **Engine shape:** the file-level twin of `ONE_SIDED_INSERTION`, but the inserted tokens are one or
  more whole **statements** inside a unit's `bodyRange`, not a whole declaration. Completeness = the
  unmatched tokens exactly cover contiguous top-level statement nodes of the body; the engine's native
  base makes the "did this line exist before" tier free.
- **Viable languages:** all eight — every language has function/method/class bodies with statements.
- **Engine change:** adapters must expose statements. The type-agnostic route: top-level *named*
  children of each unit's body node are the statements (true for the Java, Python, ECMAScript, C#, C3
  and Zig grammars); a family matches the unmatched tokens against those ranges. This is the one
  portable family that needs adapter work.
- **Documentation boundary:** a statement a unit claims as documentation (a Python docstring, an
  attached leading comment) is declined — `DOCUMENTATION_ATTACHMENT` owns that shape and its per-unit
  policy, the same docs-policy consideration as A1.
- **Status:** ✅ **implemented** — `STATEMENT_INSERTION`, eight per-language samples.

### A3. Body-internal statement composition — `METHOD_BODY_CHANGE` shape

- **Java decides:** both branches edited the *same* method body; disjoint statement edits compose
  mechanically, offered as `REVIEW` (intent is a human's); overlapping edits refuse and describe.
- **Engine shape:** both sides insert/delete different statements inside one unit body. The token map
  localises each side's edit; if the edited statement ranges are disjoint, compose both into the base
  body. The result is a `SUGGESTION`/`REVIEW`, never `AUTO` — "the edits look independent" is a
  syntactic judgement.
- **Viable languages:** all eight.
- **Engine change:** statement exposure as in A2, plus a disjointness check and a two-edit composition.
  Larger than A1/A2 because *both* sides changed.
- **Status:** ⏳ **planned** — portable, but the two-sided composition is the biggest single slice
  here; it follows A2 once statement ranges are exposed.

### A4. Primitive widening — `TYPE_CHANGE` (primitive subset only)

- **Java decides:** the same declaration's type differs; one-sided **widening** adopts the wider type
  automatically, narrowing/unrelated goes to review. Reference widening is decided by javac
  assignability (the hand-written supertype table was retired as incomplete *and* wrong).
- **Engine shape:** same declaration, one grammar field (return/parameter type) changed on one side to
  a *primitive* that is wider on the language's own conversion lattice. Recognition is a grammar field
  (the engine's `fieldGroups` already expose Java/J# return and parameter types); the primitive lattice
  is a language fact, not a type resolution.
- **Viable languages:** `java`, `jsharp`, `csharp`, `c3`, `zig` — the languages with a primitive
  conversion lattice. **Not** `typescript`/`javascript`/`python` (no primitive widening in this sense;
  a type there is not a widening conflict).
- **Engine change:** a `GRAMMAR_FIELD_MERGE`-adjacent rule restricted to one-sided primitive widening;
  the reference tier stays `REVIEW`.
- **Status:** ⏳ **planned** — narrow but clean for the typed languages; the reference tier is
  compiler-gated (Part B).

### A5. try/catch wrap composition — `TRY_CATCH_WRAP` shape

- **Java decides:** one branch wrapped a block in `try`/`catch`, the other edited inside. If the
  wrapper changed nothing inside and the catch only rethrows, the composition is offered as `REVIEW`;
  a handling catch or overlap is `MANUAL` with a precise description.
- **Engine shape:** wrap-vs-inner-edit is grammar; "the catch only rethrows what it catches" is a
  parse-only check (catch body is a single `throw` of the caught parameter). Composition = wrap + apply
  the inner edit. Exception *type* matching would need types, but the rethrow test does not.
- **Viable languages:** `java`, `jsharp`, `csharp`, `typescript`, `javascript`, `c3`, `zig`
  (`try`/`catch`); `python` (`try`/`except`, different keywords). Niche.
- **Engine change:** statement/grammar exposure of the wrap, a rethrow-only check, a composition.
- **Status:** ⏳ **planned** — portable but niche and grammar-specific; lower priority than A1–A3.

### A6. Param-add shape proof — `PARAM_ADD` shape

- **Java decides:** both branches added a *distinct* parameter to one signature; pure insertion, no
  name collision. The shape is stricter than member-add because parameter order is part of the
  signature and call sites pass positionally.
- **Engine shape:** the pure-insertion proof is the token-map machinery the engine already has; name
  collisions are parse-only; the parameter list is grammar. **The safety net is not file-local:**
  `ParamAddCallSites` sweeps the whole repository by name (without a classpath) to find callers whose
  arity would break. The single-file engine cannot do that walk.
- **Viable languages:** all eight have parameter lists, but a responsible `AUTO` needs the call-site
  sweep, which is a repo-level feature, not a per-file rule.
- **Engine change:** the shape proof is small; the honest ceiling without a repo walk is
  `SUGGESTION`/`REVIEW` describing the arity change, never `AUTO`.
- **Status:** ⏳ **planned (shape only)** — implementable as a described suggestion; `AUTO` waits on a
  call-site/index feature the engine does not have.

### A7. Annotation + member-insertion — the one provable `STRUCTURAL_CHANGE` shape

- **Java decides:** one branch changed only the annotations above a declaration, the other kept every
  base line and inserted member declarations; both are kept, inserted member first, annotation last.
  Observed once on a real merge. Every other structural residual refuses.
- **Engine shape:** annotations are grammar nodes; member insertion is units; the ordering is a fixed
  recipe. The rest of the residual is human — the engine's `MANUAL` + description already plays that
  role.
- **Viable languages:** `java`, `jsharp`, `csharp` (annotations/attributes). Niche.
- **Engine change:** an annotation-range exposure plus the fixed recipe.
- **Status:** ⏳ **planned** — portable but observed once; lowest priority.

### A8. Recognition-only: `CONDITION_CHANGE`, `API_INCOMPATIBILITY`

- **Java decides:** these **never** resolve. `CONDITION_CHANGE` describes which condition terms moved;
  `API_INCOMPATIBILITY` classifies a breaking edit to the public surface (visibility, modifiers,
  exceptions, return types) because callers outside the merge are invisible. Both are `MANUAL`/describe.
- **Engine shape:** recognition is portable — `if` conditions and declaration modifiers/visibility are
  grammar; a changed-terms description is a token diff. The *answer* is never, by policy. The engine
  could recognise and describe identically (richer `MANUAL` diagnostics), but that is description, not
  resolution.
- **Viable languages:** condition recognition — all eight; API-surface recognition — `java`/`jsharp`/
  `csharp` most fully.
- **Status:** ⏳ **optional** — only worth building if the engine wants to *describe* these blocks
  rather than leave them bare `MANUAL`. Not a resolver.

## Part B — compiler-gated (cannot be answered without a compiler now)

These decisions *are* type questions. A syntax-only rule would be a guess, and the Java resolvers
themselves refuse a text fallback for exactly this reason.

| Java resolver / tier         | The type question                                             | Why syntax cannot carry it |
| ---------------------------- | ------------------------------------------------------------- | -------------------------- |
| `OVERLOAD_ADD` AUTO tier     | two same-name methods: same signature or different overloads? | "Different" vs "same" is resolved-type comparison (`List<String>` vs `java.util.List<java.lang.String>` are one signature). The resolver declares `requiresTypeContext()` and forbids a token fallback ("one comparison path, or a second opinion that disagrees"). Compiler-free ceiling: the name-disjoint case, which `ADDITIVE_DECLARATIONS` already covers. |
| `TYPE_CHANGE` reference tier | is the wider declaration assignable from the narrower?        | javac assignability. The hand-written JDK supertype table was retired because it was incomplete (every project type escalated) *and* wrong (`Integer`→`Long` read across the primitive lattice; javac rejects it — siblings under `Number`). Only the primitive lattice (A4) is a language fact. |
| `MEMBER_ADD` signature tier  | do two added members collide by signature?                    | same resolved-signature question as overloads. The name-disjoint tier (`STRUCTURE`) is portable and already implemented as `ADDITIVE_DECLARATIONS`. |

## Part C — not a compiler question (policy or workflow; never automated anywhere)

| Java resolver                                        | Why porting it is meaningless                                                        |
| ---------------------------------------------------- | ------------------------------------------------------------------------------------ |
| `VARIABLE_RENAME`, `METHOD_RENAME`, `PACKAGE_CHANGE` | A rename or a package is a *choice*, never applied silently. The resolver's substance is presenting fix paths and recording a **sticky decision** replayed on later updates. That is review-app workflow (decision store, signature replay), not resolution. Recognition is parse-only, but there is no answer to port. |
| `MergeConflictResolver` (orchestrator)               | Registry + sticky replay + conflict signatures = workflow machinery, not a resolver. |
| `CONDITION_CHANGE` / `API_INCOMPATIBILITY` *answers* | The refusal is policy ("a condition decides *when* code runs"; "callers outside the merge are invisible"), not a missing capability. See A8 for the portable recognition half. |

## Already answered compiler-free (for reference)

`IMPORT_SET_RECONCILIATION` (imports, stricter than the add-on), `ONE_SIDED_INSERTION` (the
`ONE_SIDE_ADD` file twin, anchored on `fixtures/one-side-method-insert`), the name-disjoint tier of
`MEMBER_ADD` (`ADDITIVE_DECLARATIONS`), `DOCUMENTATION_ATTACHMENT`, the formatting families,
`KEYED_ENTRY_MERGE`, `GRAMMAR_FIELD_MERGE`, `NEW_CONTAINER_UNION`.

## Implementation order

1. **A2 statement insertion** — the flagship; needed statement exposure (top-level named body
   children), which the adapters now provide. **Done.**
2. **A3 body composition** — follows A2; two-sided, stays `REVIEW`/`SUGGESTION`.
3. **A4 primitive widening** — narrow, clean for the typed languages.
4. **A1 comment union** — blocked on the docs-policy reconciliation above, not on capability.
5. **A5/A6/A7** — niche or repo-dependent; implemented when a real merge asks, in that order.
6. **A8** — only as description, if wanted.

Part B stays `REVIEW`/`MANUAL` forever without a compiler; Part C stays in the add-on's workflow.