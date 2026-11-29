package dev.pmtd.agent.catalog

import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.springframework.context.annotation.Profile
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import dev.pmtd.agent.persistence.SqlQueryCatalog

class CatalogIdentityConflictException : RuntimeException("Conflicting trusted catalog identity")

@Repository
@Profile("postgres")
class CatalogRepository(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog) {
    /** Updates only an explicitly identified title; never matches titles by name. */
    fun save(title: CatalogTitle) {
        jdbc.sql(
            queries.getByQueryId("catalog.save"),
        ).param("id", title.id)
            .param("displayTitle", title.displayTitle)
            .param("kind", title.kind.databaseValue)
            .param("releaseYear", title.releaseYear, Types.INTEGER)
            .param("createdAt", title.createdAt.atOffset(ZoneOffset.UTC))
            .param("updatedAt", title.updatedAt.atOffset(ZoneOffset.UTC))
            .update()
    }

    fun findById(id: UUID): CatalogTitle? = jdbc.sql(queries.getByQueryId("catalog.findById"))
        .param("id", id).query { row, _ -> mapTitle(row) }.optional().orElse(null)

    fun findByExternalId(externalId: ExternalTitleId): CatalogTitle? = jdbc.sql(
        queries.getByQueryId("catalog.findByExternalId"),
    ).param("namespace", externalId.namespace.databaseValue).param("externalId", externalId.value)
        .query { row, _ -> mapTitle(row) }.optional().orElse(null)

    fun findExternalId(titleId: UUID, namespace: ExternalIdNamespace): String? = jdbc.sql(
        queries.getByQueryId("catalog.findExternalId"),
    ).param("id", titleId).param("namespace", namespace.databaseValue)
        .query(String::class.java).optional().orElse(null)

    /** A known source ID can refresh its observation, but cannot move to another title. */
    fun attachExternalId(titleId: UUID, externalId: ExternalTitleId, observedFrom: String, observedAt: Instant) {
        require(observedFrom.isNotBlank()) { "Observation provenance must not be blank" }
        val updated = try {
            jdbc.sql(
                queries.getByQueryId("catalog.attachExternalId"),
            ).param("namespace", externalId.namespace.databaseValue).param("externalId", externalId.value)
                .param("titleId", titleId).param("observedFrom", observedFrom)
                .param("observedAt", observedAt.atOffset(ZoneOffset.UTC)).update()
        } catch (_: DuplicateKeyException) {
            // Do not include private metadata or driver messages in the domain error.
            throw CatalogIdentityConflictException()
        }
        if (updated == 0) throw CatalogIdentityConflictException()
    }

    private fun mapTitle(row: ResultSet): CatalogTitle {
        val year = row.getInt("release_year").let { if (row.wasNull()) null else it }
        return CatalogTitle(
            row.getObject("id", UUID::class.java), row.getString("display_title"),
            TitleKind.fromDatabase(row.getString("kind")), year,
            row.getObject("created_at", OffsetDateTime::class.java).toInstant(),
            row.getObject("updated_at", OffsetDateTime::class.java).toInstant(),
        )
    }
}
