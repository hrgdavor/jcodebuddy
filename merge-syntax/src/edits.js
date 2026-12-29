/**
 * Apply non-overlapping edits over JavaScript string offsets. Edits are sorted, checked, and
 * spliced; the engine never reprints a syntax tree.
 */
export function applyEdits(text, edits) {
  const ordered = [...edits].sort((left, right) =>
    left.startIndex - right.startIndex || left.endIndex - right.endIndex)
  let cursor = 0
  let result = ''
  for (const edit of ordered) {
    if (!Number.isInteger(edit.startIndex) || !Number.isInteger(edit.endIndex)
      || edit.startIndex < 0 || edit.endIndex < edit.startIndex || edit.endIndex > text.length) {
      throw new RangeError(`invalid edit ${JSON.stringify(edit)} for ${text.length}-character source`)
    }
    if (edit.startIndex < cursor) {
      throw new RangeError(`overlapping edits at ${edit.startIndex} (cursor ${cursor})`)
    }
    result += text.slice(cursor, edit.startIndex) + (edit.newText ?? '')
    cursor = edit.endIndex
  }
  return result + text.slice(cursor)
}

export function replaceRange(startIndex, endIndex, newText) {
  return { startIndex, endIndex, newText }
}
