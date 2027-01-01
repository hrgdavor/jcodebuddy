import { $C } from '@jsx6/signal'
import {
  CLASS_LABELS,
  classCounts,
  displayTally,
  isCompareOnlyFile,
  isGeneratedFile,
  sidesDiffer,
} from '../classes.js'
import { fileHidden, filterTotals, loadFilters, saveFilters } from '../filters.js'
import { decisionTallies, fileBadge, fileStatus } from '../status.js'
import { $accepted, $rejected } from '../store.js'
import { CLASS_HINTS } from './classHints.js'

const percent = (part, whole) => (whole === 0 ? 0 : Math.round((part / whole) * 100))

function Chip(props) {
  const { label, value, tone, hint } = props
  return (
    // `x-if` is a host-tag directive, so a component that callers show or hide takes it as a prop
    // and puts it on its own root; `?? true` keeps an unconditional use visible.
    <div class="chip" title={hint ?? null} x-if={props['x-if'] ?? true}>
      <span class="k">{label}</span>
      <span class="v" style={tone ? `color:${tone}` : null}>
        {value}
      </span>
    </div>
  )
}

export function Summary({ summary, files = [] }) {
  const generated = files.filter(isGeneratedFile)
  const generatedCount = generated.length || (summary.generatedFiles ?? 0)
  const compareOnly = files.filter(isCompareOnlyFile)
  // The generator-drift signal (the ask of 2026-12-28, second report): generated files whose
  // latest-generated (ours) and incoming (theirs) sides differ — the count sits beside the
  // generated chip so drift is visible at a glance, and each file opens to the comparison.
  const generatedDiffer = generated.filter(sidesDiffer).length
  const tally = generatedCount > 0 || compareOnly.length > 0 ? displayTally(files) : null
  const conflicts = tally ? tally.conflicts : (summary.conflicts ?? 0)
  const auto = tally ? tally.auto : (summary.autoResolutions ?? 0)
  const review = tally ? tally.review : (summary.reviewResolutions ?? 0)
  const manual = tally ? tally.manual : (summary.manualResolutions ?? 0)
  const suggestions = tally ? tally.suggestions : (summary.suggestionResolutions ?? 0)
  return (
    <div>
      <h2>Summary</h2>
      <div class="chips" layout>
        <Chip label="replayed" value={summary.replayedDecisions ?? 0} />
        <Chip label="files" value={summary.files ?? 0} />
        <Chip label="review" value={review} tone="var(--review)" />
        <Chip
          x-if={compareOnly.length > 0}
          label="compare-only"
          value={compareOnly.length}
          tone="var(--class-compare)"
          hint="declared compare-only: visible for review, never merged or applied — updated by hand"
        />
        <Chip label="auto" value={auto} tone="var(--auto)" />
        <Chip label="clean" value={summary.cleanFiles ?? 0} />
        <Chip label="conflicts" value={conflicts} />
        <Chip label="unclassified" value={summary.leftoverBlocks ?? 0} tone="var(--manual)" />
        {/* The auto-merge guard's batch tally (AutoMergeGuard): lines of git's own auto-merge the
            tooling failed to keep verbatim. Zero is the normal state — the chip says so; a positive
            count is a tooling failure the reviewer must see before trusting the run. */}
        <Chip
          label="auto-merge guard"
          value={summary.autoMergeGuardViolations ?? 0}
          tone={(summary.autoMergeGuardViolations ?? 0) > 0 ? 'var(--manual)' : undefined}
        />
        <Chip label="manual" value={manual} tone="var(--manual)" />
        <Chip label="dry run" value={String(summary.dryRun ?? false)} />
        <Chip label="suggestions" value={suggestions} tone="var(--review)" />
        <Chip label="unapplied replays" value={summary.unappliedReplays ?? 0} tone="var(--manual)" />
        <Chip label="fully resolved" value={String(summary.fullyResolved ?? false)} />
        <Chip
          x-if={generatedCount > 0}
          label="generated"
          value={generatedCount}
          tone="var(--class-generated)"
          hint="rebuild after the merge instead of merging — their blocks leave the tallies and Apply to files skips them; the file list badges them and the filter bar hides them"
        />
        <Chip
          x-if={generatedDiffer > 0}
          label="generated differ"
          value={generatedDiffer}
          tone="var(--manual)"
          hint="generated files whose latest-generated (ours) and incoming (theirs) sides differ — check the generator"
        />
      </div>
      <div class="note">
        {percent(auto, conflicts)}% of conflicts were resolved without asking;{' '}
        {percent(review + manual + suggestions + (summary.unappliedReplays ?? 0), conflicts)}% need a
        human.
      </div>
      {/* No wall of paths here (the ask of 2026-12-28: "this list of files in summary is
          pointless"): the GENERATED chip carries the count and the policy in its hint, every
          generated row wears the generated badge, and the filter bar hides them — the list the
          summary used to print named files the reviewer never acts on here (Apply to files
          skips them; the rebuild happens outside the tool). */}
      <div class="note" style="color: var(--manual)" x-if={(summary.autoMergeGuardViolations ?? 0) > 0}>
        The auto-merge guard found {summary.autoMergeGuardViolations} line(s) where the tooling changed
        what git merged on its own — the files below carry the verdicts; do not trust those files'
        unconflicted parts until a person looks.
      </div>
    </div>
  )
}

/**
 * The summary view's file list: every file of the run with its status and the decisions taken on
 * it so far — the accepted and rejected tallies from the `$accepted`/`$rejected` signals — and one
 * click into that file's detail.
 *
 * <p>The row's badge is the awareness fact the user asked for (`fileBadge`): a file git could
 * not resolve alone says `conflicted — N block(s)` and keeps the decision tallies beside it; a
 * file git merged alone says `clean — git merged alone, N change(s)` (or "no changes") — the
 * changes count IS its row, because a clean file has no decisions to tally.</p>
 *
 * <p>The rows are computeds because the tallies move while the page is open (an accept happens in
 * detail) and jsx6 subscribes signals only. Reading them once at mount would freeze the list at
 * its first values — the dead file list found on 2026-12-24. The detail rebuild moved this list
 * from the detail view to the summary: it is how a reviewer picks the file to work on, and picking
 * is a run-level act.</p>
 *
 * <p>Beside the status badges, the file's change classes (classes.js) ride as count badges — the
 * user's ask of 2026-12-26: which changes are trivial, which are still conflict, which our
 * tooling resolved, and how many of each the file carries. The merge view marks every change
 * region with a coloured gutter icon in the same three colours while scrolling, so the list's
 * badges and the panes' markers are one vocabulary.</p>
 *
 * <p>The list carries two view filters above it (the ask of 2026-12-28: "filter view to see/unsee
 * generated and trivial so I can focus on conflicts" — filters.js): <b>hide generated</b> drops
 * the report's generated rows, <b>hide trivial</b> drops the files git merged alone with nothing
 * a human must decide. Both are off by default, remembered across visits, and flip the rows'
 * visibility imperatively — the rows themselves are never re-created by a toggle.</p>
 */
export function SummaryFiles({ files, onOpen }) {
  // The two view filters (the ask of 2026-12-28: hide generated and trivial to focus on the
  // conflicts). Plain state, not signals, for the cardUi reason (store.js): the rows are rendered
  // once and a toggle flips their visibility IMPERATIVELY — a signal read inside this list would
  // rebuild every row (and re-create every row's value computeds) on each toggle, which is exactly
  // the subscription-multiplying leak the Map pattern exists to prevent. The choices are
  // remembered across visits through localStorage (filters.js).
  const filters = loadFilters()
  const totals = filterTotals(files)
  const rowEls = []
  const filterRefs = { note: null }
  const applyFilters = () => {
    let shown = 0
    files.forEach((file, index) => {
      const el = rowEls[index]
      if (!el) return
      const visible = !fileHidden(file, filters)
      el.style.display = visible ? '' : 'none'
      if (visible) shown++
    })
    if (filterRefs.note) {
      filterRefs.note.textContent = `showing ${shown} of ${files.length}`
    }
  }
  const onFilterToggle = (field) => (event) => {
    filters[field] = event.target.checked === true
    saveFilters(filters)
    applyFilters()
  }
  return (
    <nav class="summaryfiles">
      <h2>Merge run</h2>
      <div class="summaryfilters">
        <label title="hide files the report marks generated — they are rebuilt after the merge, not merged">
          <input
            type="checkbox"
            checked={filters.hideGenerated}
            onchange={onFilterToggle('hideGenerated')}
          />
          hide generated ({totals.generated})
        </label>
        <label title="hide files git merged alone with nothing a human must decide — every change trivial, no block, no leftover">
          <input
            type="checkbox"
            checked={filters.hideTrivial}
            onchange={onFilterToggle('hideTrivial')}
          />
          hide trivial ({totals.trivial})
        </label>
        <span
          class="note"
          oncreate={(el) => {
            filterRefs.note = el
            // The first application runs after the mount pass, when every row's element exists.
            queueMicrotask(applyFilters)
          }}
        >
          showing {files.length} of {files.length}
        </span>
      </div>
      <ul>
        {files.map((file, index) => {
          // The row's badge set is fixed for this row's lifetime — the report decides the file's
          // class — so it is constructed once here, and only VALUES move on signal ticks: the
          // tallies and the status bind to stable text nodes, the finished-here segment to stable
          // hidden nodes (x-if). No signal returns JSX (jsxed plan 41, the signal-render
          // antipattern): this DOM is built once and patched in place, never rebuilt per accept.
          const badge = fileBadge(file)
          const guard = file.autoMergeGuard
          // The file's change classes (classes.js) as count badges — the user's ask: "visually
          // in listings when looking at file list if it has and how many of those changes".
          // The same three colours the merge view's gutter scroll marker draws its icons in,
          // so one vocabulary spans both places; the tooltip says what each class means.
          const classBadges = classCounts(file).map(({ kind, count }) => (
            <span key={kind} class={`badge cls-${kind}`} title={CLASS_HINTS[kind]}>
              {count} {CLASS_LABELS[kind]}
            </span>
          ))
          // The auto-merge guard's verdict on this file (AutoMergeGuard, via the report): when the
          // tooling changed lines git merged on its own, the file says so HERE — a red badge with
          // the violation count and the first disagreement named, beside the class counts.
          const guardBadge =
            guard?.checked && (guard.violations ?? []).length > 0
              ? [
                  <span
                    key="guard"
                    class="badge cls-conflict"
                    title={`The tooling changed ${guard.violations.length} line(s) git merged on its own — the file's unconflicted parts cannot be trusted until a person looks. First: ${guard.violations[0].check} at git line ${guard.violations[0].gitLine}.`}
                  >
                    guard: {guard.violations.length}
                  </span>,
                ]
              : []
          const blocks = (file.conflicts ?? []).length
          // A compare-only file's row says ONE thing (classes.js): visible for review, never
          // merged or applied — the decision tallies would be work nobody does on it, so the
          // row carries the compare-only badge instead. The block count is a report fact: static.
          const compareBadge = (
            <span
              class="badge cls-compare"
              title="compare-only — visible for review, never merged or applied; update it by hand"
            >
              {blocks
                ? `compare-only · ${blocks} block(s) — review, not merged`
                : 'compare-only — review, not merged'}
            </span>
          )
          // A generated file's row says ONE thing: it is rebuilt after the merge, not merged
          // (classes.js, the ask of 2026-12-28). The change-class badges and the decision
          // tallies would be work nobody does on it — Apply to files skips it and the summary
          // lists it for rebuild — so the row carries the generated badge instead.
          const generatedBadge = (
            <span
              class="badge cls-generated"
              title="generated output — rebuild it after the merge instead of merging; Apply to files skips it; the summary counts it in the generated chip"
            >
              {blocks
                ? `generated · ${blocks} block(s) — rebuild after the merge`
                : 'generated — rebuild after the merge'}
            </span>
          )
          // The reactive values of the row, as value-only computeds: $C is a value channel (jsxed
          // plan 41 § 1.3), so it returns numbers and strings, and the DOM binding subscribes them
          // to the stable nodes below. An accept or reject tick patches those nodes in place.
          const $status = $C(() => fileStatus(file, $accepted()))
          const $tallies = $C(() => decisionTallies(file, $accepted(), $rejected()))
          const $acceptedCount = $C(() => $tallies().accepted)
          const $rejectedCount = $C(() => $tallies().rejected)
          const $openCount = $C(() => $status().open)
          const $rejectedClass = $C(() => ($tallies().rejected ? 'open' : 'none'))
          const $openClass = $C(() => ($status().open ? 'open' : 'none'))
          const $finishedHere = $C(() => Boolean($status().finishedHere))
          // The row's shape, chosen once: the file's class cannot change while the page is open.
          let counts
          if (isCompareOnlyFile(file)) {
            counts = [compareBadge, ...guardBadge]
          } else if (isGeneratedFile(file)) {
            counts = [generatedBadge, ...guardBadge]
          } else if (badge.kind === 'clean') {
            counts = [<span class="badge">{badge.label}</span>, ...classBadges, ...guardBadge]
          } else {
            counts = (
              <>
                <span class="badge warn">{badge.label}</span>
                <span x-if={$finishedHere}> · </span>
                <b class="accepted" x-if={$finishedHere}>nothing open here</b>
                <span> · accepted </span>
                <b class="accepted">{$acceptedCount}</b>
                <span> · rejected </span>
                <b class={$rejectedClass}>{$rejectedCount}</b>
                <span> · </span>
                <b class={$openClass}>{$openCount}</b>
                <span> open</span>
                {classBadges}
                {guardBadge}
              </>
            )
          }
          return (
            <li oncreate={(el) => { rowEls[index] = el }}>
              <button type="button" class="filestate" onclick={() => onOpen(file.filePath)}>
                <span class="filename">{file.filePath}</span>
                <span class="filecounts">{counts}</span>
              </button>
            </li>
          )
        })}
      </ul>
    </nav>
  )
}
