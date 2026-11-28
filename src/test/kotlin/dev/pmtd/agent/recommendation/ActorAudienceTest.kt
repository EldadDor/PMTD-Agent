package dev.pmtd.agent.recommendation

import java.math.BigDecimal
import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ActorAudienceTest {
    @Test
    fun `only current ratings meeting both evidence thresholds count as strong`() {
        val today = LocalDate.of(2030, 1, 10)
        val candidate = RecommendationCandidate("movie", 1, "Synthetic", today, "en", listOf(18), listOf("US"), "tt1")
        fun snapshot(date: LocalDate, score: String, votes: Long) = ImdbRatingsSnapshot(date, mapOf("tt1" to AudienceRating(BigDecimal(score), votes)))
        assertThat(strongActorAudience(candidate, snapshot(today, "7.5", 1000), today)).isTrue()
        assertThat(strongActorAudience(candidate, snapshot(today.minusDays(2), "7.5", 1000), today)).isTrue()
        assertThat(strongActorAudience(candidate, snapshot(today.minusDays(3), "9.0", 5000), today)).isFalse()
        assertThat(strongActorAudience(candidate, snapshot(today.plusDays(1), "9.0", 5000), today)).isFalse()
        assertThat(strongActorAudience(candidate, snapshot(today, "7.49", 1000), today)).isFalse()
        assertThat(strongActorAudience(candidate, snapshot(today, "7.5", 999), today)).isFalse()
        assertThat(strongActorAudience(candidate, null, today)).isFalse()
        assertThat(strongActorAudience(candidate, ImdbRatingsSnapshot(today, emptyMap()), today)).isFalse()
    }
}
