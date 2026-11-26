# P1F-01 discovery coverage and replay review

Last reviewed: 2026-11-25 (Asia/Jerusalem)

This is a proposed operational model, not an approved schema or an assertion
that the existing commands implement it. The initial review used local source
and documentation; no provider or database was contacted.

## Existing behavior and limits

- TMDB requests English-language movie primary-release and TV first-air date
  windows, at most 31 days. It reads at most two pages and checks IMDb IDs for
  at most the first ten distinct candidates per media type. Both media batches
  are fetched before one transaction upserts candidates and records a run.
  A failure before or during that transaction creates no successful run record.
  A non-truncated scan can still contain unchecked identities. Repeating the
  same window starts at page one and can check the same first ten again.
- TVmaze fetches and validates the full bounded country/date response before
  one transaction upserts episodes and the successful checkpoint. An empty
  response can succeed. Failure leaves any earlier checkpoint intact, so that
  checkpoint does not establish that the latest attempt succeeded. Rows absent
  from a later response are not deleted. The country schedule excludes global
  web coverage; episode airings do not establish premieres or new seasons.
- Neither provider offers a snapshot guarantee in the implementation. Even a
  full page traversal is evidence of a successful observation at that time,
  not proof of an immutable or exhaustive historical catalog. A provider can
  revise dates or ordering between requests. Existing TMDB run rows also lack
  per-candidate membership and failed-attempt evidence; they cannot be used to
  reconstruct a complete work queue retroactively.

## Proposed coverage and replay rules

Use separate units for TMDB media type, inclusive date window and query filters,
and for TVmaze country and date. Record query version and observation time so
different filters or future source behavior are not conflated. A later schedule
may advance only across contiguous successful units under the same query scope;
gaps stay visible and retryable. This is an observation watermark, not a claim
that the provider will never change. Revisit a configurable overlap and allow
explicit historical replay; choose its policy after the manual full run.

For TMDB, retry a capped window by splitting it into disjoint inclusive date
subwindows until each is observed without the page cap. Always begin a subwindow
at page one; never store a page offset as a resume cursor. A capped single day
cannot be split further by date: mark it unresolved, report it, and do not
advance coverage through it. A further partition would need verified,
exhaustive, non-overlapping provider filters and a separate design. Treat
missing or inconsistent page metadata, request failures, malformed payloads,
and transaction failures as failed units, never complete. Record the scope,
outcome and counts for each attempt, including failed attempts if persistence is
available; failure to record an attempt must itself be visible to the operator.
Source changes while pages are fetched still limit the meaning of a successful
scan, even when all pages reported at that time were read.

Identity resolution is a separate durable work queue keyed by TMDB media type
and source ID, not a condition silently inferred from page completion. Enqueue
all observed candidates needing a check and process bounded batches fairly so
replaying page one cannot starve later IDs. Distinguish unchecked, attempted
without an IMDb ID, linked, conflict and failed/retryable outcomes. Preserve
verified links and exact source IDs; retry policy for unmatched and conflict
outcomes needs an explicit decision. Report scan coverage and identity backlog
separately. Neither an empty scan nor a scan with no unchecked IDs proves a
provider will not add or revise a record later.

| Observation | TMDB date unit | TVmaze country/date unit |
| --- | --- | --- |
| Successful empty | Record an observed empty scan; eligible for contiguous observation watermark, identity queue unchanged. | Atomically record a successful empty response and checkpoint; eligible for contiguous observation watermark. |
| Successful complete response | Record a non-capped observation and enqueue identities; identity processing may remain pending. | Atomically upsert validated episodes and checkpoint the response. |
| Capped or incomplete | Mark partial; split and retry from page one. A capped single day remains unresolved. | A size limit, malformed response, or any incomplete processing is a failure, not a partial checkpoint. |
| Failed attempt | Do not mark the unit complete or advance through it. Retry the same scope; retain earlier successful evidence separately. | Do not change observations or successful checkpoint. Report the failed attempt separately from any earlier success. |
| Replay | Upsert by media type and TMDB ID; do not duplicate candidates or erase trusted links. Reassess current source results. | Upsert by country and episode ID; update the checkpoint only with the successful transaction. Do not infer deletion from absence. |

Successful units can later become stale; an unsuccessful replay must not erase
the prior observation, but must not be presented as a fresh success either.
Future release, season and episode event models need their own evidence and
rules; a TVmaze airing is not automatically a premiere or season event.

## Synthetic validation plan

Use fixtures and fakes, with a disposable PostgreSQL target only when separately
authorized. Cover empty and nonempty complete units, capped multi-day splitting,
an unsplittable capped day, shifting page contents, malformed metadata, request
and transactional failure, and an earlier success followed by failed replay.
Check that gaps block a contiguous watermark and that adjacent inclusive splits
have neither missing nor duplicated dates. Verify bounded identity batches make
progress beyond the first ten, preserve trusted links and report conflicts.
Replay identical and changed observations and verify source-key uniqueness,
atomic checkpoints, no inferred deletions, and separate event meanings. Include
TVmaze empty schedules, multiple countries, oversized or invalid responses, and
rollback. Tests must describe observed coverage rather than assert a stable
snapshot that the provider does not promise.

## Decision and next step

This review recommends date splitting and a separate identity queue over
resuming mutable page offsets. Before implementation, prepare a concrete G2
proposal for persistence, command behavior, transaction boundaries, bounded
budgets, failure reporting, migration and rollback. Migration creation and
execution require their own explicit authorization. A manual full run and any
credentialed validation also need authorization for the specific target; the
schedule remains undecided.
