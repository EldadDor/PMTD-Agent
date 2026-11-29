# Current phase

Last reviewed: 2026-11-29 (Asia/Jerusalem)

**Phase 1F — Deferred discovery, AI and MVP acceptance**

Phase 1E closed with G4 approval after delivery of the V6 follow-up.
[Closure evidence](archive/complete_phases.md#phase-1e--notifications-and-feedback).

| ID | Task / scope | Status | Gate | Request / decision / evidence | Last reviewed |
| --- | --- | --- | --- | --- | --- |
| P1F-06 | Implement approved maintenance refactor: Spring wiring and XML query catalog | In progress | — | G0, G1 and G2 authorized on 2026-11-29. User authorized committing current work on 2026-11-29. [Progress and remaining work](refactoring-maintenance-plan.md#p1f-06-implementation-in-progress): runtime SQL extracted and first command converted; other command wiring and disposable PostgreSQL validation remain. | 2026-11-29 |
| P1F-01 | Review manual discovery coverage and safe resume rules | In progress | — | G2 approved on 2026-11-27; identity media filter implemented and offline checks passed. The focused disposable PostgreSQL test passed on 2026-11-27; the authorized TV assessment processed 60 identities on 2026-11-27, leaving 66 TV items pending; see [bounded TV identity proposal](discovery-resume-design.md#bounded-tv-identity-proposal). The approved follow-up preview displayed 69 reviewable titles, including 29 additional TV series; the user reviewed pages 1–3 and added explanations. A private assessment identifies recommendation-quality follow-up. TV identity and capped days remain open. | 2026-11-28 |
| P1F-04 | Add actor preference signals to recommendation ranking | In progress | — | User requested actor-aware MVP ranking on 2026-11-28; G0 scope and G1 intake authorized by the request; G2 approved for synthetic scoring on 2026-11-28. [Synthetic scoring](actor-preference-proposal.md#synthetic-implementation-and-verification) passed 99 offline tests; [Opt-in preview and V8](actor-preference-proposal.md#implementation-and-offline-checks) implemented; 110 offline tests passed. Full disposable PostgreSQL validation through V8 passed 44 tests on 2026-11-28; V8 applied and verified on `pmtd_agent.pmtd` on 2026-11-28 after user approval. Actor preferences and live cast collection remain outstanding. | 2026-11-28 |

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

The initial Spark explanation screen and laptop adapter verification are
complete. The comparison across model sizes remains open.
