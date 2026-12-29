# Resolver inventory

> Status: current implementation inventory, 2026-12-28. This is the list of cases
> `merge-syntax` claims today. It is intentionally narrower than the list of cases we
> eventually want; see [EXPANSION_PROPOSAL.md](EXPANSION_PROPOSAL.md).
>
> The same catalog is rendered with actual resolver results in the
> [generated UI gallery](site/index.html) (`bun run docs:build`), with an **Open live
> UI** button on every card that opens the example in the read-only review app.

The unit of resolution is one logical file with three parses: `base`, `ours` (branch 1,
normally the checked-out branch), and `theirs` (branch 2, the incoming branch). The engine
returns a full candidate text only for `AUTO` and `SUGGESTION`. No caller may treat a
`REVIEW`, `MANUAL`, or `UNSUPPORTED` result as an applicable answer.

The engine has eight language adapters: Java, TypeScript, JavaScript, Python, C# (for
.NET), C3, Zig, and a J# compatibility profile. The complete family-by-language matrix,
with an example for every language and every family it belongs to, is
[LANGUAGE_COVERAGE.md](LANGUAGE_COVERAGE.md).

The content rules below assume the three versions have already been identified as one
logical file. The separate declared identity layer (manifest validation and same-language
rename/move hand-off) is documented in [FILE_IDENTITY.md](FILE_IDENTITY.md).

## Result vocabulary

| Kind          | Meaning                                                                                      |
| ------------- | -------------------------------------------------------------------------------------------- |
| `AUTO`        | The rules and verification prove a safe textual result. The caller may apply `text`/`edits`. |
| `SUGGESTION`  | A concrete candidate exists, but a language-level risk means a person must accept it first.  |
| `REVIEW`      | The engine can describe the issue or a possible direction, but does not return text eligible for application. |
| `MANUAL`      | No compiler-free rule can safely answer this; a person must author or choose the result.     |
| `UNSUPPORTED` | An input could not be parsed or an execution error prevented analysis. No claim is made.     |

**What `NO_COMPILER_FREE_RULE` means.** It is scoped to this compiler-free engine, not a claim
that no solver exists. The toolbox's Java add-on ([`java/`](../java/README.md)) is not
compiler-free: it has compiler-backed, type-aware resolvers using `javac` through OpenRewrite and
a classpath for some Java conflicts (for example type-change widening and overload comparisons).
The add-on was not consulted for this result; it makes no claim about whether that engine would
accept or reject the same input.

Strategies currently emitted:

- `IDENTICAL_SIDES`
- `FORMATTING_EQUIVALENT`
- `INCOMING_ON_FORMATTING_ONLY`
- `FORMATTING_PRESERVING_ADDITION`
- `ADDITIVE_DECLARATIONS`
- `ONE_SIDED_INSERTION`
- `STATEMENT_INSERTION`
- `NEW_CONTAINER_UNION`
- `KEYED_ENTRY_MERGE`
- `GRAMMAR_FIELD_MERGE`
- `DOCUMENTATION_ATTACHMENT`
- `IMPORT_SET_RECONCILIATION`
- `NO_COMPILER_FREE_RULE`
- `PARSE_ERROR`
- `EDIT_COMPOSITION_FAILED`
- `VERIFICATION_FAILED`

## Order of examination

1. Parse all three texts. Any `ERROR` or `MISSING` tree-sitter node gives `UNSUPPORTED` /
   `PARSE_ERROR`; no resolver runs on a permissive recovery tree.
2. Byte-identical sides give `IDENTICAL_SIDES`. When base, branch 1 and branch 2 all
   have the same leaf-token stream and syntax-tree shape, whitespace is merged three
   ways by `FORMATTING_EQUIVALENT`: take an incoming gap only where branch 1 still
   matches base, keep branch 1's gap where branch 2 still matches base, and compose
   edits on different base lines. A base line changed on both sides is `REVIEW`.
3. If branch 1 is formatting-only from base and branch 2 adds exactly one complete
   declaration, `FORMATTING_PRESERVING_ADDITION` inserts that declaration into branch 1's
   formatting and verifies the candidate against branch 2's tokens and syntax tree.
4. If branch 1 is whitespace-only from base and the previous step did not produce a
   candidate, accept branch 2's parsed text verbatim as `INCOMING_ON_FORMATTING_ONLY`.
   Branch 1 has no semantic change to conflict with; no incoming change is refused merely
   because branch 1 was reformatted.
5. If both branches add a distinct declaration at the same base anchor,
   `ADDITIVE_DECLARATIONS` composes them in branch 1-then-branch 2 order; a same-key
   addition is `REVIEW`.
6. If one branch is token- and shape-identical to base (whitespace may differ) and the
   other inserts exactly one complete declaration, `ONE_SIDED_INSERTION` places that
   declaration into the untouched branch's layout. The insertion carries no member-order
   choice, so the result is `AUTO`.
7. If one branch is token- and shape-identical to base and the other inserts one or more
   complete statements inside a method/function body, `STATEMENT_INSERTION` places those
   statements into the untouched branch's layout. The result is `AUTO`.
8. If both branches insert a new `implements` type list where base has none,
   `NEW_CONTAINER_UNION` unions the plain/dotted interface names at that same boundary.
9. If both branches edit different existing entries in one identifier-keyed object literal
   or keyword-only Python argument list, `KEYED_ENTRY_MERGE` picks each entry's changed
   value by property/keyword name. Same-key conflicts are `REVIEW`.
10. If both branches change different fields of one Java/J# method declaration
   (return type or a parameter type), `GRAMMAR_FIELD_MERGE` takes each field from the
   side that changed it. Same-field conflicts are `REVIEW`.
11. Require the code outside imports and attached documentation to be token-identical across
   base, branch 1, and branch 2. If it is not, return `MANUAL` / `NO_COMPILER_FREE_RULE`.
12. Ask the independent documentation and import resolvers for claims. A blocking claim
   (`REVIEW` or `MANUAL`) wins and no candidate is returned.
13. Compose the remaining range edits on branch 1, apply them without reprinting, reparse,
   and verify the claims. A failed verification returns `REVIEW` / `VERIFICATION_FAILED`.

The tests call the full `resolveMerge` entry point for every case marked "result" below.
`parseDocument` tests cover the structure API used by the resolvers.

## Supported cases at a glance

| ID  | Input shape                                                                        | Result                                               | Test                                                                                     |
| --- | ---------------------------------------------------------------------------------- | ---------------------------------------------------- | ---------------------------------------------------------------------------------------- |
| F1  | Both sides have identical bytes                                                    | `AUTO` / `IDENTICAL_SIDES`                           | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F2  | Incoming whitespace-only Java change; branch 1 still matches base                  | `AUTO` / `FORMATTING_EQUIVALENT`                     | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F3  | One-sided whitespace-only Python or TypeScript change with the same grammar tree   | `AUTO` / `FORMATTING_EQUIVALENT`                     | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F4  | Python indentation changes the tree; or JavaScript line break changes ASI          | **not** `AUTO`                                       | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F6  | Both branches reformat different base lines                                        | `AUTO` / `FORMATTING_EQUIVALENT`                     | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F7  | Both branches reformat the same base line                                          | `REVIEW` / `FORMATTING_EQUIVALENT`                   | [`resolve.test.js`](../test/resolve.test.js)                                             |
| F8  | Branch 1 is whitespace-only from base; branch 2 has any other parsed change        | `AUTO` / `INCOMING_ON_FORMATTING_ONLY`               | [`per-language.test.js`](../test/per-language.test.js)                                   |
| FA1 | Branch 1 is formatting-only from base; branch 2 adds one complete declaration      | `AUTO` / `FORMATTING_PRESERVING_ADDITION`            | [`per-language.test.js`](../test/per-language.test.js)                                   |
| AD1 | Both branches add one distinct declaration at the same base anchor                 | `SUGGESTION` / `ADDITIVE_DECLARATIONS`               | [`per-language.test.js`](../test/per-language.test.js)                                   |
| AD2 | Both branches add the same declaration key                                         | `REVIEW` / `ADDITIVE_DECLARATIONS`                   | [`additive-declarations.test.js`](../test/additive-declarations.test.js)                 |
| OS1 | One branch inserts one complete declaration; the other is base                     | `AUTO` / `ONE_SIDED_INSERTION`                       | [`one-sided-insertion.test.js`](../test/one-sided-insertion.test.js), [`per-language.test.js`](../test/per-language.test.js) |
| OS2 | The inserted run is not one whole declaration (a body fragment)                    | **not claimed** (`MANUAL`)                           | [`one-sided-insertion.test.js`](../test/one-sided-insertion.test.js)                     |
| OS3 | The inserted declaration's identity already exists in base                         | **not claimed** (`MANUAL`)                           | [`one-sided-insertion.test.js`](../test/one-sided-insertion.test.js)                     |
| SI1 | One branch inserts one or more complete statements in a method body; other is base | `AUTO` / `STATEMENT_INSERTION`                       | [`statement-insertion.test.js`](../test/statement-insertion.test.js), [`per-language.test.js`](../test/per-language.test.js) |
| SI2 | The inserted tokens are not one or more whole statements (a fragment)              | **not claimed** (`MANUAL` / `PARSE_ERROR`)           | [`statement-insertion.test.js`](../test/statement-insertion.test.js)                     |
| SI3 | Both branches insert different statements (body composition)                       | **not claimed** (`MANUAL`)                           | [`statement-insertion.test.js`](../test/statement-insertion.test.js)                     |
| NC1 | Both branches add `implements Foo` / `Bar` when base has no implements list        | `SUGGESTION` / `NEW_CONTAINER_UNION`                 | [`new-container.test.js`](../test/new-container.test.js)                                 |
| NC2 | Generic type list, or implements vs extends                                        | **not claimed** (`MANUAL`)                           | [`new-container.test.js`](../test/new-container.test.js)                                 |
| KE1 | Branch 1 edits one named object property or keyword argument; branch 2 another     | `SUGGESTION` / `KEYED_ENTRY_MERGE`                   | [`keyed-entries.test.js`](../test/keyed-entries.test.js)                                 |
| KE2 | Both branches change the same named entry differently                              | `REVIEW` / `KEYED_ENTRY_MERGE`                       | [`keyed-entries.test.js`](../test/keyed-entries.test.js)                                 |
| GF1 | Branch 1 changes a method return type; branch 2 changes a parameter type           | `SUGGESTION` / `GRAMMAR_FIELD_MERGE`                 | [`grammar-fields.test.js`](../test/grammar-fields.test.js)                               |
| GF2 | Both branches change the same return type or parameter type differently            | `REVIEW` / `GRAMMAR_FIELD_MERGE`                     | [`grammar-fields.test.js`](../test/grammar-fields.test.js)                               |
| D1  | Java leading comments attach to the following declaration; blank lines detach      | structure evidence                                   | [`adapters.test.js`](../test/adapters.test.js)                                           |
| D2  | TypeScript JSDoc attaches to the following declaration                             | structure evidence                                   | [`adapters.test.js`](../test/adapters.test.js)                                           |
| D3  | Python docstrings attach to the owning class/function body                         | structure evidence                                   | [`adapters.test.js`](../test/adapters.test.js)                                           |
| D4  | Each side documents a different Java member, code unchanged                        | `AUTO` / `DOCUMENTATION_ATTACHMENT`                  | [`resolve.test.js`](../test/resolve.test.js)                                             |
| D5  | One side changes documentation and the other side is base                          | `AUTO` / `DOCUMENTATION_ATTACHMENT`                  | [`resolve.test.js`](../test/resolve.test.js)                                             |
| D6  | One side deletes a leading doc and the other side still has base                   | `AUTO` / `DOCUMENTATION_ATTACHMENT`                  | [`resolve.test.js`](../test/resolve.test.js)                                             |
| D7  | Both sides change the same member's documentation differently                      | `REVIEW` / `DOCUMENTATION_ATTACHMENT`                | [`resolve.test.js`](../test/resolve.test.js)                                             |
| D8  | Disjoint docs and import changes appear together                                   | `AUTO` / both strategies                             | [`resolve.test.js`](../test/resolve.test.js)                                             |
| D9  | A Python attribute owns a docstring immediately after its assignment               | structure evidence                                   | [`python-docstrings.test.js`](../test/python-docstrings.test.js)                         |
| I1  | Java import addition plus a different removal, reconciled against base             | `AUTO` / `IMPORT_SET_RECONCILIATION`                 | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I2  | Branch 1 already equals the reconciled import set                                  | `AUTO` / `IMPORT_SET_RECONCILIATION`                 | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I3  | Two different Java targets bind the same simple name                               | `MANUAL` / `IMPORT_SET_RECONCILIATION`               | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I4  | A wildcard import is added, removed, or swapped                                    | `REVIEW` / `IMPORT_SET_RECONCILIATION`               | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I5  | TypeScript import union, no binding collision                                      | `SUGGESTION` / `IMPORT_SET_RECONCILIATION`           | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I6  | Python import union, no binding collision                                          | `SUGGESTION` / `IMPORT_SET_RECONCILIATION`           | [`resolve.test.js`](../test/resolve.test.js)                                             |
| I7  | Branch 1 has no import block; a language anchor exists for the first block         | `AUTO` or `SUGGESTION` / `IMPORT_SET_RECONCILIATION` | [`first-import.test.js`](../test/first-import.test.js), [`resolve.test.js`](../test/resolve.test.js) |
| I8  | Both branches add different named specifiers to the same JS/TS import              | `SUGGESTION` / `IMPORT_SET_RECONCILIATION`           | [`import-specifiers.test.js`](../test/import-specifiers.test.js)                         |
| P1  | A changed side has a syntax error or missing grammar node                          | `UNSUPPORTED` / `PARSE_ERROR`                        | [`resolve.test.js`](../test/resolve.test.js), [`parser.test.js`](../test/parser.test.js) |
| P2  | Code outside imports/docs changes, with no rule claiming it                        | `MANUAL` / `NO_COMPILER_FREE_RULE`                   | [`resolve.test.js`](../test/resolve.test.js)                                             |
| A1  | A complete Java fixture where branch 2 removes one import                          | `AUTO` anchor                                        | [`java-anchor.test.js`](../test/java-anchor.test.js)                                     |
| A2  | The Java fixture where both sides write different class Javadocs                   | `REVIEW` anchor                                      | [`java-anchor.test.js`](../test/java-anchor.test.js)                                     |
| A3  | The Java fixture where theirs inserts one method and ours is base                  | `AUTO` / `ONE_SIDED_INSERTION` anchor                | [`java-anchor.test.js`](../test/java-anchor.test.js)                                     |

`IDENTICAL_SIDES` and most of the `DOCUMENTATION_ATTACHMENT` cases are Java examples in the
small tests. The adapters and parser tests establish the same structural facts for
TypeScript. Documentation auto-merge covers leading comments and Python class/function and
attribute docstrings (`docsPlacement: 'inside'`) through the same declaration-keyed
three-way rule.

## `IDENTICAL_SIDES`

**Promise.** If branch 1 and branch 2 are byte-identical, branch 1 is returned unchanged.

**Why it is safe.** No decision about either side's meaning is needed. This is also checked
before the base relationship because identical branches need no three-way explanation.

```text
base    class A {}
ours    class A {}
theirs  class A {}
        -> AUTO / IDENTICAL_SIDES, text = ours
```

**Test:** `identical sides are named as such rather than described as formatting noise`.

**Not claimed.** This does not say an identical branch is semantically correct; it only
says both inputs to this merge operation are the same bytes.

## `FORMATTING_EQUIVALENT`

**Promise.** When base, branch 1 and branch 2 all have the same leaf-token stream and
syntax-tree shape, whitespace, line endings and layout are merged as a three-way
change:

- where branch 1's gap equals base, take branch 2's gap;
- where branch 2's gap equals base, keep branch 1's gap;
- where both branches made the same gap change, use it;
- where both branches changed formatting on the same base line differently, return
  `REVIEW` and no candidate.

Edits on different base lines compose into one automatic candidate. The candidate uses
the exact gap bytes chosen from the sides plus the unchanged tokens; nothing is
pretty-printed.

**Proof used.** The parser builds one `document.structure` value containing every syntax
node type and every leaf-token value, with whitespace-only leaves omitted. It is the
combined encoding of:

- the leaf-token sequence, including comment text;
- a parenthesised tree shape containing every syntax node and leaf value, with
  whitespace-only leaves omitted.

The three structure values must be equal. Comparing tokens alone would be unsafe: the
same Python token sequence can have different block structure under different
indentation, and JavaScript automatic semicolon insertion can change with a newline
after `return`.

The whitespace is split into gaps before, between and after the leaf tokens. A newline
gap is attributed to the base line of the next token (the indentation or blank lines
belong to that line); an inline gap belongs to its own line. If both branches changed
gaps on the same base line, they touched the same section even when the gaps differ, so
the decision goes to `REVIEW`. The composed candidate is re-parsed and must preserve the
same token stream and syntax-tree shape; otherwise it is rejected as
`VERIFICATION_FAILED`.

```java
// base == ours (branch 1 left the formatting alone)
class A { int x = 1; }

// theirs (incoming whitespace-only reformat)
class A {
  int x = 1;
}
```

Result: `AUTO / FORMATTING_EQUIVALENT`, `text` is the exact `theirs` string. It is not
reprinted, so the incoming trailing newline and indentation survive verbatim. The
symmetric case — branch 2 still matches base — keeps branch 1's exact text. The eight
per-language formatting rows use this incoming-only shape. Two additional Java examples
  pin the three-way boundary: `formatting-disjoint` shows both branches' edits on
  different base lines being composed, and `formatting-overlap` shows both branches
reformatting the same base line returning `REVIEW`.

**When branch 1 reformatted but the incoming side changed tokens.** `FORMATTING_EQUIVALENT`
itself declines because the two sides' trees differ. That is not a conflict: branch 1 has
the same tokens and syntax-tree shape as base, so it carries no semantic change. After
`FORMATTING_PRESERVING_ADDITION` gets its chance for a single complete declaration, the
general `INCOMING_ON_FORMATTING_ONLY` rule takes branch 2's text verbatim. This covers any
parsed incoming change — value edits, statements, several declarations, imports, docs,
removals — because all of them apply to the same semantic base as branch 1. No incoming
change is refused merely because the local side was reformatted.

**Positive tests:**

- `formatting-only differences are an automatic, byte-preserving choice` (Java)
- `branch 1 formatting is kept when branch 2 still matches base`
- `formatting equivalence is language-neutral when the syntax tree agrees` (Python and
  TypeScript)
- `FORMATTING_EQUIVALENT per language: <language>` — one test per Java, J#, C#,
  TypeScript, JavaScript, Python, C3 and Zig
- `disjoint formatting changes on different base lines compose`

**Negative tests:**

- `formatting equivalence never ignores semantically significant layout` (Python
  indentation and JavaScript `return` line break)
- `both branches changing formatting on the same base line is a review`

**Not claimed.** Changes inside comments, string contents, or token spelling are not
formatting equivalence. A comment-only change goes through the documentation rule if it is
attached; otherwise it stays a manual/unknown change.

## `INCOMING_ON_FORMATTING_ONLY`

**Promise.** If branch 1 equals base except for whitespace and has the same syntax-tree
shape as base, accept branch 2's parsed text verbatim. Since branch 1 introduces no
semantic change, branch 2's result cannot conflict with a semantic edit from branch 1.

This is the general rule behind "a local reformat must not block incoming changes". It
does not preserve branch 1's formatting: the returned `text` is branch 2's text, including
branch 2's formatting. When branch 2's one inserted declaration has a same-shape template,
the earlier `FORMATTING_PRESERVING_ADDITION` candidate is returned instead and does keep
branch 1's formatting.

**Tests:** `INCOMING_ON_FORMATTING_ONLY per language: <language>` for all eight languages;
plus the broader statements/multiple-declarations case in
`formatting-additions.test.js`.

**Not claimed.** If branch 1 also changed a code token (it is only formatting-equivalent
when every leaf-token text is unchanged), this rule does not run and the normal
three-way checks decide.

## `ADDITIVE_DECLARATIONS`

**Promise.** If both branches add one whole declaration at the same base anchor, with
different member keys and otherwise only insertions, return a concrete union candidate:
branch 1's declaration first, then branch 2's. Existing base declarations remain once.

**Proof used.** Every base leaf token is matched in order in both branches (no deletion
or replacement), and each branch has exactly one contiguous inserted token run that is
exactly one `document.units` declaration including its trailing `;`/`,` where the grammar
leaves it outside. The two added units have the same kind, distinct names, and neither
identity exists in base. The candidate is rebuilt from branch 1 with branch 2's added
tokens inserted after branch 1's additions; it is reparsed and its full token sequence is
checked against the expected union. A same-key/same-kind addition is `REVIEW`, not a
double declaration; the `ADDITIVE_DECLARATIONS` result is `SUGGESTION` because member
order can carry meaning (field initialisers, module effects, overloads).

The eight per-language examples are `additive-declarations-<language>`. Typical shape:

```java
// base
class A {
  int x = 1;
}
// ours adds y, theirs adds z
// SUGGESTION / ADDITIVE_DECLARATIONS
class A {
  int x = 1;
  int y = 2;
  int z = 3;
}
```

**Not claimed.** More than one insertion per branch, different base anchors, different
declaration kinds, deletions/replacements, colliding member keys (returned as `REVIEW`),
or modifications to an existing member. Those remain for later members of the same
leading idea.

## `ONE_SIDED_INSERTION`

**Promise.** If one branch is token- and shape-identical to base — whitespace may differ,
because a formatting-only branch changed no structure either — and the other branch inserts
exactly one complete declaration, the insertion travels into the untouched branch's layout
as an automatic candidate. This is the one-sided-insertion shape of the 2026-12-28 merge (the
conflict block's HEAD side empty, the incoming branch inserting one complete method) at
file level, and the compiler-free answer to the Java add-on's block-level `ONE_SIDE_ADD`.

**Proof used.**

1. The untouched branch has base's leaf tokens and base's syntax-tree shape; it removed and
   replaced nothing, so no removal can be resurrected by the union.
2. A token subsequence map proves every base token still occurs in the inserting branch in
   order (no deletion or replacement), and the unmatched tokens are exactly one whole
   `document.units` declaration's tokens. The declaration's `kind`/`name` identity must be
   absent from base and its names non-empty.
3. Unlike `ADDITIVE_DECLARATIONS` there is no member-order choice: one insertion carries no
   order ambiguity, so the result is `AUTO`, not `SUGGESTION`.
4. The insertion is placed into the untouched branch's gap layout; its margin comes from a
   same-kind unit of the untouched branch (the formatting-preserving addition's template
   idea), falling back to the inserting branch's own unit line.
5. The candidate is reparsed and its complete token sequence is checked against base's
   tokens spliced with the declaration's; a mismatch is `REVIEW / VERIFICATION_FAILED`.

```java
// base
class A {
  int canPing() {
    return 1;
  }
}
// ours: unchanged. theirs inserts one method.
// AUTO / ONE_SIDED_INSERTION
class A {
  int canPing() {
    return 1;
  }
  int canPong() {
    return 2;
  }
}
```

The eight per-language examples are `one-sided-insertion-<language>`. A whitespace-only
branch 1 against an incoming insertion is claimed earlier by `INCOMING_ON_FORMATTING_ONLY`,
which returns the incoming text verbatim.

**Tests:** `ONE_SIDED_INSERTION per language: <language>` for all eight languages; plus
`one-sided-insertion.test.js` — the happy path with its evidence, the symmetric orientation,
the body-fragment decline, the duplicate-identity decline, the untouched-side-changed
decline, and CRLF preservation. The Java add-on's three-way fixture
`one-side-method-insert` anchors the same shape through `scripts/java-anchor.js`.

**Not claimed.** Statement-level insertions inside an existing body (units are
declarations), insertions that are not one whole unit, an inserted identity base already
carries, more than one inserted declaration per branch, deletions or replacements on either
side, or the untouched branch having made any semantic change. Those remain `MANUAL`.

## `STATEMENT_INSERTION`

**Promise.** If one branch is token- and shape-identical to base — whitespace may differ — and the
other inserts one or more complete **statements** inside a method/function body, those statements
travel into the untouched branch's layout as an automatic candidate. This is the `STATEMENT_ADD`
shape of the 2026-12-28 merge (the `DispatchModule.handlerTable` `conf.add` lines) at file level: the
declaration-level `ONE_SIDED_INSERTION` claims whole members; this family claims whole statements
inside a body.

**Proof used.**

1. The untouched branch has base's leaf tokens and base's syntax-tree shape; it removed and replaced
   nothing.
2. A token subsequence map proves every base token still occurs in the inserting branch in order, and
   the unmatched tokens are exactly the tokens of one or more whole statement nodes (a contiguous run
   of the body's top-level statements). A fragment or a misalignment leaves a sequence no statement run
   matches, and the rule declines.
3. The statements must sit inside an executable body — a `method`/`function`/`constructor` unit's
   `bodyRange` — so a class- or container-level insertion is not claimed here (declarations are
   `ONE_SIDED_INSERTION`'s).
4. The engine's three-way always has the base file, so the "did this statement exist before" tier is
   native: the map proves nothing was removed, so the result is `AUTO`.
5. The candidate is reparsed and its complete token sequence is checked against base's tokens spliced
   with the statements'; a mismatch is `REVIEW / VERIFICATION_FAILED`.

```java
// base
class A {
  int run() {
    int x = 1;
    return x;
  }
}
// ours: unchanged. theirs inserts one statement into the body.
// AUTO / STATEMENT_INSERTION
class A {
  int run() {
    int x = 1;
    x = x + 1;
    return x;
  }
}
```

The eight per-language examples are `statement-insertion-<language>`. Adapters expose statements via
`extractStatements` (top-level named children of `block` / `statement_block` / `compound_stmt` body
nodes); resolvers compare tokens, never grammar nodes.

**Tests:** `STATEMENT_INSERTION per language: <language>` for all eight languages; plus
`statement-insertion.test.js` — the happy path with its evidence, the symmetric orientation, several
composed statements, the changed-untouched-side decline, the both-sides body-composition decline, the
declaration-ordering check (`ONE_SIDED_INSERTION` wins), the outside-an-executable-body check, and CRLF
preservation.

**Not claimed.** Body-internal composition when *both* branches edit statements (a two-sided slice that
stays `MANUAL`), statement fragments, insertions outside an executable body, a statement a unit claims
as documentation (a Python docstring insertion belongs to `DOCUMENTATION_ATTACHMENT`, which owns its
placement and per-unit policy), deletions or replacements on either side, or a changed untouched side.
Those remain `MANUAL` or the owning family's answer.

## `NEW_CONTAINER_UNION`

**Promise.** Both branches may create a list parent that base did not have. For Java and
the J# compatibility profile, when both branches insert an `implements` clause at the
same class-header boundary before `{`, the plain or dotted interface names are unioned:
branch 1's list first, then only branch 2 names not already present. The result is
`SUGGESTION / NEW_CONTAINER_UNION` because the retained list order is not declared
semantically irrelevant.

```java
// base: class SomeClass { void doTheWork() { } }
// ours: class SomeClass implements Foo { void doTheWork() { } }
// theirs: class SomeClass implements Bar { void doTheWork() { } }
// SUGGESTION / NEW_CONTAINER_UNION:
class SomeClass implements Foo, Bar { void doTheWork() { } }
```

**Proof used.** Each branch has exactly one contiguous token insertion and every base
token survives in order. Both inserted runs start with `implements` and contain only a
comma-separated list of identifiers or dotted identifiers; base has no list and the next
base token is `{`. The candidate is rebuilt from branch 1, reparsed, and its complete
token sequence is checked against the expected union. Repeating an interface name from
branch 1 is not duplicated. The examples are `new-container-implements` (Java and TypeScript) and
`new-container-jsharp-implements`; extra tests cover branch-1 order, de-duplication, an
existing `extends Base` header, and the refusal boundaries.

**Not claimed.** Generic type arguments, annotations, array types, comments inside the
clause, wildcards, changing an existing `implements` list, an `extends` list (classes
have exactly one superclass, so two additions cannot be unioned), changing two or more
insertions, other list parents, C# base lists, or any language other than Java/J# and
TypeScript. A
different new clause on each side remains `MANUAL`.

## `KEYED_ENTRY_MERGE`

**Promise.** When each branch changes the value of a different existing entry in one
object literal (JavaScript/TypeScript), one keyword-only Python call, one C# anonymous
object or object initializer, or one Zig struct initializer, pick each entry's value by
its syntactic property/keyword name. The candidate is `SUGGESTION /
KEYED_ENTRY_MERGE`: branch 1's formatting is retained and unchanged entry order stays
branch 1's. Equal literal values and similar bodies are never identity evidence.

```js
// base, one object literal
const options = { theme: 'dark', density: 1 };
// ours changes theme; theirs changes density
// SUGGESTION / KEYED_ENTRY_MERGE
const options = { theme: 'blue', density: 2 };
```

The adapters put plain `keyedLists` ranges on the parsed document: an `object` whose named
children are all `pair`s with identifier keys, an `argument_list` whose named children are
all `keyword_argument`s, a C# anonymous-object creation or object-initializer expression
whose assignments are identifier-keyed, or a Zig struct/anonymous-struct initializer list
whose assignments are field-keyed. The resolver requires exactly one top-level keyed list in
each document, the same kind, the same key order, and equal tokens outside the entry
ranges. For each key it chooses the side that changed from base; if both changed
differently, the result is `REVIEW` naming that key. Comparison uses token types and text
inside the entry, never value equality across different names. After applying entry
replacements to branch 1, the candidate is reparsed and its complete token sequence is
checked against the per-key choice.

Examples `keyed-entry-javascript`, `keyed-entry-typescript`, `keyed-entry-python`,
`keyed-entry-csharp` and `keyed-entry-zig` cover the five supported languages. `refusal-keyed-entry-conflict` shows the same-key
`REVIEW`. Tests are `KEYED_ENTRY_MERGE per language: <language>`, plus a collision test
where one changed value equals a sibling value and the result still follows property name.

**Not claimed.** Adding, removing, renaming or reordering entries; quoted, numeric or
computed keys; shorthand properties, spreads or method definitions in the same object;
any positional argument mixed into the Python call; more than one top-level keyed list;
nested lists as separate identities; C3, whose designated initializers and struct
declarations do not parse in the vendored grammar, and Java/J#, which has no object
literal syntax; and changing two grammar fields inside the same entry. Mergiraf #829's extra `fallbackTheme` entry is therefore not
merged—this slice returns `MANUAL`, never the wrong value-based merge. Mergiraf #868's
mixed nested call remains outside the slice.

## `GRAMMAR_FIELD_MERGE`

**Promise.** When each branch edits a different grammar field of the same method
declaration, combine those field values. The adapters that expose field groups are the
Java grammar (also used by the J# compatibility profile), TypeScript, Python, C#, C3 and
Zig; the known fields are the return type and each formal parameter's type, identified
structurally by role and position.

```java
// base:   interface Api { void callback(int status); }
// ours:   interface Api { int  callback(int status); }
// theirs: interface Api { void callback(long status); }
// SUGGESTION / GRAMMAR_FIELD_MERGE:
interface Api { int callback(long status); }
```

**Proof used.** Each adapter exposes `fieldGroups`: one group per eligible method
declaration — a Java/J# method, a TypeScript method or function signature, a Python
annotated definition, a C# method, a C3 function header, or a Zig function — with slots
for the return type and every formal parameter's type, keyed by syntactic role. This first slice requires exactly one eligible group per document, the same slot
keys in order, and identical token signatures outside all slot ranges. Each slot is
compared by token type/text; when both sides differ from base differently, the result is
`REVIEW` naming the field. Otherwise each changed slot is replaced from the side that
changed it, the candidate is reparsed, and its complete token sequence is verified.

Examples are `grammar-field-return-and-parameter` (Java, TypeScript, Python, C#, C3 and
Zig) and `grammar-field-jsharp-return-and-parameter`; `refusal-grammar-field-conflict`
shows the same-field review. Tests cover distinct parameter positions, the same-field review, a
rename outside the slots (not claimed), and multiple method declarations (not claimed).

**Not claimed.** More than one eligible method declaration per document, constructors,
varargs/receiver/annotated parameter shapes, changes to modifiers, method name, parameter
name, throws clause or body, non-type grammar fields, same-field conflicting edits, or
JavaScript, whose grammar has no type annotations to extract. A signature change still can
affect callers and overload selection, so the candidate remains a `SUGGESTION`.

## `FORMATTING_PRESERVING_ADDITION`

**Promise.** If branch 1 is formatting-only relative to base (same leaf-token sequence and
syntax-tree shape, different text) and branch 2 inserts exactly one complete declaration,
the declaration is placed into branch 1's formatted document as an automatic candidate.
The local formatting is kept and the incoming declaration is not dropped.

**Proof used.**

1. Branch 1's leaf tokens equal base's tokens and its syntax-tree shape equals base's;
   only whitespace differs. This is the same structural evidence used by
   `FORMATTING_EQUIVALENT`.
2. A token subsequence map proves that every base token still occurs in branch 2 in order,
   and that branch 2 adds exactly one contiguous token run (no deletion or replacement).
3. That run is exactly one whole declaration unit from branch 2, including a trailing `;`
   or `,` where the grammar leaves the member separator outside the declaration node. The
   `kind`/`name` must be absent from base; an inserted statement inside an existing body
   is not a declaration and is not claimed.
4. Branch 1 must contain an existing declaration of the same kind with the same sequence
   of token node types. Its inter-token whitespace is the style template for the inserted
   declaration's tokens; its line indentation supplies the new declaration's margin.
5. The new declaration is inserted into branch 1's line gap after the previous base token.
   A newline gap is required. The composed text is reparsed and must have branch 2's full
   token sequence and syntax-tree shape; otherwise it is
   `REVIEW / VERIFICATION_FAILED`.

```java
// base
class A { int x=1; }
// ours: branch 1 reformats only
class A {
  int x = 1;
}
// theirs: branch 2 adds a field
class A { int x=1; int y=2; }
```

Result: `AUTO / FORMATTING_PRESERVING_ADDITION`.

```java
class A {
  int x = 1;
  int y = 2;
}
```

The new field uses branch 2's token texts and branch 1's field `x` as its layout template.
The eight per-language examples are `formatting-add-<language>`.

**Tests:** `FORMATTING_PRESERVING_ADDITION per language: <language>` for Java, J#, C#,
TypeScript, JavaScript, Python, C3 and Zig; plus
`a formatting-only branch plus one added declaration is an automatic merge`.

**Not claimed here.** Multiple inserted declarations, leading documentation on an
insertion, deletions/replacements in branch 2, inserted statements that are not whole
declarations, a missing same-shape template in branch 1, or branch 1 edits beyond
formatting do not get this specialized formatting-preserving candidate. The general
`INCOMING_ON_FORMATTING_ONLY` rule still returns `AUTO` with branch 2's text verbatim
whenever branch 1 is truly formatting-only. Branch 1 semantic edits remain outside both
rules.

## `DOCUMENTATION_ATTACHMENT`

### What is attached to what

For Java, J#, C# and the ECMAScript family, the adapter looks at the immediately preceding sibling
nodes of a declaration. Contiguous comment nodes attach to it when the text between them
contains only whitespace and at most one line break. A blank line detaches the comment.
Javadoc (`/** … */`) and JSDoc are marked as `documentation: true`; other leading comments
also participate because moving them would still change presentation.

C# XML documentation uses `///` comments; C3 uses leading doc/block comments; Zig uses
leading `///` comments. These are represented by the same `docs` field and tested in
[`adapters-new.test.js`](../test/adapters-new.test.js).

For Python, the adapter assigns the first string statement in a class or function body as
that unit's documentation (`placement: 'inside'`). A docstring is thereby owned by the
right declaration. The same three-way docs rule merges that owned docstring: an insert
goes after the body's indentation, a replacement changes only the docstring node, and a
one-sided deletion is applied. If two Python functions get different docstrings on the two
branches, both edits compose.
Class attributes are also units (`kind: 'attribute'`). A bare string expression immediately
following the attribute's assignment (`foo = 1` then `"""docs"""`) is owned by that
attribute, not by the class body. An attribute-docstring insert goes on the next line at
the attribute's indentation; replacement and deletion touch only the string node. A blank
line between assignment and string detaches the doc.
When both branches add distinct attribute-plus-docstring units with different value
shapes, `ADDITIVE_DECLARATIONS` keeps each unit's owned docstring. If branch 1 has no
same-token-shape attribute template, the added unit keeps branch 2's internal attribute
layout (as a suggestion) and takes branch 1's anchor indentation.

The resulting unit includes:

```js
{
  kind: 'field', name: 'x', names: ['x'],
  startIndex: 64, endIndex: 88,
  ownedStartIndex: 36,        // includes its leading docs
  docs: [{ startIndex: 36, endIndex: 60, text: '/** … */', documentation: true }],
  docsPlacement: 'leading',
  bodyRange: null
}
```

The adapter tests pin the ownership, not a global “nearest comment” heuristic:

- `Java attaches Javadoc to its declaration, not by global proximity`
- `TypeScript attaches JSDoc and reads default, namespace and named import bindings`
- `Python docstrings belong to the class or function whose body owns them`
- `function bodies are grammar nodes in every supported family, not brace guesses`
- `C# attaches XML doc comments and recognises using directives`
- `C3 recognises declaration docs and module imports`
- `Zig recognises @import variables, doc comments and nested declaration bodies`
- `J# is a clearly labelled Java-grammar compatibility profile`

### Three-way merge rule

The unit list must have exactly the same ordered kind/name sequence in base, ours, and
theirs. The code token streams excluding docs and imports must also be equal. For each
unit, let `b`, `o`, and `t` be its documentation lists:

- `o == t`: use `o` (already agreed);
- `o == b`: use `t` (only branch 2 changed);
- `t == b`: use `o` (only branch 1 changed);
- otherwise: `REVIEW` — both sides changed the same member's docs differently.

Edits replace only the owned documentation range. Branch 1's leading indentation outside
that range is retained. The comments stay on the declaration selected by the ordered
unit identity; no doc is attached by matching line numbers or raw text.

### Worked example

```java
// base
class A {
  int x;
  int y;
}

// ours                                  // theirs
class A {                               class A {
  /** x docs */                           int x;
  int x;                                  /** y docs */
  int y;                                  int y;
}                                       }
```

Result is `AUTO / DOCUMENTATION_ATTACHMENT`; both comment blocks are present and each is
still attached to its own field. If both branches change the `x` doc, the result is
`REVIEW`, never a concatenation or a silent pick.

**Tests:**

- `documentation attaches to declarations and disjoint Javadoc changes merge`
- `a single-sided documentation change already on branch 1 is kept`
- `a single-sided documentation deletion on branch 2 is applied on branch 1`
- `different documentation edits on the same member are a review, not a merge`
- `documentation and import claims compose on branch 1 without overlap`
- `DOCUMENTATION_ATTACHMENT per language: <language>` — one test per Java, J#, C#,
  TypeScript, JavaScript, Python, C3 and Zig
- `a Python docstring is inserted at the owning body`
- `a Python docstring replacement stays at the owning declaration`
- `different Python docstring edits on the same owner are a review`
- `a one-sided Python docstring deletion is applied`
- `a bare string after a Python attribute belongs to that attribute`
- `separate Python attribute docstrings merge on their own attributes`
- `a Python attribute docstring insertion uses its own line`
- `two different Python attribute docstrings on the same attribute are a review`
- `both branches can add distinct Python attributes with their docstrings`

**Not claimed.** Free-floating comments, comments separated by a blank line, changing
which declaration a doc belongs to, and moving a docstring between owners.

## `IMPORT_SET_RECONCILIATION`

### Canonical identity

An import is compared by the adapter's semantic key, not by source letter spacing:

| Language              | Identity                                                                                     |
| --------------------- | -------------------------------------------------------------------------------------------- |
| Java                  | target name, `static` flag, wildcard flag; local binding is the last segment unless wildcard |
| J#                    | Java compatibility profile: target name, `static` flag, wildcard flag                        |
| TypeScript/JavaScript | module source plus default/namespace/named bindings, imported names, local aliases and type-only flag |
| Python                | canonical import/from statement with aliases; bindings retain module/name/alias              |
| C#                    | `using` target, `static`/`global`/alias prefix and local alias                               |
| C3                    | module import path, with its final segment as local binding                                  |
| Zig                   | `@import("source")` variable with its local const name as binding                            |

For example, Java `import static java.util.Arrays.asList;` has key
`static java.util.Arrays.asList` and local binding `asList`; `import java.util.*;` is a
wildcard entry with no local binding.

### Three-way set rule

For an import key `k`, let presence be `(b, o, t)` in base, ours, theirs:

| Base | Ours | Theirs | In result?                           |
| ---- | ---- | ------ | ------------------------------------ |
| yes  | yes  | yes    | yes — both kept it                   |
| yes  | no   | yes/no | no — a removal wins over unchanged   |
| yes  | yes  | no     | no — a removal wins over unchanged   |
| no   | yes  | yes    | yes — both added the same item, once |
| no   | yes  | no     | yes — branch 1 added it              |
| no   | no   | yes    | yes — branch 2 added it              |
| no   | no   | no     | no                                   |

The final candidate is built from branch 1's existing import entries, preserving their
order, followed by branch-2-only entries in branch-2 order. The contiguous import block is
replaced by joining the selected entry texts with the file's detected line ending. No AST is
reprinted.

```java
// base has imports java.util.List; and java.util.Set;
// ours adds java.time.Instant; and keeps Set
// theirs removes Set and adds nothing
//
// result: List + Instant, Set is gone
```

### Safety decisions

| Situation                                                       | Result                                                                       |
| --------------------------------------------------------------- | ---------------------------------------------------------------------------- |
| Java, known non-colliding set                                   | `AUTO` — Java imports have no runtime order                                  |
| J#, known non-colliding set                                     | `AUTO` — Java compatibility profile                                          |
| C#, known non-colliding set                                     | `AUTO` — compile-time using directives                                       |
| TypeScript / JavaScript                                         | `SUGGESTION` — module evaluation order/side effects are observable           |
| Python                                                          | `SUGGESTION` — import execution can have side effects                        |
| C3 / Zig                                                        | `SUGGESTION` — no language-specific safety proof for import order            |
| Two final imports bind the same local name to different targets | `MANUAL`                                                                     |
| A wildcard import is part of the changed set                    | `REVIEW` — simple-name resolution needs types/names                          |
| Import declarations are not a whitespace-only contiguous block  | `REVIEW`                                                                     |
| Branch 1 has no import block and a safe anchor exists           | insert at the grammar anchor (`AUTO` for Java/J#/C#, otherwise `SUGGESTION`) |
| Branch 1 has no import block and no safe anchor exists          | `REVIEW` — e.g. a Python module docstring blocks a top insertion             |
| Branch 1 already matches the reconciled set                     | `AUTO` — keep branch 1 exactly                                               |

**Tests:**

- `Java import reconciliation applies a three-way addition and removal`
- `a change already present on branch 1 is resolved by keeping that branch`
- `a binding-name collision stops import reconciliation instead of guessing`
- `a changed wildcard import needs name resolution and is never automatic`
- `TypeScript import union is a suggestion because module evaluation order is observable`
- `Python import union is a suggestion and keeps import aliases as parsed bindings`
- `an import added where branch 1 has no import block is inserted at the grammar anchor`
- `first import block inserted: <language>` — one per Java, J#, C#, TypeScript, JavaScript,
  Python, C3 and Zig
- `Java imports have canonical names and local binding names`
- `IMPORT_SET_RECONCILIATION per language: <language>` — one test per Java, J#,
  TypeScript, JavaScript, Python, C#, C3 and Zig
- `IMPORT_SET_RECONCILIATION named specifiers: <language>` — TypeScript and JavaScript

**Not claimed.** Wildcard equivalence, import insertion when no safe grammar anchor exists,
visibility/access rules, unresolved module aliases, unused-import cleanup, and the
semantics of side-effect imports are outside this resolver. For one plain named-import
declaration per side from the same module, named specifiers are unioned by a three-way
membership rule and emitted once (not as duplicate import statements); clause-level
`import type` and default/namespace mixed clauses are not claimed.

## Composition and verification

Documentation and import claims can operate together because each excludes the other's
owned ranges from its precondition and their edits do not overlap. Example: branch 1 adds
an import and a doc on field `x`; branch 2 adds another import and a doc on field `y`.
Result: `AUTO / DOCUMENTATION_ATTACHMENT+IMPORT_SET_RECONCILIATION`.

Before returning a candidate:

1. edits must be non-overlapping, in-bounds string-index ranges (`EDIT_COMPOSITION_FAILED`
   otherwise);
2. the result must reparse without `ERROR`/`MISSING`;
3. core code tokens must still equal branch 1's core tokens;
4. the import keys must equal the claimed final set;
5. the docs must still belong to the claimed ordered unit sequence.

A failed check returns `REVIEW / VERIFICATION_FAILED`, not the candidate text.

The truth-table tests that cross these paths are
`documentation and import claims compose on branch 1 without overlap` and
`parse errors and unhandled code changes refuse to produce a candidate`.

## Line-ending and untouched-whitespace preservation

All edits are UTF-16 string-index ranges on branch 1's original text, so untouched leading
blank lines, indentation and trailing spaces are never reprinted or normalized. Inserted
line separators use `lineEndingAt` (the local CRLF/LF choice) rather than a hard-coded
`\n`:

- a reconciled import block is joined by the detected line ending;
- the first import block treats a CRLF immediately after the insertion anchor as an
  existing newline, so it does not add an extra blank line;
- an inserted Python function/class docstring and an inserted attribute docstring use the
  target file's line ending.

[`layout.test.js`](../test/layout.test.js) runs every affected family on LF text and the
same text converted to CRLF, and requires the CRLF result to equal the LF result with all
newlines converted to CRLF (no lone LF). It covers documentation, attribute
documentation, import reconciliation, first import after `package`, first import at top,
additive declarations, grammar fields, keyed entries and formatting. It also pins the
leading blank line / trailing-space case and the Python #695 case: reconciling
`import a / import b / import c` neither adds nor removes a leading newline.

## Java anchor and cross-language evidence

[`scripts/java-anchor.js`](../scripts/java-anchor.js) is a gate, not an oracle:

- `import-add-remove-same` must be `AUTO / IMPORT_SET_RECONCILIATION`;
- `import-add-both` must be `REVIEW / DOCUMENTATION_ATTACHMENT`, because both branches
  wrote different class Javadocs. The fact that Java would reconcile the imports does not
  make the JS engine ignore the Javadoc conflict;
- `one-side-method-insert` must be `AUTO / ONE_SIDED_INSERTION`: ours is identical to
  base, theirs inserts one complete method, and the insertion must travel verbatim. This
  is the one-sided-insertion shape the Java add-on answers as `ONE_SIDE_ADD`; the anchor proves
  the compiler-free engine reaches the same answer from the same three-way inputs.

`test/java-anchor.test.js` also checks that a gated candidate is null for the review
anchor. Adapter, parser and per-language tests cover all eight supported adapters, so
the core is not encoded around Java node names.

## What the inventory deliberately excludes

The following are **not** supported automatic cases yet, and a test asserting otherwise
would contradict the implementation:

- adding or removing a declaration/member when both branches change the file (the
  one-sided case is `ONE_SIDED_INSERTION`, the both-sides case the `SUGGESTION` of
  `ADDITIVE_DECLARATIONS`);
- composing two edited statement lists or wrapping a block in `try`/`catch`;
- moving a declaration within a file or merging a deletion with an edit;
- cross-language conversion (Java ↔ Kotlin, JavaScript → TypeScript, etc.);
- resolving wildcard imports or shadowed local names without a compiler/name model;
- any result that requires type resolution, overload resolution, inheritance, macro
  expansion, or preprocessor evaluation.

## Keeping this inventory honest

Add a case here only when a test at `resolveMerge` level names the result kind and strategy
or asserts the deliberate refusal. A parser/extractor test belongs in the unit sections,
not in the auto-resolution table. When a rule changes its precondition or result, change
the claim and its test in the same change; do not add a “works in practice” row without a
test.
