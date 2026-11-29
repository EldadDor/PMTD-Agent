package dev.pmtd.agent.discovery

import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import dev.pmtd.agent.persistence.SqlQueryCatalog
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

@Component
@Profile("postgres")
internal class ResumeLock(private val dataSource: DataSource, private val queries: SqlQueryCatalog) {
    fun <T> withLock(action: (java.sql.Connection) -> T): T {
        dataSource.connection.use { connection ->
            val acquired = connection.prepareStatement(queries.getByQueryId("resumeLock.acquire")).use { s ->
                s.executeQuery().use { r -> r.next() && r.getBoolean(1) }
            }
            check(acquired) { "Another discovery resume or identity command is running" }
            try { return action(connection) } finally {
                try {
                    connection.prepareStatement(queries.getByQueryId("resumeLock.release")).use { it.execute() }
                } catch (_: Exception) {
                    try { connection.abort { it.run() } } catch (_: Exception) { }
                }
            }
        }
    }
}

internal fun runResumeJob(store: TmdbResumeStore, source: TmdbDiscovery, resumeLock: ResumeLock,
                          existing: UUID?, from: java.time.LocalDate?, to: java.time.LocalDate?, retryCapped: Boolean) {
    resumeLock.withLock { lockConnection ->
        val job = existing ?: store.createJob(requireNotNull(from), requireNotNull(to))
        val (first, last) = store.bounds(job)
        println("Discovery job: $job ($first to $last)")
        val attempted = mutableSetOf<UUID>()
        while (true) {
            if (!source.hasRequestBudget()) break
            val units = store.units(job)
            discoveryCoverageComplete(first, last, units)
            val next = units.firstOrNull { it.id !in attempted && (it.state == DiscoveryUnitState.PENDING ||
                it.state == DiscoveryUnitState.FAILED || retryCapped && it.state == DiscoveryUnitState.CAPPED) } ?: break
            attempted.add(next.id)
            val started = Instant.now()
            val result = try { source.discover(next.media, next.from, next.to) } catch (e: Exception) {
                check(lockConnection.isValid(2)) { "Discovery lock connection lost" }
                val category = when {
                    e is IllegalArgumentException || e is tools.jackson.core.JacksonException -> "invalid_response"
                    e.message == "TMDB request budget exhausted" || e.message == "TMDB preview time limit reached" -> "budget"
                    else -> "request"
                }
                try { check(store.recordFailure(next, started, category)) { "Discovery unit changed concurrently" } }
                catch (_: Exception) { throw IllegalStateException("Discovery failed and its failure could not be recorded.") }
                break
            }
            check(lockConnection.isValid(2)) { "Discovery lock connection lost" }
            val saved = try { store.saveResult(next, started, result) } catch (_: Exception) {
                try { store.recordFailure(next, started, "persistence") }
                catch (_: Exception) { throw IllegalStateException("Discovery write failed and its failure could not be recorded.") }
                throw IllegalStateException("Discovery write failed; inspect the job before retrying.")
            }
            check(saved) { "Discovery unit changed concurrently" }
        }
        val units = store.units(job)
        val complete = discoveryCoverageComplete(first, last, units)
        val counts = units.filter { it.state != DiscoveryUnitState.SPLIT }.groupingBy { it.state }.eachCount()
        println("Discovery leaves: $counts; identity work: ${store.identityCounts()}")
        check(complete) { "Discovery remains incomplete; resume job $job" }
        println("Discovery observed without a page cap; identity checks are separate.")
    }
}

internal fun runIdentityBatch(store: TmdbResumeStore, source: TmdbDiscovery, resumeLock: ResumeLock, limit: Int, media: TmdbMedia? = null) {
    resumeLock.withLock { lockConnection ->
        store.reconcileIdentity()
        var done = 0
        var failed = 0
        var budgetStopped = false
        val outcomes = mutableMapOf<String, Int>()
        for (candidate in store.identityPending(limit, media)) {
            if (!source.hasRequestBudget()) { budgetStopped = true; break }
            val version = store.identityVersion(candidate)
            val imdb = try { source.imdbId(candidate) } catch (_: Exception) {
                check(lockConnection.isValid(2)) { "Discovery lock connection lost" }
                check(store.recordIdentityFailure(candidate, version)) { "Identity work changed concurrently" }
                failed++
                break
            }
            check(lockConnection.isValid(2)) { "Discovery lock connection lost" }
            val outcome = store.recordIdentityOutcome(candidate, imdb, version) ?: error("Identity work changed concurrently")
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
            done++
        }
        println("Identity checks completed: $done; failed: $failed; outcomes this run: $outcomes; work: ${store.identityCounts()}")
        check(failed == 0) { "Identity processing stopped after a failed request" }
        check(!budgetStopped) { "Identity processing stopped at its budget; remaining work is pending" }
    }
}
