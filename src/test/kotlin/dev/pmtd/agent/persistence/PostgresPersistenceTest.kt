package dev.pmtd.agent.persistence

import dev.pmtd.agent.MovieTvAgentApplication
import dev.pmtd.agent.discovery.TmdbCastMember
import dev.pmtd.agent.recommendation.ActorCastEvidence
import dev.pmtd.agent.recommendation.ActorDataStore
import dev.pmtd.agent.recommendation.ActorRoleEvidence
import dev.pmtd.agent.recommendation.ActorRoleImportance
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.TestMethodOrder
import dev.pmtd.agent.discovery.RatedTitle
import dev.pmtd.agent.discovery.RatedLookup
import dev.pmtd.agent.discovery.RatedTitleEnrichment
import dev.pmtd.agent.discovery.TmdbBatch
import dev.pmtd.agent.discovery.TmdbCandidate
import dev.pmtd.agent.discovery.TmdbImport
import dev.pmtd.agent.discovery.TmdbMedia
import dev.pmtd.agent.discovery.TmdbObservation
import dev.pmtd.agent.discovery.TmdbResults
import dev.pmtd.agent.discovery.TmdbResumeStore
import dev.pmtd.agent.discovery.ResumeLock
import dev.pmtd.agent.discovery.DiscoveryUnitState
import dev.pmtd.agent.discovery.TmdbDiscovery
import dev.pmtd.agent.discovery.runResumeJob
import dev.pmtd.agent.discovery.runIdentityBatch
import dev.pmtd.agent.discovery.Episode
import dev.pmtd.agent.discovery.TvmazeScheduleImport
import dev.pmtd.agent.catalog.CatalogIdentityConflictException
import dev.pmtd.agent.catalog.CatalogRepository
import dev.pmtd.agent.catalog.CatalogTitle
import dev.pmtd.agent.catalog.ExternalIdNamespace
import dev.pmtd.agent.catalog.ExternalTitleId
import dev.pmtd.agent.catalog.TitleKind
import dev.pmtd.agent.imdb.ImdbHistoryRepository
import dev.pmtd.agent.imdb.ImdbImportBatch
import dev.pmtd.agent.imdb.ImdbImportService
import dev.pmtd.agent.imdb.ImportCounts
import dev.pmtd.agent.imdb.RatingWrite
import dev.pmtd.agent.notification.LineFeedbackRepository
import dev.pmtd.agent.notification.LinePostbackEvent
import dev.pmtd.agent.recommendation.RecommendationRepository
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.time.LocalDate
import java.util.Properties
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.env.StandardEnvironment
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClient

/** Never run by `test`. Requires an authorized, existing, empty disposable schema. No cleanup/drop is performed. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.MethodName::class)
class PostgresPersistenceTest {
    @TempDir
    lateinit var fixtureDirectory: Path

    private lateinit var context: ConfigurableApplicationContext
    private lateinit var settings: Map<String, Any>
    private lateinit var schema: String
    private val now = Instant.parse("2026-01-02T03:04:05Z")

    private val catalog get() = context.getBean(CatalogRepository::class.java)
    private val history get() = context.getBean(ImdbHistoryRepository::class.java)
    private val importer get() = context.getBean(ImdbImportService::class.java)
    private val jdbc get() = context.getBean(JdbcClient::class.java)
    private val transactions get() = TransactionTemplate(context.getBean(PlatformTransactionManager::class.java))

    @BeforeAll
    fun openAuthorizedTarget() {
        val values = listOf("HOST", "PORT", "NAME", "USERNAME", "PASSWORD", "SCHEMA", "SSLMODE")
            .associateWith { suffix ->
                requireNotNull(System.getenv("PMTD_TEST_DB_$suffix")?.takeIf { it.isNotBlank() }) {
                    "Missing PMTD_TEST_DB_$suffix; integration tests require an authorized disposable target"
                }
            }
        schema = values.getValue("SCHEMA")
        require(schema.matches(Regex("pmtd_test_[a-z0-9_]{1,53}"))) { "Invalid disposable test schema name" }
        settings = values.mapKeys { "PMTD_DB_${it.key}" }
        val url = "jdbc:postgresql://${values.getValue("HOST")}:${values.getValue("PORT")}/${values.getValue("NAME")}"
        val properties = Properties().apply {
            setProperty("user", values.getValue("USERNAME"))
            setProperty("password", values.getValue("PASSWORD"))
            setProperty("sslmode", values.getValue("SSLMODE"))
            setProperty("connectTimeout", "5")
            setProperty("socketTimeout", "30")
            setProperty("options", "-c statement_timeout=15000 -c lock_timeout=5000")
        }
        DriverManager.getConnection(url, properties).use { connection ->
            connection.prepareStatement("SELECT count(*) FROM pg_namespace WHERE nspname = ?").use { statement ->
                statement.setString(1, schema)
                statement.executeQuery().use { rows ->
                    rows.next()
                    check(rows.getInt(1) == 1) { "Disposable test schema must already exist" }
                }
            }
            connection.prepareStatement(
                "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = ?",
            ).use { statement ->
                statement.setString(1, schema)
                statement.executeQuery().use { rows ->
                    rows.next()
                    check(rows.getInt(1) == 0) { "Disposable test schema must be empty; no cleanup is automatic" }
                }
            }
        }
        context = startContext(flywayTarget = "5")
        try {
            val item = notificationItem(998700)
            val repo = lineFeedbackRepository()
            repo.accept(LinePostbackEvent("fixture-line-v5-interest", item, "interested", now.toEpochMilli()))
            repo.accept(LinePostbackEvent("fixture-line-v5-watched", item, "watched", now.toEpochMilli() + 1))
            check(jdbc.sql("SELECT action FROM user_title_state WHERE media_type = 'tv' AND tmdb_id = 998700")
                .query(String::class.java).single() == "watched") { "Expected the V5 state to hold the most recent action" }
        } finally {
            context.close()
        }
        context = startContext(flywayTarget = "6")
        try {
            jdbc.sql("""
                INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
                VALUES ('movie', 998690, 'Synthetic unchecked', 'not_checked', now(), now()),
                       ('movie', 998691, 'Synthetic unmatched', 'unmatched', now(), now())
            """.trimIndent()).update()
        } finally {
            context.close()
        }
        context = startContext(flywayTarget = "7")
    }

    @AfterAll
    fun closeContext() {
        if (::context.isInitialized) context.close()
    }

    @Test
    fun `migration is confined to target schema and is not repeated`() {
        assertThat(jdbc.sql("SELECT current_schema()").query(String::class.java).single()).isEqualTo(schema)
        val flyway = context.getBean(Flyway::class.java)
        assertThat(flyway.info().applied()).hasSize(7)
        assertThat(flyway.info().current().version.version).isEqualTo("7")
        assertThat(flyway.migrate().migrationsExecuted).isZero()
        flyway.validate()
        val tables = jdbc.sql("SELECT tablename FROM pg_tables WHERE schemaname = :schema")
            .param("schema", schema).query(String::class.java).list()
        assertThat(tables).containsExactlyInAnyOrder(
            "flyway_schema_history", "catalog_title", "title_external_id", "imdb_import_batch", "imported_rating",
            "tvmaze_schedule_episode", "tvmaze_schedule_checkpoint", "tmdb_candidate", "tmdb_discovery_run", "rated_title_tmdb_metadata", "rated_title_enrichment_attempt",
            "notification_delivery", "notification_item", "line_webhook_event", "feedback_event", "user_title_state",
            "discovery_job", "discovery_unit", "discovery_attempt", "tmdb_identity_work", "tvmaze_schedule_attempt",
        )
        assertThat(jdbc.sql("SELECT viewname FROM pg_views WHERE schemaname = :schema")
            .param("schema", schema).query(String::class.java).list()).containsExactly("user_title_feedback")
    }

    @Test
    fun `V7 backfills only unchecked candidate identity work`() {
        val work = jdbc.sql("""
            SELECT tmdb_id, state, attempt_count FROM tmdb_identity_work
            WHERE media_type = 'movie' AND tmdb_id IN (998690, 998691) ORDER BY tmdb_id
        """.trimIndent()).query { row, _ ->
            Triple(row.getLong("tmdb_id"), row.getString("state"), row.getInt("attempt_count"))
        }.list()
        assertThat(work).containsExactly(Triple(998690L, "pending", 0))
    }

    @Test
    fun `V6 recovers interest and watched status from populated V5 history`() {
        assertThat(feedbackState(998700)).containsExactly("interested" to true)
    }

    @Test
    fun `catalog upsert preserves original creation and missing values`() {
        val title = title()
        catalog.save(title)
        catalog.save(title.copy(displayTitle = "Updated fixture", createdAt = now.plusSeconds(1), updatedAt = now.plusSeconds(2)))
        assertThat(catalog.findById(title.id)).isEqualTo(title.copy(displayTitle = "Updated fixture", updatedAt = now.plusSeconds(2)))
    }

    @Test
    fun `trusted identities cannot be reassigned and namespaces stay separate`() {
        val first = title()
        val second = title()
        catalog.save(first)
        catalog.save(second)
        val movieId = ExternalTitleId(ExternalIdNamespace.TMDB_MOVIE, "12345")
        val seriesId = ExternalTitleId(ExternalIdNamespace.TMDB_TV, "12345")
        catalog.attachExternalId(first.id, movieId, "fixture", now)
        catalog.attachExternalId(first.id, movieId, "fixture refresh", now.plusSeconds(1))
        catalog.attachExternalId(second.id, seriesId, "fixture", now)
        assertThat(catalog.findByExternalId(movieId)).isEqualTo(first)
        assertThat(catalog.findByExternalId(seriesId)).isEqualTo(second)
        assertThatThrownBy { catalog.attachExternalId(second.id, movieId, "fixture", now) }
            .isInstanceOf(CatalogIdentityConflictException::class.java)
        assertThatThrownBy {
            catalog.attachExternalId(first.id, ExternalTitleId(ExternalIdNamespace.TMDB_MOVIE, "99999"), "fixture", now)
        }.isInstanceOf(CatalogIdentityConflictException::class.java)
        assertThat(catalog.findByExternalId(movieId)).isEqualTo(first)
    }

    @Test
    fun `rating upsert retains first provenance without duplicate rows`() {
        val imdbId = imdbId()
        val title = title()
        val first = batch()
        val second = batch()
        transactions.executeWithoutResult {
            catalog.save(title)
            catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdbId), "fixture", now)
            assertThat(history.tryCreateBatch(first)).isTrue()
            history.saveRating(RatingWrite(imdbId, 7, null, first.id, 2, now))
        }
        transactions.executeWithoutResult {
            assertThat(history.tryCreateBatch(second)).isTrue()
            val write = RatingWrite(imdbId, 9, LocalDate.parse("2026-01-01"), second.id, 3, now.plusSeconds(1))
            history.saveRating(write)
            history.saveRating(write)
        }
        val rating = requireNotNull(history.findRating(imdbId))
        assertThat(rating.rating).isEqualTo(9)
        assertThat(rating.ratedOn).isEqualTo(LocalDate.parse("2026-01-01"))
        assertThat(rating.firstImportId).isEqualTo(first.id)
        assertThat(rating.lastImportId).isEqualTo(second.id)
        assertThat(rating.lastSourceRow).isEqualTo(3)
        assertThat(jdbc.sql("SELECT count(*) FROM imported_rating WHERE imdb_id = :id")
            .param("id", imdbId).query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `database enforces rating bounds and trusted ID references`() {
        val title = title()
        val imdbId = imdbId()
        val batch = batch()
        catalog.save(title)
        catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdbId), "fixture", now)
        history.tryCreateBatch(batch)
        history.saveRating(RatingWrite(imdbId, 7, null, batch.id, 2, now))
        listOf(0, 11).forEach { invalid ->
            assertThatThrownBy {
                jdbc.sql("UPDATE imported_rating SET rating = :rating WHERE imdb_id = :id")
                    .param("rating", invalid).param("id", imdbId).update()
            }.isInstanceOf(DataIntegrityViolationException::class.java)
        }
        assertThatThrownBy { history.saveRating(RatingWrite(imdbId(), 7, null, batch.id, 2, now)) }
            .isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(history.findRating(imdbId)?.rating).isEqualTo(7)
    }

    @Test
    fun `concurrent duplicate batches converge on one committed record`() {
        val batch = batch()
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val attempts = (1..2).map {
                executor.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    transactions.execute { history.tryCreateBatch(batch.copy(id = UUID.randomUUID())) }
                }
            }
            start.countDown()
            assertThat(attempts.map { it.get(15, TimeUnit.SECONDS) }).containsExactlyInAnyOrder(true, false)
        }
        assertThat(history.findBatch(batch.contentSha256)).isNotNull()
        assertThat(history.tryCreateBatch(batch)).isFalse()
    }

    @Test
    fun `failed transaction leaves no batch catalog ID or rating`() {
        val title = title()
        val imdbId = imdbId()
        val batch = batch()
        assertThatThrownBy {
            transactions.executeWithoutResult {
                history.tryCreateBatch(batch)
                catalog.save(title)
                catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdbId), "fixture", now)
                history.saveRating(RatingWrite(imdbId, 7, null, batch.id, 2, now))
                jdbc.sql("UPDATE imported_rating SET rating = 0 WHERE imdb_id = :id").param("id", imdbId).update()
            }
        }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(history.findBatch(batch.contentSha256)).isNull()
        assertThat(catalog.findById(title.id)).isNull()
        assertThat(catalog.findByExternalId(ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdbId))).isNull()
        assertThat(history.findRating(imdbId)).isNull()
    }

    @Test
    fun `committed data survives context and connection pool restart`() {
        val title = title()
        catalog.save(title)
        context.close()
        context = startContext(flywayTarget = "7")
        assertThat(catalog.findById(title.id)).isEqualTo(title)
        assertThat(context.getBean(Flyway::class.java).info().applied()).hasSize(7)
    }

    @Test
    fun `import uses personal rating and named headers while preserving optional values and quoted title`() {
        val id = imdbId()
        val path = fixtureCsv(
            "\uFEFFIMDb Rating,Title,Const,Year,Date Rated,Title Type,Your Rating\r\n" +
                "9.9,\"Synthetic,\nQuoted \"\"Title\"\"\",$id,,,TV Series,3\r\n",
        )

        val result = importer.import(path)

        assertThat(result.counts).isEqualTo(ImportCounts(1, 1, 0, 0, 0))
        val rating = requireNotNull(history.findRating(id))
        assertThat(rating.rating).isEqualTo(3)
        assertThat(rating.ratedOn).isNull()
        val title = requireNotNull(catalog.findByExternalId(ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id)))
        assertThat(title.displayTitle).isEqualTo("Synthetic,\nQuoted \"Title\"")
        assertThat(title.releaseYear).isNull()
        assertThat(title.kind).isEqualTo(TitleKind.SERIES)
    }

    @Test
    fun `invalid rows and all duplicate IDs are rejected including a valid twin of an invalid row`() {
        val accepted = imdbId()
        val duplicated = imdbId()
        val mixedDuplicate = imdbId()
        val invalidDate = imdbId()
        val invalidYear = imdbId()
        val path = fixtureCsv(
            "$importHeader\n" +
                "$accepted,7,2026-01-01,Synthetic,Movie,2000\n" +
                "$duplicated,5,2026-01-01,Duplicate One,Movie,2000\n" +
                "$duplicated,6,2026-01-01,Duplicate Two,Movie,2000\n" +
                "$mixedDuplicate,0,2026-01-01,Invalid Twin,Movie,2000\n" +
                "$mixedDuplicate,8,2026-01-01,Valid Twin,Movie,2000\n" +
                "$invalidDate,8,2026-02-30,Invalid Date,Movie,2000\n" +
                "$invalidYear,8,,Invalid Year,Movie,not-a-year\n",
        )

        val result = importer.import(path)

        assertThat(result.counts).isEqualTo(ImportCounts(7, 1, 0, 0, 6))
        assertThat(result.skipped).isZero()
        assertThat(result.issues.map { it.row }).containsExactly(3, 4, 5, 6, 7, 8)
        assertThat(history.findRating(accepted)).isNotNull()
        listOf(duplicated, mixedDuplicate, invalidDate, invalidYear).forEach { id ->
            assertThat(history.findRating(id)).isNull()
            assertThat(catalog.findByExternalId(ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id))).isNull()
        }
    }

    @Test
    fun `identical export digest is a no-op retaining original rating and provenance`() {
        val id = imdbId()
        val path = ratingCsv(id, 7, "2026-01-01")
        importer.import(path)
        val original = history.findRating(id)

        val repeat = importer.import(path)

        assertThat(repeat.alreadyImported).isTrue()
        assertThat(repeat.counts).isEqualTo(ImportCounts(0, 0, 0, 0, 0))
        assertThat(repeat.skipped).isEqualTo(1)
        assertThat(repeat.issues).isEmpty()
        assertThat(history.findRating(id)).isEqualTo(original)
    }

    @Test
    fun `only a newer known rating date can replace an existing different rating`() {
        val id = imdbId()
        importer.import(ratingCsv(id, 7, "2026-01-02"))
        val original = requireNotNull(history.findRating(id))
        listOf("2026-01-01", "2026-01-02", "").forEach { date ->
            val conflict = importer.import(ratingCsv(id, 9, date))
            assertThat(conflict.skipped).isEqualTo(1)
            assertThat(conflict.issues.map { it.reason }).containsExactly("Rating date conflict")
            assertThat(history.findRating(id)).isEqualTo(original)
        }

        val newer = importer.import(ratingCsv(id, 8, "2026-01-03"))

        assertThat(newer.counts.updated).isEqualTo(1)
        val current = requireNotNull(history.findRating(id))
        assertThat(current.rating).isEqualTo(8)
        assertThat(current.ratedOn).isEqualTo(LocalDate.parse("2026-01-03"))
        assertThat(current.firstImportId).isEqualTo(original.firstImportId)
        assertThat(current.lastImportId).isNotEqualTo(original.lastImportId)
    }

    @Test
    fun `a newer date for an unchanged rating prevents a later intermediate-date overwrite`() {
        val id = imdbId()
        importer.import(ratingCsv(id, 7, "2026-01-01"))

        val unchanged = importer.import(ratingCsv(id, 7, "2026-01-03"))
        val staleChange = importer.import(ratingCsv(id, 9, "2026-01-02"))

        assertThat(unchanged.counts.unchanged).isEqualTo(1)
        assertThat(staleChange.skipped).isEqualTo(1)
        val current = requireNotNull(history.findRating(id))
        assertThat(current.rating).isEqualTo(7)
        assertThat(current.ratedOn).isEqualTo(LocalDate.parse("2026-01-03"))
    }

    @Test
    fun `concurrent service imports serialize and return one imported and one digest no-op`() {
        val id = imdbId()
        val path = ratingCsv(id, 7, "2026-01-01")
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val attempts = (1..2).map {
                executor.submit<dev.pmtd.agent.imdb.ImportResult> {
                    check(start.await(5, TimeUnit.SECONDS))
                    importer.import(path)
                }
            }
            start.countDown()
            val results = attempts.map { it.get(20, TimeUnit.SECONDS) }
            assertThat(results.map { it.alreadyImported }).containsExactlyInAnyOrder(false, true)
            assertThat(results.map { it.counts.inserted }).containsExactlyInAnyOrder(1, 0)
        }
        assertThat(jdbc.sql("SELECT count(*) FROM imported_rating WHERE imdb_id = :id")
            .param("id", id).query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `TVmaze import is repeatable across countries and preserves checkpoint on invalid input`() {
        val service = context.getBean(TvmazeScheduleImport::class.java)
        val day = LocalDate.parse("2026-11-20")
        val episode = Episode(9912345, 9923456, "Synthetic", "Pilot", "2026-11-20", null)
        assertThat(service.save("US", day, listOf(episode))).isEqualTo(1)
        assertThat(service.save("US", day, listOf(episode.copy(airDate = "2026-11-21")))).isEqualTo(1)
        service.save("GB", day, listOf(episode))
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_episode WHERE episode_id = 9912345")
            .query(Long::class.java).single()).isEqualTo(2)
        assertThat(jdbc.sql("SELECT air_date FROM tvmaze_schedule_episode WHERE country = 'US' AND episode_id = 9912345")
            .query(LocalDate::class.java).single()).isEqualTo(LocalDate.parse("2026-11-21"))
        val later = day.plusDays(2)
        assertThatThrownBy { service.save("US", later, listOf(episode.copy(airDate = "invalid"))) }
            .isInstanceOf(java.time.format.DateTimeParseException::class.java)
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_checkpoint WHERE country = 'US' AND schedule_date = :date")
            .param("date", later).query(Long::class.java).single()).isZero()
    }

    @Test
    fun `TVmaze observations and checkpoint roll back together`() {
        val service = context.getBean(TvmazeScheduleImport::class.java)
        val day = LocalDate.parse("2030-01-01")
        val episode = Episode(9912350, 9923456, "Synthetic", null, null, null)
        assertThatThrownBy {
            transactions.executeWithoutResult {
                service.save("FR", day, listOf(episode))
                throw IllegalStateException("synthetic failure")
            }
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_episode WHERE country = 'FR' AND episode_id = 9912350")
            .query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_checkpoint WHERE country = 'FR' AND schedule_date = :date")
            .param("date", day).query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_attempt WHERE country = 'FR' AND schedule_date = :date")
            .param("date", day).query(Long::class.java).single()).isZero()
    }

    @Test
    fun `TVmaze empty response records a complete attempt and checkpoint`() {
        val service = context.getBean(TvmazeScheduleImport::class.java)
        val day = LocalDate.parse("2032-03-01")
        assertThat(service.save("NZ", day, emptyList(), now)).isZero()
        assertThat(jdbc.sql("SELECT outcome FROM tvmaze_schedule_attempt WHERE country = 'NZ' AND schedule_date = :date")
            .param("date", day).query(String::class.java).list()).containsExactly("complete")
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_checkpoint WHERE country = 'NZ' AND schedule_date = :date")
            .param("date", day).query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `TVmaze failed replay preserves earlier successful episode and checkpoint`() {
        val service = context.getBean(TvmazeScheduleImport::class.java)
        val day = LocalDate.parse("2032-03-02")
        val episode = Episode(9912360, 9923456, "Synthetic", null, "2032-03-02", null)
        service.save("NZ", day, listOf(episode), now)
        val before = jdbc.sql("SELECT last_success_at FROM tvmaze_schedule_checkpoint WHERE country = 'NZ' AND schedule_date = :date")
            .param("date", day).query(java.time.OffsetDateTime::class.java).single()
        service.recordFailure("NZ", day, now, "request")
        val after = jdbc.sql("SELECT last_success_at FROM tvmaze_schedule_checkpoint WHERE country = 'NZ' AND schedule_date = :date")
            .param("date", day).query(java.time.OffsetDateTime::class.java).single()
        assertThat(after).isEqualTo(before)
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_episode WHERE country = 'NZ' AND episode_id = 9912360")
            .query(Long::class.java).single()).isEqualTo(1)
        val attempts = jdbc.sql("""
            SELECT outcome, error_category FROM tvmaze_schedule_attempt
            WHERE country = 'NZ' AND schedule_date = :date
        """.trimIndent()).param("date", day).query { row, _ ->
            row.getString("outcome") to row.getString("error_category")
        }.list()
        assertThat(attempts).containsExactlyInAnyOrder("complete" to null, "failed" to "request")
    }

    @Test
    fun `concurrent TVmaze observations converge on one row`() {
        val service = context.getBean(TvmazeScheduleImport::class.java)
        val episode = Episode(9912351, 9923456, "Synthetic", null, null, null)
        val day = LocalDate.parse("2030-01-02")
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val jobs = (1..2).map {
                executor.submit<Int> {
                    check(start.await(5, TimeUnit.SECONDS))
                    service.save("CA", day, listOf(episode))
                }
            }
            start.countDown()
            assertThat(jobs.map { it.get(15, TimeUnit.SECONDS) }).containsExactly(1, 1)
        }
        assertThat(jdbc.sql("SELECT count(*) FROM tvmaze_schedule_episode WHERE country = 'CA' AND episode_id = 9912351")
            .query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `TMDB capped unit creates children and stale writes cannot overwrite a completed unit`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val first = LocalDate.parse("2033-01-01")
        val last = first.plusDays(3)
        val job = store.createJob(first, last)
        val roots = store.units(job)
        assertThat(roots).hasSize(2)
        val movie = roots.single { it.media == TmdbMedia.MOVIE }
        val tv = roots.single { it.media == TmdbMedia.TV }
        val candidate = TmdbCandidate(TmdbMedia.MOVIE, 9918800, "Synthetic", first, "en", emptyList(), emptyList())
        assertThat(store.saveResult(movie, now, TmdbResults(listOf(candidate), true, 2))).isTrue()
        val afterSplit = store.units(job)
        assertThat(afterSplit.single { it.id == movie.id }.state).isEqualTo(DiscoveryUnitState.SPLIT)
        val children = afterSplit.filter { it.parentId == movie.id }.sortedBy { it.from }
        assertThat(children.map { it.from to it.to }).containsExactly(first to first.plusDays(1), first.plusDays(2) to last)
        assertThat(children.map { it.state }).containsOnly(DiscoveryUnitState.PENDING)
        assertThat(jdbc.sql("SELECT state FROM tmdb_identity_work WHERE media_type = 'movie' AND tmdb_id = 9918800")
            .query(String::class.java).single()).isEqualTo("pending")
        assertThat(store.saveResult(tv, now, TmdbResults(emptyList(), false, 1))).isTrue()
        assertThat(store.recordFailure(tv, now, "request")).isFalse()
        assertThat(store.units(job).single { it.id == tv.id }.state).isEqualTo(DiscoveryUnitState.COMPLETE)
    }

    @Test
    fun `TMDB one day cap stays unresolved and failed unit remains retryable`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val day = LocalDate.parse("2033-02-01")
        val job = store.createJob(day, day)
        val roots = store.units(job)
        val movie = roots.single { it.media == TmdbMedia.MOVIE }
        val tv = roots.single { it.media == TmdbMedia.TV }
        assertThat(store.saveResult(movie, now, TmdbResults(emptyList(), true, 2))).isTrue()
        assertThat(store.recordFailure(tv, now, "request")).isTrue()
        val updated = store.units(job)
        assertThat(updated.single { it.id == movie.id }.state).isEqualTo(DiscoveryUnitState.CAPPED)
        val failed = updated.single { it.id == tv.id }
        assertThat(failed.state).isEqualTo(DiscoveryUnitState.FAILED)
        assertThat(store.saveResult(failed, now, TmdbResults(emptyList(), false, 1))).isTrue()
        assertThat(store.units(job).single { it.id == tv.id }.state).isEqualTo(DiscoveryUnitState.COMPLETE)
        assertThat(store.units(job).single { it.id == movie.id }.state).isEqualTo(DiscoveryUnitState.CAPPED)
    }

    @Test
    fun `TMDB split unit candidates attempts and queue roll back together`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val day = LocalDate.parse("2033-03-01")
        val job = store.createJob(day, day.plusDays(1))
        val movie = store.units(job).single { it.media == TmdbMedia.MOVIE }
        val candidate = TmdbCandidate(TmdbMedia.MOVIE, 9918820, "Synthetic", day, "en", emptyList(), emptyList())
        assertThatThrownBy {
            transactions.executeWithoutResult {
                assertThat(store.saveResult(movie, now, TmdbResults(listOf(candidate), true, 2))).isTrue()
                throw IllegalStateException("synthetic rollback")
            }
        }.isInstanceOf(IllegalStateException::class.java)
        assertThat(store.units(job)).hasSize(2)
        assertThat(store.units(job).single { it.id == movie.id }.state).isEqualTo(DiscoveryUnitState.PENDING)
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_candidate WHERE media_type = 'movie' AND tmdb_id = 9918820")
            .query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM discovery_attempt WHERE unit_id = :unit")
            .param("unit", movie.id).query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_identity_work WHERE media_type = 'movie' AND tmdb_id = 9918820")
            .query(Long::class.java).single()).isZero()
    }

    @Test
    fun `TMDB retries reject stale failed and capped snapshots even if state remains unchanged`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val day = LocalDate.parse("2033-04-01")
        val job = store.createJob(day, day)
        val movie = store.units(job).single { it.media == TmdbMedia.MOVIE }
        val tv = store.units(job).single { it.media == TmdbMedia.TV }
        assertThat(store.recordFailure(movie, now, "request")).isTrue()
        val failed = store.units(job).single { it.id == movie.id }
        assertThat(store.recordFailure(failed, now, "request")).isTrue()
        assertThat(store.recordFailure(failed, now, "request")).isFalse()
        assertThat(store.saveResult(tv, now, TmdbResults(emptyList(), true, 2))).isTrue()
        val capped = store.units(job).single { it.id == tv.id }
        assertThat(store.saveResult(capped, now, TmdbResults(emptyList(), true, 2))).isTrue()
        assertThat(store.saveResult(capped, now, TmdbResults(emptyList(), false, 1))).isFalse()
        assertThat(store.units(job).single { it.id == tv.id }.state).isEqualTo(DiscoveryUnitState.CAPPED)
    }

    @Test
    fun `TMDB identity compare and set rejects stale failure and success`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        jdbc.sql("""
            INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
            VALUES ('movie', 9918860, 'Synthetic versioned identity', 'not_checked', now(), now())
        """.trimIndent()).update()
        store.reconcileIdentity()
        val candidate = TmdbCandidate(TmdbMedia.MOVIE, 9918860, "Synthetic versioned identity", null, null, emptyList(), emptyList())
        val version = store.identityVersion(candidate)
        assertThat(store.recordIdentityFailure(candidate, version)).isTrue()
        assertThat(store.recordIdentityFailure(candidate, version)).isFalse()
        assertThat(store.recordIdentity(candidate, null, version)).isFalse()
        assertThat(store.recordIdentity(candidate, null, store.identityVersion(candidate))).isTrue()
        assertThat(store.recordIdentity(candidate, null, version)).isFalse()
    }

    @Test
    fun `identity work filters media while retaining priority ordering and limit`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        transactions.executeWithoutResult { status ->
            // Isolate the queue within a transaction; restore all pre-existing rows afterward.
            jdbc.sql("UPDATE tmdb_identity_work SET state = 'done'").update()
            jdbc.sql("""
                INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
                VALUES ('movie', 9927701, 'Synthetic movie', 'not_checked', now(), now()),
                       ('tv', 9927702, 'Synthetic TV pending two', 'not_checked', now(), now()),
                       ('tv', 9927701, 'Synthetic TV pending one', 'not_checked', now(), now()),
                       ('tv', 9927703, 'Synthetic TV failed', 'not_checked', now(), now()),
                       ('tv', 9927704, 'Synthetic TV done', 'not_checked', now(), now())
            """.trimIndent()).update()
            jdbc.sql("""
                INSERT INTO tmdb_identity_work(media_type, tmdb_id, state, last_attempt_at)
                VALUES ('movie', 9927701, 'pending', NULL),
                       ('tv', 9927701, 'pending', NULL),
                       ('tv', 9927702, 'pending', NULL),
                       ('tv', 9927703, 'failed', '2020-01-01T00:00:00Z'),
                       ('tv', 9927704, 'done', NULL)
            """.trimIndent()).update()
            assertThat(store.identityPending(20).map { it.media to it.id }).containsExactly(
                TmdbMedia.MOVIE to 9927701L, TmdbMedia.TV to 9927701L,
                TmdbMedia.TV to 9927702L, TmdbMedia.TV to 9927703L,
            )
            assertThat(store.identityPending(2, TmdbMedia.TV).map { it.id }).containsExactly(9927701L, 9927702L)
            assertThat(store.identityPending(20, TmdbMedia.TV).map { it.id }).containsExactly(9927701L, 9927702L, 9927703L)
            assertThat(store.identityPending(20, TmdbMedia.MOVIE).map { it.id }).containsExactly(9927701L)
            assertThatThrownBy { store.identityPending(0, TmdbMedia.TV) }.isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { store.identityPending(21, TmdbMedia.TV) }.isInstanceOf(IllegalArgumentException::class.java)
            status.setRollbackOnly()
        }
    }

    @Test
    fun `TMDB identity work reconciles legacy unchecked candidates and preserves source namespaces`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        jdbc.sql("""
            INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
            VALUES ('movie', 9918810, 'Synthetic movie', 'not_checked', now(), now()),
                   ('tv', 9918810, 'Synthetic show', 'not_checked', now(), now())
        """.trimIndent()).update()
        store.reconcileIdentity()
        val states = jdbc.sql("SELECT media_type, state FROM tmdb_identity_work WHERE tmdb_id = 9918810 ORDER BY media_type")
            .query { row, _ -> row.getString("media_type") to row.getString("state") }.list()
        assertThat(states).containsExactly("movie" to "pending", "tv" to "pending")
        val candidate = TmdbCandidate(TmdbMedia.MOVIE, 9918810, "Synthetic movie", null, null, emptyList(), emptyList())
        assertThat(store.recordIdentity(candidate, null)).isTrue()
        assertThat(jdbc.sql("SELECT link_status FROM tmdb_candidate WHERE media_type = 'movie' AND tmdb_id = 9918810")
            .query(String::class.java).single()).isEqualTo("unmatched")
        assertThat(jdbc.sql("SELECT state FROM tmdb_identity_work WHERE media_type = 'movie' AND tmdb_id = 9918810")
            .query(String::class.java).single()).isEqualTo("done")
        assertThat(jdbc.sql("SELECT state FROM tmdb_identity_work WHERE media_type = 'tv' AND tmdb_id = 9918810")
            .query(String::class.java).single()).isEqualTo("pending")
    }

    @Test
    fun `TMDB resume splits capped window and fetches each child from page one`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val from = LocalDate.parse("2034-01-01")
        val to = from.plusDays(1)
        val job = store.createJob(from, to)
        val builder = RestClient.builder().baseUrl("https://api.themoviedb.org")
        val server = MockRestServiceServer.bindTo(builder).build()
        fun response(media: String, filter: String, start: LocalDate, end: LocalDate, page: Int, total: Int, results: String) {
            val url = "https://api.themoviedb.org/3/discover/$media?with_original_language=en&include_adult=false&" +
                "$filter.gte=$start&$filter.lte=$end&page=$page"
            server.expect(requestTo(url)).andRespond(withSuccess(
                """{"page":$page,"total_pages":$total,"results":[$results]}""", MediaType.APPLICATION_JSON,
            ))
        }
        val movie = """{"id":9918830,"title":"Synthetic","release_date":"2034-01-01","original_language":"en"}"""
        response("movie", "primary_release_date", from, to, 1, 3, movie)
        response("movie", "primary_release_date", from, to, 2, 3, "")
        response("movie", "primary_release_date", from, from, 1, 0, "")
        response("movie", "primary_release_date", to, to, 1, 0, "")
        response("tv", "first_air_date", from, to, 1, 0, "")

        runResumeJob(store, TmdbDiscovery("synthetic-token", builder.build(), requestLimit = 50) { },
            context.getBean(ResumeLock::class.java), job, null, null, false)

        server.verify()
        assertThat(store.units(job).count { it.state == DiscoveryUnitState.COMPLETE }).isEqualTo(3)
        assertThat(jdbc.sql("SELECT state FROM tmdb_identity_work WHERE media_type = 'movie' AND tmdb_id = 9918830")
            .query(String::class.java).single()).isEqualTo("pending")
    }

    @Test
    fun `TMDB request budget leaves unattempted unit pending and reports partial`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        val day = LocalDate.parse("2034-02-01")
        val job = store.createJob(day, day)
        val builder = RestClient.builder().baseUrl("https://api.themoviedb.org")
        val server = MockRestServiceServer.bindTo(builder).build()
        val url = "https://api.themoviedb.org/3/discover/movie?with_original_language=en&include_adult=false&" +
            "primary_release_date.gte=$day&primary_release_date.lte=$day&page=1"
        server.expect(requestTo(url)).andRespond(withSuccess("""{"page":1,"total_pages":0,"results":[]}""", MediaType.APPLICATION_JSON))
        assertThatThrownBy {
            runResumeJob(store, TmdbDiscovery("synthetic-token", builder.build(), requestLimit = 1) { },
                context.getBean(ResumeLock::class.java), job, null, null, false)
        }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("incomplete")
        server.verify()
        assertThat(store.units(job).single { it.media == TmdbMedia.MOVIE }.state).isEqualTo(DiscoveryUnitState.COMPLETE)
        assertThat(store.units(job).single { it.media == TmdbMedia.TV }.state).isEqualTo(DiscoveryUnitState.PENDING)
    }

    @Test
    fun `TMDB identity batch checks beyond first ten without starvation`() {
        val store = context.getBean(TmdbResumeStore::class.java)
        assertThatThrownBy {
            transactions.executeWithoutResult {
                // Isolate the queue in this transaction; the synthetic changes are rolled back.
                store.reconcileIdentity()
                jdbc.sql("UPDATE tmdb_identity_work SET state = 'done'").update()
                for (id in 9918840..9918850) {
                    jdbc.sql("""
                        INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
                        VALUES ('movie', :id, 'Synthetic batch title', 'not_checked', now(), now())
                    """.trimIndent()).param("id", id).update()
                }
                val builder = RestClient.builder().baseUrl("https://api.themoviedb.org")
                val server = MockRestServiceServer.bindTo(builder).build()
                for (id in 9918840..9918850) {
                    server.expect(requestTo("https://api.themoviedb.org/3/movie/$id/external_ids"))
                        .andRespond(withSuccess("""{"id":$id,"imdb_id":null}""", MediaType.APPLICATION_JSON))
                }
                runIdentityBatch(store, TmdbDiscovery("synthetic-token", builder.build(), requestLimit = 60) { },
                    context.getBean(ResumeLock::class.java), 20)
                server.verify()
                assertThat(jdbc.sql("SELECT count(*) FROM tmdb_identity_work WHERE media_type = 'movie' AND tmdb_id BETWEEN 9918840 AND 9918850 AND state = 'done'")
                    .query(Long::class.java).single()).isEqualTo(11)
                throw IllegalStateException("synthetic rollback")
            }
        }.isInstanceOf(IllegalStateException::class.java).hasMessage("synthetic rollback")
    }

    @Test
    fun `TMDB import preserves verified identity on conflicting and unchecked later observations`() {
        val catalogTitle = title().copy(kind = TitleKind.MOVIE)
        val imdb = imdbId()
        catalog.save(catalogTitle)
        catalog.attachExternalId(catalogTitle.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdb), "fixture", now)
        val item = TmdbCandidate(TmdbMedia.MOVIE, 555001, "Fixture", LocalDate.parse("2026-11-20"), "en", listOf(18), listOf("US"))
        fun batch(checked: Boolean, id: String?): TmdbBatch {
            val result = TmdbResults(listOf(item), true, 2)
            return TmdbBatch(TmdbMedia.MOVIE, result, listOf(TmdbObservation(item, checked, id)))
        }
        val empty = TmdbBatch(TmdbMedia.TV, TmdbResults(emptyList(), false, 1), emptyList())
        val service = context.getBean(TmdbImport::class.java)
        val day = LocalDate.parse("2026-11-20")
        assertThat(service.save(day, day, now, batch(true, imdb), empty).truncated).isTrue()
        assertThat(service.save(day, day, now, batch(true, "tt9999999999"), empty).conflicts).isEqualTo(1)
        service.save(day, day, now, batch(false, null), empty)
        val row = jdbc.sql("SELECT imdb_id, catalog_title_id, link_status FROM tmdb_candidate WHERE media_type='movie' AND tmdb_id=555001")
            .query { rs, _ -> Triple(rs.getString(1), rs.getObject(2, UUID::class.java), rs.getString(3)) }.single()
        assertThat(row).isEqualTo(Triple(imdb, catalogTitle.id, "linked"))
    }

    @Test
    fun `TMDB observations and run evidence roll back together`() {
        val item = TmdbCandidate(TmdbMedia.MOVIE, 555002, "Fixture", null, "en", emptyList(), emptyList())
        val movie = TmdbBatch(TmdbMedia.MOVIE, TmdbResults(listOf(item), false, 1), listOf(TmdbObservation(item, true, null)))
        val tv = TmdbBatch(TmdbMedia.TV, TmdbResults(emptyList(), false, 1), emptyList())
        val day = LocalDate.parse("2031-01-01")
        assertThatThrownBy { transactions.executeWithoutResult {
            context.getBean(TmdbImport::class.java).save(day, day, now, movie, tv)
            throw IllegalStateException("fixture rollback")
        } }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_candidate WHERE media_type='movie' AND tmdb_id=555002").query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_discovery_run WHERE requested_from = :day").param("day", day).query(Long::class.java).single()).isZero()
    }

    @Test
    fun `concurrent TMDB imports retain one candidate and record both runs`() {
        val service = context.getBean(TmdbImport::class.java)
        val item = TmdbCandidate(TmdbMedia.MOVIE, 555003, "Concurrent fixture", null, "en", emptyList(), emptyList())
        val movie = TmdbBatch(TmdbMedia.MOVIE, TmdbResults(listOf(item), false, 1), listOf(TmdbObservation(item, true, null)))
        val tv = TmdbBatch(TmdbMedia.TV, TmdbResults(emptyList(), false, 1), emptyList())
        val day = LocalDate.parse("2031-01-02")
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val jobs = (1..2).map {
                executor.submit<Int> {
                    check(start.await(5, TimeUnit.SECONDS))
                    service.save(day, day, now, movie, tv).candidates
                }
            }
            start.countDown()
            assertThat(jobs.map { it.get(15, TimeUnit.SECONDS) }).containsExactly(1, 1)
        }
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_candidate WHERE media_type='movie' AND tmdb_id=555003").query(Long::class.java).single()).isEqualTo(1)
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_discovery_run WHERE requested_from=:day").param("day", day).query(Long::class.java).single()).isEqualTo(2)
    }

    @Test
    fun `rated title enrichment records safe matches and skips duplicates`() {
        val service = context.getBean(RatedTitleEnrichment::class.java)
        val title = title().copy(kind = TitleKind.MOVIE)
        val id = imdbId()
        catalog.save(title)
        catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id), "fixture", now)
        val batch = batch()
        history.tryCreateBatch(batch)
        history.saveRating(RatingWrite(id, 7, null, batch.id, 2, now))
        val item = RatedTitle(title.id, id, TmdbMedia.MOVIE)
        val match = RatedLookup.Matched(811234, listOf(18), "en", listOf("US"))
        assertThat(service.record(item, match, false)).isEqualTo("matched")
        assertThat(service.record(item, match, false)).isEqualTo("skipped")
        assertThat(jdbc.sql("SELECT count(*) FROM rated_title_tmdb_metadata WHERE catalog_title_id=:id").param("id", title.id)
            .query(Long::class.java).single()).isEqualTo(1)
        assertThat(service.pending(20, false).map { it.titleId }).doesNotContain(title.id)
    }

    @Test
    fun `rated title enrichment treats claimed TMDB ID as conflict and permits explicit retry`() {
        val service = context.getBean(RatedTitleEnrichment::class.java)
        val first = title().copy(kind = TitleKind.MOVIE)
        val second = title().copy(kind = TitleKind.MOVIE)
        val id1 = imdbId()
        val id2 = imdbId()
        for ((t, id) in listOf(first to id1, second to id2)) {
            catalog.save(t)
            catalog.attachExternalId(t.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id), "fixture", now)
        }
        val item1 = RatedTitle(first.id, id1, TmdbMedia.MOVIE)
        val item2 = RatedTitle(second.id, id2, TmdbMedia.MOVIE)
        val match = RatedLookup.Matched(811235, emptyList(), null, emptyList())
        assertThat(service.record(item1, match, false)).isEqualTo("matched")
        assertThat(service.record(item2, match, false)).isEqualTo("conflict")
        assertThat(service.record(item2, RatedLookup.Matched(811236, emptyList(), null, emptyList()), true)).isEqualTo("matched")
    }

    @Test
    fun `concurrent rated enrichment converges and transaction rollback leaves no metadata`() {
        val service = context.getBean(RatedTitleEnrichment::class.java)
        val title = title().copy(kind = TitleKind.SERIES)
        val id = imdbId()
        catalog.save(title)
        catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id), "fixture", now)
        val item = RatedTitle(title.id, id, TmdbMedia.TV)
        val match = RatedLookup.Matched(811237, emptyList(), null, emptyList())
        assertThatThrownBy { transactions.executeWithoutResult {
            service.record(item, match, false)
            throw IllegalStateException("synthetic rollback")
        } }.isInstanceOf(IllegalStateException::class.java)
        assertThat(jdbc.sql("SELECT count(*) FROM rated_title_enrichment_attempt WHERE catalog_title_id=:id")
            .param("id", title.id).query(Long::class.java).single()).isZero()
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { pool ->
            val jobs = (1..2).map { pool.submit<String> {
                check(start.await(5, TimeUnit.SECONDS))
                service.record(item, match, false)
            } }
            start.countDown()
            assertThat(jobs.map { it.get(15, TimeUnit.SECONDS) }).containsExactlyInAnyOrder("matched", "skipped")
        }
        assertThat(jdbc.sql("SELECT count(*) FROM rated_title_tmdb_metadata WHERE catalog_title_id=:id")
            .param("id", title.id).query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `recommendation snapshot excludes rated and uncertain identities and is repeatable`() {
        val service = context.getBean(RatedTitleEnrichment::class.java)
        val repo = context.getBean(RecommendationRepository::class.java)
        val uniqueGenre = 991001L
        val rated = (1..3).map { index ->
            val title = title().copy(kind = TitleKind.MOVIE)
            val id = imdbId()
            catalog.save(title)
            catalog.attachExternalId(title.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, id), "fixture", now)
            val import = batch()
            history.tryCreateBatch(import)
            history.saveRating(RatingWrite(id, 10, null, import.id, 2, now))
            service.record(RatedTitle(title.id, id, TmdbMedia.MOVIE),
                RatedLookup.Matched(990100L + index, listOf(uniqueGenre), "en", listOf("US")), false)
            title to id
        }
        // A stale discovery row must not bypass a later exact TMDB catalog link.
        catalog.attachExternalId(rated[2].first.id, ExternalTitleId(ExternalIdNamespace.TMDB_MOVIE, "990203"), "fixture", now)
        val nonRated = title().copy(kind = TitleKind.MOVIE)
        catalog.save(nonRated)
        catalog.attachExternalId(nonRated.id, ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, imdbId()), "fixture", now)
        catalog.attachExternalId(nonRated.id, ExternalTitleId(ExternalIdNamespace.TMDB_MOVIE, "990204"), "fixture", now)

        val day = LocalDate.parse("2042-01-10")
        fun insert(id: Long, imdb: String?, status: String = "unmatched", date: LocalDate? = day, media: String = "movie") {
            jdbc.sql("""
                INSERT INTO tmdb_candidate(media_type, tmdb_id, title, primary_date, original_language,
                    genre_ids, origin_countries, imdb_id, link_status, first_seen_at, last_seen_at)
                VALUES (:media, :id, 'Synthetic candidate', :date, 'en', '{991001}', '{US}', :imdb, :status, :now, :now)
            """.trimIndent()).param("media", media).param("id", id).param("date", date, java.sql.Types.DATE)
                .param("imdb", imdb, java.sql.Types.VARCHAR).param("status", status)
                .param("now", java.time.OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC)).update()
        }
        insert(990200, imdbId()) // eligible
        insert(990201, rated[0].second) // exact IMDb rating
        insert(990102, imdbId()) // matches a rated TMDB metadata ID
        insert(990203, imdbId()) // matches a rated catalog TMDB ID
        insert(990204, imdbId()) // inconsistent catalog IMDb identity
        insert(990205, imdbId(), "not_checked")
        insert(990206, imdbId(), "conflict")
        insert(990207, null)
        insert(990208, imdbId(), date = null)
        insert(990209, imdbId(), date = day.plusDays(1))
        insert(990210, imdbId(), media = "tv") // movie evidence cannot establish series support

        val before = jdbc.sql("SELECT count(*) FROM flyway_schema_history").query(Long::class.java).single()
        val first = repo.preview(day, day, 10)
        val second = repo.preview(day, day, 10)
        assertThat(first).isEqualTo(second)
        assertThat(first.map { it.candidate.tmdbId }).containsExactly(990200L)
        assertThat(first.single().score).isEqualTo(1_000_000)
        assertThat(jdbc.sql("SELECT count(*) FROM flyway_schema_history").query(Long::class.java).single()).isEqualTo(before)
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_candidate WHERE tmdb_id BETWEEN 990200 AND 990210")
            .query(Long::class.java).single()).isEqualTo(10)
        assertThatThrownBy { repo.preview(day, day.minusDays(1), 5) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { repo.preview(day, day.plusDays(31), 5) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { repo.preview(day, day, 0) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { repo.preview(day, day, 11) }.isInstanceOf(IllegalArgumentException::class.java)

        val item = notificationItem(990200, media = "movie", existingCandidate = true)
        val feedback = lineFeedbackRepository()
        feedback.accept(LinePostbackEvent("fixture-line-rank-watched", item, "watched", now.toEpochMilli()))
        feedback.accept(LinePostbackEvent("fixture-line-rank-interested", item, "interested", now.toEpochMilli() + 1))
        assertThat(repo.preview(day, day, 10)).isEmpty()
    }

    @Test
    fun `concurrent LINE redelivery records feedback once`() {
        val repo = lineFeedbackRepository()
        val item = notificationItem(998701)
        val event = LinePostbackEvent("fixture-line-repeat", item, "interested", now.toEpochMilli())
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { pool ->
            val jobs = (1..2).map { pool.submit {
                check(start.await(5, TimeUnit.SECONDS))
                repo.accept(event)
            } }
            start.countDown()
            jobs.forEach { it.get(15, TimeUnit.SECONDS) }
        }
        assertThat(jdbc.sql("SELECT outcome FROM line_webhook_event WHERE event_id = :event")
            .param("event", event.id).query(String::class.java).list()).containsExactly("applied")
        assertThat(jdbc.sql("SELECT action FROM feedback_event WHERE item_id = :item")
            .param("item", item).query(String::class.java).list()).containsExactly("interested")
        assertThat(feedbackState(998701)).containsExactly("interested" to false)
    }

    @Test
    fun `LINE feedback orders by event time and ID and ignores unknown targets`() {
        val repo = lineFeedbackRepository()
        val item = notificationItem(998702)
        val time = now.toEpochMilli()
        repo.accept(LinePostbackEvent("fixture-line-order-b", item, "interested", time))
        repo.accept(LinePostbackEvent("fixture-line-order-a", item, "not_interested", time))
        repo.accept(LinePostbackEvent("fixture-line-order-z", item, "not_interested", time - 1))
        assertThat(feedbackState(998702)).containsExactly("interested" to false)
        repo.accept(LinePostbackEvent("fixture-line-order-c", item, "watched", time))
        repo.accept(LinePostbackEvent("fixture-line-order-repeat", item, "interested", time + 2))
        repo.accept(LinePostbackEvent("fixture-line-order-late", item, "not_interested", time + 1))
        assertThat(feedbackState(998702)).containsExactly("interested" to true)
        repo.accept(LinePostbackEvent("fixture-line-order-change", item, "not_interested", time + 3))
        val unknown = "fixture-line-unknown"
        repo.accept(LinePostbackEvent(unknown, UUID.randomUUID(), "watched", time + 1))

        assertThat(feedbackState(998702)).containsExactly("not_interested" to true)
        assertThat(jdbc.sql("SELECT count(*) FROM user_title_state WHERE media_type = 'tv' AND tmdb_id = 998702")
            .query(Long::class.java).single()).isZero()
        assertThat(jdbc.sql("SELECT count(*) FROM feedback_event WHERE item_id = :item")
            .param("item", item).query(Long::class.java).single()).isEqualTo(7)
        assertThat(jdbc.sql("SELECT outcome FROM line_webhook_event WHERE event_id = :event")
            .param("event", unknown).query(String::class.java).list()).containsExactly("ignored")
        assertThat(jdbc.sql("SELECT count(*) FROM feedback_event WHERE event_id = :event")
            .param("event", unknown).query(Long::class.java).single()).isZero()
    }

    @Test
    fun `LINE feedback rolls back the event and state together and permits redelivery`() {
        val repo = lineFeedbackRepository()
        val item = notificationItem(998703)
        val event = LinePostbackEvent("fixture-line-rollback", item, "watched", now.toEpochMilli())
        assertThatThrownBy { transactions.executeWithoutResult {
            repo.accept(event)
            throw IllegalStateException("synthetic rollback after persisting feedback")
        } }.isInstanceOf(IllegalStateException::class.java)
        for (table in listOf("line_webhook_event", "feedback_event")) {
            assertThat(jdbc.sql("SELECT count(*) FROM $table WHERE event_id = :event")
                .param("event", event.id).query(Long::class.java).single()).isZero()
        }
        assertThat(feedbackState(998703)).isEmpty()
        repo.accept(event)
        assertThat(feedbackState(998703)).containsExactly(null to true)
    }

    // Existing V1-V7 tests run first; actor tests can also run individually.
    private fun migrateActorSchema() {
        if (context.getBean(Flyway::class.java).info().current().version.version != "8") {
            context.close()
            context = startContext(flywayTarget = "8")
        }
        assertThat(context.getBean(Flyway::class.java).info().current().version.version).isEqualTo("8")
    }
    private val actorStore get() = context.getBean(ActorDataStore::class.java)
    private val actorNow = Instant.parse("2030-01-10T00:00:00Z")

    private fun actorCandidate(media: String, id: Long, date: LocalDate = LocalDate.of(2039, 1, 1)) {
        jdbc.sql("""INSERT INTO tmdb_candidate(media_type,tmdb_id,title,primary_date,original_language,genre_ids,origin_countries,imdb_id,link_status,first_seen_at,last_seen_at)
            VALUES (:media,:id,'Synthetic',:date,'en','{991111}','{US}',:imdb,'unmatched',now(),now())""")
            .param("media", media).param("id", id).param("date", date).param("imdb", "tt$id").update()
    }

    @Test
    fun `zz preferences update atomically without deleting omitted actors and enforce score constraints`() {
        migrateActorSchema()
        actorStore.importPreferences(mapOf(91001L to 0, 91002L to 5))
        actorStore.importPreferences(mapOf(91001L to 10))
        val rows = jdbc.sql("SELECT tmdb_person_id,score FROM actor_preference WHERE tmdb_person_id IN (91001,91002) ORDER BY tmdb_person_id")
            .query { r, _ -> r.getLong(1) to r.getInt(2) }.list()
        assertThat(rows).containsExactly(91001L to 10, 91002L to 5)
        assertThatThrownBy { actorStore.importPreferences(linkedMapOf(91003L to 5, 91004L to 11)) }.isInstanceOf(RuntimeException::class.java)
        assertThat(jdbc.sql("SELECT count(*) FROM actor_preference WHERE tmdb_person_id IN (91003,91004)").query(Long::class.java).single()).isZero()
        actorStore.removePreference(91001)
        assertThat(jdbc.sql("SELECT count(*) FROM actor_preference WHERE tmdb_person_id=91002").query(Long::class.java).single()).isEqualTo(1)
    }

    @Test
    fun `zz fresh snapshots replace cast atomically and overrides do not fabricate membership`() {
        migrateActorSchema()
        actorCandidate("movie", 92001); actorCandidate("tv", 92001)
        actorStore.importPreferences(mapOf(92011L to 10, 92012L to 0, 92013L to 5))
        actorStore.setRole("movie", 92001, 92011, "supporting")
        actorStore.setRole("movie", 92001, 92013, "major")
        actorStore.saveCast(TmdbMedia.MOVIE, 92001, listOf(TmdbCastMember(92011, 0), TmdbCastMember(92012, 4)), actorNow)
        actorStore.saveCast(TmdbMedia.TV, 92001, emptyList(), actorNow)
        val evidence = actorStore.evidence(actorNow)
        assertThat(evidence["movie" to 92001L]!!.fresh).isTrue()
        assertThat(evidence["movie" to 92001L]!!.actors).containsExactlyInAnyOrder(
            ActorRoleEvidence(92011, 10, ActorRoleImportance.SUPPORTING, true),
            ActorRoleEvidence(92012, 0, ActorRoleImportance.SUPPORTING, false),
        )
        assertThat(evidence["tv" to 92001L]).isEqualTo(ActorCastEvidence(true, emptyList()))
        assertThat(actorStore.evidence(actorNow.plusSeconds(7 * 86400))["movie" to 92001L]!!.fresh).isTrue()
        assertThat(actorStore.evidence(actorNow.plusSeconds(7 * 86400 + 1))["movie" to 92001L]).isEqualTo(ActorCastEvidence(false, emptyList()))
        assertThat(actorStore.evidence(actorNow.minusSeconds(1))["movie" to 92001L]).isEqualTo(ActorCastEvidence(false, emptyList()))
        jdbc.sql("UPDATE tmdb_cast_snapshot SET cast_count = 3 WHERE media_type = 'movie' AND tmdb_id = 92001").update()
        assertThat(actorStore.evidence(actorNow)["movie" to 92001L]).isEqualTo(ActorCastEvidence(false, emptyList()))
        jdbc.sql("UPDATE tmdb_cast_snapshot SET cast_count = 2 WHERE media_type = 'movie' AND tmdb_id = 92001").update()

        assertThatThrownBy { transactions.executeWithoutResult {
            actorStore.saveCast(TmdbMedia.MOVIE, 92001, listOf(TmdbCastMember(92013, 1)), actorNow.plusSeconds(1))
            throw IllegalStateException("synthetic rollback")
        } }.isInstanceOf(IllegalStateException::class.java)
        assertThat(actorStore.evidence(actorNow)["movie" to 92001L]!!.actors).containsExactlyInAnyOrderElementsOf(evidence["movie" to 92001L]!!.actors)
        actorStore.saveCast(TmdbMedia.MOVIE, 92001, listOf(TmdbCastMember(92013, 1)), actorNow)
        assertThat(actorStore.evidence(actorNow)["movie" to 92001L]).isEqualTo(ActorCastEvidence(true,
            listOf(ActorRoleEvidence(92013, 5, ActorRoleImportance.MAJOR, true))))
        actorStore.setRole("movie", 92001, 92013, null)
        assertThat(actorStore.evidence(actorNow)["movie" to 92001L]!!.actors.single().overridden).isFalse()
    }

    @Test
    fun `zz opt in preview reads actor evidence without changing default or database`() {
        migrateActorSchema()
        val date = LocalDate.of(2041, 1, 1)
        actorCandidate("movie", 93001, date)
        actorStore.importPreferences(mapOf(93011L to 10))
        actorStore.saveCast(TmdbMedia.MOVIE, 93001, listOf(TmdbCastMember(93011, 0)), Instant.now())
        val repo = context.getBean(RecommendationRepository::class.java)
        val before = jdbc.sql("SELECT count(*) FROM tmdb_cast_member").query(Long::class.java).single()
        assertThat(repo.preview(date, date)).isEmpty()
        val first = repo.preview(date, date, actors = true)
        assertThat(first).hasSize(1)
        assertThat(first.single().actorCast!!.actors.single().personId).isEqualTo(93011)
        assertThat(repo.preview(date, date, actors = true)).isEqualTo(first)
        assertThat(jdbc.sql("SELECT count(*) FROM tmdb_cast_member").query(Long::class.java).single()).isEqualTo(before)
    }

    private fun lineFeedbackRepository() = LineFeedbackRepository(jdbc, context.getBean(SqlQueryCatalog::class.java), context.getBean(PlatformTransactionManager::class.java))

    private fun feedbackState(tmdbId: Long): List<Pair<String?, Boolean>> = jdbc.sql("""
        SELECT interest_action, watched FROM user_title_feedback WHERE media_type = 'tv' AND tmdb_id = :tmdb
    """.trimIndent()).param("tmdb", tmdbId)
        .query { row, _ -> row.getString("interest_action") to row.getBoolean("watched") }.list()

    private fun notificationItem(tmdbId: Long, media: String = "tv", existingCandidate: Boolean = false): UUID {
        val delivery = UUID.randomUUID()
        val item = UUID.randomUUID()
        val timestamp = java.sql.Timestamp.from(now)
        if (!existingCandidate) jdbc.sql("""
            INSERT INTO tmdb_candidate(media_type, tmdb_id, title, link_status, first_seen_at, last_seen_at)
            VALUES (:media, :tmdb, 'Synthetic feedback title', 'not_checked', :time, :time)
        """.trimIndent()).param("media", media).param("tmdb", tmdbId).param("time", timestamp).update()
        jdbc.sql("""
            INSERT INTO notification_delivery(id, retry_key, recipient_id, payload, status, created_at)
            VALUES (:id, :retry, :recipient, '[{"type":"text","text":"Synthetic delivery"}]', 'accepted', :time)
        """.trimIndent()).param("id", delivery).param("retry", UUID.randomUUID())
            .param("recipient", "U" + "1".repeat(32)).param("time", timestamp).update()
        jdbc.sql("""
            INSERT INTO notification_item(id, delivery_id, media_type, tmdb_id, title, position)
            VALUES (:id, :delivery, :media, :tmdb, 'Synthetic feedback title', 1)
        """.trimIndent()).param("id", item).param("delivery", delivery).param("media", media).param("tmdb", tmdbId).update()
        return item
    }

    private fun fixtureCsv(contents: String): Path = fixtureDirectory.resolve("${UUID.randomUUID()}.csv")
        .also { Files.writeString(it, contents) }

    private fun ratingCsv(id: String, rating: Int, date: String): Path =
        fixtureCsv("$importHeader\n$id,$rating,$date,Synthetic,Movie,2000\n")

    private val importHeader = "Const,Your Rating,Date Rated,Title,Title Type,Year"

    private fun startContext(flywayTarget: String? = null): ConfigurableApplicationContext {
        // Do not let ambient SPRING_DATASOURCE_*, SPRING_FLYWAY_* or spring.config.*
        // redirect integration writes away from the explicitly authorized test target.
        val environment = StandardEnvironment().apply {
            propertySources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)
            propertySources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME)
            val properties = if (flywayTarget == null) settings else settings + ("spring.flyway.target" to flywayTarget)
            propertySources.addFirst(MapPropertySource("authorized-postgres-test-target", properties))
        }
        return SpringApplicationBuilder(MovieTvAgentApplication::class.java)
            .environment(environment).web(WebApplicationType.NONE).profiles("postgres").run()
    }

    private fun title() = CatalogTitle(UUID.randomUUID(), "Synthetic title", TitleKind.UNKNOWN, null, now, now)

    private fun imdbId() = "tt" + UUID.randomUUID().toString().filter { it.isDigit() }.take(10).padEnd(10, '0')

    private fun batch(): ImdbImportBatch {
        val digest = MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        return ImdbImportBatch(UUID.randomUUID(), digest, now, ImportCounts(1, 1, 0, 0, 0))
    }
}
