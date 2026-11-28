# P1F-01 manual discovery resume design — G2 request

Last reviewed: 2026-11-26 (Asia/Jerusalem)

The user approved this design at G2 and separately authorized creation of V7
on 2026-11-25. V7 execution was subsequently authorized and performed first on
a disposable test database and then on `pmtd_agent.pmtd`. Live provider requests
and discovery writes remain subject to separate authorization.

## Scope and operator interface

Add a separate resumable manual TMDB command, leaving the existing bounded
import and preview intact. It uses the existing English, non-adult filters and
movie primary-release / TV first-air dates. The operator supplies an inclusive
1–31 day window and chooses a new job or a job UUID to resume. A new job creates
one root unit per media type. Resume processes only pending and failed units;
an unresolved one-day cap remains visible, with an explicit option to retry it
from page one. Successful units are not silently reclassified by a later run.
Use a new job for deliberate historical replay.

Proposed syntax, with the existing postgres/local profiles:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-resume-from=2026-11-01 --tmdb-resume-to=2026-11-21
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-resume-job=<uuid>
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-resume-job=<uuid> --tmdb-resume-retry-capped
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-identity-batch=20
```

The command prints the job ID, scope, counts by unit outcome, identity backlog,
and a clear complete/partial/failed result. It exits nonzero if any leaf is
failed, pending or unsplittably capped, or if persistence fails. A budget stop
is partial, not success. Complete means only that all leaves were observed
without the page cap, not that the provider supplied a stable snapshot or that
identity work is complete. Run budgets: at most 50 discovery HTTP requests
(including retries), 90 seconds and 31 days per invocation; process units in
media/date order. A budget stop leaves untouched work pending. Identity batches
accept 1–20 items, use at most 60 HTTP requests including retries and 90 seconds,
and report pending, attempted, linked, unmatched, conflict and failed counts.
No automatic scheduler, overlap policy, global watermark, release-event model,
or new external dependency is included. Current versions remain unchanged.

## Data and recovery

Propose a new forward migration, `V7__discovery_resume.sql`; do not modify V1–V6.
The migration will define the following tables with `NOT NULL`, foreign keys,
check constraints for enum values, valid dates and positive IDs, and indexes
supporting the work selection order. Exact SQL is to be reviewed before migration
creation and execution authorization:

- `discovery_job`: UUID primary key, requested inclusive dates, fixed query
  version `tmdb-en-v1`, creation time. Existing historical run rows are retained
  and are not promoted to completed jobs.
- `discovery_unit`: UUID primary key, job FK, media (`movie` or `tv`), inclusive
  dates, optional parent unit FK, state (`pending`, `split`, `complete`,
  `failed`, `capped`), last attempt timestamp and bounded error category.
  Unique `(job_id, media_type, date_from, date_to)`; children partition their
  parent at the midpoint into `[from, midpoint]` and `[midpoint+1, to]`.
  A capped multi-day response and creation of both pending children are one
  transaction. A capped one-day leaf is `capped`. Only leaves count toward job
  outcome. Failure preserves the unit for a future resume.
- `discovery_attempt`: UUID primary key, unit FK, start/end timestamps, outcome
  (`complete`, `split`, `capped`, `failed`), pages and candidate count when
  available, and a non-sensitive error category. Append on each terminal
  attempt; do not store response bodies, credentials or exception text.
- `tmdb_identity_work`: `(media_type, tmdb_id)` primary key and FK to the
  existing candidate key; state (`pending`, `done`, `failed`), last-attempt
  time, and attempt count. Candidate `link_status` remains the authority for
  linked/unmatched/conflict/not_checked. Enqueue newly observed `not_checked`
  candidates with `ON CONFLICT DO NOTHING`; backfill existing `not_checked`
  rows once during migration. Select pending before failed, then oldest attempt
  and source key, so a failing ID cannot starve untouched IDs. A successful
  lookup marks work done whether linked, unmatched or conflict; these terminal
  outcomes are not automatically retried in this slice. Failed work stays
  retryable on a later invocation, at most once per invocation. Existing linked
  identities must not be erased or reassigned. No name-based matching.

Each unit is fetched and validated before writing. Under the existing TMDB
transaction advisory lock, one transaction upserts the observed candidates,
enqueues unchecked identities, appends the attempt, and changes the unit state
or creates both children. A failed request is recorded in a short transaction;
if even that fails, return nonzero and leave the unit retryable. A crash before
commit leaves the unit pending or failed; a crash after commit leaves its durable
state. A capped parent may persist observed candidates but never claims coverage.
Reuse the existing identity conflict logic and unique `(media_type, tmdb_id)`
key. Fetch identity outside the transaction, then lock and re-read the candidate
and work row before applying the result atomically. Only one resumable scan or
identity command may run at a time: acquire a dedicated PostgreSQL session
advisory lock on a dedicated connection, fail immediately if unavailable, and
release it in `finally`; a lost connection releases it. Continue using the
existing transaction lock when modifying candidates, so the old import and new
commands serialize their writes. The session lock spans HTTP; no transaction
or transaction-scoped lock spans HTTP.

TVmaze keeps the existing manual import and successful checkpoint transaction.
Add `tvmaze_schedule_attempt` with UUID, country, date, start/end times, outcome
(`complete`, `failed`) and bounded error category. On success insert the attempt
in the same transaction as episode upserts and checkpoint; on fetch/validation or
transaction failure attempt to append a failure separately. Preserve an earlier
checkpoint and rows on failure; print the latest attempt independently. If
failure evidence cannot be written, exit nonzero and report that fact. This does
not infer removals, global web coverage, premieres or season events.

## Files, verification and rollback

Expected changes: the new migration; discovery clients/import services and CLI
wiring in `src/main/kotlin/dev/pmtd/agent/`; focused fixture tests in
`src/test/kotlin/dev/pmtd/agent/discovery/` and PostgreSQL tests in
`src/test/kotlin/dev/pmtd/agent/persistence/`; README and this design's evidence.
Verify official provider pagination, filters, rate guidance and terms before
implementation; avoid asserting snapshot guarantees they do not provide.

Offline tests cover split boundaries, capped one-day leaves, budget and restart,
mutable page ordering, empty responses, malformed metadata, and identity queue
fairness and conflict handling. Disposable PostgreSQL tests cover atomic split,
checkpoint and candidate writes, crash-equivalent rollback, replay uniqueness,
failed-after-success reporting, concurrent command exclusion, and backfill.
Run the smallest relevant offline Gradle checks and packaged command validation.
Disposable database migration and credentialed/live validation require separately
specified authorization and targets. Report actual commands and counts.

Alternative: use page offsets as cursors. Rejected because changing result order
can skip entries; splitting dates avoids depending on a saved offset but still
cannot guarantee snapshot completeness. Before migration, rollback removes the
new code and V7. After migration or real writes, preserve records and use a
reviewed forward correction or verified backup/restore; do not edit applied
migrations or drop data. Existing commands and historical records remain usable.

## Gate decisions

G2 and V7 migration creation were separately approved on 2026-11-25. The user
subsequently approved V7 first on a disposable test database and then on
`pmtd_agent.pmtd` on 2026-11-26.

## Proposed V7 SQL for migration-creation approval

The user approved creation, and this SQL is now in
`src/main/resources/db/migration/V7__discovery_resume.sql`. No database has been
contacted or migration executed at creation time. Existing unchecked candidates will be queued
without inventing historical job coverage. Existing migrations are unchanged.

```sql
CREATE TABLE discovery_job (
    id uuid PRIMARY KEY,
    date_from date NOT NULL,
    date_to date NOT NULL,
    query_version text NOT NULL CHECK (query_version = 'tmdb-en-v1'),
    created_at timestamptz NOT NULL,
    CHECK (date_from <= date_to AND date_to - date_from <= 30)
);

CREATE TABLE discovery_unit (
    id uuid PRIMARY KEY,
    job_id uuid NOT NULL REFERENCES discovery_job(id),
    media_type text NOT NULL CHECK (media_type IN ('movie', 'tv')),
    date_from date NOT NULL,
    date_to date NOT NULL,
    parent_id uuid REFERENCES discovery_unit(id),
    state text NOT NULL CHECK (state IN ('pending', 'split', 'complete', 'failed', 'capped')),
    last_attempt_at timestamptz,
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'budget', 'persistence')),
    UNIQUE (job_id, media_type, date_from, date_to),
    CHECK (date_from <= date_to AND date_to - date_from <= 30),
    CHECK (parent_id IS NULL OR parent_id <> id),
    CHECK (state <> 'capped' OR date_from = date_to),
    CHECK (state <> 'split' OR date_from < date_to)
);
CREATE INDEX discovery_unit_work_idx ON discovery_unit(job_id, state, media_type, date_from, date_to);

CREATE TABLE discovery_attempt (
    id uuid PRIMARY KEY,
    unit_id uuid NOT NULL REFERENCES discovery_unit(id),
    started_at timestamptz NOT NULL,
    completed_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('complete', 'split', 'capped', 'failed')),
    pages integer CHECK (pages BETWEEN 0 AND 2),
    candidate_count integer CHECK (candidate_count >= 0),
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'budget', 'persistence')),
    CHECK (completed_at >= started_at),
    CHECK ((outcome = 'failed') = (error_category IS NOT NULL))
);
CREATE INDEX discovery_attempt_unit_idx ON discovery_attempt(unit_id, completed_at);

CREATE TABLE tmdb_identity_work (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    state text NOT NULL CHECK (state IN ('pending', 'done', 'failed')),
    last_attempt_at timestamptz,
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    PRIMARY KEY (media_type, tmdb_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id)
);
CREATE INDEX tmdb_identity_work_order_idx ON tmdb_identity_work(state, last_attempt_at, media_type, tmdb_id);
INSERT INTO tmdb_identity_work (media_type, tmdb_id, state)
SELECT media_type, tmdb_id, 'pending' FROM tmdb_candidate WHERE link_status = 'not_checked';

CREATE TABLE tvmaze_schedule_attempt (
    id uuid PRIMARY KEY,
    country char(2) NOT NULL CHECK (country ~ '^[A-Z]{2}$'),
    schedule_date date NOT NULL,
    started_at timestamptz NOT NULL,
    completed_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('complete', 'failed')),
    error_category text CHECK (error_category IN ('request', 'invalid_response', 'persistence')),
    CHECK (completed_at >= started_at),
    CHECK ((outcome = 'failed') = (error_category IS NOT NULL))
);
CREATE INDEX tvmaze_attempt_scope_idx ON tvmaze_schedule_attempt(country, schedule_date, completed_at DESC);
```

The application must validate parent/child scope, midpoint partition and job
membership transactionally; the SQL checks do not enforce the whole tree. The
draft was subsequently validated on a disposable PostgreSQL target, as recorded
below. Separately approve the application database target. After application, use a reviewed forward
correction or verified backup/restore; do not edit an applied migration.

## Provider documentation review

Reviewed 2026-11-25: TMDB's [movie](https://developer.themoviedb.org/reference/discover-movie)
and [TV](https://developer.themoviedb.org/reference/discover-tv) references list
the date filters and page parameter; movie discovery defaults to popularity
ordering. Its [rate guidance](https://developer.themoviedb.org/docs/rate-limiting)
requires clients to respect 429 responses, and its [FAQ](https://developer.themoviedb.org/docs/faq)
describes attribution and noncommercial use. No stable snapshot is promised in
these reviewed pages. [TVmaze's API documentation](https://www.tvmaze.com/api)
describes country schedule exclusions, caching, 429 backoff and CC BY-SA
attribution. These checks do not authorize live calls or establish regional quotas.

## Implementation evidence

Added the inclusive date-splitting helper in `DiscoveryWindow.kt` and focused
fixtures in `DiscoveryWindowTest.kt`. The delegated tester ran
`./gradlew.bat --offline --no-daemon test --tests 'dev.pmtd.agent.discovery.DiscoveryWindowTest'`
with a workspace Gradle home: four tests passed, none failed or skipped. The
sandboxed daemon connection failed; an escalated loopback run succeeded. These
tests covered splitting only. No commit was created. V7 was created
after separate approval, and its contents were compared with the approved SQL.
Normal startup with the postgres profile can run pending Flyway migrations;
do not start it against a database until execution is explicitly authorized.

The delegated tester subsequently ran the existing `TmdbPreviewTest`,
`TvmazeDiscoveryTest` and `DiscoveryWindowTest` with offline Gradle and a
workspace Gradle home. All 25 tests passed, with no failures or skips. The
run used escalated loopback access for the Gradle daemon; no database or
provider was contacted. These tests do not exercise V7 or new persistence.

The identity batch reconciles legacy `not_checked` candidates before selection.
Transactions recheck unit state and a monotonically updated attempt timestamp,
and identity work uses its attempt count as an optimistic version. This prevents
stale writes after a session advisory-lock connection is lost. TVmaze parse and
failure-record write failures are covered by offline fakes.

On 2026-11-26 the user chose the disposable test database for V7 execution.
The delegated tester verified `pmtd_agent_test` and the `pmtd_app` role, created
and checked the empty schema `pmtd_test_resume_7613b86aff15`, and ran offline
`postgresTest` with only the migration confinement/repeatability and V7 backfill
tests selected. Both passed (zero failures or skips); V1–V7 were applied and
validated, with synthetic unchecked and unmatched candidates seeded before V7.
The schema remains for inspection. The application database was not targeted.

The tester identified a separate TMDB completeness bug: a later page could
report fewer total pages and overwrite earlier evidence of truncation. The
client now uses the largest reported page count. The offline `TmdbPreviewTest`
and `DiscoveryWindowTest` run passed 19 tests, with no failures or skips,
including rising and falling page-count fixtures. The PostgreSQL restart test's
V7 expectation was updated but was not included in the focused migration run;
the full PostgreSQL suite has not been run for this change.

TVmaze import now writes a successful attempt atomically with episode and
checkpoint changes, and records failed attempts separately. The delegated tester
ran `postgresTest --tests '*TVmaze*'` against the new, verified disposable
schema `pmtd_agent_test.pmtd_test_tvmaze_01ec92e2e5cd`: five tests passed, none
failed or skipped. They include empty success, prior success followed by failed
replay, rollback, repeatability and concurrent upserts. The schema remains for
inspection. No real provider or application database was contacted.

Offline fakes tested coverage-tree validation and TVmaze import orchestration:
eight tests passed, including malformed and incomplete partitions, failed
requests, invalid responses, persistence failures and failure-recording errors.
The TMDB resumable and identity commands now use durable work processing and
validate the coverage tree. Unit and identity outcomes remain separate.

The delegated tester then ran the full offline `test bootJar` (81 tests passed)
and `postgresTest` (31 tests passed) in the fresh verified disposable schema
`pmtd_agent_test.pmtd_test_full_ef128cbde88d`; neither run had failures or
skips. The schema remains. No application database or live provider was used.

The TMDB resume and identity changes passed 40 PostgreSQL tests in the fresh,
verified disposable schema `pmtd_agent_test.pmtd_test_resume_bc1045cb5846`.
Fixtures exercised capped-window subdivision and page-one replay, identity
batches over ten candidates, request-budget stops, stale failed/capped and
identity attempts, rollback and legacy queue reconciliation. A previous run had
one test-fixture isolation failure; the fixture was corrected and the complete
suite rerun successfully. The schema remains for inspection. No provider or
application database was contacted.

The final offline `gradlew.bat --offline --no-daemon test bootJar` passed 81
tests with no failures or skips. Six packaged CLI checks rejected reversed
dates, malformed UUID, invalid batch limit, duplicate option, mixed commands
and a valued retry flag before application startup. No commit was created.

On 2026-11-26 the user separately approved V7 on `pmtd_agent.pmtd`. A read-only
preflight confirmed the configured endpoint, database, `pmtd_app` role and
successful V1–V6 history; packaged V1–V7 SQL matched workspace bytes. A non-web
JAR startup with the `postgres` profile and `--spring.flyway.target=7` validated
seven migrations and applied only V7. Read-only postflight confirmed successful
V1–V7 history, all five V7 tables, and that all currently unchecked TMDB
candidates have identity work rows. No live discovery was run. Normal startup
uses the built JAR; no running app or webhook was restarted by this action.

## Broader candidate assessment

The user reported restarting the webhook on 2026-11-26 and requested a broader
candidate review. The restart is user-reported. The review used repository
source and existing validation evidence.

The November 1–21 preview previously produced five recommendations. Use that
same inclusive window for the first comparison. The resume command can expand
the observed pool by splitting capped windows, and separate identity work can
make more observed candidates eligible for ranking. The preview requires a
provider-supplied IMDb ID with an unmatched catalog status, checks known rated
and watched titles, and applies the existing relevance and audience rules.
Its output limit of ten applies separately to the shortlist and manual review.
LINE preparation separately caps its output at five. TVmaze country schedules
are stored separately and currently do not feed this ranking query.

Proposed live validation within P1F-01, awaiting explicit authorization:

1. Use the packaged resume command against `pmtd_agent.pmtd` for November 1–21,
   2026. Allow one initial invocation and up to two resumes of the same job,
   with the existing 50-request budget per invocation. Stop on upstream or
   database errors. Report unresolved single-day caps and remaining work.
2. Run up to three batches of 20 TMDB identity lookups on the application
   queue, which can include older unchecked candidates. Keep the existing
   per-invocation request limits and stop on errors. Capture aggregate outcome
   and backlog counts.
3. Run a local read-only recommendation preview for the same window, using
   private application ratings and a fresh public IMDb audience-ratings
   snapshot obtained from the official IMDb dataset. Review up to ten
   shortlisted and ten manual-review titles, and compare with the recorded
   five-result preview. Record observed coverage, remaining identity backlog
   and apparent constraints without treating the older preview as a controlled
   comparison. Keep personal ratings and candidate output out of Git.

If these lists fill and more review capacity is needed, propose local
pagination or export. If the lists stay sparse, check coverage, identity and
relevance before changing thresholds. Keep TVmaze identity and season/episode
work, local grounded AI evaluation, then scheduling, reliability and MVP
acceptance on the existing 1F roadmap. This review changes no phase scope,
application code or ranking rules. No tests or live calls ran for the review.

### Live assessment results

The user authorized the bounded run on 2026-11-26. Read-only preflight
confirmed `pmtd_agent.pmtd`, role `pmtd_app`, and successful V1–V7.
The packaged JAR ran with Flyway and web startup disabled.

- `--tmdb-resume-from=2026-11-01 --tmdb-resume-to=2026-11-21` and one
  `--tmdb-resume-job` invocation processed the available work. Final coverage
  was 10 complete leaves and 16 capped single days, with zero pending or
  failed leaves. Both commands exited 1 to report partial coverage.
- Three `--tmdb-identity-batch=20` invocations processed 60 identities.
  All were unmatched to the local catalog, and 50 supplied IMDb IDs. The
  date-window inventory grew from 72 to 955 stored candidates. The count with
  an IMDb ID and unmatched status rose from 18 to 68 before further ranking
  filters. The 875 remaining unchecked candidates included 749 movies and 126
  TV series. This batch processed movie identities only.
- The read-only `--recommend-limit=10` preview for the same window, using the
  public IMDb snapshot dated 2026-11-26 UTC, returned ten shortlisted movies
  and ten manual-review titles (seven movies and three TV series). Both lists
  hit their display limit, so their full sizes are unknown. The comparison
  with the earlier five-result preview uses the same window but a different
  candidate pool, IMDb snapshot and display limit. Private results were saved
  outside Git.

For a larger, more balanced review, first consider local pagination and
separate counts by media and eligibility, then assess a bounded TV identity
pass. Completing capped days requires a coverage decision beyond retrying
the same query. No test suite, delivery, or new migration ran during this
operational assessment. No commit was created.

### Candidate review pagination proposal

The discovery implementation and live assessment evidence were committed as
`db99813` on 2026-11-26. The user requested continuing with broader review.
Both lists filled in the live assessment and the identity batch processed
movies only. More output capacity and better TV coverage address different
limits.

Propose adding `--recommend-page=<positive integer>` to the existing read-only
preview. The existing `--recommend-limit` remains the page size for each list,
with a maximum of ten. Page 1 contains the current first results. With the page
option, print full counts by outcome and media type before pagination, including
audience skips among relevance-qualified candidates. Label empty pages clearly.
Each invocation uses its own read-only snapshot. Reuse the same date range and
IMDb file for a multi-page review and report that data changes can shift pages.

The change would affect preview argument parsing and rendering in
`MovieTvAgentApplication.kt`, the recommendation preview tests, and the README.
Ranking, audience rules, PostgreSQL schema and dependencies remain unchanged.
Validate stable order and totals for synthetic mixed-media inputs, page
boundaries and oversized page numbers, and the default preview and invalid
argument paths with the packaged CLI. Rollback is a code revert.

Simply raising both output limits would expand the list but make it harder to
review in batches. A private export could provide a fixed snapshot across
pages, at the cost of adding a new report format and file-writing interface.
The current proposal uses terminal output for small review batches. A later
bounded TV identity pass merits its own live authorization and would address
the input imbalance observed in the first assessment.

The user approved G2 for the new preview option and its output behavior on
2026-11-26.

Implemented pagination and full counts in the existing preview, with usage
documented in the README. The delegated tester ran
`gradlew.bat --offline --no-daemon test bootJar` and all 84 tests passed.
Synthetic tests cover stable ordering, mixed-media totals, independent page
boundaries and large page numbers. Seven packaged CLI checks passed. Five
rejected invalid page arguments, and the default and explicit first-page
forms advanced to the expected missing-profile error. The packaged checks
covered argument handling. No database-backed rendering, provider calls,
or PostgreSQL suite ran during that offline validation. Pagination has no
commit yet.

After the user approved continuing, the delegated tester verified rendered
output using the packaged JAR and a synthetic dataset in
`pmtd_agent_test.pmtd_test_page_3836f7580e32`. The non-web migration invocation
targeted V7, with all seven versions verified. Four checks passed using
six synthetic rated titles, seven mixed-media candidates, and a local
synthetic IMDb TSV. Default output kept its original first results without
totals. Explicit pages 1 and 2 showed the expected rows and equal full totals
by outcome and media type. The schema is retained for inspection. No
application database or provider was used for this verification.

The user authorized the read-only application preview on 2026-11-26.
Preflight verified `pmtd_agent.pmtd`, role `pmtd_app`, and V1–V7. The
packaged preview used `--recommend-from=2026-11-01`,
`--recommend-to=2026-11-21`, `--recommend-limit=10`, pages 1–3 and the
existing local IMDb snapshot dated November 26 UTC. It stopped after all
40 reviewable titles were displayed. All pages reported the same totals,
and no title appeared twice.

| Outcome | Movies | TV series |
| --- | ---: | ---: |
| Shortlist | 12 | 0 |
| Manual review | 25 | 3 |
| Skipped by audience rules | 15 | 6 |

The additional pages exposed 20 titles beyond the earlier capped output.
The totals describe relevance-qualified titles in the current pool. The
earlier 126 unchecked TV candidates and 16 capped source days still
limit the discovery evidence. Title details are in a private ignored report.
This run used the read-only preview and required no provider requests or
new migrations. No test suite or new commit was created for this run.


### Bounded TV identity proposal

Reviewed 2026-11-27. The 126 unchecked TV candidates and 16 capped days are
observations from November 26, not current database counts. The existing
identity command orders pending work by media type and ID, so unattempted
movies precede TV; it has no media selector. Running a few existing batches
therefore cannot reliably assess the TV backlog. Capped single-day retries
repeat the same bounded query and do not establish full coverage. A separate
coverage design is needed before claiming those days complete.

**G2 approved on 2026-11-27.** Add optional `--tmdb-identity-media=tv|movie` alongside
`--tmdb-identity-batch=1..20`. Without it, preserve the existing selection
order and behavior. With it, select only that media type while preserving
pending-before-failed ordering, attempt ordering, locking, request limits,
identity conflict handling and stop-on-error behavior. Reject the option
without an identity batch or with invalid values. The queue includes all
dates, including older candidates; filtering by media does not restrict it to
the November review window. No schema, dependency or ranking change.

Change the CLI parser, identity command and store selection, README and focused
synthetic tests. Verify default compatibility, each media filter, invalid and
mixed arguments, ordering and batch limits with offline tests and packaged CLI
checks. No database or live provider is needed for those checks. Rollback is a
code revert. An alternative is processing the whole existing queue, but that
requires many more provider requests before reaching TV; manually changing queue
state would compromise its ordering and evidence.

After implementation and validation, separately request a bounded live run:
read-only preflight of `pmtd_agent.pmtd` and V1–V7, then at most three TV-only
batches of 20 under existing per-invocation limits, stopping on errors. Report
aggregate outcomes and remaining work; a preview or additional batches require
separate authorization. This proposed live run makes provider requests and
application-database writes. It is not authorized by the G2 decision.


The filter was implemented after G2 approval. The delegated tester ran
`gradlew.bat --offline --no-daemon test bootJar`: 94 tests passed, none failed
or skipped. The initial sandbox attempt could not reach the Gradle loopback
daemon; the elevated retry passed. Six packaged CLI checks verified default,
TV and movie forms reached the missing-profile guard, and invalid media, a
missing batch and duplicate media were rejected. A synthetic PostgreSQL test
for queue selection, ordering and limits compiled but has not been run; it
requires separate authorization for a disposable target. No database or
provider was contacted. No commit was created.

Proposed remaining verification: run the focused PostgreSQL test in a fresh
disposable schema under `pmtd_agent_test` using synthetic fixtures, applying
the existing V1–V7 migrations there. Retain the schema for inspection. This
requires separate authorization for that database target and migration run.

On 2026-11-27 the user approved the focused PostgreSQL test in a fresh
disposable schema in `pmtd_agent_test`, including existing V1–V7 migrations;
the schema is to be retained. This does not authorize an application database
run or provider requests.

The delegated tester verified the configured test endpoint, `pmtd_agent_test`
and `pmtd_app`, then created the fresh, previously absent and empty schema
`pmtd_agent_test.pmtd_test_identity_91047cc95586`. Existing V1–V7 migrations
were applied and verified. `gradlew.bat --offline --no-daemon postgresTest
--tests '*PostgresPersistenceTest.identity work filters media while retaining priority ordering and limit'`
passed one test with no failures or skips; fixture queue writes rolled back.
The schema remains for inspection. No application database or provider was
contacted. The server reported its container-side address separately from the
configured published endpoint; both were checked before schema creation.

The proposed TV-only batches reconcile all legacy unchecked candidates into
the queue before selection; that reconciliation can write queue entries for
both media types even when the batch selects TV only.

On 2026-11-27 the user authorized the read-only preflight and up to three
TV-only identity batches of 20 against `pmtd_agent.pmtd`, stopping on errors.

The authorized TV assessment ran on 2026-11-27. Read-only preflight confirmed
the configured `10.100.102.12:5432` endpoint, `pmtd_agent.pmtd`, role
`pmtd_app`, and successful V1–V7. PostgreSQL reported its container-side
address `172.24.0.2`. Before the run, 126 TV and 749 movie identities were
pending. Three packaged `--tmdb-identity-batch=20 --tmdb-identity-media=tv`
invocations each completed 20 checks without errors; all 60 were unmatched to
the local catalog, and 41 had provider-supplied IMDb IDs. Aggregate postflight
showed 66 TV and 749 movie work items pending, with 60 completed TV checks.
No discovery scan, recommendation preview or migration was run. The 16 capped
single-day observations remain from November 26 and were not reassessed.


On 2026-11-27 the user authorized a read-only paginated recommendation preview
for November 1–21 using the existing November 26 IMDb snapshot. Five pages
were read from `pmtd_agent.pmtd`; the command disables Flyway and uses read-only
connections. Every page reported the same totals and no title was duplicated.
The results comprised 12 shortlisted movies and 7 TV series, 25 movies and
25 TV series for manual review, and 15 movies and 14 TV series skipped by
audience rules. Against the previous 40 reviewable titles, the 69 reviewable
titles included all 40 previous results plus 29 TV series: 7 shortlisted and
22 for manual review. Eight additional TV series were audience skips. The same
window and IMDb file were used, but each page reads its own database snapshot;
these counts do not establish complete provider coverage. The private ignored
report is `private/p1f-candidate-pages-after-tv-2026-11-27.txt`. No provider
requests, migrations, or test suite ran in this preview. The remaining 66 TV
identity work items and 16 previously capped days still limit coverage.
