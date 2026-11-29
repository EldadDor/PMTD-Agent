package dev.pmtd.agent.discovery

import dev.pmtd.agent.persistence.SqlQueryCatalog
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

@Service
@Profile("postgres")
internal class TmdbResumeStore(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog, private val tx: TransactionTemplate, private val importer: TmdbImport) {
    private fun lock() { jdbc.sql(queries.getByQueryId("tmdbResumeStore.lock1")).query { _, _ -> true }.single() }
    fun createJob(from: LocalDate, to: LocalDate): UUID {
        validateTmdbWindow(from, to)
        val job = UUID.randomUUID()
        tx.executeWithoutResult {
            lock()
            jdbc.sql(queries.getByQueryId("tmdbResumeStore.createJob1"))
                .param("id", job).param("from", from).param("to", to).param("now", Instant.now().atOffset(ZoneOffset.UTC)).update()
            for (media in TmdbMedia.entries) insertUnit(job, media, from, to, null)
        }
        return job
    }
    private fun insertUnit(job: UUID, media: TmdbMedia, from: LocalDate, to: LocalDate, parent: UUID?) {
        jdbc.sql(queries.getByQueryId("tmdbResumeStore.insertUnit1"))
            .param("id", UUID.randomUUID()).param("job", job).param("media", media.resource).param("from", from).param("to", to)
            .param("parent", parent, Types.OTHER).update()
    }
    fun units(job: UUID): List<DiscoveryUnitSnapshot> = jdbc.sql(queries.getByQueryId("tmdbResumeStore.units1"))
        .param("job", job).query { r, _ -> DiscoveryUnitSnapshot(r.getObject("id", UUID::class.java), r.getObject("parent_id", UUID::class.java),
            TmdbMedia.entries.single { it.resource == r.getString("media_type") }, r.getObject("date_from", LocalDate::class.java),
            r.getObject("date_to", LocalDate::class.java), DiscoveryUnitState.valueOf(r.getString("state").uppercase()),
            r.getObject("last_attempt_at", java.time.OffsetDateTime::class.java)?.toInstant()) }.list()
    fun bounds(job: UUID): Pair<LocalDate, LocalDate> = jdbc.sql(queries.getByQueryId("tmdbResumeStore.bounds1"))
        .param("job", job).query { r, _ -> r.getObject("date_from", LocalDate::class.java) to r.getObject("date_to", LocalDate::class.java) }
        .optional().orElseThrow { IllegalArgumentException("Unknown discovery job") }

    fun saveResult(unit: DiscoveryUnitSnapshot, started: Instant, result: TmdbResults): Boolean = tx.execute {
        lock()
        val row = current(unit.id) ?: return@execute false
        if (row != unit || unit.state !in setOf(DiscoveryUnitState.PENDING, DiscoveryUnitState.FAILED, DiscoveryUnitState.CAPPED)) return@execute false
        require(result.pagesFetched in 1..2 && result.candidates.all { it.media == unit.media })
        val job = jdbc.sql(queries.getByQueryId("tmdbResumeStore.saveResult1")).param("id", unit.id).query(UUID::class.java).single()
        importer.saveObservations(result.candidates.map { TmdbObservation(it, false, null) })
        enqueueUnchecked()
        val split = if (result.morePages) splitDiscoveryWindow(unit.from, unit.to) else null
        val outcome = if (!result.morePages) "complete" else if (split != null) "split" else "capped"
        if (split != null) {
            insertUnit(job, unit.media, split.first.start, split.first.endInclusive, unit.id)
            insertUnit(job, unit.media, split.second.start, split.second.endInclusive, unit.id)
        }
        insertAttempt(unit.id, started, outcome, result.pagesFetched, result.candidates.size, null)
        updateUnit(unit.id, outcome, null)
        true
    } ?: false

    fun recordFailure(unit: DiscoveryUnitSnapshot, started: Instant, category: String): Boolean = tx.execute {
        require(category in setOf("request", "invalid_response", "budget", "persistence"))
        lock()
        if (current(unit.id) != unit || unit.state !in setOf(DiscoveryUnitState.PENDING, DiscoveryUnitState.FAILED, DiscoveryUnitState.CAPPED)) return@execute false
        insertAttempt(unit.id, started, "failed", null, null, category)
        updateUnit(unit.id, if (unit.state == DiscoveryUnitState.CAPPED) "capped" else "failed", category)
        true
    } ?: false
    private fun current(id: UUID): DiscoveryUnitSnapshot? = jdbc.sql(queries.getByQueryId("tmdbResumeStore.current1"))
        .param("id", id).query { r, _ -> DiscoveryUnitSnapshot(r.getObject("id", UUID::class.java), r.getObject("parent_id", UUID::class.java),
            TmdbMedia.entries.single { it.resource == r.getString("media_type") }, r.getObject("date_from", LocalDate::class.java),
            r.getObject("date_to", LocalDate::class.java), DiscoveryUnitState.valueOf(r.getString("state").uppercase()),
            r.getObject("last_attempt_at", java.time.OffsetDateTime::class.java)?.toInstant()) }.optional().orElse(null)
    private fun insertAttempt(id: UUID, started: Instant, outcome: String, pages: Int?, count: Int?, category: String?) {
        jdbc.sql(queries.getByQueryId("tmdbResumeStore.insertAttempt1"))
            .param("id", UUID.randomUUID()).param("unit", id).param("start", started.atOffset(ZoneOffset.UTC))
            .param("end", Instant.now().coerceAtLeast(started).atOffset(ZoneOffset.UTC)).param("outcome", outcome)
            .param("pages", pages, Types.INTEGER).param("count", count, Types.INTEGER).param("category", category, Types.VARCHAR).update()
    }
    private fun updateUnit(id: UUID, state: String, category: String?) {
        jdbc.sql(queries.getByQueryId("tmdbResumeStore.updateUnit1"))
            .param("id", id).param("state", state).param("now", Instant.now().atOffset(ZoneOffset.UTC)).param("category", category, Types.VARCHAR).update()
    }
    private fun enqueueUnchecked(): Int = jdbc.sql(queries.getByQueryId("tmdbResumeStore.enqueueUnchecked1")).update()
    fun reconcileIdentity(): Int = tx.execute { lock(); enqueueUnchecked() } ?: 0
    fun identityCounts(): Map<String, Long> = jdbc.sql(queries.getByQueryId("tmdbResumeStore.identityCounts1"))
        .query { r, _ -> r.getString("state") to r.getLong("n") }.list().toMap()
    fun identityOutcomes(): Map<String, Long> = jdbc.sql(queries.getByQueryId("tmdbResumeStore.identityOutcomes1"))
        .query { r, _ -> r.getString("link_status") to r.getLong("n") }.list().toMap()
    fun identityPending(limit: Int, media: TmdbMedia? = null): List<TmdbCandidate> {
        require(limit in 1..20)
        val queryId = if (media == null) "tmdbResumeStore.identityPendingAll" else "tmdbResumeStore.identityPendingMedia"
        val query = jdbc.sql(queries.getByQueryId(queryId)).param("limit", limit)
        if (media != null) query.param("media", media.resource)
        return query.query { r, _ -> candidate(r) }.list()
    }
    private fun candidate(r: java.sql.ResultSet): TmdbCandidate = TmdbCandidate(
        TmdbMedia.entries.single { it.resource == r.getString("media_type") }, r.getLong("tmdb_id"), r.getString("title"),
        r.getObject("primary_date", LocalDate::class.java), r.getString("original_language"),
        (r.getArray("genre_ids").array as Array<*>).map { (it as Number).toLong() },
        (r.getArray("origin_countries").array as Array<*>).map { it.toString() })
    fun identityVersion(item: TmdbCandidate): Int = jdbc.sql(queries.getByQueryId("tmdbResumeStore.identityVersion1"))
        .param("media", item.media.resource).param("id", item.id).query(Int::class.java).single()
    fun recordIdentity(item: TmdbCandidate, imdbId: String?, expectedVersion: Int? = null): Boolean =
        recordIdentityOutcome(item, imdbId, expectedVersion) != null
    fun recordIdentityOutcome(item: TmdbCandidate, imdbId: String?, expectedVersion: Int? = null): String? = tx.execute {
        lock()
        val state = workState(item) ?: return@execute null
        if (state.first !in setOf("pending", "failed") || expectedVersion != null && state.second != expectedVersion) return@execute null
        val latest = jdbc.sql(queries.getByQueryId("tmdbResumeStore.recordIdentityOutcome1"))
            .param("media", item.media.resource).param("id", item.id).query { r, _ -> candidate(r) }.single()
        val conflicts = importer.saveObservations(listOf(TmdbObservation(latest, true, imdbId)))
        updateWork(item, "done")
        if (conflicts > 0) "conflict" else jdbc.sql(queries.getByQueryId("tmdbResumeStore.recordIdentityOutcome2"))
            .param("media", item.media.resource).param("id", item.id).query(String::class.java).single()
    }
    fun recordIdentityFailure(item: TmdbCandidate, expectedVersion: Int? = null): Boolean = tx.execute {
        lock()
        val state = workState(item) ?: return@execute false
        if (state.first !in setOf("pending", "failed") || expectedVersion != null && state.second != expectedVersion) return@execute false
        updateWork(item, "failed")
        true
    } ?: false
    private fun workState(item: TmdbCandidate): Pair<String, Int>? = jdbc.sql(queries.getByQueryId("tmdbResumeStore.workState1"))
        .param("media", item.media.resource).param("id", item.id).query { r, _ -> r.getString("state") to r.getInt("attempt_count") }.optional().orElse(null)
    private fun updateWork(item: TmdbCandidate, state: String) {
        jdbc.sql(queries.getByQueryId("tmdbResumeStore.updateWork1"))
            .param("state", state).param("now", Instant.now().atOffset(ZoneOffset.UTC)).param("media", item.media.resource).param("id", item.id).update()
    }
}
