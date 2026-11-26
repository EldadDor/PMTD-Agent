package dev.pmtd.agent.discovery

import java.time.Instant
import java.time.LocalDate
import tools.jackson.core.JacksonException

internal fun importTvmazeSchedule(
    country: String,
    date: LocalDate,
    fetch: (String, LocalDate) -> List<Episode>,
    save: (String, LocalDate, List<Episode>, Instant) -> Int,
    recordFailure: (String, LocalDate, Instant, String) -> Unit,
): Int {
    val started = Instant.now()
    var stage = "request"
    return try {
        val episodes = fetch(country, date)
        stage = "persistence"
        save(country, date, episodes, started)
    } catch (e: Exception) {
        val category = when (e) {
            is IllegalArgumentException, is java.time.DateTimeException, is JacksonException -> "invalid_response"
            else -> stage
        }
        try {
            recordFailure(country, date, started, category)
        } catch (_: Exception) {
            throw IllegalStateException("TVmaze import failed and its failure could not be recorded.")
        }
        throw IllegalStateException("TVmaze import failed; the failed attempt was recorded.")
    }
}
