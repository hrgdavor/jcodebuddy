# Declared file identity

> Status: implemented slice of the [expansion proposal](EXPANSION_PROPOSAL.md), 2026-12-26.
> The identity layer is separate from content resolution. It accepts an explicit manifest,
> validates it, and lets the existing `resolveMerge` decide same-language content.

## Why

Git presents a rename on one branch and an edit on the other as separate delete/add and
modify paths. The content engine then never sees one base/ours/theirs triple. A declared
identity mapping lets a caller say which three paths are versions of one logical file.
It does not decide content, and it does not make a move safe by itself.

## API

```js
import { planFileIdentities, resolveIdentityMerge } from './src/index.js'

const manifest = {
  schemaVersion: 1,
  artifacts: [{
    id: 'order',
    declared: true,
    sides: {
      base:   { path: 'src/acme/Order.java',   language: 'java' },
      ours:   { path: 'src/domain/Order.java', language: 'java' },
      theirs: { path: 'src/acme/Order.java',   language: 'java' }
    },
    target: { path: 'src/domain/Order.java', language: 'java' }
  }]
}

const snapshots = {
  base:   [{ path: 'src/acme/Order.java',   language: 'java', text: baseText }],
  ours:   [{ path: 'src/domain/Order.java', language: 'java', text: oursText }],
  theirs: [{ path: 'src/acme/Order.java',   language: 'java', text: theirsText }]
}

const plan = planFileIdentities({ manifest, snapshots })
const merged = await resolveIdentityMerge({ manifest, snapshots })
const candidates = suggestIdentityCandidates({ manifest, snapshots })
const broader = await suggestIdentityCandidatesWithStructure({ manifest, snapshots })
```

`planFileIdentities` validates without doing content work. Its result is:

```js
{
  ok: true,
  diagnostics: [],                // named { code, message, id? } diagnostics
  artifacts: [{
    id: 'order',
    declared: true,
    evidence: ['IDENTITY_DECLARED'],
    versions: { base: {...}, ours: {...}, theirs: {...} }, // includes text
    target: { path, language },
    conversionBridge: 'javascript-to-typescript-docs-v1' // optional explicit opt-in
  }],
  unresolved: { base: [], ours: [], theirs: [] } // snapshot paths claimed by no artifact
}
```

`resolveIdentityMerge` runs `resolveMerge` for every same-language artifact and returns the
usual result under `artifact.result`, plus `pathActions`. For a candidate it returns
`{ action: 'write', path: target }` and a deduplicated `delete` for each old path,
including when one path is shared by several sides. It does not read or write the
filesystem: these are caller-owned actions.

## Validation rules

- `manifest.schemaVersion` must be `1`; `artifacts` and the three snapshot arrays must be present.
- Paths are normalized to `/`; redundant `.` and empty segments are removed. Absolute paths,
  drive-qualified paths, and paths that climb above the repository root are rejected.
- Every artifact id is unique; every target path is unique; within one side a physical
  path belongs to at most one artifact.
- Every declared version must exist in its snapshot and its language must match.
- A missing file, duplicate path, missing language, bad target, or bad snapshot is a
  named diagnostic. `ok:false` means no content resolution was attempted.
- Files present in a snapshot without a declared artifact are listed under `unresolved`.
  They are never silently absorbed into another artifact.

## Content and conversions

For a same-language triple the content result comes from the existing `resolveMerge` rules
unchanged. The identity layer adds no automatic conflict resolution of its own.

If the declared versions (or the target) use more than one language, the result is
`REVIEW / LANGUAGE_CONVERSION` with no text. Supported-language versions are parsed for
diagnostics, but no cross-language merge is attempted unless the artifact names an
explicit bridge. A bridge is never implied by matching paths.

### First conversion bridge: JavaScript → TypeScript documentation

Set `conversionBridge: 'javascript-to-typescript-docs-v1'` on the manifest artifact to opt
in. It requires target language `typescript` and only `javascript`/`typescript` versions.
The bridge parses all three versions with the TypeScript grammar (a superset for the
supported plain JavaScript), removes whole lines occupied only by owned documentation,
and requires the remaining text to be byte-identical across base, ours and theirs. It then
runs declaration-keyed documentation merging on those parsed documents.

The result is `SUGGESTION / LANGUAGE_CONVERSION_DOCUMENTATION_BRIDGE`, includes the raw
candidate `text`, and records:

```js
result.bridge = {
  id: 'javascript-to-typescript-docs-v1',
  from: 'javascript', to: 'typescript', capability: 'documentation'
}
```

A conflicting documentation edit on one declaration stays `REVIEW` under the bridge
strategy. Any code/text change outside owned documentation (including a formatting change)
remains `REVIEW / LANGUAGE_CONVERSION`; no code conversion, imports, additive declarations
or type changes are attempted. An unknown bridge id is reported and remains `REVIEW`.
Without the explicit field the same conversion still returns the generic
`REVIEW / LANGUAGE_CONVERSION`.

Tests:

- `the explicit JS-to-TS documentation bridge merges docs and records its id`
- `the JS-to-TS bridge is opt-in and absent means REVIEW conversion`
- `the documentation bridge refuses a code change outside owned docs`
- `the documentation bridge returns REVIEW for conflicting docs on one declaration`
- `an unknown explicit bridge remains REVIEW and says it is not registered`

This slice does **not** read Git history, write a manifest to disk, or auto-accept a copied
file. Explicit acceptance into a manifest is a separate helper below. Both inference tiers
are advisory only.

## Exact-content move suggestions (I2, first tier)

`suggestIdentityCandidates({ manifest, snapshots })` returns advisory candidates for
unclaimed files only:

```js
{
  ok: true,
  suggestions: [{
    evidence: ['IDENTITY_EXACT'],
    language: 'java',
    sides: { base: {path: oldPath, language: 'java'}, ours: {path: newPath, ...}, theirs: ... },
    target: {path: newPath, language: 'java'},
    note: 'exact normalized content; ours path changed ...'
  }],
  ambiguous: []
}
```

The first tier matches after line-ending normalization when the base path is absent on one
side, exactly one same-language new path on that side has identical content, and the other
side still keeps the old path. Two or more matches go to `ambiguous` with no suggestion.
No candidate changes a merge result: pass it back as a declared artifact only if the caller
accepts it. The async ranked API below adds structure, symbol and path-hint candidates.

## Ranked async move suggestions: structure, symbols, path hints

`await suggestIdentityCandidatesWithStructure({ manifest, snapshots })` returns the same
advisory result shape and returns the strongest available evidence tier for each unclaimed
base path that disappeared on one side (with the other side still keeping the old path).
It considers same-language new paths on the moved side in this order:

- first, a unique exact normalized-content match wins with `IDENTITY_EXACT`, even if
  another candidate has the same shape;
- when no exact match exists, both old and candidate texts must parse without errors, have
  a non-empty declaration-unit sequence, the same unit `kind:name` sequence, and the same
  token-type sequence;
- when structure has no match, `IDENTITY_SYMBOLS` uses declaration-name sets: at least two
  common `kind:name` symbols with Jaccard overlap at least 0.5, or one identical single
  declaration symbol. This is a heuristic only;
- only when no stronger tier matched, `IDENTITY_PATH` is the last-resort weak hint when
  the old and new path have the same file stem ignoring extension.

At the first tier with matches, one match becomes a suggestion and two or more are returned
in `ambiguous` with evidence; no path is chosen. A stronger tier with any match prevents
weaker candidates from being returned. Every candidate remains advisory: nothing is
rewritten into a manifest and `resolveIdentityMerge` never consumes it automatically.

Tokens contain no whitespace, so indentation/reformatting does not block this tier; a
literal value token may differ while its token type stays the same. The candidate remains
only a suggestion. Parse failures or a changed declaration name/token shape do not produce
structure/symbol evidence (a last-resort same-stem path hint may still be reported).

Tests:

- `different content with the same unit sequence and token-type shape is a structural suggestion`
- `a unique exact candidate wins over another structurally matching destination`
- `two structurally matching destinations are ambiguous and produce no suggestion`
- `different declaration names are not a structural identity candidate`
- `a candidate that does not parse is not a structural identity suggestion`
- `overlapping declaration symbols produce an IDENTITY_SYMBOLS suggestion after structure fails`
- `a same file stem is the last-resort IDENTITY_PATH hint`
- `stronger symbol evidence wins over a weaker path-only candidate`

## Accepting an inference into a manifest (I3)

`acceptIdentitySuggestion(suggestion, { id })` is the only bridge from an advisory candidate
to a declared artifact. The caller supplies a unique stable id, and the returned artifact is
plain JSON data:

```js
const accepted = acceptIdentitySuggestion(candidate, { id: 'order-moved' })
const manifest = { schemaVersion: 1, artifacts: [accepted] }
const persistedText = JSON.stringify(manifest) // optional caller-owned storage
```

The artifact contains the suggestion's three side paths/languages, target, and
`acceptedFrom: { evidence: ['IDENTITY_STRUCTURE'], note: ... }`. Planning preserves that
provenance, so `resolveIdentityMerge` reports both `IDENTITY_DECLARED` and the accepted
inference evidence in `identity.evidence`, plus `identity.acceptedFrom`. Invalid evidence,
missing sides, an unsafe target path, or an empty id is rejected. No inference calls this
function; accepting, discarding or serializing the manifest is always an explicit caller act,
and no manifest file is written by the library.

Tests:

- `an accepted exact suggestion becomes a declared artifact and merges through its target`
- `acceptance provenance survives a JSON round-trip and invalid input is rejected`

## Tests

- `a declared rename feeds the renamed triple to resolveMerge`
- `the planner reports unclaimed snapshot files instead of silently absorbing them`
- `invalid identity manifests are named diagnostics and are never resolved`
- `duplicate identities, targets and side paths are rejected by the planner`
- `a declared cross-language conversion is REVIEW, not a same-language merge`
- `exact same-language content can suggest a single identity candidate`
- `two exact-content destinations are ambiguous and produce no identity suggestion`
