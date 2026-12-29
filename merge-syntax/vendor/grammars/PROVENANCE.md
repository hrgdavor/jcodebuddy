# Vendored grammar artifacts

These are upstream-prebuilt WebAssembly grammars. They are checked in so the engine
does not need a compiler, Emscripten, or a network at run time.

| File | Upstream release | License | Source |
| --- | --- | --- | --- |
| `tree-sitter-c3.wasm` | `c3lang/tree-sitter-c3` v0.13.2 | MIT (`tree-sitter-c3.LICENSE`) | <https://github.com/c3lang/tree-sitter-c3/releases/tag/v0.13.2> |
| `tree-sitter-zig.wasm` | `tree-sitter-grammars/tree-sitter-zig` v1.1.2 | MIT (`tree-sitter-zig.LICENSE`) | <https://github.com/tree-sitter-grammars/tree-sitter-zig/releases/tag/v1.1.2> |

The C# grammar is not vendored here: it is loaded from the pinned
`@vscode/tree-sitter-wasm` dependency (MIT). Java, JavaScript, TypeScript and Python
grammars come from that same dependency. J# uses the Java grammar as an explicitly
documented compatibility profile.

To update a vendored grammar, replace the `.wasm` file and its adjacent licence from a
new upstream release, update this table and the adapter tests, then run
`bun run check`. Do not compile a converter's input; these are syntax parsers only.
