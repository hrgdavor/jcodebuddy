# Anonymize a conflict from a commit for a generic example

This is the commit-oriented counterpart to `MergeFileTool`'s working-tree fixture
workspace. It takes **one commit and one file** and prepares a private local workspace
for a coding agent to recreate the conflict as a generic three-way example.

## Use

```sh
bun run merge-syntax/java/scripts/anonymize-conflict/prepare.js \
  --repo <private-repo> --commit <sha-or-ref> --file <repo-relative-path>
```

If `--file` is omitted, the helper looks for exactly one file carrying Git conflict
markers in that commit's tree. If there are several, it lists them and asks for
`--file`. You can name `--out <dir>` explicitly; it must not be inside the repository
and must be empty or new. The default is an OS-temp directory named
`merge-java-anonymize/...`.

The helper reads only with `git`, writes nothing into the source repository, and makes
no network request. It creates:

```text
<private-workspace>/
  .gitignore                     *  — never commit the raw workspace
  PROMPT.md                      the agent instruction, with paths filled in
  run.json                       private facts: repository, commit, parents, mode
  source/
    conflicted.txt               only for a commit whose file carries conflict markers
    base.txt                     two-parent merge: merge-base version, if it exists
    ours.txt                     two-parent merge: first-parent version
    theirs.txt                   two-parent merge: second-parent version
    result-at-commit.txt         the file at the selected commit
  export/                        the agent writes the neutral sample only here
```

For a two-parent merge commit, `ours` is first parent, `theirs` is second parent and
`base` is their merge-base. For a one-parent (or root) commit containing conflict
markers, the marker file is the source; complete sides may not exist, so the prompt
requires the agent to mark a missing base honestly rather than invent one. Octopus
merges are refused in this first helper. The prompt points out that merge-java's
fixture `base` is the last-synced upstream state, per
[`WHAT_IS_BASE.md`](../../docs/WHAT_IS_BASE.md), not blindly Git's merge-base.

## The agent prompt

[`prompt.md`](prompt.md) is the reusable instruction. `prepare.js` substitutes the
workspace, export directory, commit, file and mode into `PROMPT.md`. Give that file to a
local coding agent together with this workspace. The short version of what it demands:

- treat the whole workspace as confidential; no web, uploads, pastebins, other models;
- never modify the source repository, switch branches, or commit anything;
- recover one coherent conflict, choose a neutral domain, and **recreate** the code from
  its shape instead of copying or mechanically renaming it;
- replace names, comments, literals, imports, paths and domain terms while preserving
  language, syntax-tree shape, edit direction, ordering and conflict anchor;
- verify syntax, shape and a private leak scan; do not export a weak partial sanitization;
- write only to `export/<neutral-slug>/` as `base/`, `ours/`, `theirs/` complete files
  plus a neutral `README.md` and `candidate.json`, with `expected/` only if justified;
- do not add the example to the repository until a human reviews the export.

The exported `candidate.json` names the language, neutral slug/shape, expected
`AUTO` / `SUGGESTION` / `REVIEW` / `MANUAL` / `UNKNOWN`, optional strategy, and relative
paths to the neutral files. For merge-java, copy the approved directory into
`src/test/resources/fixtures/<slug>/`; for merge-syntax, turn the same texts into a case
in `examples/cases.js` and its assertions.

Run the helper's tests with:

```sh
bun test merge-syntax/java/scripts/anonymize-conflict/prepare.test.js
```
