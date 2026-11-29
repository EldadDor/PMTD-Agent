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
class TvmazeScheduleImport(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog, private val transaction: TransactionTemplate) {
    fun save(country: String, date: LocalDate, episodes: List<Episode>, started: Instant = Instant.now()): Int {
        require(country.matches(Regex("[A-Z]{2}"))) { "Invalid country" }
        val validated = episodes.map { episode ->
            require(episode.episodeId > 0 && episode.showId > 0) { "Invalid source ID" }
            episode to episode.airDate?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
        }
        require(episodes.map { it.episodeId }.toSet().size == episodes.size) { "Duplicate episode ID" }
        transaction.executeWithoutResult {
            jdbc.sql(queries.getByQueryId("tvmazeScheduleImport.save1"))
                .param("country", country).query { _, _ -> true }.single()
            val now = Instant.now().atOffset(ZoneOffset.UTC)
            for ((episode, airDate) in validated) {
                jdbc.sql(queries.getByQueryId("tvmazeScheduleImport.save2")).param("country", country).param("episodeId", episode.episodeId)
                    .param("showId", episode.showId).param("showName", episode.show, Types.VARCHAR)
                    .param("episodeName", episode.episode, Types.VARCHAR).param("airDate", airDate, Types.DATE)
                    .param("sourceUrl", episode.sourceUrl, Types.VARCHAR).param("now", now).update()
            }
            jdbc.sql(queries.getByQueryId("tvmazeScheduleImport.save3")).param("country", country).param("date", date).param("now", now).update()
            insertAttempt(country, date, started, "complete", null)
        }
        return validated.size
    }

    fun recordFailure(country: String, date: LocalDate, started: Instant, category: String) {
        require(country.matches(Regex("[A-Z]{2}"))) { "Invalid country" }
        require(category in setOf("request", "invalid_response", "persistence")) { "Invalid failure category" }
        transaction.executeWithoutResult { insertAttempt(country, date, started, "failed", category) }
    }

    private fun insertAttempt(country: String, date: LocalDate, started: Instant, outcome: String, category: String?) {
        val completed = Instant.now().coerceAtLeast(started)
        jdbc.sql(queries.getByQueryId("tvmazeScheduleImport.insertAttempt1")).param("id", UUID.randomUUID()).param("country", country).param("date", date)
            .param("started", started.atOffset(ZoneOffset.UTC)).param("completed", completed.atOffset(ZoneOffset.UTC))
            .param("outcome", outcome).param("category", category, Types.VARCHAR).update()
    }
}
