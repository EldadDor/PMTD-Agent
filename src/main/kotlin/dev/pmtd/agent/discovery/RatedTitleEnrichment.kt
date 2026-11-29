package dev.pmtd.agent.discovery

import dev.pmtd.agent.persistence.SqlQueryCatalog
import dev.pmtd.agent.catalog.CatalogRepository
import dev.pmtd.agent.catalog.ExternalIdNamespace
import dev.pmtd.agent.catalog.ExternalTitleId
import java.sql.Types
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

internal data class RatedTitle(val titleId: UUID, val imdbId: String, val media: TmdbMedia)

@Service
@Profile("postgres")
internal class RatedTitleEnrichment(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog, private val tx: TransactionTemplate,
                                    private val catalog: CatalogRepository) {
    fun pending(limit: Int, retry: Boolean): List<RatedTitle> {
        require(limit in 1..20) { "Limit must be between 1 and 20" }
        return jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.pending1")).param("retry", retry).param("limit", limit).query { row, _ ->
            RatedTitle(row.getObject("id", UUID::class.java), row.getString("external_id"),
                if (row.getString("kind") == "movie") TmdbMedia.MOVIE else TmdbMedia.TV)
        }.list()
    }

    fun record(item: RatedTitle, lookup: RatedLookup, retry: Boolean): String {
        return checkNotNull(tx.execute {
            jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record1")).query { _, _ -> true }.single()
            val title = jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record2")).param("id", item.titleId)
                .query(String::class.java).optional().orElse(null)
            val current = catalog.findByExternalId(ExternalTitleId(ExternalIdNamespace.IMDB_TITLE, item.imdbId))
            val previous = jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record3"))
                .param("id", item.titleId).query(String::class.java).optional().orElse(null)
            if (previous == "matched" || previous != null && !retry) return@execute "skipped"
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val metadata = lookup as? RatedLookup.Matched
            val target = metadata?.let { catalog.findByExternalId(ExternalTitleId(item.media.namespace, it.tmdbId.toString())) }
            val claimed = metadata?.let {
                jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record4"))
                    .param("media", item.media.resource).param("id", it.tmdbId).query(UUID::class.java).optional().orElse(null)
            }
            val discoveredOwner = metadata?.let {
                jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record5"))
                    .param("media", item.media.resource).param("id", it.tmdbId).query(UUID::class.java).optional().orElse(null)
            }
            val existingId = catalog.findExternalId(item.titleId, item.media.namespace)
            val conflict = title != item.media.kind.databaseValue || current?.id != item.titleId ||
                lookup is RatedLookup.Conflict || target != null && target.id != item.titleId ||
                claimed != null && claimed != item.titleId || discoveredOwner != null && discoveredOwner != item.titleId ||
                metadata != null && existingId != null && existingId != metadata.tmdbId.toString()
            val outcome = when {
                conflict -> "conflict"
                metadata == null -> "unmatched"
                else -> "matched"
            }
            if (outcome == "matched") {
                val match = checkNotNull(metadata)
                jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record6")).param("title", item.titleId).param("media", item.media.resource).param("id", match.tmdbId)
                    .param("genres", match.genres.joinToString(",", "{", "}"))
                    .param("language", match.language, Types.VARCHAR)
                    .param("countries", match.countries.joinToString(",", "{", "}"))
                    .param("now", now).update()
            }
            jdbc.sql(queries.getByQueryId("ratedTitleEnrichment.record7")).param("title", item.titleId).param("outcome", outcome).param("now", now).update()
            outcome
        })
    }
}
