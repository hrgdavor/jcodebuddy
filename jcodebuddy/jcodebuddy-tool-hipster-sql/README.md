# jcodebuddy-tool-hipster-sql

The JCodeBuddy agent tool over [`hipster-sql-tooling`](../../hipster-sql/hipster-sql-tooling/README.md).

It is the first-class tool layer, not a second generator. `HipsterSqlTool.preview` calls
`HipsterSqlGenerator.render(...)` — the same pure pass the CLI uses — and returns each differing file
as a `FileProposal` through the coordinator. Previewing never writes the module, its ledger or its
metadata; applying, reverting and batching are the agent's existing review protocol.

## What it proposes by default

| Output            | Default                                                                           |
| ----------------- | --------------------------------------------------------------------------------- |
| Generated `.java` | `src/main/java`, next to the hand-written entity (DEC-026)                        |
| Ordinal ledger    | `.jcodebuddy/conf/hipster-sql` (tracked, because ordinals are a persisted layout) |
| Metadata JSON     | not proposed unless `metadataOut` is passed: it is derived output                 |

The optional config is `.jcodebuddy/conf/hipster-sql.json5` (the `--config` format of the generator).
Per-request parameters override its defaults: `sourceRoot`, `javaOut`, `metadataOut`, `ledgerOut`,
`config`, `classpath`, `force`, and the option names `genVisitor`, `genMeta`, `genSql`, etc.

The pass is cooperative (DEC-020/DEC-021): a generated file the developer edited keeps their own
members, a frozen (`enabled:false`) file is never proposed, and an edit to a generated member comes
back with a `generated_member_diverged` divergence. `force: true` is the escape hatch — it replaces
the file and reports every member it discards.

The tool also reconciles orphans (port plan § 9.3): a generated file whose entity was deleted or
renamed is proposed as a deletion (`FileProposal.ChangeType.DELETE`), through the same
accept/revert protocol. Its ledger and metadata files are reported as divergences only — a tracked
ledger belongs to the project and is never proposed for deletion. The metadata also carries the
`orphanArtifacts` count.

The tool is explicit-only (`watchesFiles()` is false): a whole-module SQL pass is a decision, not a
side effect of saving one Java file. It has no `@HipsterEntity` marker of its own — that annotation is
the runtime's, not the tool's — and refuses a pass whose ledger is invalid rather than proposing a
partial rewrite.

Registered in
[`AgentTools`](../jcodebuddy-agent/src/main/java/hr/hrg/watch2/agent/server/AgentTools.java) as
`hipster-sql`, so the catalog, preview/apply path and the batch dashboard see it like `builder`,
`hipster-entity` and `hipster-ioc`.
