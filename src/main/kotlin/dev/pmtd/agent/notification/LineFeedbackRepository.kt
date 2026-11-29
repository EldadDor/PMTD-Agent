package dev.pmtd.agent.notification

import dev.pmtd.agent.persistence.SqlQueryCatalog
import java.sql.Timestamp
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

internal class LineFeedbackRepository(jdbc: JdbcClient, private val queries: SqlQueryCatalog, transactionManager: PlatformTransactionManager) : LineFeedbackHandler {
    private val jdbc = jdbc
    private val transaction = TransactionTemplate(transactionManager)

    override fun accept(event: LinePostbackEvent) {
        transaction.executeWithoutResult {
            val inserted = jdbc.sql(queries.getByQueryId("lineFeedbackRepository.accept1")).param("event", event.id).param("received", Timestamp.from(Instant.now())).update()
            if (inserted == 0) return@executeWithoutResult
            val occurred = Timestamp.from(Instant.ofEpochMilli(event.timestamp))
            val saved = jdbc.sql(queries.getByQueryId("lineFeedbackRepository.accept2")).param("event", event.id).param("item", event.itemId)
                .param("action", event.action).param("occurred", occurred).update()
            if (saved == 0) return@executeWithoutResult
            val feedbackViewExists = jdbc.sql(queries.getByQueryId("lineFeedbackRepository.accept3"))
                .query(Boolean::class.java).single()
            if (!feedbackViewExists) {
                jdbc.sql(queries.getByQueryId("lineFeedbackRepository.accept4")).param("event", event.id).param("item", event.itemId)
                    .param("action", event.action).param("occurred", occurred).update()
            }
            jdbc.sql(queries.getByQueryId("lineFeedbackRepository.accept5"))
                .param("event", event.id).update()
        }
    }
}
