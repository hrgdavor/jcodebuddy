/**
 * The moves view's rules, as pure functions: which moved members need the reviewer's eyes, what
 * each entry's decision defaults to, and what the page exports. Kept out of the component on
 * purpose — the same posture as `decisions.js` and `views.js` — so the triage contract is
 * testable without a DOM.
 *
 * <p>The unit is one preparation-run entry (`.jcodebuddy/merge-prep.json`, carried in the
 * report as `mergePrep`): one member (or file) the human-authored move map declared moved from
 * one path to another. The reviewer's two questions per entry, and the two decisions they are:
 *
 * <ul>
 *   <li><b>confirmed</b> — an assurance record: this member must NOT return to the source class.
 *       The block-level accept on the detail view already removes every moved member from the
 *       source in one action; per-member confirmation is the record of which ones the reviewer
 *       verified, and refusing one means hand-editing the source file.</li>
 *   <li><b>destination</b> — how the member lands at the destination: `prepared-patch` (the tool
 *       writes the prepared destination content at apply time), `hand` (the reviewer ports the
 *       other side's change by hand), or `defer` (nothing to update: the other side changed
 *       nothing and the destination copy is already current).</li>
 * </ul>
 */

/** The destination decisions an entry can take, in selector order. */
export const DESTINATIONS = ['prepared-patch', 'hand', 'defer']

/** What each destination means, in the words the page shows. */
export const DESTINATION_LABELS = {
  'prepared-patch': 'apply the prepared patch at the destination',
  hand: 'I will port the other side\'s change by hand',
  defer: 'nothing to update at the destination',
}

/**
 * Whether the other side changed something inside the member, measured: a range count, or - for an
 * ambiguous name - a change inside any declaration the name matches. These are the members whose
 * incoming change the reviewer has to see, decide on, and possibly hand to an agent: the change
 * exists, and where it lands is not mechanical. An ambiguous name whose candidates the other side
 * left alone carries no incoming change: there is nothing to translate, and saying so is the
 * whole story.
 */
export function hasIncoming(entry) {
  return (entry?.theirChangeRanges ?? 0) > 0
    || (entry?.candidates ?? []).some((candidate) => (candidate.theirChangeRanges ?? 0) > 0)
}

/**
 * What a destination means for THIS entry: "nothing to update" would read as a lie on a member the
 * other side DID change and the reviewer is choosing to leave alone, so the same choice carries
 * its honest words there.
 */
export function destinationLabel(dest, entry) {
  if (dest === 'defer' && hasIncoming(entry)) {
    return 'leave the destination alone: do not bring the other side\'s change in'
  }
  return DESTINATION_LABELS[dest]
}

/**
 * One entry's identity: kind, the path it left, its name (null for a file entry) and the path it
 * landed on. The manifest carries no ids, and a member name is unique per source path within one
 * run, so this is the key the decisions map is keyed by.
 */
export function moveKey(entry) {
  return `${entry?.kind ?? ''}::${entry?.from ?? ''}::${entry?.name ?? ''}::${entry?.to ?? ''}`
}

/**
 * The decision an entry opens with, before the reviewer touches it:
 * a prepared placement is confirmed by default (the preparation placed it; the confirmation says
 * it must not return), an unplaced one is not (it needs a human's judgement first); the
 * destination follows the facts - a patch exists to apply, else a change was left behind to port
 * by hand, else there is nothing to update.
 */
export function defaultDecision(entry) {
  return {
    confirmed: entry?.status === 'PREPARED',
    destination: entry?.patch
      ? 'prepared-patch'
      : hasIncoming(entry)
        ? 'hand'
        : 'defer',
  }
}

/** The entry's decision as the page holds it: the default, overridden by what the reviewer chose. */
export function effectiveDecision(entry, decisions) {
  return { ...defaultDecision(entry), ...(decisions?.[moveKey(entry)] ?? {}) }
}

/**
 * Whether the entry needs the reviewer's eyes - and so stands in the triage: the other side
 * changed something inside it (measured, per candidate included), or a prepared patch waits to be
 * applied. The view's intent is translating the other side's changes; an entry with no incoming
 * change has nothing to translate, however its status reads, and competes for no attention.
 */
export function needsEyes(entry) {
  return hasIncoming(entry) || Boolean(entry?.patch)
}

/**
 * Whether there is nothing to translate for this entry: no incoming change on any reading of it,
 * and no patch waiting. These are the tree's quiet rows - hidden by default, counted in the head -
 * including ambiguous names whose candidates the other side left alone: map hygiene, not a merge
 * decision.
 */
export function nothingToTranslate(entry) {
  return !needsEyes(entry)
}

/** The entries in triage order: the ones needing eyes first, the rest in manifest order. */
export function moveOrder(preparations) {
  return [...(preparations ?? [])].sort(
    (a, b) => Number(needsEyes(b)) - Number(needsEyes(a)),
  )
}

/** The head counts: totals by status, plus the changed and patch-carrying tallies. */
export function moveCounts(preparations) {
  const list = preparations ?? []
  const byStatus = {}
  let changed = 0
  let withPatch = 0
  for (const entry of list) {
    byStatus[entry.status] = (byStatus[entry.status] ?? 0) + 1
    if ((entry.theirChangeRanges ?? 0) > 0) changed++
    if (entry.patch) withPatch++
  }
  return { total: list.length, byStatus, changed, withPatch,
    idle: list.filter(nothingToTranslate).length }
}

/** The `from → to` pairs the entries declare, for the head line. */
export function movePairs(preparations) {
  const pairs = []
  for (const entry of preparations ?? []) {
    const pair = `${entry.from} → ${entry.to}`
    if (!pairs.includes(pair)) pairs.push(pair)
  }
  return pairs
}

/**
 * The entries grouped by destination class, in manifest order of first appearance: the tree the
 * moves view shows. Each group carries its counts - how many members have nothing to translate
 * and how many need attention - because the question the tree answers first is "of these N moved
 * members, which were left alone and which need me".
 */
export function groups(preparations) {
  const out = []
  for (const entry of preparations ?? []) {
    let group = out.find((candidate) => candidate.to === entry?.to)
    if (!group) {
      group = { to: entry?.to, entries: [] }
      out.push(group)
    }
    group.entries.push(entry)
  }
  for (const group of out) {
    group.idle = group.entries.filter(nothingToTranslate).length
    group.attention = group.entries.length - group.idle
  }
  return out
}

/**
 * The export payload: every entry with its effective decision, in manifest order. Additive in
 * the decisions document (a top-level `moveDecisions` key, schema version unchanged): a document
 * written before this existed has no key and still means "no moves were decided".
 */
export function moveDecisionsPayload(preparations, decisions) {
  return (preparations ?? []).map((entry) => ({
    kind: entry.kind,
    name: entry.name ?? null,
    from: entry.from,
    to: entry.to,
    status: entry.status,
    theirChangeRanges: entry.theirChangeRanges ?? 0,
    ...effectiveDecision(entry, decisions),
  }))
}

/** The lines of a member window out of a whole-file source, or null when the window is unknown. */
function memberText(source, line, count) {
  if (typeof source !== 'string' || line == null || count == null) {
    return null
  }
  const all = String(source).split(/\r?\n/)
  return all.slice(line, line + count).join('\n')
}

/**
 * The set of changes per member: one row per declaration an ambiguous name matched (each carrying
 * the base's copy and the other side's copy of THAT declaration), or one row for the member's own
 * window. This is the record that outlives the merge page: after the merge a human or an agent
 * reads these rows to decide, per member and by meaning, whether to port the other side's change
 * by hand or through an agent - never as raw lines to paste.
 */
export function moveChangesPayload(prep, decisions) {
  const out = []
  for (const entry of prep?.preparations ?? []) {
    if (!hasIncoming(entry)) {
      continue
    }
    const windowed = memberText(prep?.theirsSources?.[entry.from], entry.srcLine, entry.srcLines)
    const rows = entry.candidates?.length
      ? entry.candidates
      : [{ display: null, baseMember: entry.baseMember ?? null, theirsMember: windowed }]
    for (const row of rows) {
      out.push({
        kind: entry.kind,
        name: entry.name ?? null,
        from: entry.from,
        to: entry.to,
        status: entry.status,
        display: row.display ?? null,
        baseMember: row.baseMember ?? null,
        theirsMember: row.theirsMember ?? null,
        // Our side's copy at the destination and its window: the move's product per candidate,
        // readable in the record the same way the two sides' copies are.
        destMember: row.destMember ?? null,
        destLine: row.destLine ?? null,
        theirChangeRanges: entry.theirChangeRanges ?? 0,
        // The commits on their side that changed it, newest first: the record says whether the
        // change arrived in one step or several, without the page having to be open.
        theirCommits: (entry.theirsHistory ?? []).map((commit) => commit.subject),
        ...effectiveDecision(entry, decisions),
      })
    }
  }
  return out
}

/**
 * The prompt for an agent to port one member's incoming change: what the member was, what the base
 * carried, what the other side's copy carries now, and the instruction that the lines are evidence
 * of INTENT rather than a patch - the move means our side restructured the code, so the agent
 * discovers where the change lands by meaning and adapts it, then reports what it decided.
 */
export function agentPromptFor(prep, entry, candidate = null) {
  if (!entry || entry.kind !== 'member') {
    return null
  }
  const base = candidate?.baseMember ?? entry.baseMember ?? null
  const theirs = candidate?.theirsMember
    ?? memberText(prep?.theirsSources?.[entry.from], entry.srcLine, entry.srcLines)
  if (!base && !theirs && !(entry.candidates?.length ?? 0)) {
    return null
  }
  const window = entry.destLine != null
    ? ` (member window: lines ${entry.destLine + 1}-${entry.destLine + (entry.destLines ?? 0)})`
    : ''
  return [
    'Port a change across a move.',
    '',
    `Member: ${entry.name}${candidate?.display ? ` (${candidate.display})` : ''}`,
    `Left: ${entry.from}`,
    `Our side moved it to: ${entry.to}${window}.`,
    !candidate && (entry.candidates?.length ?? 0) > 0
      ? `The name is ambiguous in the old file: it matched `
        + `${entry.candidates.map((c) => c.display).join(', ')}. `
        + 'Identify which of those declarations moved before porting.'
      : null,
    '',
    'What the other side changed, inside this member (merge base -> their branch):',
    '',
    'Old code:',
    base ?? '(the merge base carries no copy of this member)',
    '',
    'New code:',
    theirs ?? '(the other side removed the member)',
    '',
    'The lines above are evidence, not a patch: the move means our side restructured this code,',
    'so applying them mechanically would be wrong. Read our side\'s copy at the destination (and',
    'the file around the window), understand what the change MEANS - the intent it carries - and',
    'bring that meaning into our side\'s copy, adapting to how our side now structures the code',
    '(the member may be split, inlined, or have its call sites changed). Do not re-add the member',
    'to the old path. Report what you changed and what you decided not to port.',
  ].filter((line) => line !== null).join('\n')
}

/** The largest middle the LCS table is built for; past it the diff is a whole replace. */
const DIFF_DP_LIMIT = 400_000

/**
 * A line diff between two copies of the same member: the base's copy against the other side's,
 * the destination's against the prepared's - whatever two readings of the member the panes put
 * side by side. The common prefix and suffix are trimmed first, so the diff covers the changed
 * middle and not the whole file: the diff is about what happens to the moved method, and the
 * unchanged lines around it are context, not content.
 *
 * <p>Lines are compared on their trimmed text: a move lands the member in another file, and the
 * two files' indentation styles differ (tabs in the old home, spaces at the destination), so a raw
 * comparison would call every line changed. Indentation-only differences are the move's artifact,
 * not the change; the printed rows keep each side's own text.</p>
 *
 * <p>Each op carries which line of which side it is ({@code a} / {@code b}, 0-based, one null for
 * an add or a del), so a pane can print both sides' line numbers on one row.
 */
export function lineDiff(aLines, bLines) {
  const a = aLines ?? []
  const b = bLines ?? []
  let start = 0
  while (start < a.length && start < b.length && keyOf(a[start]) === keyOf(b[start])) {
    start++
  }
  let endA = a.length
  let endB = b.length
  while (endA > start && endB > start && keyOf(a[endA - 1]) === keyOf(b[endB - 1])) {
    endA--
    endB--
  }
  const ops = []
  for (let i = 0; i < start; i++) {
    ops.push({ t: 'same', a: i, b: i, text: a[i] })
  }
  ops.push(...middleDiff(a, b, start, endA, start, endB))
  for (let i = endA; i < a.length; i++) {
    ops.push({ t: 'same', a: i, b: i, text: a[i] })
  }
  return ops
}

/** The text a line is compared on: indentation is the move's artifact, not the change. */
function keyOf(line) {
  return String(line).trim()
}

/** The changed middle: an LCS table and its backtrack, or a whole replace when too big to table. */
function middleDiff(a, b, aStart, aEnd, bStart, bEnd) {
  const n = aEnd - aStart
  const m = bEnd - bStart
  if (n === 0) {
    return Array.from({ length: m }, (_, k) => (
      { t: 'add', a: null, b: bStart + k, text: b[bStart + k] }
    ))
  }
  if (m === 0) {
    return Array.from({ length: n }, (_, k) => (
      { t: 'del', a: aStart + k, b: null, text: a[aStart + k] }
    ))
  }
  if (n * m > DIFF_DP_LIMIT) {
    return [
      ...Array.from({ length: n }, (_, k) => (
        { t: 'del', a: aStart + k, b: null, text: a[aStart + k] }
      )),
      ...Array.from({ length: m }, (_, k) => (
        { t: 'add', a: null, b: bStart + k, text: b[bStart + k] }
      )),
    ]
  }
  const dp = Array.from({ length: n + 1 }, () => new Uint32Array(m + 1))
  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      dp[i][j] = keyOf(a[aStart + i]) === keyOf(b[bStart + j])
        ? dp[i + 1][j + 1] + 1
        : Math.max(dp[i + 1][j], dp[i][j + 1])
    }
  }
  const ops = []
  let i = 0
  let j = 0
  while (i < n && j < m) {
    if (keyOf(a[aStart + i]) === keyOf(b[bStart + j])) {
      ops.push({ t: 'same', a: aStart + i, b: bStart + j, text: a[aStart + i] })
      i++
      j++
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      ops.push({ t: 'del', a: aStart + i, b: null, text: a[aStart + i] })
      i++
    } else {
      ops.push({ t: 'add', a: null, b: bStart + j, text: b[bStart + j] })
      j++
    }
  }
  while (i < n) {
    ops.push({ t: 'del', a: aStart + i, b: null, text: a[aStart + i] })
    i++
  }
  while (j < m) {
    ops.push({ t: 'add', a: null, b: bStart + j, text: b[bStart + j] })
    j++
  }
  return ops
}

/**
 * The "show / hide untouched parts" option: an unchanged run longer than the keep windows folds
 * to its first and last {@code keep} lines with a gap row counting what it hid. A short run stays
 * whole - folding three lines of context hides more than it shows.
 */
export function collapseDiff(ops, keep = 3) {
  const out = []
  let i = 0
  while (i < ops.length) {
    if (ops[i].t !== 'same') {
      out.push(ops[i])
      i++
      continue
    }
    let run = i
    while (run < ops.length && ops[run].t === 'same') {
      run++
    }
    const length = run - i
    if (length <= keep * 2 + 1) {
      for (let k = i; k < run; k++) {
        out.push(ops[k])
      }
    } else {
      for (let k = i; k < i + keep; k++) {
        out.push(ops[k])
      }
      out.push({ t: 'gap', count: length - keep * 2 })
      for (let k = run - keep; k < run; k++) {
        out.push(ops[k])
      }
    }
    i = run
  }
  return out
}

// ---------------------------------------------------------------- the compact reading

/**
 * One line's change as character segments: what stayed is one segment, what changed is another,
 * so a few characters inside a long line read as those characters and not as the whole line
 * replaced. The structure comes from a token diff - words, whitespace runs and punctuation runs -
 * so a change that swaps whole words highlights the words; each change run is then char-diffed
 * when it is short enough, which is what splits a type name gaining a suffix into the suffix.
 * A run too long to char-table keeps its token segments: the highlight is coarser, never wrong.
 */
export function wordDiff(aText, bText) {
  const ops = tokenDiffOps(tokens(String(aText ?? '')), tokens(String(bText ?? '')))
  const segs = []
  const push = (t, text) => {
    if (!text) {
      return
    }
    const last = segs[segs.length - 1]
    if (last && last.t === t) {
      last.text += text
    } else {
      segs.push({ t, text })
    }
  }
  let i = 0
  while (i < ops.length) {
    if (ops[i].t === 'same') {
      push('same', ops[i].text)
      i++
      continue
    }
    // A change run: the del tokens and the add tokens together, char-diffed as one change.
    let delText = ''
    let addText = ''
    let j = i
    while (j < ops.length && ops[j].t !== 'same') {
      if (ops[j].t === 'del') {
        delText += ops[j].text
      } else {
        addText += ops[j].text
      }
      j++
    }
    if (delText.length <= CHAR_RUN_LIMIT && addText.length <= CHAR_RUN_LIMIT) {
      for (const seg of charMiddle(delText, addText)) {
        push(seg.t, seg.text)
      }
    } else {
      for (let k = i; k < j; k++) {
        push(ops[k].t, ops[k].text)
      }
    }
    i = j
  }
  return segs
}

/**
 * The compact pairing: a del run against its add run becomes one changed row - both sides' line
 * numbers, and the line's change as {@link wordDiff} segments - so a one-word edit is one row and
 * not two. Lines the pairing cannot match (a run longer on one side) keep their own row.
 */
export function compactOps(ops) {
  const out = []
  const list = ops ?? []
  let i = 0
  while (i < list.length) {
    const op = list[i]
    if (op.t !== 'del' && op.t !== 'add') {
      out.push(op)
      i++
      continue
    }
    const dels = []
    const adds = []
    let j = i
    while (j < list.length && (list[j].t === 'del' || list[j].t === 'add')) {
      if (list[j].t === 'del') {
        dels.push(list[j])
      } else {
        adds.push(list[j])
      }
      j++
    }
    const pairs = Math.min(dels.length, adds.length)
    for (let k = 0; k < pairs; k++) {
      out.push(chgOp(dels[k], adds[k]))
    }
    for (let k = pairs; k < dels.length; k++) {
      out.push(dels[k])
    }
    for (let k = pairs; k < adds.length; k++) {
      out.push(adds[k])
    }
    i = j
  }
  return out
}

/**
 * The intra-line markup of a paired deletion and addition, for the line reading: the characters
 * that changed on each side, when the pair is mostly the same line - the deleted line carries its
 * removed characters, the added line its added ones, harder than the row's own tint. A pair that
 * is not mostly the same line gets nothing, because a character diff of two different lines is
 * noise dressed as markup.
 *
 * <p>The diff runs on the trimmed texts and each side keeps its own leading whitespace as plain
 * same text, for the same reason the paired chg row does: the two sides' indentation is the move's
 * artifact (tabs in the old home, spaces at the destination), not a change, and marking it would
 * put a phantom edit at the start of every re-indented pair.</p>
 */
function pairMarkup(delOp, addOp) {
  const aRaw = String(delOp.text ?? '')
  const bRaw = String(addOp.text ?? '')
  const a = aRaw.trimStart()
  const b = bRaw.trimStart()
  const segs = wordDiff(a, b)
  let same = 0
  for (const seg of segs) {
    if (seg.t === 'same') {
      same += seg.text.length
    }
  }
  if (same < 0.5 * Math.max(a.length, b.length)) {
    return null
  }
  const withLead = (raw, text, keep) => [
    { t: 'same', text: raw.slice(0, raw.length - text.length) },
    ...segs.filter((seg) => seg.t !== (keep === 'add' ? 'del' : 'add')),
  ].filter((seg) => seg.text)
  return { a: withLead(aRaw, a, 'del'), b: withLead(bRaw, b, 'add') }
}

/**
 * One paired row: both sides' line numbers, the new line's text, and the change as segments on
 * the new side's own indentation - the indentation itself is the move's artifact (tabs in the
 * old home, spaces at the destination), not a change, so the diff runs on trimmed texts and the
 * row opens with the new side's leading whitespace as an unchanged segment.
 */
function chgOp(del, add) {
  const bText = add.text
  const lead = bText.slice(0, bText.length - bText.trimStart().length)
  const segs = wordDiff(del.text.trimStart(), bText.trimStart())
  return {
    t: 'chg',
    a: del.a,
    b: add.b,
    text: bText,
    segs: lead ? [{ t: 'same', text: lead }, ...segs] : segs,
  }
}

// ---------------------------------------------------------------- the reading inventory

/**
 * Where the compact (word) reading is the default and where the legacy whole-line rows are: the
 * inventory the page obeys, keyed by the scenario id the gallery shows and the inventory
 * document names. The first rule that matches a change run decides the run's default; the
 * reviewer's per-change icon on the ribbon beats the default for that change alone.
 */
export const AUTO_WORD_LINE_LIMIT = 64
export const AUTO_TOKEN_DELTA = 2

export const DIFF_RULES = [
  {
    id: 'dvc0001',
    scenario: 'the change is not one line against one line: an insertion, a deletion, or one side gaining extra lines',
    mode: 'line',
    why: 'a line that exists on one side only has nothing to diff inside it, and a restructured block reads as rows, not as characters',
    example: {
      a: ['if (flag) {', '    return old;'],
      b: ['if (flag) {', '    return other;', '    log.queueRetry();'],
    },
  },
  {
    id: 'dvc0002',
    scenario: 'either side of the pair is longer than a line a reader keeps in their head',
    mode: 'line',
    why: 'a character diff over a long condition scatters the highlight over tokens that did not change; the rows carry the restructure honestly',
    example: {
      a: ['if (previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now)) {'],
      b: ['if (!(state == State.BLOCKED && callbackDue != null) && previousAttempt != null) {'],
    },
  },
  {
    id: 'dvc0003',
    scenario: 'the token counts of the two sides differ by more than a word or two',
    mode: 'line',
    why: 'the change added or removed structure, not just characters inside a line that stayed',
    example: {
      a: ['return a && b;'],
      b: ['return a && b && c || d;'],
    },
  },
  {
    id: 'dvc0004',
    scenario: 'the pair differs in indentation as well as in content: the move landed it in a file with another whitespace style',
    mode: 'word',
    why: 'the indentation is the move\'s artifact; the trimmed diff shows the characters that really changed and opens the row on the new side\'s indent, so the artifact never highlights',
    example: {
      a: ['\t\tint x = 1;'],
      b: ['    int x = 2;'],
    },
  },
  {
    id: 'dvc0005',
    scenario: 'a short edit inside a line that is otherwise unchanged',
    mode: 'word',
    why: 'the characters that changed are the change; highlighting the whole replaced line tells the reader nothing they can act on',
    example: {
      a: ['GateState gateState = loadGate(record);'],
      b: ['GateStateMain gateState = loadGate(record);'],
    },
  },
  {
    id: 'dvc0006',
    scenario: 'a condition wrapped over lines on one side, which joined is the other side verbatim plus one boolean clause added (or removed)',
    mode: 'word',
    why: 'the line breaks are wrapping of one logical line, not separate statements: joined and diffed as tokens, the preserved condition stays readable and the added clause is the highlight - one row, not a restructure',
    example: {
      a: [
        '}else if(',
        '(previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))',
        '|| (callbackDue != null && callbackDue.isAfter(now))) {',
      ],
      b: [
        '}else if(',
        '(!(state == State.BLOCKED && callbackDue != null)',
        '&& previousAttempt != null && previousAttempt.plusMinutes(retryDelay).isAfter(now))',
        '|| (callbackDue != null && callbackDue.isAfter(now))) {',
      ],
    },
  },
]

/** The rule the inventory looks up by id. */
export function diffRule(id) {
  return DIFF_RULES.find((rule) => rule.id === id) ?? null
}

/** A wrapped continuation: a line of a wrapped condition begins with a boolean operator. */
const WRAP_CONTINUATION = /^(?:&&|\|\||\?|:)/

/**
 * The re-wrap clause case, recognised structurally: one side spans lines whose continuation
 * begins a boolean operator, so the breaks wrap one logical line; joining each side's lines and
 * diffing them as tokens, the pair then differs by exactly one direction of change - one side is
 * the other with a contiguous clause added (or removed), every token of the preserved side
 * matching in order - and the changed run carries a boolean operator or a negation. That is the
 * case where the line breaks are not the change: the change is one clause inside a condition that
 * stayed. Returns the joined display text and the segments, or null when the run is not this.
 */
export function reWrapClause(run) {
  const dels = run.dels ?? []
  const adds = run.adds ?? []
  if (!dels.length || !adds.length) {
    return null
  }
  const wrapped = (lines) => lines.length > 1
    && lines.some((op, k) => k > 0 && WRAP_CONTINUATION.test(String(op.text).trimStart()))
  if (!wrapped(dels) && !wrapped(adds)) {
    return null
  }
  // The wrap's indentation is not part of the logical line: a continuation line's leading
  // whitespace joins as a single space (and trailing whitespace goes on every line), so the
  // display text reads as the condition a writer would produce unwrapped, and the preserved
  // side's tokens still match in order - the comparison happens on these joined texts.
  const joinSide = (ops) => ops.map((op, k) => {
    const text = String(op.text).replace(/[ \t]+$/, '')
    return k === 0 ? text : text.replace(/^\s+/, '')
  }).join(' ')
  const oldJoined = joinSide(dels)
  const newJoined = joinSide(adds)
  const segs = wordDiff(oldJoined, newJoined)
  const changes = segs.filter((seg) => seg.t !== 'same')
  if (!changes.length) {
    return null
  }
  const direction = changes.every((seg) => seg.t === 'add') ? 'add'
    : changes.every((seg) => seg.t === 'del') ? 'del'
      : null
  if (!direction) {
    return null
  }
  // Every token of the preserved side matched in order: the preserved condition is verbatim in
  // the joined text, and the change is only what was added (or removed) around it.
  const sameText = segs.filter((seg) => seg.t === 'same').map((seg) => seg.text).join('')
  if (sameText !== (direction === 'add' ? oldJoined : newJoined)) {
    return null
  }
  const extra = changes.map((seg) => seg.text).join('')
  if (!/&&|\|\||!|==|!=|<=|>=/.test(extra)) {
    return null
  }
  return { text: newJoined, segs, direction }
}

/**
 * Which inventory rule decides a change run, and so which mode auto defaults to: the decision
 * rules in order - dvc0006 first, because it is the most specific: a wrapped condition whose
 * joined form differs by one clause is a word reading however long the joined line is - then
 * dvc0001 - dvc0003), else the word default dvc0005 states. dvc0004 is a
 * rendering rule of the word reading, not a decision: it is why the paired row's indentation
 * never highlights.
 */
export function autoRuleFor(run) {
  if (reWrapClause(run)) {
    return diffRule('dvc0006')
  }
  if ((run.dels ?? []).length !== (run.adds ?? []).length) {
    return diffRule('dvc0001')
  }
  for (let k = 0; k < (run.dels ?? []).length; k++) {
    const a = run.dels[k].text.trim()
    const b = run.adds[k].text.trim()
    if (a.length > AUTO_WORD_LINE_LIMIT || b.length > AUTO_WORD_LINE_LIMIT) {
      return diffRule('dvc0002')
    }
    if (Math.abs(tokens(a).length - tokens(b).length) > AUTO_TOKEN_DELTA) {
      return diffRule('dvc0003')
    }
  }
  return diffRule('dvc0005')
}

/**
 * The rows a pane prints: every op, plus - on the row that heads each change run - the run's key
 * and the run itself, so the ribbon can carry a per-change icon and the mode a change gets can be
 * read off the row. `modeFor(run, key)` decides word or line per run: the global mode, the auto
 * heuristic, or the reviewer's override.
 */
export function diffRows(ops, modeFor, keyPrefix = '') {
  const out = []
  const list = ops ?? []
  let i = 0
  let aIdx = 0
  let bIdx = 0
  while (i < list.length) {
    if (list[i].t !== 'del' && list[i].t !== 'add') {
      out.push({ op: list[i], side: 'a', idx: aIdx })
      aIdx++
      bIdx++
      i++
      continue
    }
    const run = { dels: [], adds: [], slice: [] }
    const runA = aIdx
    const runB = bIdx
    let delsSeen = 0
    let addsSeen = 0
    let j = i
    while (j < list.length && (list[j].t === 'del' || list[j].t === 'add')) {
      const op = list[j]
      run.slice.push(op)
      if (op.t === 'del') {
        op.aIdx = runA + delsSeen
        delsSeen++
        run.dels.push(op)
      } else {
        op.bIdx = runB + addsSeen
        addsSeen++
        run.adds.push(op)
      }
      j++
    }
    aIdx = runA + delsSeen
    bIdx = runB + addsSeen
    const key = `${keyPrefix}|${run.dels[0]?.a ?? run.adds[0]?.b ?? ''}`
    if (modeFor(run, key)) {
      // A re-wrapped condition reads as one row on the joined text: the breaks are wrapping, so
      // pairing the lines index-by-index would split one logical change across rows.
      const reWrap = reWrapClause(run)
      if (reWrap) {
        out.push({
          op: {
            t: 'chg',
            a: run.dels[0]?.a,
            b: run.adds[0]?.b,
            text: reWrap.text,
            segs: reWrap.segs,
          },
          key, head: true, run,
          side: 'b', idx: run.adds[0]?.bIdx,
        })
        i = j
        continue
      }
      const pairs = Math.min(run.dels.length, run.adds.length)
      for (let k = 0; k < pairs; k++) {
        out.push({
          op: chgOp(run.dels[k], run.adds[k]), key, head: k === 0, run,
          side: 'b', idx: run.adds[k].bIdx,
        })
      }
      for (let k = pairs; k < run.dels.length; k++) {
        out.push({ op: run.dels[k], key, head: k === pairs, run, side: 'a', idx: run.dels[k].aIdx })
      }
      for (let k = pairs; k < run.adds.length; k++) {
        out.push({ op: run.adds[k], key, head: k === pairs, run, side: 'b', idx: run.adds[k].bIdx })
      }
    } else {
      const pairs = Math.min(run.dels.length, run.adds.length)
      for (let k = 0; k < run.slice.length; k++) {
        const op = run.slice[k]
        let markSegs = null
        if (op.t === 'del' || op.t === 'add') {
          const pairIndex = (op.t === 'del' ? run.dels : run.adds).indexOf(op)
          if (pairIndex !== -1 && pairIndex < pairs) {
            const markup = pairMarkup(run.dels[pairIndex], run.adds[pairIndex])
            if (markup) {
              markSegs = op.t === 'del' ? markup.a : markup.b
            }
          }
        }
        out.push({
          op, key, head: k === 0, run, markSegs,
          side: op.t === 'del' ? 'a' : 'b',
          idx: op.t === 'del' ? op.aIdx : op.bIdx,
        })
      }
    }
    i = j
  }
  return out
}

/** The collapse over rows: an unchanged run folds to its edges with a gap row counting what it hid. */
export function collapseRows(rows, keep = 3) {
  const out = []
  let i = 0
  while (i < rows.length) {
    if (rows[i].op.t !== 'same') {
      out.push(rows[i])
      i++
      continue
    }
    let run = i
    while (run < rows.length && rows[run].op.t === 'same') {
      run++
    }
    const length = run - i
    if (length <= keep * 2 + 1) {
      for (let k = i; k < run; k++) {
        out.push(rows[k])
      }
    } else {
      for (let k = i; k < i + keep; k++) {
        out.push(rows[k])
      }
      // The first hidden row rides the gap: the gap's block label names the block the fold
      // starts in, so a folded run reads as "N lines inside <block>" and not as a bare count.
      out.push({ gap: length - keep * 2, first: rows[i + keep] })
      for (let k = run - keep; k < run; k++) {
        out.push(rows[k])
      }
    }
    i = run
  }
  return out
}

// ---------------------------------------------------------------- the structural lens

/** The two sides' line lists a diff reads: same and del on the old side, same and add on the new. */
export function opsSides(ops) {
  const a = []
  const b = []
  for (const op of ops ?? []) {
    if (op.t === 'same' || op.t === 'del') {
      a.push(op.text)
    }
    if (op.t === 'same' || op.t === 'add') {
      b.push(op.text)
    }
  }
  return { a, b }
}

/** One line's code with string and char literals and comments blanked out, the block-comment
 *  state carried in: a brace inside a string or a comment opens no block. */
function codeOf(text, state) {
  let out = ''
  let i = 0
  while (i < text.length) {
    const two = text.slice(i, i + 2)
    if (state.inBlock) {
      if (two === '*/') {
        state.inBlock = false
        i += 2
        continue
      }
      i++
      continue
    }
    if (two === '/*') {
      state.inBlock = true
      i += 2
      continue
    }
    if (two === '//') {
      break
    }
    const quote = text[i]
    if (quote === '"' || quote === '\'') {
      i++
      while (i < text.length && text[i] !== quote) {
        if (text[i] === '\\') {
          i++
        }
        i++
      }
      i++
      out += ' '
      continue
    }
    out += text[i]
    i++
  }
  return out
}

/**
 * The block structure of one side's lines: for each line, the chain of the blocks it resides in,
 * outermost first - the member, then the if, then the else-if branch - so a change reads in the
 * block where it resides and not only in the lines around it. The scan is textual and honest
 * about it: braces outside literals and comments open and close blocks, and a block's header is
 * the text of the line that opens it. A block whose brace line is a continuation - a condition
 * wrapped over lines, the brace landing on the last of them - takes its header from the line the
 * construct starts on, because a header read off the continuation is the tail of the sentence,
 * not its subject.
 *
 * <p>Alongside the chains, each line carries an anchor: the line of the construct whose parentheses
 * are still open at this line. A change inside a wrapped condition anchors on the `else if (` line
 * that opens the condition, not on the block whose brace the condition's tail lands in; a change
 * inside a body anchors on nothing and reads in its innermost block. What a textual scan cannot
 * know - a brace inside an annotation, say - it reads as structure, which is the same mistake a
 * reader of the raw lines makes.</p>
 */
function constructHeaderOf(text) {
  let header = String(text ?? '').trim()
  if (header.startsWith('}')) {
    header = header.slice(1).trim()
  }
  const brace = header.indexOf('{')
  if (brace !== -1) {
    header = header.slice(0, brace)
  }
  return header.replace(/\s*\($/, '').trim()
}

export function blockMapOf(lines) {
  const source = lines ?? []
  const state = { inBlock: false }
  const codes = []
  const parenOpen = []
  const parenClose = []
  for (const line of source) {
    const code = codeOf(String(line ?? ''), state)
    codes.push(code)
    parenOpen.push((code.match(/\(/g) ?? []).length)
    parenClose.push((code.match(/\)/g) ?? []).length)
  }
  // The anchor of each line: the line of the construct whose parentheses are still open here,
  // or -1 when none is. A wrapped condition's tail line anchors on the `else if (` line that
  // opens the condition; a body statement anchors on nothing and reads in its innermost block.
  const anchors = []
  const anchorHeaders = []
  for (let i = 0; i < source.length; i++) {
    let balance = 0
    let anchor = -1
    for (let k = i; k >= 0; k--) {
      balance += parenOpen[k] - parenClose[k]
      if (balance > 0) {
        anchor = k
        break
      }
    }
    anchors.push(anchor)
    anchorHeaders.push(anchor === -1 ? null : constructHeaderOf(source[anchor]))
  }
  const stacks = []
  const chains = []
  for (let i = 0; i < source.length; i++) {
    const code = codes[i]
    const opens = (code.match(/{/g) ?? []).length
    const closes = (code.match(/}/g) ?? []).length
    for (let k = 0; k < closes; k++) {
      stacks.pop()
    }
    if (opens > 0) {
      // A brace line that closes a paren the previous line left open is the tail of a wrapped
      // construct: its block takes its header from the construct's start, not from the tail,
      // because a header read off the tail is the end of the sentence, not its subject.
      const tail = i > 0 && anchors[i - 1] !== -1 && parenClose[i] > 0
      const headerLine = tail ? anchors[i - 1] : i
      stacks.push({ header: constructHeaderOf(source[headerLine]) || '{' })
    }
    chains.push(stacks.map((block) => block.header))
  }
  return { chains, anchors, anchorHeaders }
}

/** The innermost block header a line resides in, or null: the block the change reads in. */
export function innermostAt(chains, idx) {
  const chain = chains?.[idx] ?? chains?.[idx - 1] ?? []
  return chain.length ? chain[chain.length - 1] : null
}

/** The tokens a line is diffed on: words, whitespace runs, punctuation runs. */
function tokens(text) {
  return text.match(/\s+|[A-Za-z0-9_$]+|[^\sA-Za-z0-9_$]/g) ?? []
}

/** The token-level LCS, prefix and suffix trimmed: a change that swaps whole words is whole words. */
const TOKEN_DP_LIMIT = 250_000

function tokenDiffOps(a, b) {
  let start = 0
  while (start < a.length && start < b.length && a[start] === b[start]) {
    start++
  }
  let endA = a.length
  let endB = b.length
  while (endA > start && endB > start && a[endA - 1] === b[endB - 1]) {
    endA--
    endB--
  }
  const ops = []
  for (let i = 0; i < start; i++) {
    ops.push({ t: 'same', text: a[i] })
  }
  const midA = a.slice(start, endA)
  const midB = b.slice(start, endB)
  if (midA.length * midB.length > TOKEN_DP_LIMIT) {
    for (const token of midA) {
      ops.push({ t: 'del', text: token })
    }
    for (const token of midB) {
      ops.push({ t: 'add', text: token })
    }
  } else {
    const n = midA.length
    const m = midB.length
    const dp = []
    for (let i = 0; i <= n; i++) {
      dp.push(new Uint32Array(m + 1))
    }
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i][j] = midA[i] === midB[j]
          ? dp[i + 1][j + 1] + 1
          : Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
    backtrackTokens(ops, midA, midB, dp)
  }
  for (let i = endA; i < a.length; i++) {
    ops.push({ t: 'same', text: a[i] })
  }
  return ops
}

function backtrackTokens(ops, midA, midB, dp) {
  let i = 0
  let j = 0
  while (i < midA.length && j < midB.length) {
    if (midA[i] === midB[j]) {
      ops.push({ t: 'same', text: midA[i] })
      i++
      j++
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      ops.push({ t: 'del', text: midA[i] })
      i++
    } else {
      ops.push({ t: 'add', text: midB[j] })
      j++
    }
  }
  while (i < midA.length) {
    ops.push({ t: 'del', text: midA[i] })
    i++
  }
  while (j < midB.length) {
    ops.push({ t: 'add', text: midB[j] })
    j++
  }
}

/** A change run short enough to char-table: the characters that changed, inside the words. */
const CHAR_RUN_LIMIT = 120
const CHAR_DP_LIMIT = 40_000

function charMiddle(a, b) {
  let start = 0
  while (start < a.length && start < b.length && a[start] === b[start]) {
    start++
  }
  let endA = a.length
  let endB = b.length
  while (endA > start && endB > start && a[endA - 1] === b[endB - 1]) {
    endA--
    endB--
  }
  const segs = []
  const push = (t, text) => {
    if (!text) {
      return
    }
    const last = segs[segs.length - 1]
    if (last && last.t === t) {
      last.text += text
    } else {
      segs.push({ t, text })
    }
  }
  push('same', a.slice(0, start))
  const midA = a.slice(start, endA)
  const midB = b.slice(start, endB)
  if (midA.length * midB.length > CHAR_DP_LIMIT) {
    push('del', midA)
    push('add', midB)
  } else {
    const n = midA.length
    const m = midB.length
    const dp = []
    for (let i = 0; i <= n; i++) {
      dp.push(new Uint32Array(m + 1))
    }
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i][j] = midA[i] === midB[j]
          ? dp[i + 1][j + 1] + 1
          : Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
    let i = 0
    let j = 0
    while (i < n && j < m) {
      if (midA[i] === midB[j]) {
        push('same', midA[i])
        i++
        j++
      } else if (dp[i + 1][j] >= dp[i][j + 1]) {
        push('del', midA[i])
        i++
      } else {
        push('add', midB[j])
        j++
      }
    }
    while (i < n) {
      push('del', midA[i])
      i++
    }
    while (j < m) {
      push('add', midB[j])
      j++
    }
  }
  push('same', a.slice(endA))
  return segs
}
