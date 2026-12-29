# Anonymize a private merge conflict into a reusable example

You are a coding agent working locally on a private merge conflict. Recreate its useful
structural shape as a small, generic three-way example that can improve merge-java or
merge-syntax resolvers. The original is only evidence of shape. It must not leak.

## Private inputs

- repository: `{{REPO}}`
- commit: `{{COMMIT}}`
- file: `{{FILE}}`
- recovery mode: `{{MODE}}`
- private workspace: `{{WORKSPACE}}`
- source snapshots: `{{WORKSPACE}}/source/`
- output root: `{{EXPORT_DIR}}`
- private facts: `{{WORKSPACE}}/run.json`

Treat everything under `{{WORKSPACE}}` as **confidential**.

## Hard confidentiality rules

1. Work locally. Do not use web search, uploads, pastebins, external services, or
   issue trackers. Do not send source to another model or remote host.
2. Do not copy, quote, paraphrase, or mechanically rename private source directly into
   repository content, docs, tests, commit messages, branch names, issue text, or your
   final answer.
3. Only files under `{{EXPORT_DIR}}` may leave the workspace. No original source,
   file path, repository path, commit hash, author identity, branch name, or message may
   appear there.
4. You may read the original only to identify the shape. Keep notes about the original
   in the private workspace and outside the export.
5. If the case cannot be anonymized without retaining sensitive information, stop and
   say so. Do not produce a weak "sanitized" copy.
6. Never modify the source repository, switch branches, or commit anything. The prepared
   files are read-only inputs for you.

## 1. Recover and understand the conflict

Read `{{WORKSPACE}}/run.json` and list `source/`. Depending on its `mode`:

- `merge-parents`: `base.txt` is the merge base (it can be absent for add/add),
  `ours.txt` is parent 1, `theirs.txt` is parent 2, and `result-at-commit.txt` is the
  tree at the chosen commit when available. First parent is not a moral "correct" side;
  keep the roles exactly.
- `conflict-markers`: `conflicted.txt` contains Git conflict markers. Parse the
  `<<<<<<<` / `|||||||` / `=======` / `>>>>>>>` sections. Use a real base only when a
  `|||||||` section or the prepared parent snapshots give one. Never invent a base
  silently; mark it absent if the input has no base.

If both marker and parent snapshots exist, use the parents for complete clean sides and
the marker file only to identify which hunk(s) were contested. Do not use marker labels
as trusted branch names.

Select **one coherent conflict block** (or one tight change pair) that demonstrates the
shape. If the file has several unrelated blocks, describe them privately and export only
the strongest one; include adjacent declarations only when they are needed to make the
example parse and to show the collision. Confirm there is a real conflict: at least two
sides differ, and there must be an overlapping/contested region. If the supplied input
actually merges cleanly or has no conflict, stop and report that.

For merge-java's fixture format, read `merge-syntax/java/docs/WHAT_IS_BASE.md` before calling a
recovered version `base/`: the fixture's "base" is the last-synced upstream state, not
blindly Git's merge base. Record the distinction privately and in the neutral README's
generic provenance note if it affects the example's meaning.

## 2. Recreate, do not copy

Invent a neutral domain unrelated to the original, for example `example.orders`,
`Ledger`, `Order`, `LineItem`, `pricing`, `retry`, or `assign`. Rewrite the code from
the structural facts; do not use a mechanical identifier-substitution map.

Replace all of these when they occur:

- package, module, namespace, import paths, file names and type names;
- class/interface/enum/record/function/method/field/parameter/local/enum names and
  annotation arguments;
- string and character literals, numbers with domain meaning, URLs, hostnames, emails,
  property keys, log/error messages, comments and documentation;
- dates, ticket numbers, author names and any other project-identifying details.

Tiny syntactic constants such as `0`, `1`, `null`, `true`, or `false` may remain only
when the language shape needs them. Ordinary language keywords and genuinely generic
platform types already in the language may remain. Do not carry over license headers or
boilerplate that names a real organization.

Preserve the **shape**, not the words:

- language and grammar constructs (interface vs class, annotation, generic, overload,
  control-flow nesting, declaration order and member kind);
- which side inserted, removed, replaced or reordered what, and at which anchor;
- whether the sides collide on a list, a field group, a parent clause, docs, an import,
  a token, an expression or a declaration boundary;
- whitespace that affects meaning (Python indentation, JavaScript line breaks, etc.)
  and the relative placement of the conflict.

Keep the example minimal but parseable/complete for the language. This is not the place
to fix the conflict: the base, ours and theirs inputs must remain three distinct inputs.

## 3. Verify before export

- Check each of `base`, `ours`, `theirs` parses (or at least is syntactically valid for
  the language). For merge-java, the files must be complete declarations, not hunks.
- Check that the neutral inputs reproduce the same structural relationship as the
  private originals: same kind of declarations, same edit direction, same collision
  anchor, same relative ordering. Write down what you preserved.
- Build a private leak-check list from the original: identifiers, string literals,
  comments, package/import names, paths. No original identifier of four or more
  characters may appear in the exported files except language keywords and genuinely
  standard platform names. No original comment, prose, literal text, or paraphrased
  version of it may survive. Do not put that private list in the export.
- Check that the export contains no original repository path, commit hash, author,
  branch, ticket, URL, hostname, or copied line sequence.
- For merge-java, run `ConflictDetectionService.detect(...)` on the neutral three-way
  fixture and confirm it produces the same `ConflictType` as the private original. If
  the original is not classified yet or the tool is unavailable, record that limitation
  rather than pretending the check ran.
- If a trustworthy expected resolution is known, you may add `expected/<File>.txt` and
  label its basis neutrally (`observed merge result` / `hand-verified expected result`).
  Otherwise omit it and set `expectedKind` to `UNKNOWN`; do not force an answer.
- If the current resolver is available, run it on the neutral case and report what it
  returns. This is evidence about the current engine, not permission to leak the source.

## 4. Export shape

Write only under `{{EXPORT_DIR}}/<neutral-slug>/` using a new generic file name:

```text
README.md                 neutral shape description, language, why it is useful,
                          expected kind/strategy or UNKNOWN
candidate.json            machine-readable summary (see below)
base/<GenericName>.<ext>.txt
ours/<GenericName>.<ext>.txt
theirs/<GenericName>.<ext>.txt
expected/<GenericName>.<ext>.txt   optional, only when justified
```

`candidate.json` must be neutral source-free metadata:

```json
{
  "schemaVersion": 1,
  "language": "java",
  "slug": "neutral-shape-name",
  "shape": "one sentence describing the conflict shape",
  "expectedKind": "AUTO | SUGGESTION | REVIEW | MANUAL | UNKNOWN",
  "strategy": "optional current resolver strategy or null",
  "files": {
    "base": "base/GenericName.java.txt",
    "ours": "ours/GenericName.java.txt",
    "theirs": "theirs/GenericName.java.txt",
    "expected": "expected/GenericName.java.txt or null"
  }
}
```

Use the real neutral type name in the file name (for example
`ours/InventoryOrder.java.txt`), not `ours.txt`. The `.txt` suffix keeps a fixture out
of compilation while remaining readable source.

Do not add the example to the repository until a human reviews the export. Your final
answer may name the neutral slug, language, conflict shape and verification result only.
Do not repeat identifiers, literals, paths, hashes or code lines from the private input.
