# What lives in `.jcodebuddy/`, and what may be committed

A `.jcodebuddy/` directory means **this module applies `project-automation`**. It is per-module — never a
repository-wide default — and a module that does not use the tooling has none. The directory holds reports,
indexes, caches and host state produced by the JCodeBuddy ecosystem; it does not hold generated program
source.

This page is the human-facing summary. The normative rule is
[DEC-026](../architecture/decisions/DEC-026.md); the worked example is
[`hipster-entity-example/.jcodebuddy/README.md`](../../hipster-entity/hipster-entity-example/.jcodebuddy/README.md)
and its `.gitignore` beside it.

## The short rule

> **Only `conf/`, `README.md` and `.gitignore` are tracked by default. Everything else is derived,
> machine-local or scratch, and is ignored.** A project may opt in a narrow subtree, but never the
> machine state below.

`conf/` is for committed configuration only: shared settings, naming contracts, invariants a tool must
honour. It must never contain a port that is currently taken, a pid, a token, a cache, a report or a
database.

## Subtree policy

| Subtree             | Default | What it holds                                                        | Commit?                        |
| ------------------- | ------- | -------------------------------------------------------------------- | ------------------------------ |
| `README.md`         | tracked | the layout contract for this module                                  | **yes**                        |
| `.gitignore`        | tracked | the authority for this split                                         | **yes**                        |
| `conf/`             | tracked | shared configuration, naming contracts, invariants                   | **yes**                        |
| `context/`          | ignored | hand-written specs/invariants for this module's generators           | opt-in, as text only           |
| `reports/`          | ignored | human-readable run records worth keeping                             | opt-in, reviewed text only     |
| `metadata/`         | ignored | machine-written `<Entity>.metadata.json`, generation records, caches | no; a `README` may be opted in |
| `index/`            | ignored | `classes.json`, `mtimes.json` and other derived addressing tables    | no; coupled to `metadata/`     |
| `cache/`            | ignored | any tool's reusable cache or state                                   | **never**                      |
| `ipc/`              | ignored | sockets, queues and per-run IPC state                                | **never**                      |
| `agent-state/`      | ignored | run logs, probes, temporary copies                                   | **never**                      |
| `webview/`          | ignored | bound port, token, page undo journal                                 | **never**                      |
| `app/`              | ignored | built webview pages and client assets                                | **never**                      |
| `chat/`             | ignored | local chat/H2 database and its WAL files                             | **never**                      |
| `merge-history/`    | ignored | merge tool's per-branch state                                        | **never**                      |
| any future subtree  | ignored | whatever the next tool writes                                        | only if it is human-authored   |

Two entries are coupled: a metadata document references the class index, so committing `metadata/`
without `index/` commits dangling references. Opt in both or neither.

## Never commit

- `cache/`, `ipc/`, `webview/`, `agent-state/`, `app/`, `chat/` and `merge-history/`;
- any socket, token, port reservation, pid, journal, H2 database or WAL file;
- logs, build captures and temporary copies;
- generated `.java` anywhere under `.jcodebuddy/` — generated source belongs under `src/main/java`
  (DEC-019, DEC-026 § 5);
- a copy of a source file; metadata records paths and fully qualified names, never file text.

## Opting a subtree in

Git never re-includes a file whose parent directory is excluded, so an opt-in re-includes the directory
before its contents:

```gitignore
# Keep only the explanation, not the generated content.
!metadata/
!metadata/README.md
!metadata/*/
!metadata/*/README.md
```

An opt-in must stay narrow enough not to carry generated `.java`. A subtree that is genuinely
human-authored — `context/` or a reviewed `reports/` file — is the intended case; `cache/` and `ipc/` are
not.

The example module's `.gitignore` is the worked example of both shapes.
