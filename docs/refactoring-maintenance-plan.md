# Maintenance and refactoring plan

Status: approved for implementation on 2026-11-29. The user approved the plan and requested proceeding, approving both G0 scheduling and G2 design for the described maintenance workstream. G1 intake is recorded as P1F-06. Existing approvals for other work remain unchanged.

## Goals

Make initialization, configuration and persistence easier to understand and maintain while preserving current behavior. Use Spring-managed services and profile-specific configuration, focused design patterns where they solve a real problem, and dependency injection. Keep deterministic ranking, transaction boundaries, provider behavior and CLI behavior intact. Apply SpEL only when a clear configuration need cannot be expressed simply with typed properties or ordinary Kotlin.

## Review findings

- `MovieTvAgentApplication.kt` handles many CLI paths, repeatedly builds application contexts and calls `getBean`; it also constructs collaborators such as `LineDelivery` and `TmdbPreview` directly. These are the first wiring targets. Capture each command's arguments, output, exit behavior, enabled integrations and context lifetime before changing it.
- Spring services and repositories already use constructor injection and the `postgres` profile. `LineWebhookConfiguration` already declares a bean for `line-webhook & postgres`, while `application.yml` disables database auto-configuration without `postgres`. Retain useful existing configuration and make profile activation explicit and testable.
- SQL is embedded across catalog, IMDb, discovery, recommendation and notification code, including advisory locks and schema-version-dependent query selection. Preserve SQL text, binding, result mapping, transaction boundaries, locks, ordering, upsert semantics and fallback behavior while extracting it.
- Scoring uses Kotlin `object` declarations, and several classes have companion objects. Review each use: application services and replaceable collaborators should be Spring beans; constants, value factories and sealed/data objects need not become beans. A constructor itself is not a problem: constructor injection makes dependencies explicit and remains the default for beans.
- The checkout includes active discovery and actor preference work. Migrate in small slices after coordination with that work; do not change recommendation semantics or run live operations as part of this plan.

## Target design

### Spring initialization and patterns

1. Keep one clear composition root. Move CLI orchestration into focused Spring-managed command handlers, with injected dependencies and explicit command selection. Select a design that preserves command-specific startup, profile requirements, resource cleanup and exit codes; avoid eagerly requiring optional integrations for unrelated commands.
2. Use `@Configuration`, `@Bean`, `@Profile`, conditional configuration and typed `@ConfigurationProperties` as appropriate. Preserve existing `postgres` and `line-webhook` semantics, default offline behavior and the no-model-download setting. Provide fake or disabled integrations for tests without exposing credentials.
3. Apply a command/handler pattern for CLI operations, and small interfaces or strategy implementations only at meaningful variability boundaries such as external clients or explanation providers. Avoid a generic framework, service locator or a bean for every value object. Review static utility objects for conversion where injection or substitutability is useful.
4. Group excessive constructor dependencies by actual responsibility, not by passing an application context or hiding dependencies in a catch-all holder. Prefer explicit construction at the Spring composition boundary and normal constructors for data and pure domain values.

### XML query resources

Place runtime SQL under `src/main/resources/queries/` in feature-oriented files whose names end in `-queries.xml`, for example `catalog-queries.xml`, `discovery-queries.xml` and `recommendation-queries.xml`. The requested shape uses valid XML attributes and CDATA:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<queries>
    <query id="catalog.findById"><![CDATA[
        SELECT * FROM catalog_title WHERE id = :id
    ]]></query>
    <query id="catalog.upsert" update="true"><![CDATA[
        INSERT INTO catalog_title (id, display_title)
        VALUES (:id, :title)
    ]]></query>
</queries>
```

These statements illustrate the format only; actual extraction must preserve the full existing SQL. `update="true"` identifies a write; omission means false. The initial reader parses query elements and exposes `getByQueryId(id)` to return their SQL, without executing statements or adding a general SQL validation framework. Keep update metadata available for future validation, but do not change transaction or execution behavior based on it in this first version.

Create a Spring-managed query service initialized at application startup. Discover all matching classpath resources in the queries folder, including resources packaged in the executable JAR, parse their elements and build an in-memory lookup. Configure the standard JVM XML parser to prohibit DTDs and external entities; parse CDATA as text. Fail startup with a clear resource and parse error for unreadable or malformed XML, and make missing IDs fail clearly at lookup. Do not log SQL parameters or secrets. Decide and document a deterministic duplicate-ID policy during design review; avoid silently selecting a query according to resource discovery order. Further checks of statement type, parameters and completeness are future work.

Use stable, feature-qualified IDs and named JDBC parameters; never interpolate untrusted values into SQL. Move every application-runtime SQL query, including selects, writes, advisory locks and schema-detection statements, to these resources. Existing dynamic choices, such as feedback-schema versions, select among complete named statements rather than assembling SQL from user input. Flyway migration scripts under `db/migration` remain Flyway-owned versioned schema artifacts, and test fixture/setup SQL is outside the runtime query catalog; do not rewrite applied migrations or change the schema as part of extraction.

## Proposed sequence and acceptance

| Step | Work and intended files | Acceptance and checks |
| --- | --- | --- |
| 1 | Inventory CLI commands, profiles, construction sites and runtime SQL, including active uncommitted or subsequently changed work. `MovieTvAgentApplication.kt`, feature packages, existing tests and configuration. | Record command/profile matrix and query inventory; establish existing offline baseline and identify SQL branches and transactions. No live access. |
| 2 | Design and implement a first narrow command-handler slice and Spring configuration in `config/` and the relevant feature package. | Context tests for applicable profile combinations and command tests with fakes confirm existing arguments, outputs, shutdown and disabled integrations. No blanket eager startup. |
| 3 | Add the query reader under a persistence/config package, query XML resources and focused tests. No new third-party dependency is proposed; use the existing Spring resource APIs and JVM XML parser. | Startup parses multiple matching resources, including from a packaged JAR; CDATA and update metadata are read, nonmatching files ignored, malformed XML and missing IDs fail clearly, and external entities cannot be resolved. Determine duplicate-ID handling before implementation. |
| 4 | Pilot extraction of a small repository such as `CatalogRepository.kt` and its XML; then migrate IMDb, discovery, recommendation and notification in cohesive batches. Include queries presently inside services. | Compare each statement and parameter set to its prior version; offline tests pass, and authorized disposable PostgreSQL tests cover writes, reads, locks, transaction rollback and schema variants where relevant. No application database access is implied. |
| 5 | Complete command/client wiring, review remaining service-like `object`/static uses, remove obsolete construction paths and document profiles and query conventions. | All supported command/profile combinations are tested with fakes; a source scan finds no runtime SQL outside query XML, excluding explicit migration and test fixtures. Existing operational behavior remains unchanged. |

Run the project's existing offline Gradle test task after relevant code changes, with the existing cache and no dependency installation. Run `postgresTest` only against an explicitly authorized disposable target; no live APIs, real messages, model downloads, schema migrations or deployment changes are authorized by this proposal. Add focused tests for behavior and profile wiring, not tests that merely duplicate implementation. Record commands, actual test counts and limitations per slice. The currently configured tester role should handle substantial test work when available.

## Decisions, alternatives and rollback

- **G0 proposal:** keep this as an independent maintenance workstream, ordered as above and coordinated with active Phase 1F, rather than replacing its roadmap or delaying MVP acceptance by default. Alternative: schedule only the CLI and query-reader pilot first. Agree timing and task promotion separately.
- **G2 proposal:** Spring command handlers plus a startup XML query service as described. Alternatives include retaining inline SQL or using individual `.sql` files; both conflict with the requested common XML catalog. A separate DI container or a general-purpose query framework would add complexity without a demonstrated need.
- **Open design decisions:** choose duplicate-ID behavior and whether missing files should prevent startup; determine exact command/profile activation and whether an update attribute is needed for all write statements. The example's false default is a proposed convention for review. Query IDs should be unique across files, with enforcement planned as a later validation decision unless necessary to prevent ambiguous lookup.
- **Dependencies:** no new dependencies or version changes proposed. **Database:** no migration creation, execution or schema changes proposed. **Configuration:** no deployment configuration changes proposed; existing runtime profile behavior must be preserved.
- **Rollback:** make each slice independently revertible. A rollback restores the old Kotlin SQL and wiring alongside removal of that slice's XML resources; do not revert applied Flyway migrations or stored data. Test old and new paths in isolation during each transition and do not run both writes.

## Planning evidence

P1F-05: user requested a separate maintenance plan, Spring-managed services and XML query files on 2026-11-29; later specified CDATA, `-queries.xml`, startup parsing and `getByQueryId`. G1 intake authorized by the request. Reviewed repository workflow, phase boards, decisions, project specification, Spring wiring and runtime SQL by source inspection. The user authorized committing existing tracked and untracked work; commit `5290414` records that work. No application changes or tests were performed for this planning task; historical test results in existing phase records are not fresh runs. Validation of this document is limited to link and whitespace checks. No commit or delivery of this new plan is implied by the earlier commit.

## P1F-06 implementation in progress

On 2026-11-29 the user approved the plan and requested proceeding: G0 and G2 approved; G1 intake authorized. Runtime SQL was extracted to 11 XML catalogs, including advisory locks and both variants of the media-filtered identity query. Query IDs are unique; duplicate IDs fail at startup. No matching files is currently accepted, and a missing requested ID fails at lookup. CDATA, metadata, safe XML parsing and JAR discovery are covered by focused offline tests. Flyway migrations are unchanged.

`RatingStatisticsCommand` is the first Spring-injected command handler. `LineDelivery` and `ResumeLock` are now managed beans. Remaining work: convert the other CLI command paths and their manual bean lookups, review remaining directly constructed clients and service-like objects, and validate each profile and command with fakes. The SQL move has not yet been verified against an authorized disposable PostgreSQL target; do not treat offline compilation or source comparison as database validation.

Source comparison against commit `5290414` found each original literal JDBC and connection-level statement in the XML resources after normalizing whitespace; the two media filter variants were reviewed separately. A lookup inventory found 73 unique IDs, all referenced. No migrations, live provider calls or real sends were performed. The user authorized committing all current changes on 2026-11-29; the Git history records the resulting commit.

Delegated offline validation: `$env:GRADLE_USER_HOME = Join-Path $PWD '.gradle-user-home'; .\gradlew.bat --offline --no-daemon test bootJar` passed 118 tests with no failures, errors or skips; the packaged JAR contains all 11 query XML files. A JAR fixture verifies classpath discovery. Gradle required escalation for loopback daemon communication after the sandboxed attempt failed. Disposable PostgreSQL validation was not run because this refactor has not been authorized against a specific disposable target.
