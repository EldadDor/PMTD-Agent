# Actor preferences in recommendation ranking

P1F-04 · Reviewed 2026-11-28 · G2 approved 2026-11-28 for the synthetic scoring slice

## User direction and scope

The user explicitly requested actor liking and non-liking as ranking signals
in the MVP, with a 0–10 scale. Low values express concern about enjoying a
performance, not hatred. Even a strongly disfavored actor is not an automatic
exclusion: the importance of the role and strong evidence about the title can
change the decision. The request authorizes this addition to Phase 1F (G0) and
intake of P1F-04 (G1). No individual preferences are recorded here.

For the first design, assume integer scores, 5 neutral, 6–10 increasingly
positive, 0–4 increasingly negative; an unscored actor is unknown rather than
neutral. These are implementation assumptions to validate with the user.

The current scorer sees genre affinity and audience decisions, but no cast,
actor preference, role importance or person identity. Existing user title
feedback does not establish an actor score. Titles with little cast evidence
should retain their existing result with an explicit unknown, not a penalty.

## First slice: synthetic scoring model — G2 approved

Implement a pure actor adjustment in the existing recommendation package and
exercise it with synthetic facts. It has no real preference input, provider
requests, database storage, application wiring, or change to live ranking.
This slice tests the interaction of signals before choosing integration.

Proposed deterministic baseline, not a claim of calibrated taste:

- Input: actor preference (0–10), role importance (`major`, `supporting`,
  `unknown`), and whether current independent audience evidence is strong.
  For a fixture, strong means a current IMDb score at least 7.5 with at least
  1,000 votes; all other cases, including stale or missing evidence, are not
  strong. These values are hypotheses for tests, not user-imposed thresholds.
- Major-role weight is 1, supporting weight is 1/2, and unknown has no numeric
  effect and is reported as uncertain. For each known role, calculate
  `(preference - 5) / 5 × role weight × 0.10` on a 0–1 relevance scale.
  For a negative adjustment only, strong audience evidence halves the penalty.
- If several rated actors appear, combine the largest positive and largest
  negative adjustment, rather than summing an unlimited cast. Clamp the final
  actor adjustment to −0.10 through +0.10 and the adjusted relevance to 0–1.
  Use integer fixed-point arithmetic with documented truncation toward zero.
  Score 5 is zero; no cast data means no adjustment, flagged unknown.
- Actor score never independently blocks a title. Evidence and the resulting
  adjustment stay inspectable; no AI-generated preference or automatic
  individual-actor rating is inferred from a single title. Synthetic tests
  check scale endpoints, neutrality, unknowns, role-size and audience effects,
  multiple actors, caps, determinism and baseline compatibility.

Intended files: a focused pure scorer under
`src/main/kotlin/dev/pmtd/agent/recommendation/`, synthetic tests under the
matching `src/test` package, and this evidence record. No new library or version
changes, no migration and no schema. Run
`gradlew.bat --offline --no-daemon test bootJar`; tester delegates focused
validation. Revert the slice to roll it back. The alternative of a hard
actor blacklist is rejected because it conflicts with the user's direction.
An arbitrary cast-position cutoff is also rejected as proof of role size:
billing and episode counts are only imperfect proxies.

## Subsequent integration, not approved by this G2

Design before use with real data: local preference entry and editing with
confirmed TMDB person IDs and scores, provider credit collection and freshness,
role-confidence semantics, PostgreSQL schema and forward migration, conflict
resolution, privacy, and placement in the existing ranking/audience pipeline.
The current genre threshold can exclude a candidate before any later actor
adjustment; the integration design must explicitly address whether a strongly
liked actor can bring a title into consideration without erasing other safety
rules. It must also address movie versus series credits and real-world limits.
Names alone must not silently select or merge people. No change is proposed to
automatic LINE sends or to the existing audience thresholds here.

TMDB documents [movie credits](https://developer.themoviedb.org/reference/movie-credits),
[TV aggregate credits](https://developer.themoviedb.org/reference/tv-series-aggregate-credits),
and [person search](https://developer.themoviedb.org/reference/search-person).
Its TV aggregate documentation distinguishes it from the newest-season
credits endpoint, so role recency and coverage must remain explicit. Verify
source terms and behavior for the exact implementation; conform to
[attribution](https://developer.themoviedb.org/docs/faq) and
[rate guidance](https://developer.themoviedb.org/docs/rate-limiting).
Provider metadata is untrusted and no user preferences are sent to TMDB.

A new schema migration requires a separate proposal and explicit authorization
for creation and for each execution target. Live provider calls and
application-database writes require their own authorization. The synthetic
slice does not authorize any of those operations, a commit, or deployment.

## Synthetic implementation and verification

G2 for this slice was approved on 2026-11-28. Added the pure
`ActorPreferenceScore.kt` model and synthetic `ActorPreferenceScoreTest.kt`;
no application wiring or real ranking behavior was changed. The delegated
tester ran `gradlew.bat --offline --no-daemon test bootJar` using the workspace
Gradle cache. All 99 tests passed, none failed or skipped, and the JAR built.
The five new tests covered 44 score/role/audience combinations, missing or
unknown roles, mixed actors, ordering independence, clamps and invalid input.
Gradle loopback required an approved elevated execution. No database, provider
or personal data was used. The implementation is uncommitted.

The model accepts a caller-provided strong-audience Boolean and a role
importance classification; this synthetic slice does not derive either from
real metadata or evaluate the proposed thresholds against real titles. The
reported adjustment is the actor contribution before relevance is clamped.
Production integration and end-to-end evaluation remain open.


## Opt-in real-data preview integration — G2 approved

Prepared 2026-11-28 after the user requested proceeding with integration
design. The user approved G2 and V8 migration creation on 2026-11-28;
execution against any database remains separately gated.

### Entry, credits and privacy

- Import a local UTF-8 TSV with exactly `tmdb_person_id` and `score` columns;
  IDs are positive integers chosen and confirmed by the user, scores are
  integers 0–10, duplicate IDs or malformed lines reject the entire file
  before any write. Upsert in one database transaction; omitted IDs are left
  unchanged, so an incomplete file cannot erase prior preferences. A separate
  explicit remove command deletes only the specified ID. A score of 5 is
  neutral; no row is unknown. Never infer scores from title reviews. The file
  and database values remain private and are not printed or logged.
- For selection, a separately authorized read-only TMDB person search can
  display candidate identities and identifying context; the user selects the
  person ID, including where names collide. Do not silently select a match.
  A personal score is never sent to TMDB. CLI examples (paths are placeholders):

  ```powershell
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' '--actor-person-search=<name>'
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' '--actor-preference-import=<private-tsv-path>'
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-preference-remove=<person-id>
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-role-media=movie --actor-role-title=<title-id> --actor-role-person=<person-id> --actor-role-importance=supporting
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-credits-from=2026-11-01 --actor-credits-to=2026-11-21 --actor-credits-limit=20
  java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --recommend-from=2026-11-01 --recommend-to=2026-11-21 --recommend-imdb-ratings=<private-snapshot> --recommend-imdb-date=2026-11-26 --recommend-actors
  ```

- Credits are collected separately from ranking, from TMDB movie credits or
  series aggregate credits, keyed by the existing candidate media/ID. A batch
  chooses at most 20 candidates in date/media/ID order from the stated 1–31 day
  window, preferring missing then stale credit snapshots. Limit to 60 HTTP
  requests including retries and 90 seconds; stop on error, preserve previous
  successful snapshots, and report only aggregate outcomes. Hold the existing
  discovery session lock across a batch; do not hold a database transaction
  during HTTP. Validate source title ID, unique positive person IDs and billing
  positions; reject malformed, oversized (>500 cast entries) or truncated
  responses rather than treat them as complete. Save the entire validated cast
  and its success marker atomically per candidate; a successful empty cast is
  distinct from missing/failed. Cache is fresh for seven days; stale, missing,
  failed or incomplete credits yield unknown, not evidence an actor is absent.
  TV aggregate credits do not establish a particular season's cast or role.
- A user-confirmed per-title role override, entered by a local command with
  person ID, media, title ID and `major`, `supporting`, or `unknown`, takes
  precedence. Without an override, billing positions 0–2 are treated as an
  *estimated* major role, 3–9 as estimated supporting, and other or missing
  positions as unknown. These are tentative proxies, never factual claims
  about screen time; surface the estimate and allow correction. Duplicate
  billing positions are acceptable; duplicate person IDs are not. Unknown
  role contributes no numerical actor adjustment and is surfaced as unknown.
  Remove an override using `--actor-role-remove` with the media, title and person
  options instead of importance; reject mixed or duplicate commands.
  An override does not make stale or absent cast data fresh.

### Proposed forward schema: V8

The following SQL is in the separately approved new
`src/main/resources/db/migration/V8__actor_preferences.sql`. Existing V1–V7
remain untouched. Execution against any database requires separate authorization.

```sql
CREATE TABLE actor_preference (
    tmdb_person_id bigint PRIMARY KEY CHECK (tmdb_person_id > 0),
    score smallint NOT NULL CHECK (score BETWEEN 0 AND 10),
    updated_at timestamptz NOT NULL
);

CREATE TABLE tmdb_cast_snapshot (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    fetched_at timestamptz NOT NULL,
    source_endpoint text NOT NULL CHECK (source_endpoint IN ('movie_credits', 'tv_aggregate_credits')),
    cast_count integer NOT NULL CHECK (cast_count BETWEEN 0 AND 500),
    PRIMARY KEY (media_type, tmdb_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id),
    CHECK ((media_type = 'movie' AND source_endpoint = 'movie_credits') OR
           (media_type = 'tv' AND source_endpoint = 'tv_aggregate_credits'))
);

CREATE TABLE tmdb_cast_member (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    tmdb_person_id bigint NOT NULL CHECK (tmdb_person_id > 0),
    billing_order integer CHECK (billing_order >= 0),
    PRIMARY KEY (media_type, tmdb_id, tmdb_person_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_cast_snapshot(media_type, tmdb_id) ON DELETE CASCADE
);
CREATE INDEX tmdb_cast_person_idx ON tmdb_cast_member(tmdb_person_id);

CREATE TABLE actor_role_override (
    media_type text NOT NULL,
    tmdb_id bigint NOT NULL,
    tmdb_person_id bigint NOT NULL CHECK (tmdb_person_id > 0),
    role_importance text NOT NULL CHECK (role_importance IN ('major', 'supporting', 'unknown')),
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (media_type, tmdb_id, tmdb_person_id),
    FOREIGN KEY (media_type, tmdb_id) REFERENCES tmdb_candidate(media_type, tmdb_id)
);
```

Refresh updates the snapshot header and replaces members in a single locked
transaction; `cast_count` must match the inserted member count in application
validation. Serialize against other actor-credit writers with the discovery
session lock. A failure never deletes an earlier snapshot. Overrides survive
refresh and do not themselves assert the person appears in current credits.
Repeated imports are deterministic upserts. Preference and override commands
disable Flyway and require explicit approval for the particular target/write.

### Ranking and delivery boundaries

- Only `--recommend-actors` enables the new behavior initially. Load preference,
  credits and candidate facts in the same repeatable-read database snapshot;
  load the existing dated IMDb file locally before applying the actor model.
  The unflagged preview and LINE prepare use the existing ranking unchanged.
- Keep the existing identity and watched exclusions and audience skip/review
  rules. Compute genre relevance before its threshold, then the bounded actor
  adjustment. Admit a candidate when adjusted relevance meets the existing
  0.35 threshold. A positive actor adjustment can therefore bring a title
  within 0.10 of the threshold into consideration; a disfavored actor alone
  does not blacklist a title. Missing genres or lower scores remain outside
  this first preview and should be reported as a limitation. A candidate with
  missing or stale cast evidence retains its baseline and is flagged unknown.
  A fresh complete cast with no scored actor is a known no-match, not missing
  data; adjust the synthetic result interface to preserve this distinction.
- Derive strong audience evidence only from the same fresh IMDb snapshot: score
  at least 7.5 with 1,000 or more votes; otherwise false. These are evaluation
  defaults, not an assertion that other titles are bad. Apply the tested
  strongest-positive plus strongest-negative model, then sort within each
  existing audience class by the existing 1,000-vote band, adjusted relevance
  and existing deterministic tie breakers. Explain known actor contribution
  and estimated/overridden role in the private preview without disclosing
  scores in logs. No actor data enters the optional model prompt.

### Verification, dependencies and rollback

Expected changes: `MovieTvAgentApplication.kt`, existing TMDB client and new
actor credit/preference services under `discovery/` and `recommendation/`,
`RecommendationRepository.kt`, `RecommendationScorer.kt`, `ImdbRatingsSnapshot.kt`,
new V8 migration, matching synthetic tests, README and this design record.
Keep Kotlin 2.3.21, Spring Boot 4.1.2, Spring AI 2.0.2, Gradle 9.2.1, Flyway
12.4.0 and pgJDBC 42.7.14 unchanged; add no dependency. Offline fake HTTP and
unit tests cover ambiguous people, ID confirmation, atomic imports, 0/5/10,
score boundaries, role overrides, missing/stale credits, TV/movie separation,
non-automatic exclusion, current versus stale audience evidence, thresholds,
ties, pagination, no flag compatibility, invalid responses and request budgets.
Disposable PostgreSQL tests cover V8 constraints, idempotent upsert, batch
rollback, snapshot replacement and read-only repeatability. Run
`gradlew.bat --offline --no-daemon test bootJar` and, after separate target
authorization, focused `postgresTest` in a fresh disposable schema. A private
real-data comparison, live credit lookup, actor-score import and application
migration all need separate target-specific authorization.

Alternatives: relying on billing order as fact gives false certainty; explicit
estimates plus overrides preserve the distinction. Fetching credits in each
preview makes a read-only review dependent on the network and rate limits;
separate bounded collection makes missing coverage visible. A hard actor
blacklist contradicts the user's preferences. Before migration, revert the
code and new migration. After application, preserve personal rows and use a
reviewed forward correction or verified backup/restore; disable the opt-in
flag for immediate rollback, and never edit an applied migration.


### Implementation and offline checks

The user approved the opt-in integration at G2 and V8 creation on 2026-11-28.
Implemented preference import/removal and role overrides, bounded TMDB person
search and cast collection, the V8 schema, and an actor-aware preview that
preserves the original unflagged and LINE paths. Added synthetic parser,
mock-provider, freshness, actor-ranking, threshold, ordering and pagination
tests. The delegated tester ran `gradlew.bat --offline --no-daemon test bootJar`
with the workspace Gradle cache: 110 tests passed, none failed or skipped.
An earlier attempt exposed a Kotlin JSON-mapping compilation error; it was
fixed before the successful run. Three synthetic PostgreSQL V8 tests compiled
but were not run. Existing V1–V7 tests were ordered before the V8 tests so a
combined suite can check both migration stages; this ordering and database
integration await a separately authorized disposable test target. No provider
or database was contacted, no migration was executed, and no commit was made.

Normal PostgreSQL-profile application startup runs Flyway and may apply
pending V8. Do not start that profile against a database without a separate
approval for V8 execution on the specific target.

On 2026-11-28 the user authorized a fresh disposable schema in `pmtd_agent_test`,
V1–V8 execution there, and the full synthetic PostgreSQL suite. The schema is
to be retained. This does not authorize migration of the application database.

The delegated tester verified the configured published test endpoint,
`pmtd_agent_test`, the dedicated role and schema absence, then created and
verified empty `pmtd_agent_test.pmtd_test_actor_4b839791afee`. The full
`gradlew.bat --offline --no-daemon postgresTest` passed 44 synthetic tests,
with no failures or skips. V1–V8 were verified successful and the schema is
retained. This exercised the ordered V7-to-V8 test fixture and actor database
operations. No provider or application database was contacted.


### Application migration execution request

Propose applying V8 once to `pmtd_agent.pmtd` on the configured laptop
PostgreSQL endpoint, using the packaged JAR with the `postgres,local` profiles,
non-web startup, SQL initialization disabled and Flyway target 8. Before
execution, verify the configured endpoint, database and role, successful
V1–V7 history, no failed or unexpected migrations, and packaged V1–V8 bytes
against the workspace; stop on any discrepancy. The local JAR/workspace V1–V8
bytes matched on 2026-11-28. Afterwards, verify successful V1–V8 history and
the four V8 tables. Do not restart a running service or run discovery, enter
actor preferences, call TMDB, send messages or modify existing title data.
This requires explicit approval for V8 execution on that specific database.

On 2026-11-28 the user explicitly approved V8 execution on `pmtd_agent.pmtd`
after the specified preflight and with postflight verification.

Preflight on 2026-11-28 confirmed the configured application endpoint,
`pmtd_agent.pmtd`, role `pmtd_app`, successful V1–V7 history with no failed
migrations, and byte-for-byte agreement between packaged and workspace V1–V8.
A non-web JAR startup with `postgres,local`, SQL initialization disabled and
Flyway target 8 validated eight migrations and applied only V8. Read-only
postflight confirmed successful V1–V8 history and all four V8 tables. No
provider requests, actor-preference imports or service restarts occurred.
