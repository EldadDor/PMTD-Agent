# Personal Movie & TV Discovery Agent

A local-first movie and TV discovery project. The initial foundation contains a
Kotlin/Spring Boot application and a loopback health endpoint. Manual IMDb
import, TVmaze discovery, a TMDB preview and a local personalized ranking preview
are available. Messaging is planned. PostgreSQL JDBC is available through the opt-in
`postgres` profile.
The Spring AI 2.0.2 Ollama starter is present. The default application disables
chat, embeddings and model pulling. Spark-X2.6-4B is the first laptop Ollama trial.

Runtime SQL statements live in `src/main/resources/queries/*-queries.xml`.
Each query has a feature-qualified ID and SQL in a CDATA section; writes use
`update="true"`. The Spring query catalog loads matching resources at startup
and exposes `getByQueryId`. Query IDs must be unique across files. Use named
parameters for values. Flyway's versioned migration scripts remain under
`src/main/resources/db/migration`.

## Build and test

Requires Java 25. The checked-in Gradle wrapper selects Gradle 9.2.1; no global
Gradle installation is needed. The first build downloads the selected Gradle
distribution and Maven/plugin dependencies.

```powershell
$env:GRADLE_USER_HOME = Join-Path $PWD '.gradle-user-home'
.\gradlew.bat --no-daemon test
.\gradlew.bat --no-daemon bootJar
```

Test results: `build/reports/tests/test/index.html`.
Packaged application: `build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar`.

## Local operation

The current POC target is this Windows desktop. In IntelliJ, open the project as
a Gradle project, choose JDK 25 for the project and Gradle JVM, and use the Gradle
wrapper. Set Gradle user home to this checkout's `.gradle-user-home` if needed.
Run `dev.pmtd.agent.MovieTvAgentApplicationKt` to start the app; set `PMTD_PORT`
in the run configuration's environment to override port 8080. The default app
needs no database, model, LINE credentials or schedule. `.env` is not auto-loaded.

When ready to start the app locally:

```powershell
$env:PMTD_PORT = '8080'
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar
```

`GET http://127.0.0.1:8080/actuator/health` reports `status: UP` when healthy
and may include liveness/readiness group names. The server binds to loopback and exposes only the health actuator
endpoint, with component details disabled. Stop with Ctrl+C. `.env.example`
documents configuration; `.env` is not automatically loaded. Boot's standard
console logging is used; avoid credentials or personal history in log messages.

The desktop app uses a dedicated database on the user's laptop PostgreSQL. The
default profile excludes datasource/Flyway setup even
if database environment variables are present. The `postgres` profile wires JDBC
and runs the approved V1 migration on startup. See the
[persistence manifest](docs/persistence-manifest.md). The laptop already has
`SparkLLM/Spark-X2.6-4B:latest` installed for the inference trial. See the
[current phase board](docs/work_current_phase.md) for validation and the
[decision register](docs/decisions.md) for model selection status. Scheduling and
feedback are deferred.

The LINE account is PMTD-Agent (`@966sowkr`); see the
[API setup guide](docs/line-api-setup.md). Messaging API is enabled. The user will
enter the ngrok HTTPS webhook URL in LINE when the handler is ready.
Kind + ArgoCD and Hostinger VPS are future context; desktop POC work adds no
Docker, cluster or remote deployment configuration.

## TVmaze manual discovery

The public TVmaze schedule requires no API key. Provide an uppercase country
code, date and result limit from 1 to 100. The country schedule lists episode airings and does
not include global web channels. Results are displayed locally with TVmaze credit.

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar --tvmaze-country=US --tvmaze-date=2026-11-20 --tvmaze-limit=20
```

## TVmaze schedule import

After V7 has been applied to an explicitly authorized PostgreSQL target, the
manual import stores a complete country schedule, a checkpoint and an attempt
record. Failed attempts do not replace an earlier successful checkpoint. Run from the
repository root with your local database configuration and replace the example
country and date with your chosen values:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tvmaze-import-country=US --tvmaze-import-date=2026-11-20
```

The command disables automatic Flyway migration. It stores TVmaze observations
separately from IMDb titles and does not infer streaming availability. TV data
is supplied by TVmaze under CC BY-SA.

## TMDB discovery preview

Set `PMTD_TMDB_READ_TOKEN` in the process environment or in the ignored
`application-local.yml`. Use the TMDB read access token. Run from the repository
root with your local PostgreSQL settings and an inclusive date window of up to
31 days.

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-preview-from=2026-11-01 --tmdb-preview-to=2026-11-21
```

The preview queries original English movies and shows. It shows movie release
dates and series premiere dates, available metadata, and exact IMDb match status
for up to ten candidates per media type. It reads the local catalog, disables
Flyway, and leaves catalog links untouched.

### Credits

[<img src="https://www.themoviedb.org/assets/2/v4/logos/v2/blue_long_2-9665a76b1ae401a510ec1e0ca40ddcb3b0cfe45f1d51b77a308fea0845885648.svg" alt="TMDB" width="105">](https://www.themoviedb.org/)

This product uses the TMDB API but is not endorsed or certified by TMDB.

## TMDB candidate import

Once V3 has been separately authorized and applied, the manual import uses the
same local token and database settings as the preview:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-import-from=2026-11-01 --tmdb-import-to=2026-11-21
```

It reads at most two pages and checks at most ten IMDb IDs per media type.
Truncated runs leave results unread. The command disables Flyway and stores
source observations, not recommendations. Other PostgreSQL profile startups
normally run Flyway and would apply any pending migration.

### Experimental actor-aware preview

**Migration caution:** A regular PostgreSQL-profile application startup runs
Flyway and can apply pending V8. Obtain separate authorization for the chosen
database before such a startup.

After V8 is separately approved and applied to the chosen database, a local
UTF-8 TSV headed `tmdb_person_id<TAB>score` can hold manually confirmed TMDB
person IDs and integer scores from 0 to 10. Keep it in an ignored private
location. Scores of 5 are neutral; missing preferences are unknown. Import
upserts the listed IDs and leaves omitted IDs unchanged. These operations and
live TMDB requests require separate authorization for the target.

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' '--actor-person-search=<name>'
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' '--actor-preference-import=<private-tsv-path>'
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-preference-remove=<person-id>
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-role-media=movie --actor-role-title=<title-id> --actor-role-person=<person-id> --actor-role-importance=supporting
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-role-media=movie --actor-role-title=<title-id> --actor-role-person=<person-id> --actor-role-remove
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --actor-credits-from=2026-11-01 --actor-credits-to=2026-11-21 --actor-credits-limit=20
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --recommend-from=2026-11-01 --recommend-to=2026-11-21 '--recommend-imdb-ratings=<private-snapshot>' --recommend-imdb-date=2026-11-26 --recommend-actors
```

Review search results and choose the person ID; names do not automatically
identify people. Credits use TMDB's movie or aggregate series endpoints. The
billing-based major/supporting labels are estimates and can be overridden;
unknown or stale credits are not evidence an actor is absent. Preference data
is never sent to TMDB. The flag affects only this preview; ordinary preview
and LINE preparation retain their current ranking. A movie or series with no
supported genre remains outside the experimental preview even when it includes
a preferred actor. The scoring weights and audience threshold are provisional.

### Resumable TMDB discovery

After V7 is separately approved and applied to the selected database, create a
manual discovery job using an inclusive window of at most 31 days:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-resume-from=2026-11-01 --tmdb-resume-to=2026-11-21
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-resume-job=<job-uuid>
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-identity-batch=20
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-identity-batch=20 --tmdb-identity-media=tv
```

Retain the printed job ID to resume pending or failed units. An unsplittable
capped day stays incomplete; add `--tmdb-resume-retry-capped` to a resume
command to retry it explicitly. Identity checks are processed separately in
batches of at most 20. Scan completion describes observed pages at that time,
not an immutable provider snapshot or completion of identity work. The optional
identity media filter accepts `tv` or `movie` and selects queued candidates across
all dates; without it, the existing queue order applies. These
commands disable Flyway and require separately authorized live provider calls
and database writes on the specific target.

## Rated-title metadata enrichment

After V4 is authorized and applied to the intended PostgreSQL target, this
manual command processes at most 20 eligible rated titles per invocation:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --tmdb-enrich-limit=20
```

Each lookup shares an IMDb title ID with TMDB, which can reveal part of your
viewing history. Explicitly authorize the real-history run before executing it.
The command does not send rating values, and prints aggregate outcomes only.
Add `--tmdb-enrich-retry` to revisit unmatched and conflict attempts. It disables
Flyway for this command and stops at 40 HTTP attempts, including retries. If a
request fails, earlier completed titles remain saved.

## Personalized recommendation preview

The manual preview ranks stored TMDB candidates using genre evidence from local
IMDb ratings. It only considers candidates with a checked IMDb identity and
excludes known rated titles; an unrated title may still have been watched. The
limited discovery and conservative identity checks can yield no recommendations.
By default it uses local data. It opens PostgreSQL read-only and disables Flyway.
Movie dates are primary releases; TV dates are series premieres, not new-season
events or streaming availability. Results reveal personal preferences and should
be kept private. A preview using actual history requires separate authorization.

For individual personal use, download `title.ratings.tsv.gz` from the
[IMDb datasets page](https://data.imdb.com/non-commercial-datasets/) and keep
it outside Git. Pass the local file and its UTC snapshot date with an inclusive
release window of at most 31 days for already-imported candidates:

```powershell
$snapshotDate = (Get-Date).ToUniversalTime().ToString('yyyy-MM-dd')
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --recommend-from=2026-11-01 --recommend-to=2026-11-21 '--recommend-imdb-ratings=private/title.ratings.tsv.gz' "--recommend-imdb-date=$snapshotDate" --recommend-limit=5
```

Use the current UTC date variable only for a snapshot obtained that day. The
limit defaults to five and applies to each list independently. A title still
needs enough relevant genre evidence to be shown. A fresh IMDb score below 6.5
excludes it. At least 100 votes are needed for the shortlist, and 1,000 or more
votes receive priority. Missing or older ratings, sparse votes, and reality or
documentary formats place otherwise eligible titles in manual review. A snapshot
more than two days old is treated as stale. Running without a snapshot produces
only manual-review candidates. Check the linked synopsis and format before
selecting any title for delivery.

Add `--recommend-page=1` to show the total movies and TV series in each review
outcome before pagination, including relevance-qualified titles skipped by the
audience rules. Use `--recommend-page=2` for the next batch in each list.
`--recommend-limit` controls the page size for each list, up to ten titles.
Reuse the same dates and IMDb snapshot across pages. Each invocation reads a
fresh database snapshot, so changes to candidate data or feedback can shift
the results.

Add `--recommend-explain-local` to try local explanations for up to the first
three displayed titles, starting with the shortlist. Set
`PMTD_OLLAMA_BASE_URL` to the approved laptop Ollama HTTP origin when running
from the desktop. The default is `http://127.0.0.1:11434`. The preview uses the
installed `SparkLLM/Spark-X2.6-4B:latest` model. It sends only named genre
matches and any applicable audience review caveat. The app writes the final
explanation from the selected facts and falls back to its fixed reason if
the model is unavailable or returns unusable output.

Manual review includes a TMDB reviews link. If a live TMDB lookup is approved,
add `--recommend-tmdb-context` with the existing local TMDB read token. This
fetches synopsis and any TMDB audience score with a vote count for manual-review
titles. TMDB scores provide additional context and do not affect shortlist
eligibility.

## PostgreSQL setup

The laptop hosts `pmtd_agent` with schema `pmtd` and a dedicated `pmtd_app` login.
Flyway applied V1 there. The ignored root `application-local.yml` holds the
desktop's connection settings and LINE channel settings. The PostgreSQL server
currently lacks TLS, so this local LAN connection uses `sslmode=disable`.

Run from the repository root with the `postgres,local` profiles. In IntelliJ,
set the working directory to the repository root and add
`--spring.profiles.active=postgres,local` to the program arguments.

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local'
```

JDBC operations preserve trusted source IDs, retain the first import provenance on
rating updates and allow composing writes in a Spring transaction. These are
storage primitives. The IMDb import command has been tested with fabricated data.
Repositories are active only under
the `postgres` profile. Never log private rating records or driver error details.

Once validated and authorized for your export, run it from the repository root
using the local PostgreSQL settings. Replace the sample path with your export.
The command uses the current directory for the ignored local configuration.

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' '--import-imdb=docs/resources/your-export.csv'
```

The command reports counts and record numbers for invalid or conflicting rows.
It does not print titles or ratings. Equal ratings are counted as unchanged, and
newer known rating dates are retained. Identical exports are skipped by digest.

To show the local rating distribution, run:

```powershell
java -jar build/libs/pmtd-agent-0.0.1-SNAPSHOT.jar '--spring.profiles.active=postgres,local' --imdb-stats
```

The command prints counts for each rating from 1 to 10, including zeros. It
uses the existing database and disables Flyway for this invocation. The output
is personal aggregate information; keep it private. Genre statistics are not
available because the importer does not store genres.

Regular `test` excludes PostgreSQL integration tests and forces the test profile;
it needs no database credentials. It compiles the integration suite and checks
offline profile wiring with Flyway disabled, without opening a DB connection.

For an integration run, use `pmtd_agent_test` and provide all `PMTD_TEST_DB_*`
variables in the invoking process. Use an existing,
empty schema named `pmtd_test_<unique-suffix>` (lowercase letters, digits and
underscores, at most 63 characters total). The suite checks emptiness before
applying V1, uses fabricated data, and never falls back to `PMTD_DB_*` credentials.

```powershell
$env:GRADLE_USER_HOME = Join-Path $PWD '.gradle-user-home'
.\gradlew.bat --no-daemon postgresTest
```

The task fails before tests if settings are missing. The suite checks migration
repeatability, schema routing, trusted-ID conflicts, rating constraints/provenance,
duplicate batches under concurrency, rollback and restart persistence. It retains
the synthetic schema/data for inspection; no automatic drop/cleanup occurs. Each
suite run needs a fresh empty schema. Reports are in `build/reports/tests/postgresTest/`.

## Project records and privacy

See the [project index](docs/README.md) for phase status, decisions, deployment
instructions and archived implementation evidence.

Keep real IMDb exports, ratings, feedback, tokens and databases in ignored
`private/` or `data/` directories. Use fabricated test data. `.gitignore` also
excludes environment files, CSV exports, databases and build caches; review
staged files before any separately authorized commit. Keep `application-local.yml`
out of source control and the packaged app.
