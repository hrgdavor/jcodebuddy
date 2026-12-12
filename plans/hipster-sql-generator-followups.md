# hipster-sql generator — follow-ups after the port

> **Status: planned 2026-12-12. F1–F5 landed 2026-12-12 — cooperative codegen, orphan
> reconciliation and deletion proposals, the generated-file discovery skip, javac metadata
> positions and the minor drift clean-up; F6 is open.**
>
> **Scope.** `hipster-sql/hipster-sql-tooling` and its agent tool
> `jcodebuddy/jcodebuddy-tool-hipster-sql`, after the port
> ([`hipster-sql-processor-port.md`](hipster-sql-processor-port.md)) reached generation and option
> parity. This plan holds the gaps that analysis of the converted module found — the ones the port
> plan's own "remaining" list does not cover. One gap per section, each with the problem, the steps,
> and what a finished section has to prove. The order is the recommended order: F2 before any real
> consumer switch-over (a consumer that deletes an entity must not leave stale source behind), F3
> before the watch phase (a watch loop re-parses the generated tree every change otherwise), F4
> whenever metadata is touched next, F5 and F6 when convenient.
>
> **What this plan does not cover.** The real consumer switch-over and the watch phase — they stay
> in the port plan's progress table. The legacy `processor` remains the frozen oracle.

## F1 — Cooperative codegen (done 2026-12-12)

Recorded here so the follow-ups are read against what already landed.

- `CooperativePass` (new, `hr.hrg.hipster.sql.tooling.coop`) implements the port plan § 9.4's
  contract, which is the same three-state mechanism `hipster-entity-tooling`'s `CooperativeCodegen`
  implements: a member the canonical emission does not contain is the developer's and is carried
  through verbatim (javac span via `TreeQueries.memberText`, attached comment included, inserted
  before the top-level type's closing brace); a member the generator owns that was edited keeps the
  canonical body and is reported `generated_member_diverged`; an identical member is left alone and
  a clean regeneration is byte-identical.
- The whole-file freeze outranks force: `enabled:false` in the DEC-021 header returns the file byte
  for byte, reported `file_frozen`. The header blob is read with the pinned JSON5 subset, now built
  in one place (`GenerationConfig.json5()`) shared by `--config` and the header.
- `--force` (CLI) / `force` (tool parameter) / `RenderRequest.force` is the loud escape hatch: every
  discarded member is reported `force_discarded_member`.
- Wiring: `HipsterSqlGenerator.render` reconciles every `.java` output against the file on disk;
  the JSON outputs (ledger, metadata, model dump) are out of scope — DEC-020 governs Java source.
  `HipsterSqlTool` passes `force` through; previewing is still the same pure pass.
- Tests: `CooperativeCodegenTest` — 6 tests, run-twice fixed-point assertions, a real javac compile
  of the preserved tree, freeze/thaw, force, clean-regeneration idempotency, header-reader unit
  cases. Module total: 79.
- The recognition rule is published in the module README, as DEC-020's acceptance criteria require.
- Deliberately deferred, with reasons:
  - **`--report-preserved-blocks`** (DEC-020 § 2's SHOULD): the reference does not implement it
    either; adding it to one generator and not the other would make the two diverge further. Decide
    it with F6, for both at once.
  - **Promotion to `jcodebuddy-core`**: see F6 — the "second project needs it" condition from the
    port plan § 9.4 is now met, and the decision needs its own step.

## F2 — Orphan reconciliation and deletion proposals (done 2026-12-12)

Recorded here so the follow-ups are read against what already landed.

- `OrphanScan` (new, `hr.hrg.hipster.sql.tooling.orphans`) names what earlier passes left behind
  for entities this pass no longer sees, in DEC-022's format, and never deletes anything on its
  own: `orphan_metadata` for a ledger or metadata document whose FQN is no longer discovered,
  `orphan_artifact` for a `.java` file under `--java-out` carrying this generator's DEC-035 file
  marker that no discovered entity owns any more, and `ledger_missing` for an FQN the previous
  manifest listed but whose ledger file is gone.
- The previous view is read before the pass overwrites `manifest.json`; a missing, unreadable or
  malformed manifest is an empty previous view, so a fresh checkout never fails on it. Ownership is
  judged against the full discovery set, before any `--packages` filter — a filtered-out entity
  still exists and is not an orphan.
- `ledger_missing` refuses to guess (port plan § 9.3): the pass writes nothing for that entity
  until the ledger is restored or the stale manifest entry is dropped. A lost tracked ledger must
  not silently renumber the entity.
- `--check` fails on any of the three kinds: a tree with stale output is not a clean tree, even
  when every emitted file is byte-identical. Benign reporting divergences still do not fail it.
- `--prune-metadata` is the only deletion the CLI performs: it deletes the orphaned **metadata
  documents** and reports each one. A tracked ledger is never pruned by any flag, and `--check`
  never prunes.
- The agent tool proposes the stale sources' deletion through the write coordinator
  (`FileProposal.ChangeType.DELETE` — the first DELETE the tool family produces), keeping the
  accept/revert protocol; its metadata carries the `orphanArtifacts` count. Ledgers and metadata
  documents are reported as divergences only.
- Tests: `OrphanScanTest` — deletion reported and `--check` failing, restore going silent again
  (after one write pass: the delete pass had rewritten the registry and the manifest without the
  entity), rename leaving the old artifacts, a missing ledger refusing to bootstrap, prune deleting
  exactly the metadata documents, and foreign-marker/hand-written files never being orphans. The
  tool test pins the DELETE proposal, and `WriteCoordinatorTest` pins the DELETE apply/revert path —
  the plan's step 4 required proving revert handles it before relying on it. Module total: 84.
- The proof found a real bug in the coordinator: `FileProposal.afterHash()` hashed the empty string
  for a proposal whose after-state is *no file*, while `WriteCoordinator.currentHash` represents a
  missing file as `""` — so reverting any deletion was refused as somebody else's change. Fixed in
  `FileProposal.afterHash()` (null after content is `""`, the coordinator's absence representation),
  which is also what the agent's `ownWrites` bookkeeping compares against.
- The registry interaction was checked, not assumed: `AllEntitiesInPackage`'s entity entries live
  inside the two `Class[]` field initializers, so the cooperative pass sees a diverged generated
  member, reverts it to the canonical list, and the stale registry reference cannot survive a pass.
- Deferred, with reasons: the `ledger_missing` protection lasts one manifest generation — a pass
  that skips an entity does not list it, so the next pass re-baselines unless the ledger was
  restored. Carrying skipped entities forward in the manifest would fix that but changes a shape
  `MetadataSchemaTest` freezes; decide it with F4's metadata work, if it is still wanted.

## F3 — Discovery skips generated files (done 2026-12-12)

Recorded here so the follow-ups are read against what already landed.

- `EntityDiscovery.read` skips a compilation unit whose first line is DEC-035's file marker
  (`// @generated file`) before parsing: the unit is dropped from the type index **and** from the
  divergence scan alike — a generated file's copied wildcard import can never be reported against
  it — so a tree that generates into itself (the agent tool's DEC-026 default) reaches a fixed
  point on the second pass.
- The skip keys on the marker, not on the freeze: a frozen (`enabled:false`) generated file is
  still generated output and still skipped, while a hand-written entity interface — which never
  carries the marker, `{enabled:false}` header blob or not — is still discovered.
- Interaction with F1 is none, as planned: `CooperativePass` reads the output files it reconciles
  directly and never goes through discovery.
- Tests: `GeneratedFileSkipTest` — the wildcard fixture generated into the same tree it is read
  from produces no divergence from any generated file and a clean second pass; a frozen generated
  file contributes nothing; a hand-written entity with a header blob is still discovered.
  Module total: 87.

## F4 — Metadata positions from javac, not text search (done 2026-12-12)

Recorded here so the follow-ups are read against what already landed.

- `EntityMetadataWriter` no longer text-searches for a member's line: the entity type's line comes
  from `JavaSyntaxCheck.typeNameLines`, matched by the entity's FQN — name, enclosing chain and
  package — and each accessor's line from `JavaSyntaxCheck.inspect(...).methods()`, keyed by the
  getter name and zero arity. The column is the member name's whole-token offset on that line; a
  line javac does not give — or a name's own line that does not carry the name, which contradicts
  the position — is `null`, never a guess (DEC-028 verifies every recorded line against the text).
- The declaring file is read at most once per pass instead of once per member.
- The payload shape is unchanged (`{"file", "line", "column"}`), and the frozen schema golden did
  not move: on a clean fixture the javac position and the old text search agree to the column, so
  the consumers (`MetadataConsumerTest`, the report renderer) see no change.
- F2's deferred manifest question — carrying skipped entities forward, which would change a shape
  `MetadataSchemaTest` freezes — was left alone: nothing asked for it, and the frozen golden is the
  better reason to leave it.
- Test: `MetadataConsumerTest.javadocMentionDoesNotWinOverTheDeclaration` — a fixture whose
  Javadoc mentions `getId()` above the declaration records the declaration's line (11), not the
  mention's (6). Module total: 88.

## F5 — Minor drift (done 2026-12-12)

Recorded here so the follow-ups are read against what already landed.

- **Consumer proto naming** — the consumer's dev module is `devrig` everywhere now: the directory
  (`project-automation` → `devrig`), the root POM's `<module>`, the module POM's artifactId,
  `scripts/generate-new.js` and `scripts/compare.js`, and the README's bullets and instructions.
  The module's internal Java package (`demo.automation`) is untouched — the drift was the module's
  name, not its sources. That tree is not a git checkout, so the change is a working-tree edit
  there with no commit to make.
- **Dead writers** — deleted, per the recommendation: `EntityMetadataWriter.write` and
  `writeManifest` had no callers; the CLI and the tool both write through `render`/`renderManifest`
  and `writeOrCompare`, which is the one writer with `--check` semantics. A second write path
  nothing exercises is a second write path that will drift.
- **`--run-record`** — implemented, not struck: `--run-record <file>` writes what the pass ran
  with — generator, version, status (`ok`/`failed`), the failure reason, timing, roots, flags,
  packages, args, the entity/file counts and the divergences it reported — as JSON, in the shape
  hipster-entity's `generation.json` established. It is opt-in (a pass without the flag writes
  nothing, so every existing caller is unaffected), written for a failed pass as well as a
  successful one (the failure is the run somebody will want to read), and excluded from `--check`
  by construction: the check compares rendered outputs, and the record is not one. Tests:
  `RunRecordTest` — 3 tests. Module total: 91.

## F6 — Decision: promote the cooperative reconciler to `jcodebuddy-core` (open decision)

**The situation.** Two generators now implement the same shape reconciliation:
`hipster-entity-tooling`'s `CooperativeCodegen` (the reference, with its enum-constant/record
shapes and the R1 ledger's `noLongerEmitted` policy) and `hipster-sql-tooling`'s `CooperativePass`
(F1, in-module per the port plan § 9.4's allowance). § 9.4 recommended promotion "only if a second
project needs it" — that condition is now met. The engine half is already shared (`SourceReader`,
`TreeQueries.memberText`); what is duplicated is the walk, the three-state comparison, the freeze
check and the divergence wording — the parts most at risk of drifting apart, because the contract
(DEC-020) is one contract.

**Options.**

- **A. Promote.** Move a generalised reconciler into `jcodebuddy-core` (engine source or a small
  `engine.codegen` package): the member walk, the three states, force, the freeze check parameterised
  by a header reader (DEC-021 blob parsing), and the divergence wording. `CooperativeCodegen` and
  `CooperativePass` become thin per-generator shells that supply their header reader and their
  `noLongerEmitted` policy. Cost: a refactor of `hipster-entity-tooling` against its own gate
  (`CooperativeCodegenTest`, `CooperativeCodegenEnabledTest`, `CooperativeCodegenForceTest`), and a
  new public API surface in the core. Benefit: one contract, one place for DEC-020's follow-ups
  (`--report-preserved-blocks`, CI idempotency fixtures) to land.
- **B. Keep two copies.** Unify at the next contact point — the first time a behaviour fix has to be
  made twice. Cheaper now, and the two shapes are not identical (the reference walks enum constants
  and records; hipster-sql's generated classes hold neither).

**Recommendation:** A, as its own step — it touches `hipster-entity`'s gate and deserves its own
review, not a ride-along on a hipster-sql change. Decide it before F2's tool-side DELETE work, if
only because the coordinator's DELETE path is the same surface both generators will lean on.

## Verification

- Affected tests (the default loop for this scope):
  `bun scripts/test-affected.js`, or targeted:
  `bun scripts/mvn-fast.js -pl :hipster-sql-tooling,:jcodebuddy-tool-hipster-sql -am test`
  (the fast lane, cache on; `--tests <Class>` to narrow).
- The full suite (`bun scripts/mvn-jdk25.js`) is on request only; record it as not run when it was
  not.
- Every step above lands with its own tests: the repository's rule is that a generator change gets
  test evidence, and DEC-020's acceptance criteria are the bar for F1-shaped work — regeneration is
  idempotent, and the preserved block is proven to be the developer's text and to compile.
