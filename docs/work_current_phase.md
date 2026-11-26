# Current phase

Last reviewed: 2026-11-26 (Asia/Jerusalem)

**Phase 1F — Deferred discovery, AI and MVP acceptance**

Phase 1E closed with G4 approval after delivery of the V6 follow-up.
[Closure evidence](archive/complete_phases.md#phase-1e--notifications-and-feedback).

| ID | Task / scope | Status | Gate | Request / decision / evidence | Last reviewed |
| --- | --- | --- | --- | --- | --- |
| P1F-01 | Review manual discovery coverage and safe resume rules | In progress | — | Discovery and [live assessment](discovery-resume-design.md#live-assessment-results) are recorded in `db99813`. G2-approved [pagination](discovery-resume-design.md#candidate-review-pagination-proposal) passed offline and disposable checks. The user authorized the application preview, which displayed all 40 reviewable titles across three pages. TV identity and capped days remain open. | 2026-11-26 |

TMDB fetches at most two pages and checks IMDb identity on at most ten
candidates per media type. It records page counts and truncation per run.
A capped run is partial. A completed page scan can still leave unchecked
identities. TVmaze checkpoints a successful country/date response in the same
transaction as its episode upserts. That checkpoint describes the country
schedule response. Global web coverage and removal of previously observed
episodes require separate rules.

The approved G2 design defines coverage units and replay behavior, including
unresolved single-day TMDB caps and failed TVmaze replays. Choose schedule
times after the manual full run.

The live assessment exercised TMDB resume and identity processing. TVmaze
identity, season and episode work remain on the roadmap.

The initial Spark explanation screen is complete. Adapter design and the
planned comparison across model sizes remain on the Phase 1F roadmap.
