package dev.pmtd.agent.recommendation

import dev.pmtd.agent.discovery.validateTmdbWindow
import dev.pmtd.agent.persistence.SqlQueryCatalog
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

@Service
@Profile("postgres")
internal class RecommendationRepository(private val jdbc: JdbcClient, transactionManager: PlatformTransactionManager, private val actorStore: ActorDataStore, private val queries: SqlQueryCatalog) {
    private val snapshot = TransactionTemplate(transactionManager).apply {
        isReadOnly = true
        isolationLevel = TransactionDefinition.ISOLATION_REPEATABLE_READ
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    fun preview(from: LocalDate, to: LocalDate, limit: Int? = null, actors: Boolean = false): List<ScoredRecommendation> {
        validateTmdbWindow(from, to)
        require(limit == null || limit in 1..10) { "Recommendation limit must be between 1 and 10" }
        return checkNotNull(snapshot.execute {
            val history = jdbc.sql(queries.getByQueryId("recommendation.history")).query { row, _ ->
                RatedEvidence(row.getObject("catalog_title_id", UUID::class.java), row.getString("media_type"),
                    row.getInt("rating"), row.longArray("genre_ids"))
            }.list()
            val candidates = jdbc.sql(queries.getByQueryId("recommendation.candidates")).param("from", from).param("to", to).query { row, _ ->
                RecommendationCandidate(row.getString("media_type"), row.getLong("tmdb_id"),
                    row.getString("title"), row.getObject("primary_date", LocalDate::class.java),
                    row.getString("original_language"), row.longArray("genre_ids"), row.stringArray("origin_countries"),
                    row.getString("imdb_id"))
            }.list()
            val feedbackVersion = jdbc.sql(queries.getByQueryId("recommendation.feedbackVersion")).query(Int::class.javaObjectType).single()
            val watchedQuery = when (feedbackVersion) {
                6 -> queries.getByQueryId("recommendation.watchedFeedback")
                5 -> queries.getByQueryId("recommendation.watchedState")
                else -> null
            }
            val watched = watchedQuery?.let { sql ->
                jdbc.sql(sql).query { row, _ -> row.getString("media_type") to row.getLong("tmdb_id") }.list().toSet()
            }.orEmpty()
            val eligible = candidates.filterNot { (it.media to it.tmdbId) in watched }
            val ranked = RecommendationScorer.rank(history, eligible, limit, includeBelowThreshold = actors)
            if (!actors) ranked else {
                val evidence = actorStore.evidence(java.time.Instant.now())
                ranked.map { it.copy(actorCast = evidence[it.candidate.media to it.candidate.tmdbId] ?: ActorCastEvidence(false, emptyList())) }
            }
        })
    }
}

private fun ResultSet.longArray(column: String): List<Long> =
    (getArray(column).array as Array<*>).map { (it as Number).toLong() }

private fun ResultSet.stringArray(column: String): List<String> =
    (getArray(column).array as Array<*>).map { it as String }
