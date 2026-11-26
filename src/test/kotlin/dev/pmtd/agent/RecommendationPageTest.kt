package dev.pmtd.agent

import dev.pmtd.agent.recommendation.AudienceDecision
import dev.pmtd.agent.recommendation.AudienceRating
import dev.pmtd.agent.recommendation.ImdbRatingsSnapshot
import dev.pmtd.agent.recommendation.RecommendationCandidate
import dev.pmtd.agent.recommendation.ScoredRecommendation
import java.math.BigDecimal
import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class RecommendationPageTest {
    private val today = LocalDate.parse("2026-11-26")

    private fun scored(id: Long, media: String = "movie") = ScoredRecommendation(
        RecommendationCandidate(media, id, "Synthetic $id", today, "en", listOf(18), listOf("US"), "tt$id"),
        (1000 - id).toInt(),
    )

    @Test
    fun `counts precede pagination and high vote candidates precede lower vote candidates stably`() {
        val candidates = listOf(scored(1), scored(2, "tv"), scored(3), scored(4, "tv"), scored(5), scored(6))
        val snapshot = ImdbRatingsSnapshot(today, mapOf(
            "tt1" to AudienceRating(BigDecimal("7.0"), 100),
            "tt2" to AudienceRating(BigDecimal("7.0"), 1000),
            "tt3" to AudienceRating(BigDecimal("7.0"), 2000),
            "tt4" to AudienceRating(BigDecimal("7.0"), 99),
            "tt5" to AudienceRating(BigDecimal("7.0"), 99),
            "tt6" to AudienceRating(BigDecimal("6.4"), 2000),
        ))
        val pageOne = buildRecommendationPage(candidates, snapshot, today, page = 1, limit = 2)
        val pageTwo = buildRecommendationPage(candidates, snapshot, today, page = 2, limit = 2)

        assertThat(pageOne.shortlist.map { it.candidate.tmdbId }).containsExactly(2L, 3L)
        assertThat(pageTwo.shortlist.map { it.candidate.tmdbId }).containsExactly(1L)
        assertThat(pageOne.review.map { it.candidate.tmdbId }).containsExactly(4L, 5L)
        assertThat(pageTwo.review).isEmpty()
        assertThat(pageOne.totals).isEqualTo(mapOf(
            AudienceDecision.SHORTLIST to mapOf("movie" to 2, "tv" to 1),
            AudienceDecision.REVIEW to mapOf("movie" to 1, "tv" to 1),
            AudienceDecision.SKIP to mapOf("movie" to 1),
        ))
        assertThat(pageTwo.totals).isEqualTo(pageOne.totals)
    }

    @Test
    fun `page boundaries and oversized page numbers return empty lists without overflow`() {
        val candidates = (1L..5L).map { scored(it) }
        val first = buildRecommendationPage(candidates, null, today, page = 1, limit = 2)
        val third = buildRecommendationPage(candidates, null, today, page = 3, limit = 2)
        val beyond = buildRecommendationPage(candidates, null, today, page = 4, limit = 2)
        val extreme = buildRecommendationPage(candidates, null, today, page = Int.MAX_VALUE, limit = 10)
        assertThat(first.review.map { it.candidate.tmdbId }).containsExactly(1L, 2L)
        assertThat(third.review.map { it.candidate.tmdbId }).containsExactly(5L)
        assertThat(beyond.review).isEmpty()
        assertThat(extreme.shortlist).isEmpty()
        assertThat(extreme.review).isEmpty()
        assertThat(extreme.totals).isEqualTo(mapOf(AudienceDecision.REVIEW to mapOf("movie" to 5)))
    }

    @Test
    fun `invalid page and limit values are rejected`() {
        for ((page, limit) in listOf(0 to 1, -1 to 1, 1 to 0, 1 to 11)) {
            assertThatThrownBy { buildRecommendationPage(emptyList(), null, today, page, limit) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}
