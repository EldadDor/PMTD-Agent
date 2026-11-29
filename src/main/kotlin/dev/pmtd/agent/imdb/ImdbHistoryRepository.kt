package dev.pmtd.agent.imdb

import java.sql.Types
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import dev.pmtd.agent.persistence.SqlQueryCatalog

/** Primitives participate in the caller's transaction; they do not implement a CSV import. */
@Repository
@Profile("postgres")
class ImdbHistoryRepository(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog) {
    fun lockImport() {
        jdbc.sql(queries.getByQueryId("imdb.lockImport")).query { _, _ -> true }.single()
    }
    /** The caller must skip all further writes when a digest was already committed. */
    fun tryCreateBatch(batch: ImdbImportBatch): Boolean = jdbc.sql(
        queries.getByQueryId("imdb.createBatch"),
    ).param("id", batch.id).param("digest", batch.contentSha256)
        .param("importedAt", batch.importedAt.atOffset(ZoneOffset.UTC))
        .param("total", batch.counts.total).param("inserted", batch.counts.inserted)
        .param("updated", batch.counts.updated).param("unchanged", batch.counts.unchanged)
        .param("invalid", batch.counts.invalid).update() == 1

    fun findBatch(contentSha256: String): ImdbImportBatch? = jdbc.sql(
        queries.getByQueryId("imdb.findBatch"),
    ).param("digest", contentSha256).query { row, _ ->
        ImdbImportBatch(
            row.getObject("id", UUID::class.java), row.getString("content_sha256"),
            row.getObject("imported_at", OffsetDateTime::class.java).toInstant(),
            ImportCounts(
                row.getInt("total_rows"), row.getInt("inserted_rows"), row.getInt("updated_rows"),
                row.getInt("unchanged_rows"), row.getInt("invalid_rows"),
            ),
        )
    }.optional().orElse(null)

    /** Apply an explicit rating decision, retaining the original import provenance. */
    fun saveRating(write: RatingWrite) {
        jdbc.sql(
            queries.getByQueryId("imdb.saveRating"),
        ).param("imdbId", write.imdbId).param("rating", write.rating)
            .param("ratedOn", write.ratedOn, Types.DATE).param("importId", write.importId)
            .param("sourceRow", write.sourceRow).param("updatedAt", write.updatedAt.atOffset(ZoneOffset.UTC))
            .update()
    }

    fun ratingDistribution(): Map<Int, Long> = jdbc.sql(
        queries.getByQueryId("imdb.ratingDistribution"),
    ).query { row, _ -> row.getInt("rating") to row.getLong("rating_count") }
        .list().toMap()

    fun findRating(imdbId: String): ImportedRating? = jdbc.sql(queries.getByQueryId("imdb.findRating"))
        .param("imdbId", imdbId).query { row, _ ->
            ImportedRating(
                row.getString("imdb_id"), row.getInt("rating"), row.getObject("rated_on", LocalDate::class.java),
                row.getObject("first_import_id", UUID::class.java), row.getObject("last_import_id", UUID::class.java),
                row.getInt("last_source_row"), row.getObject("updated_at", OffsetDateTime::class.java).toInstant(),
            )
        }.optional().orElse(null)
}
