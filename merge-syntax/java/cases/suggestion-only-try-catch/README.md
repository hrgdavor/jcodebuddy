# suggestion-only-try-catch

One branch wraps a method body in try/catch; the other adds a statement inside the wrapped
body. The merge is not applied: both detected conflicts carry `SUGGESTION` resolutions,
which need a person to accept or refuse them.

This is the false-clean regression case. Before the completion fix the aggregate counted
only review/manual conflicts, so this run said `fullyResolved=true` and exited 0 while
nothing had been applied. The expected facts now require two suggestions, no automatic
resolution, a pending human decision and exit 1.

The real report is written under `review/build/cases/suggestion-only-try-catch/report.json`
when this corpus runs.
