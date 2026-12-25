/**
 * The sides viewer's rules (U3): what one side's rows are, which lines belong to that side
 * alone, and when the side collapses.
 *
 * The generated registry blocks this page reviews on a real merge (2026-12-24, nexios-server)
 * ran past 100 lines each, and a full `<pre>` per side buried the decision under scrolling. The
 * rules live here and not in the component so they can be tested without a DOM — the same shape
 * `lineViewer.js` uses for the current-line view: the module owns the answers, the component owns
 * rendering.
 *
 * "Unique" is a set difference against the OTHER sides, compared trimmed: indentation is not
 * content, so a line both sides carry under different indentation is not unique to either, and a
 * line only one side carries is exactly what that side contributes. Blank lines are never unique —
 * an empty line is shared by every side that has one.
 */

/** A side with more lines than this starts collapsed, showing a window of the first lines. */
export const COLLAPSE_THRESHOLD = 30

/** How many lines a collapsed side shows. */
export const COLLAPSED_WINDOW = 12

/**
 * The rows of one side's text: numbered lines, each flagged `unique` when no other side carries
 * it (compared trimmed; blank lines are never unique).
 *
 * @param text   the side's text; `null` is a missing fact and yields one empty row, not a crash
 * @param others the other sides' texts, for the unique flag — the sides this one is compared against
 */
export function sideRows(text, others = []) {
  const lines = (text ?? '').split('\n')
  const otherTrims = new Set()
  for (const other of others) {
    for (const line of (other ?? '').split('\n')) {
      const trimmed = line.trim()
      if (trimmed !== '') {
        otherTrims.add(trimmed)
      }
    }
  }
  return lines.map((line, index) => {
    const trimmed = line.trim()
    return {
      number: index + 1,
      text: line,
      unique: trimmed !== '' && !otherTrims.has(trimmed),
    }
  })
}

/** Whether a side collapses: more lines than the threshold. */
export function collapsible(rows) {
  return rows.length > COLLAPSE_THRESHOLD
}

/** The rows a collapsed side shows: the first window of them. */
export function collapsedRows(rows) {
  return rows.slice(0, COLLAPSED_WINDOW)
}