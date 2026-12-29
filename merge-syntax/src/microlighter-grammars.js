/**
 * The demo's grammars for the languages the vendored highlighter does not carry.
 *
 * microlighter 2.2.0 ships seven grammars (json, yaml, css, javascript, java, html, markdown)
 * and DEC-043 keeps that copy verbatim — its parity tests compare it upstream, so a grammar
 * added here never touches the vendored asset. The demo speaks eight languages, and four of
 * them (python, csharp, c3, zig) are outside the seven, so this file registers them onto the
 * highlighter's PUBLIC `grammars` object at load time: merge-syntax's own content, riding the
 * same inlined <script> the asset does, no request at view time.
 *
 * TypeScript and J# need no grammar of their own: the runner aliases them to javascript and
 * java (the DEC-043 same-family rule — the alternative is no colour at all, which is what
 * microlighter does for a language it does not know).
 *
 * The patterns are the match/captures subset the scanner supports and use NO `include`, so the
 * highlighter's private scope registry is never consulted for these grammars and registering
 * them late is safe. Categories are the ~20 buckets microlighter flattens TextMate scopes to;
 * a name outside them would register a highlight range the theme has no rule for.
 */
;(function () {
  if (typeof window === 'undefined' || !window.microlighter || !window.microlighter.grammars) {
    return
  }
  var grammars = window.microlighter.grammars

  function register(name, grammar) {
    if (!grammars[name]) grammars[name] = grammar
  }

  register('python', {
    scopeName: 'source.python',
    patterns: [
      { match: '#.*$', name: 'comment.line.number-sign' },
      { match: "'''[\\s\\S]*?'''|\"\"\"[\\s\\S]*?\"\"\"", name: 'string.quoted.triple' },
      { match: '\\bdef\\s+([A-Za-z_][\\w]*)\\b', captures: { 1: { name: 'entity.name.function' } } },
      { match: '\\bclass\\s+([A-Za-z_][\\w]*)\\b', captures: { 1: { name: 'entity.name.type.class' } } },
      { match: '@[A-Za-z_][\\w.]*', name: 'entity.name.function.decorator' },
      { match: "[fFrRbBuU]?'(?:\\\\.|[^'\\\\\\n])*'", name: 'string.quoted.single' },
      { match: '[fFrRbBuU]?"(?:\\\\.|[^"\\\\\\n])*"', name: 'string.quoted.double' },
      { match: '\\b(?:def|class|return|if|elif|else|for|while|in|is|not|and|or|import|from|as|with|try|except|finally|raise|yield|lambda|pass|break|continue|global|nonlocal|assert|del|async|await)\\b', name: 'keyword.control' },
      { match: '\\b(?:True|False|None)\\b', name: 'constant.language' },
      { match: '\\b(?:int|str|float|bool|list|dict|set|tuple|bytes|object)\\b', name: 'support.type.builtin' },
      { match: '(?<![\\w.])-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?[jJlL]?\\b', name: 'constant.numeric' },
    ],
  })

  register('csharp', {
    scopeName: 'source.cs',
    patterns: [
      { match: '//.*$', name: 'comment.line.double-slash' },
      { match: '/\\*[\\s\\S]*?\\*/', name: 'comment.block' },
      { match: '\\$@?"(?:\\\\.|[^"\\\\])*"', name: 'string.quoted.interpolated' },
      { match: '@?"(?:\\\\.|[^"\\\\])*"', name: 'string.quoted.double' },
      { match: "'(?:\\\\.|[^'\\\\])*'", name: 'string.quoted.single' },
      { match: '^\\s*\\[(?:[A-Z][\\w.]*)\\]', name: 'storage.type.attribute' },
      { match: '\\b(?:using|namespace|class|interface|struct|enum|record|public|private|protected|internal|static|readonly|const|void|return|if|else|for|foreach|while|do|switch|case|default|break|continue|new|var|this|base|null|true|false|async|await|try|catch|finally|throw|override|virtual|abstract|sealed|partial|get|set|init|is|as|in|out|params)\\b', name: 'keyword.control' },
      { match: '\\b(?:int|long|string|bool|double|float|decimal|object|byte|char|short|sbyte|uint|ulong|ushort|dynamic)\\b', name: 'support.type.builtin' },
      { match: '(?<![\\w.])-?(?:0|[1-9]\\d*)(?:\\.\\d+)?(?:[eE][+-]?\\d+)?[fFdDmMuUlL]?\\b', name: 'constant.numeric' },
    ],
  })

  register('c3', {
    scopeName: 'source.c3',
    patterns: [
      { match: '//.*$', name: 'comment.line.double-slash' },
      { match: '/\\*[\\s\\S]*?\\*/', name: 'comment.block' },
      { match: '"(?:\\\\.|[^"\\\\])*"', name: 'string.quoted.double' },
      { match: "'(?:\\\\.|[^'\\\\])*'", name: 'string.quoted.single' },
      { match: '\\b(?:func|struct|enum|interface|typedef|bitstruct|macro|module|import)\\b\\s*([A-Za-z_][\\w]*)', captures: { 1: { name: 'entity.name.type' } } },
      { match: '\\b(?:if|else|for|while|loop|break|continue|return|var|let|const|mut|pub|switch|case|default|try|catch|defer|and|or|not|true|false|null)\\b', name: 'keyword.control' },
      { match: '\\b(?:int|char|bool|float|double|void|any|ushort|uint|ulong|byte|sbyte|short|long|type|string)\\b', name: 'support.type.builtin' },
      { match: '(?<![\\w.0xXbB])(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|(?:0|[1-9]\\d*)(?:_\\d+)*(?:\\.\\d+(?:_\\d+)*)?(?:[eE][+-]?\\d+)?)\\b', name: 'constant.numeric' },
    ],
  })

  register('zig', {
    scopeName: 'source.zig',
    patterns: [
      { match: '//[/!].*$', name: 'comment.line.double-slash' },
      { match: '"(?:\\\\.|[^"\\\\\\n])*"', name: 'string.quoted.double' },
      { match: "\\\\[\\.\\*']", name: 'constant.character.escape' },
      { match: '\\b(?:fn|pub|const|var|return|if|else|for|while|break|continue|struct|enum|union|switch|orelse|try|catch|errdefer|defer|comptime|true|false|null|undefined|and|or|import|usingnamespace|test|inline|export|extern|noinline|suspend|resume|unreachable|error)\\b', name: 'keyword.control' },
      { match: '\\b(?:i8|i16|i32|i64|i128|u8|u16|u32|u64|u128|f16|f32|f64|f128|bool|void|type|anyerror|noreturn)\\b', name: 'support.type.builtin' },
      { match: '(?<![\\w.])(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|(?:0|[1-9]\\d*)(?:_\\d+)*(?:\\.\\d+(?:_\\d+)*)?(?:[eE][+-]?\\d+)?)\\b', name: 'constant.numeric' },
    ],
  })
})()