# sparse-tier-settlement

Two members are inserted at an empty base on opposite branches. The member-adding claim
settles both conflicts, which means the weaker API-shape claim is never asked and has no
resolution of its own.

That is deliberate: `conflicts` contains both detected conflicts so the report can show
what was seen and what the stronger claim settled, while `resolutions` contains only the
claim that answered. The v2 `conflictIndex` and `conflictSignature` bind that answer to
`MEMBER_ADD` at index 1. A page or checker that indexes the shorter resolution list by
the conflict index would attach it to `API_INCOMPATIBILITY` instead.

The expected facts pin both conflicts, the one resolution, and the successful review.
The real report is written under `review/build/cases/sparse-tier-settlement/report.json`
when this corpus runs.
