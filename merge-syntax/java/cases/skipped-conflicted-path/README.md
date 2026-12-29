# skipped-conflicted-path

This case is index-only on purpose: the path is at conflict stages 2 and 3, but the working
tree has no file for it. `MergeReviewTool` reports the path under `skipped` instead of
pretending it was analyzed.

A skipped conflicted path is unfinished review work. The report has no analyzed files and a
zero conflict count, so before the completion fix the aggregate looked clean and exited 0.
The expected facts pin `skipped: true`, an empty file list and exit 1.

Omitting `conflicted.java` is what creates this shape; the corpus builder requires
`"skipped": true` in `expected.json` so a missing fixture is not silently accepted. The
review's report lands under `review/build/cases/skipped-conflicted-path/report.json`.
