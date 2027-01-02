# Changelog

## [Unreleased]

### Changed

- **2026-12-28 - the module is no longer a separate project: it moved to
  `merge-syntax/java`, the merge-syntax toolbox's compiler-backed add-on.** The
  root-level `merge-java` project and its plans are now part of `merge-syntax`:
  the directory is `merge-syntax/java`, the Maven artifact is
  `merge-syntax-java`, and the review follow-up plan moved to
  `merge-syntax/plan/plan.md`. The Java compiling part is an add-on to the merge
  tooling toolbox for extra certainty and for the cases that need a compiler;
  the compiler-free `merge-syntax` engine and this add-on stay independent
  engines. Consequences that are safe but visible: the artifactId rename
  invalidates this module's build-cache entry (one rebuild expected for it and
  anything downstream); persisted runtime names keep their historical
  `merge-java-` spelling (fixture run prefixes, decision-store folders, git
  author names in samples), so stored decision identities do not change and no
  re-decision is expected.

### Added

- **2027-01-01 - a move map, and a preparation pass that places the other side's change in the moved
  content.** A human declares the moves up front in `.jcodebuddy/merge-moves.json` at the target
  repository's root: a member by its **unique name** (parse-verified: methods and fields counted at
  class-body level, a colliding name fails with the reason, never a guess) or a whole file.
  `MovePreparer` then reads the three trees git will merge - the merge base computed the way git
  computes it, through JGit as a library, never a subprocess - and runs a member-level 3-way: the
  other side's line changes, located in the moved copy by exact window with the drift a move
  refactor allows, applied onto it; a file entry is the old path's diff applied to the new path. An
  entry the trees contradict comes back as data with a reason (ambiguous name, missing path,
  unplaceable change), never a crash. The pass writes `.jcodebuddy/merge-prep.json`; at kickoff
  `MergeFileTool` stamps prepared entries onto the blocks they explain, and
  `DeleteVsKeepConflictResolver` answers `REVIEW` with the prepared removal - the empty side
  verbatim - the destination patch and the move-map provenance, for a reviewer to accept; nothing is
  applied silently, and an unprepared entry leaves the block `MANUAL` naming the reason. The
  stamped facts travel in the report as the conflict's `movePreparation` key (kind, name, from, to,
  status, reason, the other side's change, and the patch), and the review page renders them as a
  "what moved" panel beside the block's answer (2027-01-01: the writer originally dropped the key,
  so the analysis answered from the preparation but the page could show none of it). The block is
  the unit the reviewer decides on, so the kickoff stamps a `moveBlockSummary` beside the single
  entry (declared, prepared, withPatch, and the unplaced entries with the changes the other side
  made inside them): the resolver's explanation is the ONE action plus the ONE trap - "the other
  side changed getNext inside this block and preparation left it behind: apply it at the
  destination by hand after accepting, or refuse" - as a warning on the card, and
  `MovePreparer` carries the change count on an entry whose placement failed so the trap keys on
  the fact instead of on a zero it threw away. The triage then got its own page (2027-01-01): the
  report carries the preparation manifest as a top-level `mergePrep` key (`MergeReportWriter`'s new
  overload, absent when no preparation ran - the honest state), and the review page grew a **moves**
  view as a tree: destination classes as parents, the members that landed there as children, each
  group head carrying its tally (members, unchanged, need attention) and each row a status icon, the
  assurance record ("must not return to <source class>", confirmed by default when prepared) and the
  destination icon (the prepared patch / port by hand / nothing to update), hints on all of them, so
  "of these N moved members which need me" is answered at a glance; a "hide unchanged" filter folds
  the members the other side left alone. Selecting a member opens the regular diff's editor set
  beside the tree - the same three panes and the same controls (renderer, dimming, alignment),
  mounted through the same codeEditor machinery - over the selected member: ours as our side
  carries it, theirs AS IF THEY HAD MADE THE MOVE TOO (their member's text spliced at the
  destination, their intent translated into the moved location), and the merged result (the
  prepared text where preparation placed it, the port target where it did not). Each pane is the
  destination file with everything outside the member's window dimmed and the pane landed on that
  window, and the member-scoped diffs light as the panes' change tints - the diff rewritten to map
  onto the method in its moved location - the manifest carrying the whole-file sources
  once per path per side plus each member's window in each file it is read in (a window travels even
  on an entry whose placement failed, the one whose context the reviewer needs most); a
  `?move=<key>` URL parameter deep-links a member. The prepared text and the write back carry the
  destination's own line endings - the other side's lines arrive re-expressed in ours - so an
  LF-bound tree stays LF and a CRLF one stays CRLF. Defaults follow the
  facts. The decisions export carries them as an additive top-level `moveDecisions` key (schema
  version unchanged, empty stays absent), and `Apply to files` runs the new `MoveApplyTool` after
  the per-file merges: every confirmed prepared-patch entry's prepared destination content is
  spliced over the window re-located in the working tree at apply time, refusals (a window that no
  longer locates, a destination outside the tree) are listed with their reasons and the rest still
  apply. The pass is
  invoked before kickoff with `MovePrepTool <repoRoot> <oursRef> <theirsRef>`, which exits 0 even
  when some entries could not be prepared: a map entry the trees contradict is data, not a failure.
  The one-command wrapper for the recovery flow is
  `bun run merge-syntax/java/scripts/merge-report/merge-prep.js <repoRoot> --theirs <ref>`: the
  undo is the human's step (removed from the tool by decision on 2027-01-01), so the wrapper gates
  on the state that step leaves - it complains and refuses when a merge is still in progress or the
  tree is dirty - then reads the repository's move map, compiles the module, and runs the pass. The
  ref being merged in is required and asked for when nothing can discover it: after the undo git no
  longer remembers it, so the served page prompts for it and retries. Following the move across
  files **automatically** stays recorded as an open improvement: the declaration is the human's.
- **2027-01-02 - a move entry's name is disambiguated by its signature.** A Java class body
  carrying one name twice (an overload, or a field sharing a method's name) is rare but real,
  and preparation answered AMBIGUOUS and guessed nothing. The map entry gains an optional
  `signature` - the parameter list as the source writes it, whitespace ignored, parentheses
  balanced across the lines the list spans - and preparation compares it against every
  declaration the name matches at class-body depth: exactly one match prepares that
  declaration; no match, or no signature, keeps the entry ambiguous with the candidates named
  in the reason, so the map can be completed instead of guessed. The signature rides the
  manifest entry and the apply pass re-locates with it, so the write lands on the declaration
  that was prepared.
- **2027-01-02 - the moves view carries the regular diff's controls, and the incoming change
  is visible even when the name is ambiguous.** The editor set's layout picker (columns / rows /
  grid / diff) and its three toggles moved to a bar above the view, so they are there whether
  or not the set is mounted - an ambiguous entry has no window to focus, and its controls must
  not disappear with it. An ambiguous entry shows the other side's change per candidate
  declaration (each carrying the base's copy and the other side's copy of that declaration, so
  the change is readable even when the name resolves to no single member), each candidate with
  its own copy-agent prompt, and the destination's "leave alone" choice says it does not bring
  the change in instead of claiming there is nothing to update. The export carries a
  `moveChanges` record: one row per member, or per candidate declaration, with both sides'
  member text and the effective decision - the record that outlives the merge page, so a human
  or an agent reads the rows by meaning (old code, new code, where the member landed) and
  decides by hand or through an agent, never by pasting raw lines.
- **2027-01-02 - ambiguous entries are measured, not assumed, and their side's history reads
  as steps.** An ambiguous entry's range count is now the measured sum over its candidates (each
  candidate's base-to-theirs window diff), so "the other side changed nothing inside it" is a
  fact and not a placeholder. Every entry carries `theirsHistory`: the commits on their side,
  between the merge base and their branch, that changed the member - or, for an ambiguous name,
  any declaration the name matches - newest first, each with the per-window line ops it made.
  Merge commits are skipped, so a change appears in the commit that made it and not again in the
  merge that carried it. The page renders one card per commit with the diff of the window that
  commit changed; an empty history is itself the answer - no commit on their side changed it.
  The export's `moveChanges` rows carry the commit subjects beside the two copies of the member.
- **2027-01-02 - a candidate block shows measured facts, not fixed panes.** Each declaration an
  ambiguous name matches now carries our side's copy at the destination and its window beside
  the base's and theirs, with the range count the move made to it. The page renders one pane
  per fact: the incoming change when their side made one, the move's product when our move
  changed the declaration, and - when neither side touched it - a single sentence saying the
  destination carries it verbatim and the confirmation is the whole decision. An unchanged
  member no longer reads as a screen of identical rows and empty notes.
- **2027-01-02 - the triage shows what has something to translate, nothing else.** `needsEyes`
  no longer counts any non-PREPARED status: an entry needs the reviewer iff the other side
  changed something inside it (measured, per candidate included) or a patch waits to be applied.
  An ambiguous name whose candidates were left alone carries no incoming change - it is map
  hygiene, not a merge decision - so quiet entries sink to the bottom, are hidden by default
  behind "hide entries with nothing to translate", and the group heads and tally say how many
  members have nothing to translate beside how many need attention. The view opens on the first
  entry that actually has something to translate; a deep link still opens any entry on demand.
- **2027-01-02 - the diff has a compact reading: the characters that changed, on one gray row.**
  `wordDiff` diffs a line as token segments (words, whitespace, punctuation) and char-diffs each
  change run when it is short enough, so a type name gaining a suffix highlights the suffix and
  not the whole line; `compactOps` pairs a deletion against its addition into one row carrying
  both line numbers and the segments, and runs the diff on trimmed texts because the two sides'
  indentation is the move's artifact, not a change. The toolbar's `compact` toggle (on by
  default) switches between it and the legacy whole-line rows, which stay exactly as they were.
- **2027-01-02 - the reading of a diff is an inventory, not a mood: `dvc0001` - `dvc0005`, a
  gallery, and a per-change icon.** The word reading confused where it should: a restructured
  condition char-diffed into scattered strikethroughs. The rules now decide per change and are
  documented by scenario id in `review/DIFF-MODES.md` and rendered as a gallery from the
  toolbar's `diff rules` button (or `?diffrules`), each scenario in both readings side by side.
  The toolbar's compact toggle is three ways - auto, on, off - auto asks the inventory: one
  line against one line, short sides, few tokens changed, else the line reading. Every change
  carries its own icon at the right end of its ribbon showing the reading it gets and its
  source; clicking overrides that change alone, word - line - back to the inventory.
- **2027-01-02 - the diff reads through the structure and the block where a change resides.**
  The ops carry every unchanged line, so the page reconstructs each side's line list from them
  and scans block structure - braces outside literals and comments - per side. A change run
  heads with the construct it resides in: the innermost block, or, inside a wrapped condition,
  the construct whose parentheses are open at the line; a folded gap names the block the fold
  starts in, so a bare count reads as `inside if (nextPreviewA.expires > ...)`. Documented in
  `review/DIFF-MODES.md` with the next pass's candidates inventoried beside it.
- **2027-01-02 - the classic view reads the change inside its rows, too.** A deletion and its
  addition that are mostly the same line - at least half of the longer side unchanged - mark the
  characters that changed inside the rows: removed characters a harder red on the deletion,
  added ones a harder green on the addition, so the line reading is not two whole lines replaced
  but the change with context. A pair that is not mostly the same marks nothing, and the diff
  runs on trimmed texts with each side's indent plain, as in the word reading. A link can now
  open the page on a reading (`?compact=off`), the way `?diffrules` opens the gallery.
- **2027-01-02 - the commit pane's sides say what they are.** A commit on their side diffs as
  `hash^` against `hash`, which read as the same commit compared to itself; the panes now say
  `their side before <hash>` and `their side after <hash>` - the commit's own change, their
  branch before the commit against their branch at the commit.
- **2027-01-02 - the diff controls moved into the diff components, and the detail view's hunks
  render through them.** The reading control (auto / on / off) now lives in each diff pane's
  head and in each hunk card's head, not in a toolbar far from the rows; the detail view's
  silent-merge hunks render through the same component as the moves view's panes, so they
  carry the control, the per-change icons and the line reading's intra-line markup too - the
  hunk becomes diff ops (`hunkOps` in `changes.js`) and the strip's own row renderer is gone.
  The structural lens stays off on hunks: block structure read off a fragment of a file would
  misname the block the fragment sits in.
- **2027-01-02 - the moves view and the diff components belong to jsxed again.** jsxed scopes its
  file tree, its tabs and its source↔DOM index to the active editing set's `owns` globs, and the
  moves view's files were in no set - so alt-clicking a diff row (or a hunk row, now that hunks
  render through `DiffPane.jsx`) resolved to a file no set owns and led nowhere. A `review-moves`
  set now owns the moves area, the detail set owns `DiffPane.jsx` and `diffControls.js` beside
  the hunks that render through them, and the shell set picks up `MergePrep.jsx`, which no set
  owned either. A regression test asserts every source file the page builds is owned by some
  set, so a new view can no longer arrive uneditable.
- **2027-01-02 - the inventory recognises a wrapped condition that gained one boolean clause.**
  `dvc0006` joins `DIFF_RULES`: one side wraps one logical condition over lines and, joined,
  it is the other side verbatim plus one clause around `&&`, `||`, `!` or a comparison. The
  check is `reWrapClause` in `moves.js` - join each side, word-diff the joined texts, require
  the preserved side to reappear exactly and the extra text to be boolean-operator material -
  and auto reads it first, being the most specific shape. Compact mode then shows the change
  as one row of the joined logical line: the physical breaks are gone, the added clause is the
  highlight, and the preserved condition stays readable around it.
- **2027-01-02 - a condition refactored into named variables and a term the other side added
  to it now merge structurally.** When the line-wise placement window does not locate in the
  moved copy - our side refactored an if-condition into `boolean` variables while the other
  side added a conjunct to the same condition - `MovePreparer` falls to
  `RefactoredConditionMerge`: the conflict is read as one added conjunct, the declaration the
  refactor named the disjunct's atoms after is found, and the term is folded into it (`&&
  !name` when the refactor named the negated clause too, else the term's own text). The
  destination's if lines stay as our side wrote them, and a conflict wider than the shape -
  two disjuncts changed, a change outside the condition, a slot left inline - keeps today's
  line-wise verdict. Pinned by unit tests and by a preparation test on a real three-tree
  repository.
- **2027-01-02 - the compiler-free engine folds an incoming condition term into a refactored
  condition, and the catalog names the case mcc0033.** The new rule
  `REFACTORED_CONDITION_ADDITION` (`src/resolvers/refactored-condition.js`, dispatched before
  the core-token gate) reads the shape where one side named a condition's atoms in boolean
  declarations while the other added one conjunct to the same condition as the base carried it:
  the term folds into the declaration the refactor named the atoms after (`&& !name` when the
  refactor named the negated clause too), the local if lines stay as they were written, and any
  wider conflict keeps the line-wise verdict. The catalog case `mcc0033`
  (`refactored-condition-addition`, java) pins it end to end: fixtures, the expected merged
  text, the gallery card with its strategy purpose and git-failure narrative, the regenerated
  docs site, and the append-only frozen-code row and live-report counts.
- **2027-01-02 - the example catalog supports several tests per case, and the gallery shows
  them.** A case can carry variants: `examples/cases/mccNNNN/<lang>/variants/<slug>/` holds
  the same three inputs and expectation shape beside the language folder's own fixtures, and
  the loader exposes each as its own catalog entry sharing the scenario key, the mcc code and
  the language's contract test file. `mcc0033` is the first case with them: the raw-term
  fold (the added clause names atoms no declaration carries, so the fold carries the term
  itself) and the two-disjuncts boundary (a term added to two disjuncts is wider than the
  rule claims, and stays MANUAL). The gallery gained the display: one tab per language per
  scenario, a labelled card per variant inside it (a `variant` badge, a `data-variant`
  attribute), the snapshot JSON carries the variant fields, and the pins that counted tabs
  per example now count them per scenario-language, beside new pins for the variant cards,
  the variants-share-the-code identity, and the refusal variant's two tags.
- **2027-01-02 - the gallery categorises cases by resolver family, with coloured
  resolution-level icons, a language selector at the menu top, and variant tabs.** The
  outcome grouping (Auto-merged / Suggested merge / Left to a human) is gone: a case's
  automerge ability varies by variant and by language - the same import merge automerges in
  Java and stays manual in Python, where ordering is meaning - so outcome is not a strict
  grouping. The menu groups by RESOLVER FAMILY instead, one row per case in catalog order,
  and every row and section header carries the coloured dot of each resolution level the case
  reaches (`RESOLUTION_LEVELS`, exported from src/docs.js so the review GUI can speak the
  same vocabulary; cards carry their own level icon beside the kind pill). The language
  chooser moved from the floating icon to the menu top, where it narrows the whole gallery -
  rows, icons and tabs - saved in localStorage. The per-case tabs are now the VARIANTS
  ("Java · raw-term fold"); the hash keeps its /<language> segment as the variant's language
  scope, and the variant itself is named by its card's id hash.
- **2027-01-02 - the gallery's language scope is a real choice: no all-languages option,
  an ask dialog when none is chosen, the choice in the address, and a logo per language.**
  The selector's empty value is the not-chosen state, covered by a modal that asks for one
  language (a logo button per language); a pick persists, narrows the gallery, and rewrites
  the address - the shown scenario's `#mccXXXX/<language>` segment, or the bare
  `#<language>` on the intro, which a shared link can now carry and which moves the selector
  on load. Every option and ask button carries the language's glyph (`LANGUAGE_LOGOS`,
  exported), so the collapsed selector shows the chosen language's logo too. Glyphs, not
  images: the page stays self-contained at view time.
- **2027-01-02 - the gallery's language logos are the icon tree's marks, inlined, and the
  language control is a custom dropdown.** The selector is no longer a native select - one
  cannot render an image inside its options or in its collapsed face - but a dropdown button
  whose face and whose list options carry each language's mark from
  `src/icons/language-icons/<lang>.svg`, inlined at build time so the page stays
  self-contained (24 marks: list, ask dialog, and the hidden logos div the collapsed button
  clones from). The glyph map (`LANGUAGE_LOGOS`) stays as the stated fallback for a language
  the tree carries no svg for, and `build-docs.js` reports any such language instead of
  letting one pass in silence; the catalog's eight languages all carry marks today. The ask
  dialog, the hash-carried choice, the saved scope and the narrowing all moved with the
  control (`selectedLanguage` / `setLanguageScope` / `chooseLanguage`), and docs.test pins
  the per-language mark in all three places plus the not-a-native-select face.
- **2027-01-02 - a menu row's corner is one group: the resolution-level dots sit left of the
  mcc code.** The dots rode the row's flex flow beside the title while the code floated alone
  in the bottom-right corner, so the two met pieces read as one space split in two. They now
  share it: a `.menu-meta` group holds the dots and the code at the row's bottom-right, dots
  left of the code, and the row is a plain block with the wrapping title above the corner.
  docs.test pins the corner's order - title, then dots, then code - and the group's own CSS.
- **2027-01-02 - with no language chosen the gallery opens on the introduction with the
  cases disabled, a menu click opens the selection, the selector loses its label, and the
  top item becomes home.** The covering ask dialog is gone: a load with no saved choice and
  no language in the address lands on the introduction, every menu case carries
  `aria-disabled` and its name recedes to the muted grey, and every click on one opens the
  language dropdown instead of the case. The LANGUAGE label above the selector is gone - the
  selection and its name are the label now, larger to take the space the label had - and the
  top-level item is renamed home with an inlined house icon (`HOME_ICON_SVG`); the #intro
  hash grammar is unchanged. docs.test pins the gating, the disabled look, the label-less
  larger selector and the home item.
- **2027-01-02 - the menu is one flat list ordered by case number with a search box, and the
  language is forced by the address alone.** The family grouping heads are gone: the rail is
  ONE flat list in mcc-number order (the right pane's sections follow the same order), with a
  search box above it filtering the rows by title, code or language name (a `data-search` per
  row, an empty-list note when nothing matches). The language choice is no longer saved in
  localStorage - a load without a language in the address ALWAYS forces the selection (cases
  disabled, a click on one opens the dropdown), so a saved browser value can never skip it;
  the hash remains the choice's carrier. docs.test pins the flat order, the search text, and
  the absence of any browser-saved language.
- **2027-01-02 - the address names the variant, and the display tabs are the variants only.**
  The hash grammar gained its third segment: `#mccXXXX/<language>/<variant>` - a row click,
  a tab click (replaceState) and a language pick all write the selected variant's slug, and an
  incoming hash's variant segment picks its tab on load. The display tab row is the case's
  variants and nothing else: a case without variants carries NO tab row - its card sits
  directly under the header, the language scope choosing which panel stands (`data-has-variants`
  on the section drives it) - while mcc0033 keeps its three shape tabs. docs.test pins the
  grammar, the variant writes, the tab count per variant-carrying scenario, and the
  tab-less variant-less sections.
- **2027-01-02 - the search query wins over the language scope, so a case code finds its
  case.** Scoping AND-ed the query down to nothing whenever the case lived in another
  language (searching 33 with Zig scoped matched nothing, because mcc0033 is java): a
  non-empty query now shows every row it matches whatever the scope, and clicking an
  out-of-scope result widens the scope to the case's first language - the way an incoming
  hash widens it - so the pane shows what the click asked for. An empty query keeps the pure
  scope narrowing. docs.test pins both halves.
- **2027-01-02 - the rail keeps unavailable cases visible: disabled, and without their
  dots.** The language scope no longer hides rows: a case the scoped language does not carry
  stays on the rail with `aria-disabled`, its name receded and its level dots hidden (the row's
  `.menu-levels` span hidden), and a click on it does nothing - the rail always shows the
  whole catalog's shape and the scope only disables. Search keeps hiding only the rows it does
  not match, and the widen-on-click for out-of-scope results is gone with the hiding, since an
  unavailable case cannot be opened at all now. docs.test pins the availability test, the
  hidden dots and the dead click.
- **2027-01-02 - the display tabs are named by the shape they study, and the level dots lead
  the tab row.** A variant tab no longer carries its language name - the scope already says the
  language - so the base entry gained a `variantLabel` ("fold by named clause") beside the two
  variant labels, and a tab is the shape name alone. The resolution dots move into the tab row
  as its FIRST item when a case carries variants (`.language-tabs .section-levels`, centred on
  the tabs' height), and stay in the section header when it carries none. docs.test pins the
  three shape names, the absence of any language-prefixed tab label, and the dots-leading-row
  order.
- **2027-01-02 - the outcome palette separates its hues by hue AND lightness, so the dots
  never blur together.** Suggestion sat at #b45309 (orange) beside manual's #b91c1c (red): the
  same lightness, 26 degrees of hue - at dot size the two read as one mark. Suggestion moves to
  blue (#2563eb) and review out of the warm band into a single bright yellow (#eab308, dark ink
  on its pill because white on yellow fails contrast), so the warm band holds one yellow and
  red stays alone in the warm-dark band; auto's green and the unsupported grey stay. The intro
  paragraph names the four dots by their new colours and drops its stale "groups the cases by
  resolver family" claim. docs.test pins the three hexes and the yellow pill's ink.
- **2027-01-02 - the section header drops its top rule and its amber eyebrow: the mcc code is
  the title's first words, in gray.** The 2px ink rule above every section and the
  "MCC0033 · REFACTORED CONDITION" eyebrow are gone; the h2 now opens with a gray
  `.section-code` span carrying the mcc code, and the family label survives only on the
  cards' eyebrows and the byline count. docs.test pins the absent rule, the eyebrow-less
  header, the gray code span and its CSS.
- **2027-01-02 - the dots belong to each tab: one per tab, and no combined row anywhere.** The
  previous turn's combined dot row - at the head of the tab row and in variant-less headers -
  is gone. The menu row keeps the union of every level the scenario reaches, but each specific
  test carries exactly one dot: a variant tab carries the level its own variant decides
  (mcc0033: two suggestion tabs and one manual tab), and each card its one dot beside its
  outcome pill. The `.section-levels` markup and its CSS are gone; `.language-tab
  .level-icon` leads the tab label. docs.test pins one dot per tab with the right hue per
  variant and the absent combined row.
- **2027-01-02 - a click on a disabled case now actually opens the language selection.** The
  row click called setListOpen(true), but the very same click then bubbled to the document's
  click-outside handler, which closed the list again on the spot - the popup never appeared to
  open at all. The row handler now takes the event and stops propagation on that path, so the
  selection stays open until an option is picked, Escape, or a click outside it. docs.test
  pins the propagation stop alongside the open call, and the hamburger test pins the new
  handler signature.
- **2027-01-02 - every click that is not the toggle or an option dismisses the language
  popover.** The document handler treated the whole dropdown container as "inside", so a click
  on the list's own padding - between two options - left it open. Now only the toggle button
  and the option rows are exempt: a click on the padding, on a menu row, or anywhere outside
  closes it. An option pick dismisses first and lands the choice after it, so the pick always
  closes the list even if applying the choice were to throw. docs.test pins both halves.
- **2027-01-02 - the menu row's dots narrow to the chosen language.** The row carried the
  union of every level the scenario reaches in ANY language, so with Java scoped mcc0015
  showed two dots (auto and suggestion) although java is a single auto-merging test. Every
  menu dot now carries the languages that reach it (`data-langs`), and the scope filter hides
  the ones it excludes - java scoped shows mcc0015's auto dot alone, and mcc0033 (java-only
  variants) keeps its two - while no language chosen keeps the whole row disabled and
  dot-less. `.level-icon[hidden]` restates the hidden state against the author display, and
  the intro sentence and the menu comment now say per-language. docs.test pins the filter
  line, the hidden rule and mcc0015's two dots' language sets.
- **2027-01-02 - the language popover matches the selector's face, recedes what the shown
  scenario lacks, and announces a receded pick.** The list rows carry the button face's style
  and size - 18px mark, 15px bold, 11px padding - so the popover reads as a stack of the
  selector's own face. When a scenario is shown, the languages with no case for it recede to
  gray with a desaturated mark, refreshed on open and on every scenario change. Clicking a
  receded option writes a notice under the selector ("No test for mccXXXX in <language>.
  Opening the introduction in <language>."), takes the language as the scope and lands on the
  introduction in it under #<language>. docs.test pins the face match, the receded class and
  CSS, the notice element and text, and the redirect.
- **2027-01-02 - the receded-pick notice is a top-of-screen toast, gone after a few seconds.**
  The sticky panel under the language selector is gone: the notice is now a fixed toast
  centred at the top of the screen (role=status), written by a receded pick and hidden again
  four seconds later, the timer cleared on every pick so a new notice replaces the old one.
  docs.test pins the toast placement, the notice's absence under the selector, and the timer.
- **2027-01-02 - a gray menu row opens a language popover anchored to the row.** With a
  language scoped, clicking a case the scope does not carry used to do nothing; it now opens a
  fixed popover beside the clicked row - below it when the viewport has room, above when it
  does not - carrying the selector's face, gray for the languages that hold no test for that
  case and navigable for the ones that do. A gray pick writes the top toast ("No test for
  mccXXXX in <language>.") without redirecting, since the reader is browsing support; a
  carried pick switches the scope, selects the case in that language and scrolls to its card.
  Escape and a click outside close it, and it and the selector's list are mutually
  exclusive. docs.test pins the anchor, the navigation pick, the gray toast and both closes.
- **2027-01-02 - neither language list scrolls, and the row popover's navigation pick
  stopped swallowing its own case code.** The 320px cap and overflow on the selector list and
  the row popover are gone: eight rows fit the selector's face stack without a scrollbar,
  and a cap hid the first language behind one. The pick handler closed the popover before
  navigating, and closing clears the popover's code, so the navigation ran with an empty
  code: every section hid, the intro hid with it, and no hash was written - the "url stayed
  and the right side went empty" report. The code is captured before the close now, for both
  the navigation and the gray toast. docs.test pins the captured code, both navigations and
  the absent max-height on both lists.
- **2027-01-02 - mcc0033 carries the scenario in all eight languages, measured not assumed.**
  The refactored-condition case had java-only variants for no reason; the other seven now
  carry the same three shapes - the named-clause fold, the raw-term fold, the two-disjuncts
  boundary - in their own spelling: const/bool declarations, and/or, python's if-elif. Every
  verdict is measured from the live resolver: jsharp, spelled like java, folds exactly as
  java does (two SUGGESTION files and the boundary refusal), while the textual rule reads the
  `boolean` keyword and `&&`/`||`/`!` and finds no declaration to fold into elsewhere, so the
  other six languages measure MANUAL - the boundary the rule honestly claims. Seven new
  contract test files mirror java.test.js per language, the metadata carries all eight
  languages, and the live report counts move: suggestion 57 -> 59, manual 57 -> 76, files
  207 -> 228. The resolver header records the structural twin - the AST parsers sit beside
  the rule, and which of the two is suited as the tester is a measured future comparison,
  not an assumption - while the current textual approach stays.
- **2027-01-02 - the catalog now says why mcc0009 is a J#-only telling.** The implements-union
  row looked arbitrary as a single-language case, but the merge is not J#-exclusive: java and
  typescript carry it as mcc0008 (new-container-implements), and the resolver claims the
  literal `implements` keyword in exactly java, jsharp and typescript. JavaScript has no such
  keyword - the rule's own comment says it is deliberately absent - and c# and c3 spell the
  parent list as a colon inheritance, python as base classes, zig has no implements syntax,
  so those five cannot carry this shape. The J# telling keeps its own scenario, the way
  mcc0012 mirrors mcc0011 for grammar fields. The NEW_CONTAINER_UNION purpose in the catalog
  now states the language claim beside the strategy, so the gallery explains the row instead
  of leaving it strange.
- **2027-01-02 - the J# implements telling joined mcc0008, and mcc0033 moved into the
  freed mcc0009 slot.** The jsharp-only scenario was the same merge mcc0008 already told in
  java and typescript, so jsharp joined it as a third language (fixtures moved to
  mcc0008/jsharp, the test to test/mcc0008/jsharp.test.js, the separate scenario removed)
  and refactored-condition-addition took the freed mcc0009 slot: its example and test
  folders renamed, the frozen map updated, every other code untouched - mcc0033 is now the
  empty slot at the end, 32 scenarios and 228 files as before. The catalog export narrowed
  to the one scenario, and the three docs naming it (language coverage, resolver inventory,
  expansion proposal) now say java, typescript and J# carry the union in one case.
- **2027-01-01 - a removal-vs-keep collision gets its own type: `DELETE_VS_KEEP` (handling
  `MANUAL`).** Measured on a real merge the same day: one branch relocated a group of methods to
  another class, the other kept them in place, and the line merge cut the group as a one-sided
  insertion the removing branch had never seen — while the merge base proved the removal. Detection
  keeps naming the block-local posture because detection never holds the base file; the run that
  probes the repository now retypes, after stamping the base evidence and before resolution, any
  one-sided block whose inserted content's identity (its first significant line) the base file
  already carried. `DeleteVsKeepConflictResolver` then states the evidence, carries the move caution
  (keeping the kept side would duplicate logic the removing branch relocated), offers both readings
  as fix paths with no recommended one-click, and is never answered by the ported tiers, whose
  word-level merge would compose the kept side verbatim and stamp it `PASSED`. The identity rule is
  deliberately narrower than the one-sided resolver's any-line guard: mirrored bodies are not proof
  of a removal. The replication fixture and the resolver carry **neutral names only**: no project
  code leaks into either. Following the move across files is recorded the same day as an **open
  improvement, deliberately not implemented**: removed members are likely only moved, but following
  them needs a cross-file script checking the destination for changes and applying them per method,
  without any old state before the move; until then such blocks remain conflicts this module does
  not know how to solve (MANUAL, move caution in the explanation, both readings as fix paths).
- **2027-01-01 - a position collision on one statement gets its own type:
  `STATEMENT_EDIT_SIBLING_INSERT` (handling `AUTO`), the sibling of `ARG_ADD_STATEMENT_INSERT`.**
  Measured on the same real merge the same day: one branch re-pointed a manager call at a different
  module chain (same call, same argument text — the receiver path is the edit), the other kept that
  call and inserted one statement after it before the shared tail. `METHOD_BODY_CHANGE` rules
  rewrites out by contract, `STATEMENT_ADD` needs both sides to be pure additions, and the ported
  `MergeResolve` tier declined (change versus adjacent insertion). `StatementEditSiblingInsertConflictResolver`
  proves the shape without a compiler: the shared tail taken once, the edit side's head exactly one
  line, both versions of the line sharing the same target call (name and argument text, brackets
  matched backwards from the close) with different receivers, every line one complete statement
  under the parse-only gate, and the same independence checks as its sibling (no crossed names, no
  shared call-and-key, nothing stranded after a top-level return). The composition is the edited
  line, the inserted statements, then the tail; the tier defers to the verification gate exactly as
  `ARG_ADD_STATEMENT_INSERT` does, and the resolution carries the IDE-merge credit. The replication
  fixture and the resolver carry **neutral names only**: no project code leaks into either.
- **2027-01-01 - a granularity collision gets its own type: `ARG_ADD_STATEMENT_INSERT` (handling
  `AUTO`), with the IDE-merge credit recorded on the answer.** Measured on a real merge the same
  day: one branch inserted two statements after a map-building call, the other added one entry
  inside the same call, so the line merge cut one hunk mid-statement and every line-level reader
  collided the two — `METHOD_BODY_CHANGE`'s gate could not see the disjointness (the anchor's moved
  close reads as a rewrite), `STATEMENT_ADD` declined (one side's lines are argument fragments, not
  sibling statements), and the ported `MergeResolve` tier composes at line/word granularity only.
  `ArgAddStatementInsertConflictResolver` reads the shape at the granularity it actually has — the
  anchor's tail proof (`);` vs `,` plus the entry lines carrying the call's new close), a
  parse-only reading of the other side's lines as complete statements, and independence checks
  (no crossed names, no shared call-and-key, nothing stranded after a top-level return) — and
  composes the entry edit with the statements after the call's close. The tier follows the
  verification gate and never the resolver's confidence: applied when the gate passes the
  composition, offered for confirmation as a one-click answer when it can only skip a
  mid-statement fragment's inherited imbalance. The replication fixture and the resolver carry
  **neutral names only**: no project code leaks into either. `ConflictResolution`
  gains `resolvedBy` (the credit: `tool` by default, `ide-merge` for this shape, `reviewer` for a
  page-accepted decision); it travels with the answer through the report JSON, the branch history
  store and the decisions export, and the review page shows it beside the resolution's meta line.
- **2026-12-28 - the compiler-free engine answers the same shape: `ONE_SIDED_INSERTION`,
  anchored on a new three-way fixture of this module.** The maintainer's directive of the same
  day: the one-sided insertion mechanism "must be done without compiler and java at all, java
  impl only as additional fixture". The `merge-syntax` engine (tree-sitter, Bun, no JVM) now
  claims the file-level shape as `AUTO / ONE_SIDED_INSERTION`: one branch token- and
  shape-identical to base, the other inserting exactly one complete declaration whose identity
  base does not carry; body fragments, identities base already carries, and a changed untouched
  side decline to `MANUAL`. All eight language adapters are covered by catalog examples, and a
  new fixture of this module — `fixtures/one-side-method-insert`, ours identical to base, theirs
  inserting `canPong` into a one-sided-insertion-shaped file — is the engine's java-anchor case
  (`merge-syntax/src/java-anchor.js`), so the two engines are cross-checked on the same inputs.
  `OneSideAddConflictResolver` stays the review app's block-level mechanism; the fixture is the
  additional evidence, not the answer.
- **2026-12-28 - one-sided insertions resolve structurally: `ONE_SIDE_ADD` (handling `AUTO`), and
  the corpus cases now carry an explanation narrative.** The ask of the same day's
  one-sided-insertion merge, second block: the HEAD side of the block was **empty** — that branch changed no structure
  here — and DEV inserted one complete method (`canPong`) at the same point. Git's line
  merge has no notion of members, so the insertion fused with whatever the other branch touched
  nearby into one marked region; and this module's own residual declined it outright ("both sides
  must have changed something"), landing the block **unclassified**: no answer, no explanation.
  `OneSideAddConflictResolver` reads the shape **structurally, without a compiler**: strip the lines
  the two sides share (prefix and suffix), exactly one remainder may survive — the insertion — and
  that remainder must parse as complete content (whole members in a class body or whole statements
  in a method body). Three guards stand between a fragment and the union: an erroneous node is a
  parse failure in disguise (OpenRewrite recovers a dangling `@Override` into one recovered
  statement — declined), the inserted lines' own braces must balance (the wrapper's closing braces
  complete a signature without its body — declined), and a comment-only insertion is not content.
  The union is the inserting side verbatim. The base-evidence tiering mirrors `STATEMENT_ADD`'s: an
  "inserted" line the base file already carried declines — resurrection in its other clothes, the
  empty side reading as "the other branch removed content this side kept" — base evidence present
  means the proven insertion is **applied** (`AUTO`, `STRUCTURE`), and with no base evidence at all
  it stays a `REVIEW` suggestion. `MergeCaseTool` now stages an optional `base.java` as the case
  repository's stage-1 entry, so a case pins the base-evidence tier end to end: the new corpus case
  `one-side-method-insert` reproduces the real block's synthesized shape and asserts the applied
  union. Every case's `expected.json` also carries a `narrative` — `howGitBreaks`, `howWeSolve`,
  `whyItIsSafe` — the words a later explanation generator will render, enforced by a corpus test: a
  case that drifts without them cannot generate its explanation later.
- **2026-12-28 - sibling statement additions resolve structurally: `STATEMENT_ADD` (handling
  `AUTO`), a parse-only independence proof, and a base-evidence channel on `Conflict`.** When both
  branches added *different* statements at the same spot — the real shape that asked for it:
  sample-repo's `DispatchModule.handlerTable`, where `conf.add("alpha", ...)` and
  `conf.add("beta", ...)` were inserted at one place in a default-style block
  ("99.9% resolvable by choosing order, and most of the time order is not important") —
  `ConflictDetectionService` emits `STATEMENT_ADD` for the region instead of the structural
  residual that asked a human to rediscover that on every occurrence. The resolvability is proven
  **structurally, without a compiler**: line arithmetic first (shared prefix taken once, each
  side's remainder non-empty and disjoint, every base line kept when the base is known), then a
  parse-only reading through `JavaParse` — every added line exactly one complete statement (a
  fragment declines; the corpus case `override-vs-method-insert` pinned what unioning
  fragments does), the two sides introduce no shared name and neither reads a name the other
  introduces, and no call name pairs with a shared string literal (`DESIGN_NEVER_AUTO_RESOLVED.md`
  § 5.2's `conf.add("k", a)` against `conf.add("k", b)`). The union itself stays safe: a top-level
  return on branch 1 strands branch 2's remainder (unreachable — declined), and the same assignment
  target on both sides is one assignment in two versions (declined) — which is how the measured
  generated Dagger blocks of the same merge (two versions of one return, one of one assignment)
  left this type for the structural residual instead of an applied union that would not compile.
  The history the lines cannot show is
  decided by git, not by a compiler: `MergeFileTool` stamps the base file's lines (the diff3 base
  section, or mid-merge the index's stage-1 entry) onto every detected conflict
  (`Conflict.withBaseEvidence`, outside `equals`/`hashCode` like the PARAM_ADD facts), and
  `StatementAddConflictResolver` tiers on it — an "added" line the base file already carried
  declines (the union would resurrect a removal), base evidence present means the proven union is
  **applied** (`AUTO`, `STRUCTURE`), and with no base evidence at all the same proven union stays a
  `REVIEW` suggestion: the proof is of the lines, not of their history. The boundary crossing is
  recorded with its limits in `DESIGN_NEVER_AUTO_RESOLVED.md`'s 2026-12-28 revisit section — what
  the proof rests on, what it still cannot prove (type-level interaction; receiver order is the
  shape's accepted assumption), and what declines. With a base, `METHOD_BODY_CHANGE` still owns
  disjoint body edits (its gate requires a non-empty base statement set); this type fills the
  base-unknown gap and defers whenever another detector recognised the block, so one region never
  carries two additive answers.
- **2026-12-28 - parameter-addition conflicts are resolvable: `PARAM_ADD`, its union resolver,
  and the call-site list found by name without a classpath.** When both branches insert parameters
  into the same signature — the real shape that asked for it: sample-repo's
  `DispatchModule.contribute`, one parameter added before the shared one and one after, in a
  default-style block carrying no base section — `ConflictDetectionService` emits `PARAM_ADD`
  (handling `REVIEW`) for the region and suppresses the TYPE_CHANGE misreading and the structural
  residual that otherwise bury it. `ParamAddConflictResolver` reads each side's entries through
  the parse-only OpenRewrite path (`JavaParse`), infers the base from the lines both sides kept
  when no base section exists (the resolution carries a warning saying so), refuses name
  collisions, removals and rewrites, and renders the union — each side's insertion at its own
  position, ours first at a shared anchor, commas and closer rebuilt, the fragment's own trailing
  shape kept — as a REVIEW resolution the suggestion channel carries. A review-tool enrichment
  pass then names the enclosing method from the ours-side source (matched per side: the parsed
  source carries one side's names, not the union's), finds every caller of it in the HEAD and
  MERGE_HEAD trees (`ParamAddCallSites`: by name, a textual declaration filter, balanced-paren
  argument extraction, an LST invocation-count confirmation), and merges each call's arguments by
  the signature's own rule — an inserted argument that names none of the new parameters is a
  rewrite and goes to review by hand. Phase one is the LIST: the facts ride on the conflict
  (`method`, `paramAdd`, `callSites` report keys) and the review page shows them beside the union
  suggestion (`paramAddView` in classes.js, the action row's PARAM_ADD panel with the call-site
  table); the combined signature+call-site patching UI is the next pass.
- **2026-12-28 - folder sets with a handling each: `merge-config.json`, and the guarded
  regeneration step.** The repository's root `merge-config.json` declares folder sets — `{ "<name>": {
  "handling": "rebuild"|"compare-only", "prefixes": [...], "regenerate": "<command>" } }` — and the
  review reads it: `rebuild` sets mark files generated (the day's earlier entry), `compare-only` sets
  mark files visible-for-review-but-never-merged (`compareOnly` per-file key, `compareOnlyFiles`
  summary count, an amber row badge, Apply skips them: "it stays for review, update it by hand"). One
  prefix belongs to one set — a claim twice is a config error, never an order-dependent handling; the
  ad-hoc `--generated` flag joins the config's rebuild prefixes. **`MergeRegenerateTool`** runs a
  rebuild set's command AFTER the other conflicts are resolved — it refuses while any conflicted path
  outside the declared sets is unresolved (the index is the question), then reports the files added,
  changed and removed by the repository's one content hash (WyHash64, CRLF-normalised — a run that
  only renormalised endings is not a change), and a failed command is reported with the diff it left.
  The apply outcome names the config's regenerate command beside the rebuild list, and the summary's
  **`generated differ`** chip counts generated files whose latest-generated (ours) and incoming
  (theirs) sides differ — the generator-drift signal the maintainer asked to keep visible.
- **2026-12-28 - generated files are rebuilt instead of merged: a repeatable `--generated <dir>`
  prefix.** `MergeReviewTool --generated` (and the same-named `serve.js` flag, passed through to the
  tool) marks every examined file under a named repository-relative prefix as generated: the report's
  per-file `generated` key, the summary's `generatedFiles` count, and a CLI summary line. **No default** —
  nothing is marked until a prefix is named (the maintainer's choice, 2026-12-28) — and matching is
  path-prefix, never a glob dialect. The Java facts do not change (conflicts, resolutions, the guard, the
  exit code); the display does: the page's row for a generated file carries a `generated` badge instead of
  the change-class badges, the summary gains a `generated` chip and a rebuild list of the marked paths, and
  their blocks leave the needs-a-human tally (`displayTally`, classes.js). `POST /api/apply` **skips**
  decided generated files and answers with a top-level `rebuild` list the outcome bar shows — generated
  output is regenerated from its inputs, so writing the merge result into it would be work thrown away.
  The measurement that asked for it: a real mid-merge run (sample-repo, 2026-12-28) carried 35 generated
  files among its 67 conflicted ones, holding 33 of its 36 MANUAL blocks.
- **2026-12-27 - the served review page applies the decisions: an "Apply to files" button and
  `POST /api/apply`.** The export bar (served pages only) posts the SAME decisions document to
  `serve.js`, which runs one `MergeFileTool --decisions … --apply` per decided file — the command
  the standalone flow prints — and answers with a per-file outcome the bar shows; blocks nobody
  decided keep their markers. The repository root is chosen by which candidate actually carries the
  decided files — the folder the last analysis ran on first, then the payload's `repoPath`, then
  `--repo` — because the payload's root is where the page was BUILT from (jcodebuddy itself when no
  `--repo-label` said otherwise), not necessarily the repository under review: a first version
  trusted it first and every decided file "did not exist" (observed 2026-12-27). Two hardening
  fixes came with it, both from a
  real 500: `serve.js` regenerates `target/cp.txt` when it is missing or older than either POM (a
  file written before wyhash joined the POM left the spawned JVM one `NoClassDefFoundError`
  short), and a JVM crash — a wrong-JDK `LinkageError`, say — is now reported as the failure it
  is instead of riding exit code 1's "a human is needed" reading; `record()` runs
  `DecisionRecorder` on the full dependency classpath rather than `target/classes` alone.
- **2026-12-26 - report schema v2 binds resolutions to conflicts explicitly; completion is no longer guessed from kind names.**
  `MergeReport.ResolutionBinding` records the conflict index and conflict signature each resolution answers, so tiered
  resolution may leave a `resolutions` list shorter than `conflicts` without the page pairing by position. Those fields
  are serialized in report schema v2; a schema-v1 report stays viewable but cannot export a decision until it is
  regenerated. `MergeReport.needsAttention()` now uses the marker-file runner's actual block outcomes when present and
  otherwise classifies every `ResolutionKind`: suggestions, unapplied replays and inapplicable automatic claims are
  pending work. `MergeBatch.Summary` carries `suggestionResolutions`, `unappliedReplays` and `attentionFiles`, and the
  workflow, review tool and file report all use the same completion answer. `MergeReviewTool` now exits non-zero when
  a conflicted path was skipped. `ConflictSignature` and fixture identifiers use WyHash64 with version-2 filenames
  and decision records carry `signatureVersion`; **hashes invalidated - existing SHA-keyed decisions must be
  re-decided** and are reported as stale by the loader.
- **2026-12-26 - the auto-merge guard: git's own merge is the oracle, and a failed check refuses
  the write.** `AutoMergeGuard` verifies in pure text and line space that every line git merged
  silently survives the tooling verbatim: the marker spans cover exactly the marker lines, both
  sources' segments between the splices equal git's, and the resolved text's segments equal
  git's. A side's line count mirrors the parser's `splitSide` — a side ending with a blank line
  counts it — the corpus case `override-vs-method-insert` caught the miscount, and a
  test pins the shape. `MergeFileTool` refuses to write on a failed guard, the report carries the
  violations per file and in the summary, the batch exit code becomes 2, and the review page shows
  the verdict beside the file's class badges. `MergeCaseCorpusTest` is the standing
  false-positive gate.
- **2026-12-26 - the review page classes every change: trivial / tool-resolved / still conflict.**
  `review/src/classes.js` holds the rules (pure, headless-tested): the file list's rows carry
  per-class count badges, and the merge view marks every change region with a coloured icon in the
  gutter beside the line numbers — on EVERY line of it (the day's sixth report: the tint is rather
  thin, so per-line icons make the region noticeable) — the ask of the day's second report ("the underline was too
  aggressive and noisy") moved the marker off the lines onto a gutter column. The glyphs are pane-aware (the day's third
  report: the arrows are the result editor's, and the day's fifth report turned them directional —
  ← in from theirs, → from ours): the result pane keeps ← where the merge brought lines in and →
  where lines ours carried are gone, while ours and theirs carry +/− for the simple
  insertion or deletion instead — and only where the pane carries the lines: a side whose block is
  empty for the change did not contribute and gets no icon there (fourth report), the blank block
  reading through its tint alone — and the class dots (purple tool-resolved, red still-conflict)
  stay ● in every pane; both renderers read one marker (the DOM span plus CSS, the canvas `toCanvas`
  from the same palette), and a selection move rebuilds the marks in place through the tints'
  one-transaction effect shape.

### Changed

- **2026-12-27 - a report without the v2 bindings pairs resolutions to conflicts by signature.**
  `conflictForResolution` refused everything a report predating the `conflictIndex`/`conflictSignature`
  fields carried — "Apply all resolved" counted 0 and clicking did nothing on a real 12-25 report —
  even though the resolution's own signature, computed from both sides' code, matched the conflict's
  exactly. Such a report now pairs by signature equality, the one proof a positionless report
  carries; array position remains never a proof, and v2 bindings still require index and signature
  to agree.
- **2026-10-11 - the doc-injection mirror is deleted: the package checks the examples and a Bun checker asks
  it about markers; the Java test keeps only the registry checks.** `ResolverDocsTest` carried its own marker
  parse, region extraction, fence handling and a byte comparison of every rendered block - a second
  implementation of `@hrg/inject-examples`, the reference implementation of section searching. All of that is
  gone. Drift is `npm run check:examples` (the plan's EXAMPLES gate), made by the reference itself; the page
  policy is `bun scripts/check-resolver-docs.js` (`npm run check:resolver-docs`), which imports the reference's
  own `parseMarker`/`findMarkers`/`fenceRanges`/`regionDirective` instead of a regex — the deleted Java regex
  was fence-blind, accepted a scheme-like target the reference rejects, and refused the empty `#` fragment the
  reference reads as a whole-file marker. The Java test now holds the three checks that need the resolver
  registry: folders against `ConflictResolvers.defaultResolvers()`, the index rows with their declared analysis
  levels, and a page naming its resolver and conflict type. Relative links stay with the repository's LINKS
  gate. merge-java: 936 tests green; the checker: 12 pages, 89 markers, 0 problems.
- **2026-10-03 - the review page can record a decision, and a command replays it.** Plan step 4.3: per
  resolution the page offers a fix-path choice, an editable result and Accept, then exports what was accepted
  as `decisions.json`; `DecisionRecorder` records each one into `BranchConflictStore` as a sticky replay, so
  the next merge answers that conflict with it. The page writes nothing itself - it is opened from `file://`
  - and the recorder verifies the signature the page showed against the conflict it builds, refusing a
  mismatch rather than recording a decision against the wrong conflict. `--history` is the BRANCH directory
  (`<historyRoot>/decisions/`), which is what `MergeConflictResolver` is given; the command prints the
  absolute path it used because passing the parent fails silently.
- **2026-10-03 - the review display is a jsx6 page, and the vanilla `scripts/merge-report/render.js`
  it replaced is deleted.** DEC-027's 2026-10-01 amendment sends a per-item review workflow to jsx6, so
  the page lives in `review/` with a build of its own (`src_build/`), renders the three sides beside the
  resolved code, and emits one self-contained HTML file that opens from `file://`; `MergeReportWriter`
  gained the `sides` field it needed. Tests on both sides of the split hold it:
  `review/src_build/build.test.js` (Bun, run from that directory) and `MergeReportWriterTest` (JVM).

- **`requiresTypeContext()` now means "a classpath is a hard requirement *for this
  resolver*", and `TypeChangeConflictResolver` no longer declares it.** The entry below
  said the type-change resolver refuses to run without a context; that was true for one
  revision and is superseded here — changelog entries are appended, never edited.

  The rule is in two strengths, because a blanket requirement and a blanket silence are
  both wrong:
  - **`true` — cannot degrade.** `OverloadAddConflictResolver`: comparing resolved
    parameter types has no weaker form. A resolver set containing it is refused at
    construction, the message now names both the diagnostic name and the **class** so the
    caller knows what to remove, and the remedy is to supply a context or remove it by
    hand.
  - **`false` — degrades visibly.** `TypeChangeConflictResolver`: without a context it
    still decides the JLS 5.1.2 primitive conversions and the common JDK hierarchies from
    a built-in best-effort table (`ArrayList → List → Collection → Iterable`,
    `HashMap → Map`, the wrapper types into `Number`/`Comparable`/`Object`), and every
    resolution it reaches that way carries a warning saying the declared types were not
    checked against compiled types. With a context it resolves, and a type it cannot
    resolve — a project type missing from the caller's classpath arrives as
    `JavaType.Unknown` — escalates with its own warning instead of falling back to
    matching simple names.

- **Resolutions can carry warnings.** `ConflictResolution.Builder.warning(String)` /
  `getWarnings()` / `hasWarnings()`, written to the report JSON as a `warnings` array
  beside the explanation. They describe *how* the decision was reached rather than what
  was decided, which is why they are separate: a degraded or unresolved comparison reads
  exactly as confidently as a resolved one in the explanation alone.

- The fallback table is written to the invariant the removed table broke: every chain
  contains only true relations, and a type with two unrelated supertypes gets two chains
  (`Integer → Number → Object` and `Integer → Comparable → Object`, since `Number` is not
  a `Comparable`). A partial table can only add decisions; a wrong chain removes safety.

### Added

- **`TypeChangeConflictResolver` classifies widening by resolution.** The
  hand-written `WIDENING_CHAINS` list of JDK type names is gone. A pair of
  reference types is now decided by resolving both declarations against the type
  context and asking javac whether the narrower type is assignable to the wider
  one; a pair involving a primitive keeps the JLS 5.1.2 conversion lattice, which
  is the language's own rule and the only table left. Three consequences worth
  naming:
  - a supertype the list never carried is now **answered instead of escalated** —
    `TreeSet` was listed against `AbstractSet`/`Set`/`Collection`/`Iterable`, so
    `NavigableSet` and `SortedSet`, the interfaces it actually implements, were
    absent, and a `TreeSet`/`NavigableSet` pair went to a reviewer for no reason;
  - the boxed-type entries were **wrong**, not merely coarse: the list read the
    primitive lattice across the wrapper classes, so `widens("Long", "Integer")`
    was `true` where javac rejects `Long x = anInteger`, because the two are
    siblings under `Number`. That pair escalates now, and a commit that would have
    auto-adopted the `Long` declaration no longer does;
  - the resolver now declares `requiresTypeContext()`, so a run with no type
    context is refused at construction with its name in the message rather than
    resolved by a weaker rule. A direct caller gets a manual resolution carrying
    the reason.
  The stale note at the end of the WS2 step 2 entry below — that the hardcoded
  `WIDENING_CHAINS` table and Phase 13 are what remain open — is corrected by this
  entry as far as that table is concerned; Phase 13 is still open.

### Added

- **Resolver reference documentation** (`docs/resolvers/`) — one folder per
  registered resolver with a README detailing its decision logic, and every
  example **included verbatim from test material** through the published
  `@hrg/inject-examples` package, which the root npm scripts drive with `npx`
  (`npm run inject:examples` / `npm run check:examples`). An injection
  marker is a single line that is nothing but a self-labelled link to its
  source, optionally with a `#region:name` fragment: the canonical
  per-type samples in `ConflictFixtures` (now named `//#region` blocks), the
  marked test methods that validate each behaviour, and the whole-file
  three-way fixtures. `ResolverDocsTest` makes drift a build failure: folders
  and registry must match in both directions, every include must resolve under
  `src/test/`, every rendered block must equal its source, fenced blocks in
  resolver READMEs must be include blocks (no hand-written examples), and
  every relative link must resolve. New examples enter the docs only by first
  entering the tests — e.g. the partly-overlapping method-body edit
  (`reportsOverlappingButDifferentEdits`) added for the method-body page.
- **`MergeFileTool`** — the marker-file entry point: give it a path to a file
  carrying git conflict markers and it resolves every block it safely can
  (single automatic answer, gate passed, resolution covers the whole block) and
  prepares everything that remains as a **private fixture workspace** under
  `${java.io.tmpdir}` — `.gitignore *`, the original file, whole-file three-way
  reconstructions, per-case slices and manifests, plus a bundled `AGENTS.md`
  that binds any LLM agent to the anonymize → build → re-verify loop. Only the
  anonymized fixture may ever enter this repository; `MergeFileTool.reverify`
  closes the loop by running a candidate resolver against the *original* case
  through the same verification gate. Dry by default, CI-shaped exit codes,
  diff3 bases and the git index stage-1 base honoured, never fabricated. With
  `ConflictMarkerParser` (merge + diff3 markers, loud on corrupt blocks),
  `ConflictFixtureWriter`, `RepositoryProbe` (branch + staged base through
  JGit) and `FixtureAgentInstructions`. Documented in
  `docs/CONFLICT_FILE_TOOL.md`.
- **Conflict composition** (`Region`, `MergeReport.getIndependentlyApplicable()`).
  A file that is mostly mechanical used to be reported as wholly manual, because
  any unrecognised change replaced the recognised conflicts rather than joining
  them. Detection now emits the residual structural conflict *alongside* the
  others, and each conflict carries the base lines it covers so the safe subset
  can be applied on its own. `summarize()` distinguishes *automatic* from
  *applicable* so a caller cannot apply something a manual conflict overlaps.
- **Verification gate** (`ResolutionVerifier`). Nothing is applied as automatic
  without passing a structural check. A failure downgrades the resolution to
  review and carries the reason as a fix path; a verifier can never promote. The
  scope is documented rather than implied: fragments whose delimiter balance is
  undefined are *skipped*, not failed, so the gate does not train callers to
  ignore it.
- **`DeclarationScanner`** — a formatting-tolerant declaration view. Previously a
  comment between two declarations, or an opening brace on the following line,
  made a conflict *vanish* rather than mis-classify, which is the worst failure
  mode a merge tool can have.
- **History trust**: schema version on every decision file, load diagnostics for
  skipped entries, `prune`/`pruneStale`/`oldestDecisionAt`, and property tests
  proving the conflict signature neither collides for distinct disagreements nor
  changes under reformatting.
- **`MergeWorkflow`** — the original goal, end to end, through JGit: discover the
  branch and merge base, read all three versions from the object database, apply
  the independently applicable resolutions to the working tree, and report what is
  left. Dry by default; writes only when asked; no staging or committing.
- **`MergeReportWriter` + `scripts/merge-report/render.js`** — the report split
  this repository prescribes: Java writes the facts as JSON, a Bun script renders
  one self-contained HTML file with framework-free vanilla JS, no network and no
  verified-missing links. Exercised end to end by a test that runs Bun.
- **`MergeBatch`** — many files in one pass, with aggregate counts, a dry run, the
  list of files needing attention, and `exitCode()` for CI.
- **`DESIGN_NEVER_AUTO_RESOLVED.md`** — why structural, API and overlapping-body
  conflicts are never auto-resolved, with worked examples and the enforcement map.
- **`IMPROVEMENTS_DELIVERED.md`** — what the improvement proposal produced.

### Changed

- **"base" is now defined explicitly as the last-synced upstream state**, not Git's
  merge base. The two are different reference points: a merge base is *derived* from
  the commit graph and a rebase silently changes it, whereas the last-synced point is
  *recorded* as a fact about the branch. `LastSyncMarker` records it per branch
  alongside the decision history, `MergeWorkflow` resolves against it and reports which
  reference it used, and it falls back to the common ancestor only on a branch that has
  never synced. See `docs/WHAT_IS_BASE.md`. Passing a stale base makes the upstream look
  as though it re-added everything already merged, and the branch look as though it
  deleted it - conflicts that do not exist, which is the failure this module exists to
  remove.
- **Upgraded OpenRewrite 8.40.1 → 8.90.4 and the parser `rewrite-java-21` →
  `rewrite-java-25`**, so this module builds and runs at the parent's Java 25 level
  instead of needing a release-21 override. `rewrite-java-25` was published in
  8.61.3; the Java 21 ceiling was a property of the old pin, not of OpenRewrite. No
  source change was needed - the API this module uses is unchanged - and the
  unchanged 573-test suite passes on JDK 25.
- **`MergeConflictResolver.create()` is in-memory and instance-scoped.** No branch
  was named, so there is no history it could legitimately read or write; it cannot
  be influenced by an earlier run, and one resolver's decisions cannot reach
  another's verification gate.
- **Automatic resolutions are no longer recorded in history.** They are
  deterministic, so the resolver reproduces them - and recording them would let a
  resolution skip the verification gate on every run after the first.
- **`Conflict` and `ConflictResolution` carry a `Region`**, so a report can prove
  which changes are independent.
- **Overload detection is keyed on `name(parameters)`**, not on the name, because
  adding an overload deliberately reuses the method name.
- **Structural detection checks for removed members as well as added ones.** A
  deletion is the more dangerous half: a branch that removes a method while another
  keeps calling it produces code that compiles nowhere.
- **`widens` consults every supertype chain**, not the first one mentioning both
  types, and now knows the common JDK collection and functional supertypes.
- **Merge-base discovery uses a revision walk**, not a three-way merge: "these tips
  conflict" and "I could not find the base" are different answers, and only the
  second should skip a file.

### Fixed

- **A conflict could disappear entirely.** When both branches added a *different*
  statement to the same method body, detection reported nothing: every base line
  still appeared in both branches, so the line-level residual check saw no
  divergence, and no detector named the case either. This is worse than a
  mis-classification - the change does not move to a review pile, it vanishes, and
  the merge looks clean. Two causes were fixed together: the structural detector
  now compares changed *content* as well as disappeared *lines* (reporting
  competing edits when neither change contains the other), and a recognised
  conflict only accounts for the divergence if it can actually be resolved, so a
  `REVIEW` conflict can no longer make a file look resolved. Guarded by
  `StructuralResidualTest`.
- A test no longer leaves decision files in the repository tree.
- `summarize()` reports "no conflicts detected" only when there is genuinely
  nothing to report, rather than whenever the conflict list is empty.
- **2026-10-07 — a residual `STRUCTURAL_CHANGE` no longer vetoes a block it is subsumed by.**
  Plan step 4.5. Detection emits the residual *alongside* the recognised conflicts on purpose — a
  residual that replaced them once lost a mechanical import addition — but the application rule
  needs one resolution to claim the block, so a block whose only real change was a decided
  widening came out `LEFT_MANUAL` while its own report said `[TYPE_CHANGE/AUTO] 'Widget' is a
  widening of 'Gadget'`. A subsumed residual is now dropped from the block's **decision** and stays
  in the report, so the resolutions that remain decide it. Two shapes, each on the strongest
  evidence the run has: **with a base side** (`diff3`/`zdiff3`) the residual is subsumed when
  another conflict's region covers the span of base lines neither branch kept; **without one** —
  git's default `merge` style writes no base, so every claim the residual makes is relative to a
  base this run does not have — it is subsumed only by a single `AUTO` conflict whose code accounts
  for the whole block. A residual that reaches a line no other conflict places keeps its veto, and
  so does one whose only sibling is a review or a partial answer. `MergeFileTool.residualSubsumed`
  holds the rule, and both halves are pinned by `MergeFileToolTest` — the subsumed block applies
  and the applied code compiles, the unexplained one stays marked. The expectation step 4.1 pinned
  (`classpathDecidesProjectTypes`: the block is left "regardless of the classpath") is updated,
  because changing exactly that is what this step is.
- **2026-10-07 — every resolution now records the evidence it rests on, and stronger evidence outranks a
  weaker objection.** Plan step 4.6, decision
  [DEC-045](../../doc-hipster-entity/architecture/decisions/DEC-045.md). A block can be claimed by several conflicts
  at once and the application rule treated every claim alike, so a claim that read one line of text could veto an
  answer that had parsed the project's types. `AnalysisLevel` is the ordered scale that makes the two comparable —
  `TEXT_LOCAL` → `TEXT_FILE` → `STRUCTURE` → `PLATFORM_TYPES` → `PROJECT_TYPES`, ordered by what the answer was
  checked against — declared as a maximum on each resolver (`ConflictResolver.maxAnalysisLevel()`, all ten
  declare it now) and recorded on each resolution, because the same resolver is weaker without a classpath:
  `TypeChangeConflictResolver` and `OverloadAddConflictResolver` record `PLATFORM_TYPES` when no project
  classpath was supplied and `PROJECT_TYPES` when one was, and `TypeContext.hasProjectEntries()` — derived from
  the entries themselves, so every factory keeps its meaning — is the fact that separates them.
  `MergeFileTool.outranking` then applies an `AUTO` claim that covers the block and strictly outranks every other
  claim, but only where it *accounts for* what each claim was protecting: by covering that claim's region, or by
  keeping every line of both its sides. A `DEFERRED` claim is never outranked, and the level never promotes a
  `REVIEW` or `MANUAL` answer into application, so `DESIGN_NEVER_AUTO_RESOLVED.md` is untouched. One bug was
  found and fixed on the way, and it is load-bearing: the rule first read the regions the report *stamps* onto
  every conflict of a block, which makes all claims share one region and turned the protection into a formality —
  `unexplainedResidualStillVetoes` failed, the block applied, and `retries = 7` would have been dropped. It reads
  the detector's pre-stamp regions now. The report gained an `analysisLevel` key per resolution, and
  `AnalysisLevelTest` (6 tests) plus two new `MergeFileToolTest` tests hold both halves. Stated honestly: with the
  current resolver set the rule is nearly inert, because the type-level resolvers seldom share a block with a
  claim they fully account for — the payoff needs the structure-level resolver that is still to come, and step
  4.6 records that as outstanding.
- **2026-10-07 — the payoff resolver: `MEMBER_ADD`, two branches adding a distinct member in the same place.**
  Plan step 4.6 continued. Two branches appending a method beside the one the base declared produce adjacent
  insertions, which is a conflict to a line-based tool and nothing of the sort to a reader; the block came out
  `LEFT_MANUAL` with the structural residual as its *only* claim, so there was no stronger answer for the
  evidence scale to arbitrate in — which is why the scale alone changed nothing.
  `ConflictDetectionService.detectMemberAddConflicts` now recognises the shape and `MemberAddConflictResolver`
  answers `KEEP_BOTH` at `AnalysisLevel.STRUCTURE`: nothing collides, each call site binds to the member it
  names, and a text-level claim has no business outranking that. Detection requires a **base side** and no
  removal on either side, so "both branches added it" is never confused with "one branch added it and the other
  deliberately deleted it" — the distinction the import resolver draws, for the same reason — and a shared
  signature is refused, because only one member can exist. **A defect fell out of this and is fixed: `KEEP_BOTH`
  was implemented as concatenation, and both sides carry the members the base already declared, so keeping both
  repeated them.** Measured: the merged class declared `audit()` twice and javac rejected it, and the same
  `branch1Code + "\n" + branch2Code` in `OverloadAddConflictResolver` declared `process()` twice on the
  canonical overload sample. Both now build the union through `SideUnion`, which takes the longest shared prefix
  once, appends only the remainders, and verifies structurally that no member appears twice — refusing the block
  when that cannot be proved, because a "keep both" that emits code the compiler rejects is worse than a block
  left for a human. New: `MEMBER_ADD` (declared handling `AUTO`), the resolver, its
  `docs/resolvers/member-add-conflict-resolver/` page with fixture-backed examples, `SideUnion`, a
  `ConflictFixtures` sample, and an end-to-end test asserting the shared member appears **once** and the merged
  class compiles. The `docs/resolvers/README.md` index gained each resolver's declared evidence level, and
  `ResolverDocsTest` now fails if a resolver's row omits it.
- **2026-10-07 — `MEMBER_ADD` reaches the shape a real merge actually produces, and covers fields.** Plan step
  4.6, second pass, and it began by finding the first pass short: measured on a `diff3` hunk whose base section is
  present but **empty** — two adjacent additions, the ordinary case — the block came out `LEFT_MANUAL`, because
  detection required a non-blank base and a pure insertion has none. A blank base means two different things and
  only the marker parser knows which: **present and empty** says the base had no lines there, so both sides
  inserted, while **no base section at all** says the base is unknown, where an addition cannot be told from a
  deletion. `ConflictDetectionService.detect(...)` gained an overload carrying that fact and `MergeFileTool`
  passes `block.hasBase()`; the four-argument detector overload keeps the conservative reading, so a caller who
  cannot tell the two apart is never assumed to know. With that, the ordinary insertion applies — and the
  text-level `API_INCOMPATIBILITY` objection is outranked, which is the evidence scale doing what it exists for.
  **Fields are members too**: `DeclarationScanner.membersOf` sees methods and fields, with two guards against
  reading a statement as one, because "keeping both" two locals would concatenate two competing bodies and call
  it a member addition — a fragment that declares a method or a type establishes the member level by depth, and a
  bare insertion without one is read from its *modifier*, since a local variable cannot be declared `private`. A
  package-private field in a bare insertion is declined rather than guessed. Parameter spelling is deliberately
  left alone: additions whose method names match are declined here so `OverloadAddConflictResolver` answers them
  from resolved types — verified rather than assumed, because `process(List<String>)` against
  `process(java.util.List<java.lang.String>)` resolves through that resolver to one signature and is refused as a
  collision instead of kept twice. Finally, the `analysisLevel` key the report already wrote is **now rendered**
  by the review page, with the wording owned by the page (DEC-027) — built from a real report and checked, so
  `evidence: resolved platform types` and `evidence: the block's own lines` appear beside the resolutions they
  describe.

### Earlier in this cycle

- **Resolver extension pattern.** `AbstractConflictResolver` reduces a new
  resolver to three overrides (`supportedType`, `doResolve`, `describeOptions`);
  `ConflictResolvers` is the single registration point. See
  `ADDING_A_RESOLVER.md`, and `ResolverExtensionTest`, which executes the
  documented pattern so the guide cannot drift from the code.
- **`MergeUtil`** — a convenience facade over `MergeConflictResolver`. It is an
  ordinary library class, not a Maven plugin, build extension or CLI. Replaces
  the misleadingly named `MergePlugin`.
- **Per-branch decision history** with real persistence.
  `BranchConflictStore` writes one JSON file per decision under
  `.jcodebuddy/merge-history/<branch>/decisions/`.
- **Sticky replay.** A recorded decision is replayed when the incoming conflict
  has the same `ConflictSignature`; replayed results are marked
  `ResolutionKind.DEFERRED` / `ResolutionStrategy.STICKY_REPLAY`.
- **`ConflictSignature`** — formatting-insensitive conflict identity.
- **`FixPath`** gained `recommended`, `impact` and a builder.
- **Four further resolvers** so every conflict type is handled:
  `CommentAddConflictResolver`, `ConstantAddConflictResolver`,
  `MethodBodyChangeConflictResolver`, `ApiIncompatibilityConflictResolver`.
- **`ConflictType` declares a `Handling` policy** (`AUTO`, `REVIEW`, `STICKY`,
  `MANUAL`) driving both the resolution kind and whether decisions are remembered.

### Fixed (earlier in this cycle)

- **Import conflict detection reported two *different* additions.** It previously
  required both branches to add the *same* import, so the motivating case - two
  branches adding different imports to the same neighbourhood - fell through to a
  structural conflict. This was the most important fix in the module.
- `TypeChangeConflictResolver.widens(wider, narrower)` returned the opposite of its
  contract, so a narrowing type could be adopted automatically.
- The overload declaration regex let the method-name group swallow part of the
  return type, so `void process()` parsed as a method named `oid`.
- Pre-existing overloads common to both branches were counted as collisions.
- `isReplayable()` excluded `DEFERRED`, so a decision that had been replayed once
  was forgotten on the next update.
- Import resolutions emitted bare qualified names instead of valid `import ...;`
  statements, so the resolved code would not have compiled.
- Two stray `ConflictResolution$Builder.java` / `ConflictResolution$Data.java`
  files in `src/main` were removed; they were orphan duplicates of nested classes.
- A broken placeholder `recipes` package that did not compile against
  OpenRewrite 8.x was removed. It contained no working logic.

### Notes

- `JavaParser` is deliberately **not** a dependency: OpenRewrite bundles its own
  parser.
- WS2 step 2 - semantic analysis through OpenRewrite's AST rather than the
  token-based scanner - remains the main outstanding item. See
  `IMPROVEMENTS_DELIVERED.md`.

---

## Appendix note — Phase 8 of the rewrite migration (2026-09-22)

**A changelog entry is appended, never edited: this mention describes a past release and stays.**

The Notes entry "`JavaParser` is deliberately **not** a dependency: OpenRewrite bundles its own parser" records a fact about the release it was written under — no `com.github.javaparser` artifact is declared, because OpenRewrite supplies its own parser — and that fact still holds. In this module the name means OpenRewrite's `org.openrewrite.java.JavaParser`.

The representation decision is [DEC-030](../../doc-hipster-entity/architecture/decisions/DEC-030-openrewrite-source-representation.md) and the reader's guide is [`doc_knowledge/code.graph.md`](../../doc_knowledge/code.graph.md).

---

## Appendix note — the WS2 status line in the Notes above (2026-10-01)

**A changelog entry is appended, never edited, so the Notes line "WS2 step 2 …
remains the main outstanding item" stays as written — and is corrected here.**

That sentence described the state when the entry was written. It is no longer true:
[`IMPROVEMENTS_DELIVERED.md`](IMPROVEMENTS_DELIVERED.md) records **WS2 as Done** —
step 1 `DeclarationScanner` (line-based scanning removed), step 2 `ResolvedTypeReader`
+ `TypeContext`, which compare parameter types as *resolved* types, so there is one
comparison path that cannot disagree with itself. The token-based comparison is gone.

What is still open in this module is **Phase 13 — analysis display and UI helper** and
`TypeChangeConflictResolver`'s hardcoded `WIDENING_CHAINS` table; both are listed in
[`plans/unified-plan.md`](../../plans/unified-plan.md).
