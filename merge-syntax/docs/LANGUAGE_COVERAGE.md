# Language coverage and resolver-family membership

> Status: implementation inventory, 2026-12-28. This table is the support claim. If a
> row says “suggestion”, `AUTO` for that family/language pair would be a bug in the
> claim or the implementation, not a bonus.

The inputs from this matrix are shown with their actual resolver output in the
[generated UI gallery](site/index.html), and every card can open the same example in
the read-only live review app; the source catalog is
[`examples/cases.js`](../examples/cases.js).

The engine has five resolver families. A strategy belongs to a family, and a language
is a member of that family only when its adapter can supply the required structure and
a test exercises the resolver entry point.

| Family                           | Strategies in the family                                                  | Required adapter evidence                                                        |
| -------------------------------- | ------------------------------------------------------------------------- | -------------------------------------------------------------------------------- |
| Formatting                       | `IDENTICAL_SIDES`, `FORMATTING_EQUIVALENT`, `INCOMING_ON_FORMATTING_ONLY` | token stream plus syntax-tree shape                                              |
| Formatting-preserving addition   | `FORMATTING_PRESERVING_ADDITION`                                          | formatting evidence plus declaration units and a same-shape branch 1 template    |
| Additive declarations            | `ADDITIVE_DECLARATIONS`                                                   | declaration units with unique member keys at the same anchor                     |
| One-sided insertion              | `ONE_SIDED_INSERTION`                                                     | declaration units at an insertion boundary where one side is base-identical      |
| Statement insertion              | `STATEMENT_INSERTION`                                                     | statement ranges inside executable bodies where one side is base-identical       |
| New container list               | `NEW_CONTAINER_UNION`                                                     | two inserted `implements` runs at one class-header boundary (Java/J#/TypeScript) |
| Named entries                    | `KEYED_ENTRY_MERGE`                                                       | `keyedLists` with matching identifier keys and tokens outside entries equal      |
| Grammar fields                   | `GRAMMAR_FIELD_MERGE`                                                     | `fieldGroups` with return-type and formal-parameter-type slots (Java/J#, TypeScript, Python, C#, C3, Zig) |
| Documentation attachment         | `DOCUMENTATION_ATTACHMENT`                                                | declaration units with attached leading comments                                 |
| Import reconciliation            | `IMPORT_SET_RECONCILIATION`                                               | canonical import entries and local binding names                                 |

`NO_COMPILER_FREE_RULE`, `PARSE_ERROR`, `EDIT_COMPOSITION_FAILED` and
`VERIFICATION_FAILED` are pipeline outcomes, not resolver families. They carry no
candidate text.

## Family × language matrix

| Language                   | Grammar                   | Formatting | Formatting-preserving addition | Additive declarations | One-sided insertion | Statement insertion | New container list | Named entries | Grammar fields | Documentation merge | Import reconciliation |
| -------------------------- | ------------------------- | ---------- | ------------------------------ | --------------------- | ------------------- | ------------------- | ------------------ | ------------- | -------------- | ------------------- | --------------------- |
| Java                       | `tree-sitter-java`        | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | `SUGGESTION`       | —             | `SUGGESTION`   | `AUTO`              | `AUTO`                |
| J# (compatibility profile) | `tree-sitter-java`        | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | `SUGGESTION`       | —             | `SUGGESTION`   | `AUTO`              | `AUTO`                |
| C#                         | bundled C# WASM           | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | —                  | `SUGGESTION`  | `SUGGESTION`   | `AUTO`              | `AUTO`                |
| TypeScript                 | bundled TypeScript WASM   | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | `SUGGESTION`       | `SUGGESTION`  | `SUGGESTION`   | `AUTO`              | `SUGGESTION`          |
| JavaScript                 | bundled JavaScript WASM   | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | —                  | `SUGGESTION`  | —              | `AUTO`              | `SUGGESTION`          |
| Python                     | bundled Python WASM       | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | —                  | `SUGGESTION`  | `SUGGESTION`   | `AUTO`              | `SUGGESTION`          |
| C3                         | vendored official release | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | —                  | —             | `SUGGESTION`   | `AUTO`              | `SUGGESTION`          |
| Zig                        | vendored official release | `AUTO`     | `AUTO`                         | `SUGGESTION`          | `AUTO`              | `AUTO`              | —                  | `SUGGESTION`  | `SUGGESTION`   | `AUTO`              | `SUGGESTION`          |

Import reconciliation is automatic for Java, J# and C# because those using/import
directives do not evaluate run-time side effects. TypeScript, JavaScript and Python
can observe module evaluation order; C3 and Zig use suggestion until their import
semantics get language-specific proof.

Line-ending preservation is adapter-independent: [layout.test.js](../test/layout.test.js)
runs affected families on LF and CRLF input and rejects lone LF in the CRLF result.

### J# is a compatibility profile, not a native grammar

J# is Microsoft's discontinued Java-syntax language for .NET. No maintained
tree-sitter J# grammar was found. The `jsharp` adapter therefore reuses the Java
grammar and the Java adapter. Its tests cover the Java-shaped syntax that the profile
claims: class/import/Javadoc structure and the generic resolver rules. It does not claim
coverage of .NET-specific J# semantics, J# compiler conformance, or behaviour that is not
also Java syntax. Reports should show the adapter as `jsharp` so this limitation is
visible.

## Formatting family — one example per language

Each row is a real three-way input in [per-language.test.js](../test/per-language.test.js):
branch 1 equals base, while branch 2 supplies a whitespace-only incoming reformat of
the same code. The two sides produce the same syntax tree and token stream, so the
result is `AUTO / FORMATTING_EQUIVALENT` and returns the exact `theirs` bytes. The full
fixtures are in [`examples/cases.js`](../examples/cases.js).

| Language   | `base` = `ours`                         | `theirs` (incoming reformat)          |
| ---------- | --------------------------------------- | ------------------------------------- |
| Java       | `class A { int x=1; }`                  | `class A {\n  int x = 1;\n}`          |
| J#         | same Java-shaped class                  | same Java-shaped class                |
| C#         | `class A { int x=1; }`                  | `class A {\n  int x = 1;\n}`          |
| TypeScript | `function m():number{return 1}`         | `function m(): number { return 1 }`   |
| JavaScript | `function m(){return 1}`                | `function m() { return 1 }`           |
| Python     | two-space `return 1` body               | four-space `return 1` body            |
| C3         | one-line function body                  | spaced one-line function body         |
| Zig        | one-line `const x = 1;` body            | multi-line body with two-space indent |

The tests are named `FORMATTING_EQUIVALENT per language: <language>`.

The family is three-way, not “always use branch 1”:

- an incoming reformat is taken verbatim when branch 1 still matches base — the table
  above is that case;
- branch 1's formatting is kept when branch 2 still matches base;
- formatting edits on different base lines compose: `formatting-disjoint` shows
  both branches' indent changes in one result;
- when both branches reformat the same base line differently, the result is `REVIEW`
  with no candidate: `formatting-overlap`.

The family also explicitly rejects layout that changes the tree:
`formatting equivalence never ignores semantically significant layout` covers Python
indentation and JavaScript automatic semicolon insertion. Python's whitespace is
structure; JavaScript's line break after `return` is not ignorable formatting. Those
inputs do not reach this family.

It does not absorb new incoming declaration tokens itself: when branch 1 is
formatting-only and branch 2 adds exactly one complete declaration, the separate
`FORMATTING_PRESERVING_ADDITION` family takes over. Any other incoming parsed change is
still accepted through `INCOMING_ON_FORMATTING_ONLY`: branch 1 has the same tokens and
syntax-tree shape as base, so it has no semantic change to conflict with. That general
rule returns branch 2's text verbatim, including branch 2's formatting; it never refuses
incoming changes merely because branch 1 was reformatted.

Each language has one `formatting-incoming-<language>` example for this rule: branch 1
reformats the value `1`, and branch 2 changes it to `2` (Zig changes a field type instead).
The eight tests are named `INCOMING_ON_FORMATTING_ONLY per language: <language>`.

## Formatting-preserving addition family — one example per language

These examples have a local reformat on branch 1 and one added declaration on branch 2.
The result is `AUTO / FORMATTING_PRESERVING_ADDITION`: the field/method/function is inserted
using branch 1's indentation and a same-kind, same-token-shape declaration from branch 1
as its style template. The incoming declaration's token texts are kept.

| Language   | Branch 2 adds                 | Example                         |
| ---------- | ----------------------------- | ------------------------------- |
| Java       | field `y`                     | `formatting-add-java`           |
| J#         | field `y`                     | `formatting-add-jsharp`         |
| C#         | field `y`                     | `formatting-add-csharp`         |
| TypeScript | class field `y`               | `formatting-add-typescript`     |
| JavaScript | class field `y`               | `formatting-add-javascript`     |
| Python     | method `g`                    | `formatting-add-python`         |
| C3         | function `extra`              | `formatting-add-c3`             |
| Zig        | container field `y`           | `formatting-add-zig`            |

The tests are named `FORMATTING_PRESERVING_ADDITION per language: <language>`.

The rule is deliberately narrow: branch 1 must have the same leaf-token stream and
syntax-tree shape as base (whitespace changed only); branch 2 must insert exactly one
complete declaration with no deletions or replacements; and branch 1 must have a
same-kind declaration with the same token-type shape to copy spacing from. A missing
template, multiple inserted declarations, or inserted statements rather than whole
declarations do not get this specialized composed candidate; they fall back to
`INCOMING_ON_FORMATTING_ONLY`, which accepts branch 2's text verbatim.

## Additive declarations family — one example per language

Each language has an `additive-declarations-<language>` example: both branches append one
distinct declaration at the same base anchor while every base token remains in order.
The candidate is `SUGGESTION / ADDITIVE_DECLARATIONS` in branch 1-then-branch 2 order.
It is a suggestion rather than `AUTO` because member order can carry semantics
(initialisers, module effects, overloads). Java, J#, C#, TypeScript and JavaScript use
two new fields, Python two new methods, C3 two new functions, and Zig two new container
fields, so all eight adapters expose the required declaration units.

The tests are named `ADDITIVE_DECLARATIONS per language: <language>`. A same-kind,
same-name addition from both branches returns `REVIEW` with no candidate; different
anchors and multiple insertions are not claimed by this first additive slice.

## One-sided insertion family — one example per language

Each language has an `one-sided-insertion-<language>` example: branch 1 equals base, and
branch 2 inserts one complete declaration (a method for Java/J#/C#/TypeScript/JavaScript/
Python, a function for C3, a container field for Zig). The result is
`AUTO / ONE_SIDED_INSERTION`: the insertion travels into branch 1's layout. It is
automatic rather than a suggestion because one insertion carries no member-order choice —
unlike the both-sides `ADDITIVE_DECLARATIONS` family. Java, J#, C#, TypeScript,
JavaScript and Python insert `canPong`/`can_pong` next to `canPing`/
`can_ping`, C3 inserts `canPong` after `canPing`, and Zig adds a `ready`
field to the struct.

The tests are named `ONE_SIDED_INSERTION per language: <language>`, and
[one-sided-insertion.test.js](../test/one-sided-insertion.test.js) pins the declines: a
body fragment, an identity base already carries, and an untouched side that changed are
`MANUAL`. The Java add-on's three-way fixture `one-side-method-insert` — the SampleService
shape — anchors the same answer through `scripts/java-anchor.js`.

## Statement insertion family — one example per language

Each language has a `statement-insertion-<language>` example: branch 1 equals base, and
branch 2 inserts one complete statement inside a method/function body (Java/J#/C# insert
`x = x + 1;`, JavaScript/TypeScript `x = x + 1;`, Python `x = x + 1`, C3 `x = x + 1;`, Zig
a `const y: i32 = x + 1;` declaration). The result is `AUTO / STATEMENT_INSERTION`: the
statement travels into the untouched branch's body. It is automatic because the token map
proves purity and the statement ranges prove completeness — one insertion carries no
order ambiguity. This is the `STATEMENT_ADD` shape (the DispatchModule `conf.add` lines) at file
level; declaration-level insertions remain `ONE_SIDED_INSERTION`'s.

Adapters expose statements through `extractStatements` — the top-level named children of
`block` (Java/J#/C#/Zig/Python), `statement_block` (TypeScript/JavaScript) and
`compound_stmt` (C3) body nodes — and resolvers compare tokens, never grammar nodes.

The tests are named `STATEMENT_INSERTION per language: <language>`, and
[statement-insertion.test.js](../test/statement-insertion.test.js) pins the boundaries: a
changed untouched side and both-sides statement edits (body composition, a separate slice)
stay `MANUAL`; a declaration insertion stays `ONE_SIDED_INSERTION`; an insertion outside an
executable body is not claimed.

## New container list family — Java/J# and TypeScript

`new-container-implements` (Java, TypeScript and J# - the J# telling joined it as a
language; its separate scenario is gone) starts from a class without an `implements` list. Branch 1 adds `implements Foo`, branch 2 adds
`implements Bar`; the result is `SUGGESTION / NEW_CONTAINER_UNION` with
`implements Foo, Bar`. The tests are named `NEW_CONTAINER_UNION per language: <language>`.
JavaScript has no `implements` keyword and stays out. Only plain/dotted interface names at the same class-header boundary are claimed;
generic type arguments, existing-list edits, interface `extends`, and other list
parents stay outside this slice.

## Named-entry family — JavaScript, TypeScript, Python, C# and Zig

`keyed-entry-javascript`, `keyed-entry-typescript`, `keyed-entry-python`,
`keyed-entry-csharp` and `keyed-entry-zig` each have two existing named entries
(`theme`, `density`). Branch 1 changes `theme`, branch 2 changes `density`; the result
picks both values by property/keyword name as `SUGGESTION / KEYED_ENTRY_MERGE`.
`refusal-keyed-entry-conflict` changes `theme` differently on both sides and returns
`REVIEW`. Tests are named `KEYED_ENTRY_MERGE per language: <language>`.

Adapters expose `keyedLists` as plain ranges. JavaScript/TypeScript object literals need
identifier-keyed `pair` children only; Python calls need a keyword-only `argument_list`;
C# anonymous object creations and object-initializer expressions need identifier-keyed
`identifier = value` assignments; Zig struct and anonymous-struct initializers need
`field_expression = value` assignments. The slice handles one top-level list per document
with unchanged key order and no other token changes. Adding/removing/reordering entries,
mixed positional arguments, quoted or computed keys, nested/multiple lists, and C3
(designated initializers do not parse in the vendored grammar) or Java/J# (no object
literal syntax) are not claimed. A changed value equal to a sibling's value never
supplies identity: the key name does.

## Grammar-field family — every language except JavaScript

`grammar-field-return-and-parameter` (Java, TypeScript, Python, C#, C3 and Zig) and
`grammar-field-jsharp-return-and-parameter` each start from one method declaration.
Branch 1 changes its return type and branch 2 changes a formal parameter type; the
`SUGGESTION / GRAMMAR_FIELD_MERGE` result has both changes. `refusal-grammar-field-conflict`
changes the same return type differently on both branches and returns `REVIEW`.

Each adapter exposes `fieldGroups` with `return-type` and `parameter-type:<n>` slots: the
Java grammar (also the J# profile), TypeScript method and function annotations, Python
annotated definitions, C# method declarations, C3 function signatures and Zig function
declarations. The slice requires one eligible method declaration per document, identical
slot keys and equal token signatures outside those slots. A change to a method name,
parameter name, modifier or body is outside the slots and is not claimed. JavaScript has
no type annotations to extract, so the grammar-field column stays empty there — a true
language limit, not an engine gap.

## Documentation family — one example per member language

The resolver compares documentation per declaration identity. Its per-language fixtures
add a doc to `x` on branch 1 and to `y` on branch 2, with unchanged code; the result must
contain both docs on the right units. The tests are named
`DOCUMENTATION_ATTACHMENT per language: <language>`.

| Language   | Documentation syntax                            | Tested units                    |
| ---------- | ----------------------------------------------- | ------------------------------- |
| Java       | `/** … */`                                      | fields `x`, `y`                 |
| J#         | `/** … */` using the Java compatibility grammar | fields `x`, `y`                 |
| C#         | `/// <summary>…</summary>`                      | fields `x`, `y`                 |
| TypeScript | `/** … */`                                      | class fields `x`, `y`           |
| JavaScript | `/** … */`                                      | class fields `x`, `y`           |
| C3         | `/** … */` leading comment                      | function `main`, struct `Foo`   |
| Zig        | `/// …` leading comment                         | type `Foo`, container field `x` |
| Python     | docstring inside a class/function body          | functions `f`, `g`              |
| Python     | bare string immediately after an attribute      | attributes `foo`, `bar`         |

Canonical examples:

```java
// Java, C#, J#, TypeScript or JavaScript shape:
// branch 1 adds the doc before int x; branch 2 adds it before int y.
```

```c3
// branch 1: /** main docs */ before fn void main()
// branch 2: /** Foo docs */ before struct Foo
```

```zig
// branch 1: /// type docs before const Foo = struct { … }
// branch 2: /// field docs before x: i32
```

Python joins the documentation family through its owned docstring nodes:
`documentation-python` adds a docstring to function `f` on one side and to `g` on the
other. Its test is `DOCUMENTATION_ATTACHMENT per language: python`. The ownership test
`Python docstrings belong to the class or function whose body owns them` still anchors
the attachment rule.
`documentation-python-attributes` adds docs to class attributes `foo` and `bar`; the
attribute owns an immediately following bare string literal, and the docstring follows
that attribute's line. This is the Python attribute-docstring convention, not the
class/function first-statement docstring.
The additive-declarations path merges distinct new attributes with their docstrings
(`both branches can add distinct Python attributes with their docstrings`), including
different value token shapes.

## Import family — one example per language

The per-language tests use a three-way addition: both branches add a different import to
the same base, and none collides with a local binding. The result contains both.

| Language   | Base                          | Branch 1 adds                 | Branch 2 adds                 | Result       |
| ---------- | ----------------------------- | ----------------------------- | ----------------------------- | ------------ |
| Java       | `import java.util.List;`      | `java.math.BigDecimal`        | `java.time.Instant`           | `AUTO`       |
| J#         | `import java.util.List;`      | `java.math.BigDecimal`        | `java.time.Instant`           | `AUTO`       |
| C#         | `using System;`               | `using System.Text;`          | `using System.IO;`            | `AUTO`       |
| TypeScript | `import {x} from './a';`      | `import {y} from './b';`      | `import {z} from './c';`      | `SUGGESTION` |
| JavaScript | same ECMAScript import shape  | `./b`                         | `./c`                         | `SUGGESTION` |
| Python     | `import os`                   | `import sys`                  | `import json`                 | `SUGGESTION` |
| C3         | `import std::io;`             | `import std::math;`           | `import std::mem;`            | `SUGGESTION` |
| Zig        | `const std = @import("std");` | `const foo = @import("foo");` | `const bar = @import("bar");` | `SUGGESTION` |

Tests are named `IMPORT_SET_RECONCILIATION per language: <language>`.

The refusal rules in the inventory apply to every language in this family: local-name
collision is `MANUAL`, a changed wildcard is `REVIEW`, and a non-contiguous import block
is `REVIEW`. An absent import block on branch 1 is inserted at a grammar anchor: after
`package` for Java/J#, after `module` for C3, after a shebang for JS/TS/Python, or at
the top for C#/Zig. The `first-import-<language>` examples cover all eight languages.
Python alias parsing is separately covered by
`Python import union is a suggestion and keeps import aliases as parsed bindings`.
TypeScript and JavaScript also have `import-specifiers-<language>` examples: both branches
add a different named specifier to the same existing import declaration; the result has
one declaration with all names. The tests are named
`IMPORT_SET_RECONCILIATION named specifiers: <language>`.

## Adapter-level coverage

Per-language adapter tests pin the facts the families use, independently of the resolver
result:

- `test/adapters.test.js` — Java Javadoc/ownership, Java import identity, TypeScript
  JSDoc/import bindings, Python docstrings.
- `test/adapters-new.test.js` — C# XML docs/using directives, C3 docs/module imports,
  Zig docs/`@import` variables, J# compatibility profile.
- `test/parser.test.js` — all eight grammar ids parse, error nodes are data, Unicode
  string offsets, declaration bodies, `enclosingUnit` for Java/TypeScript/JavaScript/Python.
- `test/java-anchor.test.js` — the three complete Java add-on anchors remain an
  external quality gate.

## Adding a language

1. Add its WASM grammar and an adapter returning units, docs ownership and import
   bindings. State any compatibility profile (as for J#) in the adapter and this table.
2. Add it to the parser and adapter registries.
3. Add at least one row to each family it joins in
   [per-language.test.js](../test/per-language.test.js), including the expected
   `AUTO`/`SUGGESTION` outcome.
4. Add adapter tests for any syntax the generic families depend on.
5. Update this table, the [resolver inventory](RESOLVER_INVENTORY.md), and the README.

Do not add a language only to `supportedLanguages()`: a parser that loads but has no
family tests is not a supported resolver language.
