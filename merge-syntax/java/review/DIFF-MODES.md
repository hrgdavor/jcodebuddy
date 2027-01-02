# The diff reading inventory

The moves view reads a change in one of two ways: the **word reading** pairs a deletion against
its addition into one gray row whose text highlights the characters that changed, and the
**line reading** is the legacy whole-line rows - one pink `-` row and one green `+` row per
changed line. Which one a change gets by default is an inventory of rules, not a mood: each rule
names the scenario it decides, the mode it defaults to, and why. The page's `diff rules` button
(open it with `?diffrules`) renders the gallery: every rule's scenario as its own example, in both
readings side by side, so a rule is read against what it decides.

The ids below are the contract: the code (`review/src/moves.js`, `DIFF_RULES`), the gallery, and
this document name the same scenarios. A rule added means a gallery card and a row here.

| id      | scenario                                                                                   | default   | why                                                                                  |
| ------- | ------------------------------------------------------------------------------------------ | --------- | ------------------------------------------------------------------------------------ |
| dvc0001 | the change is not one line against one line: an insertion, a deletion, or one side gaining extra lines | line | a line that exists on one side only has nothing to diff inside it, and a restructured block reads as rows, not as characters |
| dvc0002 | either side of the pair is longer than a line a reader keeps in their head (64 characters) | line      | a character diff over a long condition scatters the highlight over tokens that did not change; the rows carry the restructure honestly |
| dvc0003 | the token counts of the two sides differ by more than a word or two                        | line      | the change added or removed structure, not just characters inside a line that stayed |
| dvc0004 | the pair differs in indentation as well as in content: the move landed it in a file with another whitespace style | word | the indentation is the move's artifact; the trimmed diff shows the characters that really changed and opens the row on the new side's indent, so the artifact never highlights |
| dvc0005 | a short edit inside a line that is otherwise unchanged                                     | word      | the characters that changed are the change; highlighting the whole replaced line tells the reader nothing they can act on |
| dvc0006 | a condition wrapped over lines on one side, which joined is the other side verbatim plus one boolean clause added (or removed) | word | the line breaks are wrapping of one logical line, not separate statements: joined and diffed as tokens, the preserved condition stays readable and the added clause is the highlight - one row, not a restructure |

dvc0006 is checked **first**, before dvc0001 to dvc0003: a wrapped clause is the most specific
shape - one side wraps one logical line, and joined the sides are the same condition plus one
boolean clause. Its display is the joined logical line as one row: the physical breaks are gone,
the highlight is the added (or removed) clause, and the preserved condition stays readable around
it. Otherwise the first decision rule that matches a change run wins: dvc0001, then dvc0002, then
dvc0003; otherwise dvc0005. dvc0004 is not a decision but a property of the word reading: the paired row's
diff runs on trimmed texts and opens on the new side's leading whitespace as an unchanged segment,
because the two sides' indentation styles are the move's artifact, not the change.

## Choosing a mode

- The reading control lives inside the diff components, not in a toolbar far from the rows: every
  diff pane's head carries a `compact` button (auto / on / off), and so does every hunk card of
  the detail view, which renders through the same component. The mode is a property of the page -
  the buttons on every head cycle the one mode - and **auto** asks the inventory per change. A
  link may open the page on a mode (`?compact=off`), the way `?diffrules` opens the gallery.
- Every change carries its own icon at the right end of its ribbon - the head row of the change's
  first row. It shows the reading this change gets (`w` or `l`) and its source in the tooltip: the
  inventory rule in auto, the global mode, or the override. Clicking overrides this change alone:
  word, then line, then back to the inventory. The override never moves another change. The
  detail view's hunks carry the same icons, over their own overrides.

## Markup inside the line reading

The line reading is not plain: when a deletion and its addition are **mostly the same line** - at
least half of the longer side's characters unchanged - the characters that changed are marked
inside the rows: removed characters a harder red on the deletion, added ones a harder green on the
addition. The classic view then reads as the change and not as two whole lines replaced. A pair
that is not mostly the same marks nothing: a character diff of two different lines is noise dressed
as markup. As in the word reading, the diff runs on trimmed texts and each side keeps its own
leading whitespace plain (dvc0004): the indentation is the move's artifact, not the change.

## The structural lens

Lines alone are half a reading: a change in a wrapped condition or in one branch of a long method
needs the structure and the block where it resides to read as what it is. The ops carry every
unchanged line, so the page reconstructs each side's line list from them and scans block structure
per side - braces outside literals and comments - into, per line, the chain of blocks it resides in
and an anchor: the construct whose parentheses are still open at the line.

What the lens adds to a pane:

- **A construct header before each change run** - one header while the changes stay in the same
  construct. Inside a wrapped condition the header is the construct that opens the condition
  (`else if`), not the tail line whose brace the condition lands in; inside a body it is the
  innermost block (`while (callId != null)`, `if (nextPreviewA.expires > ...)`).
- **A named fold**: `⋯ 66 unchanged line(s)` reads as `⋯ 66 unchanged line(s) inside if (...)`,
  naming the block the fold starts in.

The scan is textual and says so in its own comments: a brace inside an annotation, say, would be
read as structure - the same mistake a reader of the raw lines makes. Candidates for the next
pass, inventoried but not built: folding that folds whole blocks rather than line counts;
classifying the change kind (condition, guard, return, call site) beside the block; structure from
the Java side's parse for the main panes instead of a textual scan; aligning blocks across the two
sides so a change reads block-against-block.