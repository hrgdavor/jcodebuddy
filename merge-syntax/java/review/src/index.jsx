/**
 * The review page's composition root (P-22): the shared state lives in store.js, every view
 * component is a file under components/, and this file imports them explicitly, wires the view
 * switching and the URL route, and mounts <App />. The report payload is a static import (build.js
 * aliases the specifier to `.generated/report.js`; jsxed's per-file transform carries no alias, so
 * edit-review.js materializes the same name as a node_modules stub re-exporting that generated
 * file: one source, both resolvers), so every module of the bundle has it at evaluation time and
 * store.js can create its signals at module level. The mount order is unchanged: all state exists
 * before this file mounts <App />.
 */
import { insert } from '@jsx6/jsx6'
import { signal, $C } from '@jsx6/signal'
import { report, reportSource, isSample } from 'review-report-data'
import {
  $accepted,
  $change,
  $selected,
  docsBackHref,
  exampleMode,
  firstSelectionFor,
  initialFile,
  initialRoute,
  layoutGen,
} from './store.js'
import { runStatus } from './status.js'
import { parseRoute, serializeRoute } from './routing.js'
import { jumpEntries } from './sourcePanes.js'
import { initialView, normalizeView } from './views.js'
import { isServed } from './save.js'
import { DetailBar, FileSection, FileShell } from './components/Detail.jsx'
import { ExportBar } from './components/ExportBar.jsx'
import { Launcher } from './components/Launcher.jsx'
import { MergePrep } from './components/MergePrep.jsx'
import { MovesView } from './components/MovesView.jsx'
import { Summary, SummaryFiles } from './components/Summary.jsx'

function App() {
  const files = report.files ?? []
  // Nodes-only array, for the reason in SummaryFiles' $counts: no bare strings or nulls in a
  // computed's value. The run head lives in the summary now: it is a fact about the run, and the
  // run's facts belong with the run's view.
  const $runhead = $C(() => {
    const totals = runStatus(files, $accepted())
    return [
      <span>{files.length} file(s) · </span>,
      <b>{totals.decided}</b>,
      <span> decided by the tool · </span>,
      <b>{totals.accepted}</b>,
      <span> accepted by you</span>,
      ...(totals.acceptedInOneAction
        ? [<span> (</span>, <b>{totals.acceptedInOneAction}</b>, <span> in one action)</span>]
        : []),
      <span> · </span>,
      <b class={totals.open ? 'open' : 'none'}>{totals.open}</b>,
      <span> open</span>,
    ]
  })
  const $section = $C(() => {
    // The one subscription to the layout: the pane↔diff boundary re-evaluates the section (the
    // strip appears or goes, the action bar stays); pane-to-pane switches do not reach it.
    layoutGen()
    // And the one to the selection: a different change rebuilds the section — the strip's
    // highlight moves and the action bar swaps to the new change's decisions. The EDITOR SET is
    // deliberately NOT in here: it is the fixed frame `$filePane` mounts once per file and
    // updates in place (EditorSet's docstring) — rebuilding three full-file views to move a
    // highlight is the 1000ms clear-then-show the reviewer reported (2026-12-25).
    $change()
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <FileSection file={file} /> : null
  })
  // The open file's persistent shell: the editor frame plus a slot the section binds into on a
  // microtask (the section's own binding swaps on $change; the frame's hosts stand). Computed over
  // $selected ONLY — a sourced file's frame never depends on the selection: no signal renders the
  // editors' DOM, and no selection change re-evaluates this computed. The layout boundary is NOT a
  // dependency either — the editor set hides across it (applyLayout's display pass), it is never
  // deleted here.
  const $filePane = $C(() => {
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <FileShell file={file} section={$section} /> : null
  })
  // The detail view's top-bar controls rebuild with the open file, so the jump dropdown always
  // lists the file on screen. A computed created once here and subscribed once, for the reason at
  // $view below — App is rendered once and never rebuilt.
  const $detailBar = $C(() => {
    const file = files.find((candidate) => candidate.filePath === $selected()) ?? files[0] ?? null
    return file ? <DetailBar file={file} /> : null
  })

  /**
   * The view the top nav switches between: init (the launcher), summary (the run), detail (the
   * open file's conflicts). A signal because the nav's own highlight is a computed over it:
   * created once here, subscribed once, because App is rendered once and never rebuilt. The view
   * CONTAINERS are shown and hidden imperatively instead, so switching a view re-creates no
   * subtree and multiplies no subscription. The route names the view first: a `?view=` deep link
   * (and an editing set's `previewQuery`, which opens the preview on its view through this same
   * routing) lands on that view even in example mode; only when the route names none do the
   * defaults apply — a `?file=` deep-link opens on detail (`initialView` in views.js), the rule
   * the page has always had, and example mode opens read-only on the example itself.
   */
  const $view = signal(
    normalizeView(initialRoute.view) ?? (exampleMode ? 'detail' : initialView(files, initialRoute.file)),
  )
  const refs = { init: null, summary: null, moves: null, detail: null, detailbar: null }
  const paintViews = () => {
    const view = $view()
    if (refs.init) refs.init.style.display = view === 'init' ? '' : 'none'
    if (refs.summary) refs.summary.style.display = view === 'summary' ? '' : 'none'
    if (refs.moves) refs.moves.style.display = view === 'moves' ? '' : 'none'
    if (refs.detail) refs.detail.style.display = view === 'detail' ? '' : 'none'
    // The top bar's detail controls belong to detail and to no other view.
    if (refs.detailbar) refs.detailbar.style.display = view === 'detail' ? '' : 'none'
  }
  const showView = (view) => {
    $view(view)
    paintViews()
  }
  /**
   * The route the current state serializes to, and the one writer of the URL on navigate: pushState
   * keeps back/forward moving through views and files (the wiring store.js's route note promises).
   * serializeRoute's fixed parameter order lets a candidate be compared to the current URL, so a
   * switch that does not change the route adds no history entry. A file:// document has no usable
   * history; the try/catch leaves the URL alone there.
   */
  const routeNow = (view) => ({ view, file: $selected() || null, change: $change()?.id ?? null })
  const pushRoute = (route) => {
    try {
      const search = serializeRoute(route)
      if (search === serializeRoute(parseRoute(window.location.search))) return
      // pushState(state, title, url): the search is the URL, so it goes in the third slot.
      window.history.pushState(null, '', search)
    } catch {
      // No history API (file://): the view still switches, the URL just does not follow.
    }
  }
  const setView = (view) => {
    showView(view)
    pushRoute(routeNow(view))
  }
  const navButton = (view, label) => {
    const $class = $C(() => `navbtn${$view() === view ? ' current' : ''}`)
    return (
      <button type="button" class={$class} onclick={() => setView(view)}>
        {label}
      </button>
    )
  }
  return (
    <div
      class="approot"
      oncreate={() => {
        // Back/forward through the routes pushState wrote: apply the named view, file and change.
        // showView, not setView — a popstate must not write a history entry of its own.
        window.addEventListener('popstate', () => {
          const route = parseRoute(window.location.search)
          const nextFile =
            route.file && files.some((file) => file.filePath === route.file) ? route.file : null
          if (nextFile && nextFile !== $selected()) {
            $selected(nextFile)
            const entries = jumpEntries(nextFile)
            const wanted = route.change ? entries.find((entry) => entry.id === route.change) : null
            $change(wanted ?? entries[0] ?? null)
          } else if (route.change && route.change !== $change()?.id) {
            const wanted = jumpEntries($selected()).find((entry) => entry.id === route.change)
            if (wanted) $change(wanted)
          }
          if (route.view && route.view !== $view()) showView(route.view)
        })
      }}
    >
      {/* One slim top bar: the view switch always, the detail controls only in detail. */}
      <nav class="topbar">
        {exampleMode ? (
          <a class="navbtn" href={docsBackHref(initialFile())}>← docs</a>
        ) : (
          <>
            {navButton('init', 'init')}
            {navButton('summary', 'summary')}
          </>
        )}
        {/* The moves view is the move map's triage page: it exists only when the report carries a
            preparation run, so the nav button appears only then - a view with nothing to triage is
            an empty promise. */}
        {report.mergePrep?.preparations?.length ? navButton('moves', 'moves') : null}
        {navButton('detail', 'detail')}
        <span
          class="topbar-detailwrap"
          oncreate={(el) => {
            refs.detailbar = el
            el.style.display = $view() === 'detail' ? '' : 'none'
          }}
        >
          {$detailBar}
        </span>
        {/* The repository-level recovery control lives in the top bar, visible from every view:
            the reviewer spots a move-caused merge while looking at its conflicts, and the undo +
            prepare click should not require navigating to a view first. Served-only. */}
        {isServed() && !exampleMode ? <MergePrep /> : null}
      </nav>
      <div
        class="view view-init"
        oncreate={(el) => {
          refs.init = el
          el.style.display = $view() === 'init' ? '' : 'none'
        }}
      >
        {isServed() ? (
          <Launcher />
        ) : (
          <div class="note">
            the analysis launcher needs the served page; this one is opened as a file, so it reviews the
            report inlined in it.
          </div>
        )}
      </div>
      <div
        class="view view-summary"
        oncreate={(el) => {
          refs.summary = el
          el.style.display = $view() === 'summary' ? '' : 'none'
        }}
      >
        <h1>
          {exampleMode ? (report.reportTitle ?? 'merge-syntax resolver examples') : 'merge-java resolution report'}{' '}
          {exampleMode ? (
            <span class="badge sample">generated example · read only</span>
          ) : isSample ? <span class="badge sample">sample data</span> : <span class="badge">live report</span>}
        </h1>
        <div class="source">
          schema v{report.schemaVersion} · from <code>{reportSource}</code>
        </div>
        {report.schemaVersion < 2 ? (
          <div class="note">
            this report predates explicit conflict-to-resolution bindings. Its conflicts are
            shown as recorded, but decisions cannot be accepted from it; re-run the merge
            analysis to produce a schema v2 report.
          </div>
        ) : null}
        <Summary summary={report.summary ?? {}} files={files} />
        {files.length ? (
          <div class="summarybody">
            <div class="runhead" layout>{$runhead}</div>
            <SummaryFiles
              files={files}
              onOpen={(path) => {
                $selected(path)
                // The new file's first change is the selection: the editor set opens on it.
                $change(firstSelectionFor(path))
                setView('detail')
              }}
            />
            {/* The export bar belongs with the summary: decisions and export are a run-level act,
                and the detail view is for the work itself. */}
            {exampleMode ? null : <ExportBar branchName={files[0]?.branchName ?? ''} />}
          </div>
        ) : (
          <div class="note">No files in this report.</div>
        )}
      </div>
      <div
        class="view view-moves"
        oncreate={(el) => {
          refs.moves = el
          el.style.display = $view() === 'moves' ? '' : 'none'
        }}
      >
        <MovesView />
      </div>
      <div
        class="view view-detail"
        oncreate={(el) => {
          refs.detail = el
          el.style.display = $view() === 'detail' ? '' : 'none'
        }}
      >
        {exampleMode ? (
          <div class="note" style="margin: 6px 2px 0">
            {report.reportTitle ?? 'merge-syntax resolver example'} · actual resolveMerge result,
            rendered by the review app in read-only example mode.
          </div>
        ) : null}
        {files.length ? (
          <div class="rundetail">
            {/* The open file is a computed child over $selected ONLY: selecting another file
                re-evaluates it and the frame is rebuilt around the new file's sources. A
                SELECTION change never reaches this computed — the section below the editor set
                binds to $change on its own slot (FileShell's attachSectionSlot), so the editors
                stand through every jump (FileShell's and EditorSet's docstrings). */}
            {$filePane}
          </div>
        ) : (
          <div class="note">No files in this report.</div>
        )}
      </div>
    </div>
  )
}

insert(document.getElementById('app') ?? document.body, <App />)
