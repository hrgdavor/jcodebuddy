/**
 * Editing sets for the merge-syntax/java review page, for use with jsxed.
 *
 * This is the project-level config jsxed loads through its `/editing-sets` route. The dev loop in
 * `merge-syntax/java/scripts/merge-report/edit-review.js` starts the jsxed proxy with
 * `--project=<review>` and `--entry=src/index.jsx`, so jsxed reads this file from the review
 * package root and uses these sets instead of its built-in (jsxed-own) ones.
 *
 * What an editing set does here:
 *  - it scopes the file tree and the component tree to one area of the review UI, so the editor and
 *    the DOM panel show the files and elements you are working on;
 *  - it defines the live app context. Every set is `mode: 'live'` with no `targetUrl`, so jsxed
 *    inherits the project's live app URL (`config.appUrl`, the proxy's own origin). The live app is
 *    the review page the proxy serves at `/` with its agent injected; alt-clicking an element there
 *    navigates into the source of the area the active set owns. Nothing here hardcodes a host or a
 *    port, so the sets work on any `--jsxed-port`. The summary and detail sets also carry
 *    `previewQuery`, so switching to one opens the preview on that view (`view=summary`,
 *    `view=detail`) through the page's own routing; the shell set opens on the app's default.
 *    The moves set opens on `view=moves`.
 *    The user-mode set does the same on the init view (`view=init`) and carries the launcher's
 *    URL prefill (`folder`, `classpathFile` — read by `launcherPrefill`), so one switch points
 *    the empty launcher at the repository mid-merge and leaves only Start analysis to press.
 *
 * The review page is ONE jsx6 app, composed in `src/index.jsx`: the composition root holds `App`
 * (the shell, the view switching, the bootstrap) and imports every view component explicitly. The
 * components live in `src/components/`, one area per file: `Launcher.jsx`, `Summary.jsx` (Chip,
 * Summary, SummaryFiles), `AgentActions.jsx`, `CardActions.jsx` (Actions, BlockActions,
 * ParamAddPanel), `Detail.jsx` (FileSection, FileShell, DetailBar, ChangesStrip, Hunk,
 * ChangeActionBar), `EditorSets.jsx` (EditorSet, SelectionEditorSet and the editor-mount helpers)
 * and `ExportBar.jsx`. The shared state the components act on (the accepted/rejected/selected/
 * change signals, the per-card UI maps, the layout variable, the route-derived selection) is
 * `src/store.js`; the per-area helper modules still carry the logic. So `src/index.jsx` and
 * `src/store.js` are owned by every set (alt-clicking the shell or the shared state resolves in
 * any set), each area's component files go to its own set, and the area-specific modules are what
 * each set focuses on. The moves view's area is `review-moves`: the moves view itself and the
 * diff components (`DiffPane.jsx`, `DiffGallery.jsx`) plus the modules they read (`moves.js`,
 * `movesPanes.js`, `diffControls.js`, `layoutControls.js`). The detail set also owns
 * `DiffPane.jsx` and `diffControls.js`, because the detail view's hunks render through the same
 * diff component: an element alt-clicked on a hunk row resolves to the file that rendered it. A
 * file no set owns is invisible in every set's tree and tab list and filtered out of the DOM
 * index - how a whole view once became uneditable in jsxed.
 *
 * Ownership globs are jsxed's small dialect (jsxed `src/editing-sets/glob.js`): `*` matches within
 * one path segment, `**` matches across segments, and a plain path matches that file exactly. Paths
 * are project-relative POSIX.
 */

export const editingSets = [
  {
    id: 'review-shell',
    label: 'Review parts',
    description:
      'The app shell and navigation, the init launcher, and the modules every view shares (views, '
      + 'classes, status badges, the agent payload, save/export).',
    entry: 'src/index.jsx',
    owns: [
      'src/index.jsx',
      'src/store.js',
      'src/routing.js',
      'src/views.js',
      'src/classes.js',
      'src/status.js',
      'src/launcher.js',
      'src/agent.js',
      'src/save.js',
      'src/components/Launcher.jsx',
      'src/components/MergePrep.jsx',
      'index.html',
    ],
    components: ['App', 'Launcher', 'MergePrep'],
    mode: 'live',
  },
  {
    id: 'review-user',
    label: 'User mode · launcher',
    description:
      'The served page\'s init view: the empty Launcher waiting for a folder. The URL prefill '
      + '(?folder=…, ?classpathFile=…) points it at a repository mid-merge — currently '
      + 'D:/wrk/_DEV/example-repo — so only Start analysis is left to press.',
    entry: 'src/index.jsx',
    owns: [
      'src/index.jsx',
      'src/views.js',
      'src/routing.js',
      'src/launcher.js',
      'src/save.js',
      'src/components/Launcher.jsx',
      'index.html',
    ],
    components: ['App', 'Launcher'],
    mode: 'live',
    previewQuery:
      'view=init&folder=D:/wrk/_DEV/example-repo&classpathFile=D:/wrk/_DEV/example-repo/classpath-lock.txt',
  },
  {
    id: 'review-summary',
    label: 'Summary view',
    description:
      'The run counts, the file list with its status badges and decisions, the hide filters, and the '
      + 'export bar.',
    entry: 'src/index.jsx',
    owns: [
      'src/index.jsx',
      'src/store.js',
      'src/views.js',
      'src/classes.js',
      'src/status.js',
      'src/filters.js',
      'src/save.js',
      'src/components/Summary.jsx',
      'src/components/ExportBar.jsx',
      'src/components/classHints.js',
    ],
    components: ['Summary', 'SummaryFiles'],
    mode: 'live',
    previewQuery: 'view=summary',
  },
  {
    id: 'review-detail',
    label: 'Detail view',
    description:
      'The open file: the three-pane editor set, alignment and dimming, the change blocks and hunks, '
      + 'decisions and fix paths, the jump menu, and scroll sync.',
    entry: 'src/index.jsx',
    owns: [
      'src/index.jsx',
      'src/store.js',
      'src/views.js',
      'src/classes.js',
      'src/status.js',
      'src/save.js',
      'src/blocks.js',
      'src/changes.js',
      'src/decisions.js',
      'src/jumpMenu.js',
      'src/sourcePanes.js',
      'src/codeEditor.js',
      'src/alignPanes.js',
      'src/lineViewer.js',
      'src/scrollSync.js',
      'src/sides.js',
      'src/spacers.js',
      'src/renderMode.js',
      'src/components/Detail.jsx',
      'src/components/EditorSets.jsx',
      'src/components/CardActions.jsx',
      'src/components/AgentActions.jsx',
      'src/components/classHints.js',
      'src/components/DiffPane.jsx',
      'src/diffControls.js',
    ],
    components: ['FileShell', 'DetailBar'],
    mode: 'live',
    previewQuery: 'view=detail',
  },
  {
    id: 'review-moves',
    label: 'Moves view',
    description:
      'The moves view: the move list, the candidate and member panes, the placed change, the history '
      + 'commits, the diff components the panes and the detail view\'s hunks render through, and the '
      + 'reading inventory the diff controls ask.',
    entry: 'src/index.jsx',
    owns: [
      'src/index.jsx',
      'src/store.js',
      'src/components/MovesView.jsx',
      'src/components/MovesEditorSet.jsx',
      'src/components/DiffPane.jsx',
      'src/components/DiffGallery.jsx',
      'src/moves.js',
      'src/movesPanes.js',
      'src/diffControls.js',
      'src/layoutControls.js',
      'src/codeEditor.js',
      'index.html',
    ],
    components: ['MovesView', 'DiffPane', 'DiffGallery'],
    mode: 'live',
    previewQuery: 'view=moves',
  },
]
