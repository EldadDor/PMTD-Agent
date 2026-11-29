package dev.pmtd.agent.notification

import dev.pmtd.agent.persistence.SqlQueryCatalog
import dev.pmtd.agent.recommendation.ScoredRecommendation
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Service

@Service
@Profile("postgres")
internal class LineDelivery(private val jdbc: JdbcClient, private val queries: SqlQueryCatalog, manager: PlatformTransactionManager) {
    private val tx = TransactionTemplate(manager)
    private val mapper = JsonMapper.builder().build()

    fun prepare(recipient: String, candidates: List<ScoredRecommendation>): Pair<UUID, String> {
        require(candidates.isNotEmpty() && candidates.size <= 5) { "Choose one to five recommendations" }
        val id = UUID.randomUUID()
        val items = candidates.map { UUID.randomUUID() to it.candidate }
        val bubbles = items.map { (itemId, item) ->
            val buttons = listOf(
                Triple("Interested", "interested", "#15803D"),
                Triple("Not interested", "not_interested", "#B91C1C"),
                Triple("Watched", "watched", "#1D4ED8"),
            )
            mapOf(
                "type" to "bubble",
                "body" to mapOf("type" to "box", "layout" to "vertical", "contents" to listOf(
                    mapOf("type" to "text", "text" to item.title, "wrap" to true, "weight" to "bold"),
                    mapOf("type" to "text", "text" to if (item.media == "movie") "Movie" else "TV series", "wrap" to true),
                )),
                "footer" to mapOf("type" to "box", "layout" to "vertical", "contents" to buttons.map { (label, action, color) ->
                    mapOf(
                        "type" to "button", "style" to "primary", "color" to color,
                        "action" to mapOf("type" to "postback", "label" to label, "data" to "item=$itemId&action=$action"),
                    )
                } + mapOf("type" to "button", "action" to mapOf(
                    "type" to "uri", "label" to "Details",
                    "uri" to "https://www.themoviedb.org/${item.media}/${item.tmdbId}",
                ))),
            )
        }
        val payload = mapper.writeValueAsString(listOf(mapOf(
            "type" to "flex", "altText" to "PMTD-Agent recommendations",
            "contents" to mapOf("type" to "carousel", "contents" to bubbles),
        )))
        tx.executeWithoutResult {
            jdbc.sql(queries.getByQueryId("lineDelivery.prepare1")).param("id", id).param("key", UUID.randomUUID()).param("recipient", recipient)
                .param("payload", payload).param("created", Timestamp.from(Instant.now())).update()
            items.forEachIndexed { index, (itemId, item) ->
                jdbc.sql(queries.getByQueryId("lineDelivery.prepare2")).param("id", itemId).param("delivery", id).param("media", item.media)
                    .param("tmdb", item.tmdbId).param("title", item.title).param("position", index + 1).update()
            }
        }
        return id to payload
    }

    fun send(id: UUID, recipient: String, gateway: LineGateway): LinePushResult {
        val claim = tx.execute {
            jdbc.sql(queries.getByQueryId("lineDelivery.send1")).param("id", id).param("recipient", recipient)
                .param("now", Timestamp.from(Instant.now()))
                .param("retry_after", Timestamp.from(Instant.now().minusSeconds(23 * 60 * 60)))
                .query { row, _ -> row.getObject("retry_key", UUID::class.java) to row.getString("payload") }
                .optional().orElseThrow { IllegalStateException("Delivery is not available for sending") }
        } ?: error("Unable to claim delivery")
        val outcome = gateway.push(claim.second, claim.first)
        tx.executeWithoutResult {
            jdbc.sql(queries.getByQueryId("lineDelivery.send2")).param("id", id).param("status", outcome.name.lowercase())
                .param("accepted", if (outcome == LinePushResult.ACCEPTED) Timestamp.from(Instant.now()) else null)
                .update()
        }
        return outcome
    }
}
