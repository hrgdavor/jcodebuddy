# The repository root's `.jcodebuddy/`

This checkout carries a root-level `.jcodebuddy/` because JCodeBuddy's own repository-wide tooling
writes here (the class index and the page caches). It is the rare repo-wide case DEC-026 § 1 permits; a
normal module has its own `.jcodebuddy/` beside its `pom.xml`.

The same check-in rule applies: **only `README.md`, `.gitignore` and `conf/` are tracked.** Everything
else — `index/`, `metadata/`, `cache/`, `ipc/`, `app/`, `agent-state/`, `webview/`, `chat/`,
`merge-history/`, and any future tool subtree — is derived, machine-local or scratch and is ignored.
`cache/` and `ipc/` are never committed; `index/` is derived and is not either.

See [`doc-hipster-entity/user/jcodebuddy-directory.md`](../doc-hipster-entity/user/jcodebuddy-directory.md)
and [DEC-026](../doc-hipster-entity/architecture/decisions/DEC-026.md).
