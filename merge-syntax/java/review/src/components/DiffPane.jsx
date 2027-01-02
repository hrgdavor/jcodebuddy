import { autoRuleFor, blockMapOf, collapseRows, diffRows, innermostAt, opsSides } from '../moves.js'
import { $diffMode, cycleDiffMode } from '../diffControls.js'

/**
 * One diff pane: the member's two copies as rows - both sides' line numbers on each row, a mark
 * on the changed ones - or a single column when there is no second side to diff against (the
 * port target, when preparation placed nothing). The collapse option folds long unchanged runs to
 * their edges with a count, so the changed lines are the view and not the context.
 *
 * <p>The reading of each change run is decided per run: the reviewer's per-change icon on the
 * ribbon's head row overrides, else the global mode - `on` pairs and highlights the characters
 * that changed, `off` is the legacy whole-line rows, `auto` asks the inventory (dvc0001 - dvc0005
 * in `moves.js`) which reading this change reads best in. The icon cycles the override:
 * auto - word - line - auto.</p>
 *
 * <p>The line reading carries its own markup: a deletion and an addition that are mostly the same
 * line mark the characters that changed inside the row - harder red on the removed characters,
 * harder green on the added ones - so the classic view still reads as the change, not as two
 * whole lines replaced. A pair that is not mostly the same line marks nothing.</p>
 */
export function DiffPane({
  title, aLabel, bLabel, ops, plain, collapse, mode, overrides, onOverride, note,
  lens = true, cap = true,
}) {
  // The reading: the prop when a caller fixes it (the gallery shows both readings of one
  // scenario), else the page-wide mode that this pane's own head control cycles.
  const current = mode ?? $diffMode()
  const rows = ops ? collapseRows(diffRows(ops, (run, key) => {
    const override = overrides ? overrides()[`${title}|${key}`] : null
    if (override === 'word') {
      return true
    }
    if (override === 'line') {
      return false
    }
    if (current === 'on') {
      return true
    }
    if (current === 'off') {
      return false
    }
    return autoRuleFor(run).mode === 'word'
  }, title), collapse ? 3 : Number.MAX_SAFE_INTEGER) : null
  // The structural lens: each side's line lists from the ops' own rows, scanned for the blocks
  // their lines reside in. A change run heads with the innermost block it resides in - one header
  // while the changes stay in the same block - and a folded gap names the block the fold starts
  // in, so neither reads as loose lines anymore. Callers whose rows are not a whole file (the
  // detail view's hunks) pass lens off: block structure read off a fragment would misname the
  // block the fragment sits in.
  const sides = ops && lens ? opsSides(ops) : null
  const maps = sides ? [blockMapOf(sides.a), blockMapOf(sides.b)] : null
  const blockOf = (row) => {
    if (!row || !maps) {
      return null
    }
    const map = row.side === 'a' ? maps[0] : maps[1]
    // The construct whose parentheses are open at the line names the change; without one, the
    // innermost block the line resides in.
    return map.anchorHeaders[row.idx] ?? innermostAt(map.chains, row.idx)
  }
  const rendered = []
  let lastBlock
  for (const row of rows ?? []) {
    if (row.gap != null) {
      const label = blockOf(row.first)
      rendered.push({ kind: 'gap', row, label })
      continue
    }
    if (row.head) {
      const block = blockOf(row)
      if (block && block !== lastBlock) {
        rendered.push({ kind: 'block', header: block })
        lastBlock = block
      }
    }
    rendered.push({ kind: 'row', row })
  }
  return (
    <div class="movediff">
      <div class="movediffhead">
        <span class="movedifftitle">{title}</span>
        <span class="note">
          {aLabel}{bLabel ? ` → ${bLabel}` : ''}
        </span>
        {mode == null ? (
          <button
            type="button"
            class="diffmodebtn"
            title="the reading of these rows: auto asks the inventory (dvc0001 - dvc0005) per change, on is the character-level rows, off is the legacy whole-line rows"
            onclick={(event) => {
              event.stopPropagation()
              cycleDiffMode()
            }}
          >
            compact: {current}
          </button>
        ) : null}
      </div>
      {rows ? (
        <div class={`movediffbody${cap ? '' : ' nocap'}`}>
          {rendered.map((item, index) => item.kind === 'block'
            ? <div class="moveline blockhead" key={index}>
                <span class="lineno"></span>
                <span class="lineno"></span>
                <span class="mark"></span>
                <span class="text">inside {item.header}</span>
              </div>
            : item.kind === 'gap'
              ? <div class="moveline gap" key={index}>
                  ⋯ {item.row.gap} unchanged line(s){item.label ? ` inside ${item.label}` : ''}
                </div>
              : <DiffRow row={item.row} key={index} overrides={overrides} onOverride={onOverride} mode={current} title={title} />)}
        </div>
      ) : plain ? (
        <div class="movediffbody">
          {plain.map((text, index) => (
            <div class="moveline same" key={index}>
              <span class="lineno">{index + 1}</span>
              <span class="lineno"></span>
              <span class="mark"></span>
              <span class="text">{text}</span>
            </div>
          ))}
        </div>
      ) : (
        <div class="note">{note ?? 'nothing to diff'}</div>
      )}
    </div>
  )
}

/** One row of a pane: the changed row's mark, its text, and - on the row heading a change run -
 *  the ribbon's per-change icon that overrides this change's reading alone. */
function DiffRow({ row, mode, title, overrides, onOverride }) {
  const op = row.op
  const key = row.key
  const override = overrides && key != null ? overrides()[`${title}|${key}`] ?? null : null
  // Only the row heading a change run carries the run, and only that row carries the icon.
  const effective = row.head
    ? override ?? (mode === 'on' ? 'word'
      : mode === 'off' ? 'line'
        : autoRuleFor(row.run).mode)
    : null
  return (
    <div class={`moveline ${op.t === 'chg' ? 'chg' : op.t}`}>
      <span class="lineno">{op.a == null ? '' : op.a + 1}</span>
      <span class="lineno">{op.b == null ? '' : op.b + 1}</span>
      <span class="mark">{op.t === 'add' ? '+' : op.t === 'del' ? '-' : op.t === 'chg' ? '~' : ''}</span>
      <span class="text">{op.t === 'chg'
        ? (op.segs ?? []).map((seg, index) => (
            <span class={`w-${seg.t}`} key={index}>{seg.text}</span>
          ))
        : row.markSegs
          ? row.markSegs.map((seg, index) => (
              <span class={`w-${seg.t}`} key={index}>{seg.text}</span>
            ))
          : op.text}</span>
      {row.head && key != null ? (
        <button
          type="button"
          class="diffmodebtn"
          title={`this change reads as ${effective} (${override
            ? 'overridden for this change alone'
            : mode === 'auto' ? `auto, rule ${autoRuleFor(row.run).id}` : `the global mode ${mode}`}); click to override this change alone: word - line - auto`}
          onclick={(event) => {
            event.stopPropagation()
            onOverride?.(key, override == null ? 'word' : override === 'word' ? 'line' : null)
          }}
        >
          {effective === 'word' ? 'w' : 'l'}
        </button>
      ) : null}
    </div>
  )
}
