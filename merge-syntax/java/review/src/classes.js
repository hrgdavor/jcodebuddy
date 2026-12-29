/**
 * The three classes a merge change belongs to — the user's ask, in the module's terms: "I must
 * know which changes are trivial and which are still conflict and which were resolved by our
 * advanced tooling ... visually in listings when looking at file list if it has and how many of
 * those changes and also in merge view when scrolling as some marker."
 *
 * <p>Every change in the report belongs to exactly one class, and the class is a fact about the
 * data, not about the selection — so it lives here as rules, tested without a DOM (the shape
 * `blocks.js`, `status.js` and `changes.js` use), and the page reads it in two places: the file
 * list's per-file counts, and the merge view's scroll marker — a coloured icon in the gutter,
 * beside the line numbers, in both renderers.</p>
 *
 * <ul>
 *   <li><b>{@code trivial}</b> — git merged it silently: a `changes` record. No decision exists
 *   for it and none is needed here; the reviewer looks, moves on. A clean file's whole content
 *   is trivial.</li>
 *   <li><b>{@code tool}</b> — our tooling answered it: a conflict block whose every conflict
 *   carries an answer (an automatic resolution, or a suggestion the tool worked out and offers).
 *   The answer is the tooling's until the reviewer accepts or refuses it — the decision tallies
 *   beside the file's badge say which — but the WORK is done.</li>
 *   <li><b>{@code conflict}</b> — still needs a person: a block with any conflict unanswered,
 *   and every leftover block (nothing classified it, so nothing answered it).</li>
 * </ul>
 *
 * <p>A block is `tool` only when EVERY one of its conflicts has an answer: a block sharing its
 * region with two conflicts, one answered and one not, is still a conflict on disk — the marker
 * is still there — and counting it resolved would hide the half that needs a person.</p>
 */
import { blocksOf } from './blocks.js'
import { hasAnswer } from './decisions.js'
import { changesFor } from './changes.js'

/** git merged it silently: a `changes` record, no decision needed. */
export const CLASS_TRIVIAL = 'trivial'
/** our tooling answered it: every conflict in the block carries an answer. */
export const CLASS_TOOL = 'tool'
/** still needs a person: an unanswered block, or a leftover. */
export const CLASS_CONFLICT = 'conflict'

/** The three classes in the order the page shows them. */
export const CLASSES = [CLASS_TRIVIAL, CLASS_TOOL, CLASS_CONFLICT]

/** The short label each class carries in the file list and the merge view's legend. */
export const CLASS_LABELS = {
  [CLASS_TRIVIAL]: 'trivial',
  [CLASS_TOOL]: 'tool-resolved',
  [CLASS_CONFLICT]: 'still conflict',
}

/**
 * One conflict block's class: `tool` when EVERY conflict in it carries an answer (an automatic
 * resolution or a suggestion the tool worked out), `conflict` otherwise — a block with any
 * conflict unanswered is still a conflict on disk, and one without entries answers nothing.
 *
 * @param {object|null|undefined} block one entry of {@link blocksOf}'s output
 * @returns {'trivial'|'tool'|'conflict'}
 */
export function blockClass(block) {
  const entries = block?.entries ?? []
  if (!entries.length) return CLASS_CONFLICT
  return entries.every((entry) => hasAnswer(entry)) ? CLASS_TOOL : CLASS_CONFLICT
}

/**
 * One file's change counts, per class — the file list's badges and the merge view's marker both
 * read this. A file git merged alone carries only `trivial`; a conflicted file carries all three.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {{trivial: number, tool: number, conflict: number}}
 */
export function changeClasses(file) {
  let trivial = 0
  let tool = 0
  let conflict = 0
  // Every silent merge git made is trivial: no decision exists for it.
  trivial = changesFor(file).length
  for (const block of blocksOf(file)) {
    if (blockClass(block) === CLASS_TOOL) tool++
    else conflict++
  }
  // A leftover carries no conflict entry and no answer: it is a conflict on disk, full stop.
  conflict += (file?.leftoverBlocks ?? []).length
  return { trivial, tool, conflict }
}

/**
 * The classes a file actually carries, as `{kind, count}` pairs in {@link CLASSES} order —
 * the pairs whose count is zero are left out, so a file git merged alone lists one badge and
 * not three. The file list renders these.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {Array<{kind: 'trivial'|'tool'|'conflict', count: number}>}
 */
export function classCounts(file) {
  const counts = changeClasses(file)
  return CLASSES.filter((kind) => counts[kind] > 0).map((kind) => ({ kind, count: counts[kind] }))
}

/**
 * The gutter scroll marker's vocabulary (the ask of 2026-12-26, second report: the underline was
 * "too aggressive and noisy" — the marker moved to a coloured icon beside the line numbers, one
 * per LINE of every change region (the day's sixth report: the tints are rather thin, so per-line
 * markers make the region noticeable), the same across the blocks and both renderers). The icon
 * answers "what happened HERE, to WHOSE lines":
 *
 * <ul>
 *   <li>{@code insert} — a green LEFT arrow: the merge brought lines INTO this region FROM THEIRS.
 *   A theirs side simple insert (ours carries no lines of the hunk, theirs does), or a replacement
 *   region whose result lines differ from ours' — in both, new lines arrived. The arrows point the
 *   way the lines travel (the ask of 2026-12-26, fifth report): the theirs pane sits RIGHT of the
 *   result, so lines flowing in from it travel LEFT.</li>
 *   <li>{@code delete} — a blue RIGHT arrow: lines OURS carried are gone from the merge. The
 *   hunk's ours side has lines, theirs side has none: branch 2 dropped them. "From ours" — the
 *   ours pane sits LEFT of the result, so the arrow points RIGHT, away from the side the lines
 *   came from.</li>
 *   <li>{@code tool} — a purple dot: the tooling resolved the block (every conflict carries an
 *   answer). The section is the tooling's until the reviewer accepts or refuses.</li>
 *   <li>{@code conflict} — a red dot: still needs a person (an unanswered block, a leftover).</li>
 * </ul>
 *
 * <p>The hunk record is a diff of the OURS document against the MERGE result
 * (`MergeReviewTool.lineChanges`), so the acting side is read off which side carries the hunk's
 * lines: ours empty + theirs filled = theirs inserted; theirs empty + ours filled = ours' lines
 * dropped; both filled = the region's lines were rewritten (new lines arrived — `insert`). The
 * colours pair with the file list's badges: green is the trivial insert's, purple the tooling's,
 * red the conflict's; blue is the ours side's own (the block tint's blue).</p>
 */
/** lines arrived in the merge (theirs insert / rewritten region): green ←, in from theirs. */
export const MARK_INSERT = 'insert'
/** lines ours carried are gone from the merge: blue →, from ours (the left pane). */
export const MARK_DELETE = 'delete'
/** the tooling resolved the block: purple ●. */
export const MARK_TOOL = 'tool'

/**
 * The file-level class that sits ABOVE the three change classes: the file is GENERATED — its path
 * sat under a `--generated` prefix the review ran with — so it is rebuilt after the merge rather
 * than merged (the ask of 2026-12-28). A marker in generated output is noise the generator
 * overwrites, so a generated file's blocks leave the needs-a-human tally, its row carries one
 * `generated` badge instead of the change-class badges, and Apply to files skips it and reports it
 * in the rebuild list. The fact comes from the report's per-file `generated` key; there is no
 * default — a report written without the key marks nothing generated.
 */
export const CLASS_GENERATED = 'generated'

/**
 * The other file-level class: the file is COMPARE-ONLY — a `compare-only` folder set of the
 * repository's merge-config.json. Its files stay visible for review and are never merged or
 * applied (the ask of 2026-12-28, second report: folder sets "handled in different ways"); there
 * is no regeneration for them — docs and lock files like these are updated by hand.
 */
export const CLASS_COMPARE_ONLY = 'compare-only'

/** Whether a report file row is generated: the writer's per-file `generated` key, true only. */
export function isGeneratedFile(file) {
  return file?.generated === true
}

/** Whether a report file row is compare-only: the writer's per-file `compareOnly` key, true only. */
export function isCompareOnlyFile(file) {
  return file?.compareOnly === true
}

/**
 * Whether a file's two whole sides DIFFER: the latest generated (ours — what this branch's
 * generator last produced) against the incoming (theirs — what the other branch carries). The ask
 * of 2026-12-28, second report: "user still will want to see what latest generated is versus
 * incoming to catch possible issues with generators" — a difference here is the signal that the
 * generator drifted, that the inputs diverged, or that someone hand-edited generated output.
 * Line endings are not content (the repository's one-hash rule), so CRLF against LF is a match.
 *
 * @param {object|null|undefined} file one entry of the report's `files`
 * @returns {boolean} false when either side is absent — no sides, no comparison
 */
export function sidesDiffer(file) {
  const ours = file?.sources?.ours
  const theirs = file?.sources?.theirs
  if (typeof ours !== 'string' || typeof theirs !== 'string') return false
  return ours.replace(/\r\n/g, '\n') !== theirs.replace(/\r\n/g, '\n')
}

/**
 * The decision tally recomputed from the file rows with the generated files LEFT OUT: conflict
 * counts and resolution kinds (AUTO/REVIEW/MANUAL/SUGGESTION) of every non-generated file. The
 * summary JSON stays the Java facts as they are — generated included — and this is the page's
 * display view of what a human still owes, used only when generated files exist (the ask of
 * 2026-12-28: generated blocks leave the needs-a-human tally).
 *
 * @param {Array<object>} files the report's `files` rows
 * @returns {{conflicts: number, auto: number, review: number, manual: number, suggestions: number}}
 */
export function displayTally(files) {
  const tally = { conflicts: 0, auto: 0, review: 0, manual: 0, suggestions: 0 }
  for (const file of files ?? []) {
    if (isGeneratedFile(file) || isCompareOnlyFile(file)) continue
    tally.conflicts += (file.conflicts ?? []).length
    for (const resolution of file.resolutions ?? []) {
      if (resolution.kind === 'AUTO') tally.auto++
      else if (resolution.kind === 'REVIEW') tally.review++
      else if (resolution.kind === 'MANUAL') tally.manual++
      else if (resolution.kind === 'SUGGESTION') tally.suggestions++
    }
  }
  return tally
}
/** still needs a person: red ●. */
export const MARK_CONFLICT = 'conflict'

/** The glyph each mark draws in the RESULT pane's gutter (DOM: this character; canvas: the same
 * character through its glyph atlas, or the dot shape). The result's arrows are DIRECTIONAL (the
 * ask of 2026-12-26, fifth report): they point the way the lines travel — ← in from theirs (the
 * right pane), → from ours (the left pane). The sides carry their own set —
 * {@link MARK_GLYPHS_BY_PANE}. */
export const MARK_GLYPHS = {
  [MARK_INSERT]: '←',
  [MARK_DELETE]: '→',
  [MARK_TOOL]: '●',
  [MARK_CONFLICT]: '●',
}

/**
 * The pane-aware glyph table (the ask of 2026-12-26, third report: "these icons are for the
 * result editor only, mine and theirs should have different icons depicting plus minus when
 * simple insertion or deletion"). The result pane keeps the arrows and dots — it is the document
 * the merge produced, so "lines arrived" / "lines left" is what happened THERE. The sides carry
 * plus/minus instead: a PLUS where the merge inserted lines, a MINUS where it dropped them,
 * placed wherever the pane's own document can show the change — on the lines when it carries them
 * (an insertion sits in theirs' file; a deletion sits in ours'), at the anchor when it does not
 * (ours' file lacks the inserted lines; the merge lacks the deleted ones). Both glyphs are ASCII
 * so the canvas glyph atlas draws them from any font. Blocks keep their dots in EVERY pane: the
 * class vocabulary (tool-resolved / still conflict) is one set across the page, file list and
 * panes alike.
 */
export const MARK_GLYPHS_BY_PANE = {
  ours: { [MARK_INSERT]: '+', [MARK_DELETE]: '-', [MARK_TOOL]: '●', [MARK_CONFLICT]: '●' },
  theirs: { [MARK_INSERT]: '+', [MARK_DELETE]: '-', [MARK_TOOL]: '●', [MARK_CONFLICT]: '●' },
  result: { ...MARK_GLYPHS },
}

/**
 * The glyph one mark draws in one pane's gutter: the pane's table when it has one, the result
 * set otherwise (an unknown pane side falls back to the arrows rather than drawing nothing).
 *
 * @param {'insert'|'delete'|'tool'|'conflict'} mark
 * @param {string|null|undefined} paneSide the pane key ('ours'/'theirs'/'result')
 * @returns {string}
 */
export function markGlyph(mark, paneSide) {
  return MARK_GLYPHS_BY_PANE[paneSide]?.[mark] ?? MARK_GLYPHS[mark] ?? ''
}

/**
 * The colour each mark draws in, as the page's own values: the DOM rules read them as CSS custom
 * properties (`--mark-*` in index.html, same hexes as fallbacks), and the canvas marker's
 * `toCanvas` reads these constants — the canvas glyph is drawn from the palette directly, the
 * DOM span from the stylesheet, one value each.
 */
export const MARK_COLORS = {
  [MARK_INSERT]: '#1a7f37',
  [MARK_DELETE]: '#2f6feb',
  [MARK_TOOL]: '#8250df',
  [MARK_CONFLICT]: '#cf222e',
}

/**
 * One silent-merge hunk's gutter mark, read off which side carries the hunk's lines: theirs'
 * lines with ours empty = the merge brought them in (`insert`); ours' lines with theirs empty =
 * the merge dropped ours' content (`delete`); both sides filled = the region was rewritten and
 * new lines arrived (`insert`). A hunk carrying no lines on either side carries no mark.
 *
 * @param {object|null|undefined} change one entry of `changes`
 * @returns {'insert'|'delete'|null}
 */
export function hunkMark(change) {
  const ours = Array.isArray(change?.oursLines) ? change.oursLines.length : 0
  const theirs = Array.isArray(change?.theirsLines) ? change.theirsLines.length : 0
  if (!ours && !theirs) return null
  return theirs > 0 && !ours ? MARK_INSERT : !theirs && ours ? MARK_DELETE : MARK_INSERT
}

/**
 * The PARAM_ADD review facts of one conflict, shaped for display, or `null` for every other type
 * (the ask of 2026-12-28: a parameter both branches added is resolvable — the union suggestion —
 * and what the reviewer needs beside it is what each side added and every place the changed
 * method is called).
 *
 * <p>The union code itself is the resolution's suggestion, which the page already renders; what
 * comes from here is the shape's own facts, as the report's writer left them: the enclosing
 * method's name (null when it could not be named, and the call-site scan did not run), whether
 * the base parameter list was inferred from the lines both sides kept, the two additions as
 * declared text, and the call sites with their merged arguments. A missing key is the honest
 * empty — the writer omits `callSites` when the scan found none — never an error.</p>
 *
 * @param {object|null|undefined} conflict one entry of a report file's `conflicts`
 * @returns {null | {
 *   methodName: string|null,
 *   baseInferred: boolean,
 *   oursAdded: string[],
 *   theirsAdded: string[],
 *   callSites: Array<{file: string, line: number|null, ours: string|null,
 *                    theirs: string|null, union: string|null, note: string|null}>
 * }}
 */
export function paramAddView(conflict) {
  if (conflict?.type !== 'PARAM_ADD') return null
  const paramAdd = conflict.paramAdd ?? {}
  return {
    methodName: conflict.method ?? null,
    baseInferred: paramAdd.baseInferred === true,
    oursAdded: Array.isArray(paramAdd.oursAdded) ? paramAdd.oursAdded : [],
    theirsAdded: Array.isArray(paramAdd.theirsAdded) ? paramAdd.theirsAdded : [],
    callSites: (Array.isArray(conflict.callSites) ? conflict.callSites : []).map((site) => ({
      file: site?.file ?? '<unknown>',
      line: typeof site?.line === 'number' ? site.line : null,
      ours: site?.ours ?? null,
      theirs: site?.theirs ?? null,
      union: site?.union ?? null,
      note: site?.note ?? null,
    })),
  }
}