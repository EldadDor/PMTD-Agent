package dev.pmtd.agent

import dev.pmtd.agent.recommendation.*
import java.math.BigDecimal
import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ActorRecommendationTest {
    private val today = LocalDate.of(2030, 1, 10)
    private fun item(id: Long, score: Int, cast: ActorCastEvidence? = null, lang: String = "en") = ScoredRecommendation(
        RecommendationCandidate("movie", id, "Synthetic $id", today, lang, listOf(18), listOf("US"), "tt$id"), score, actorCast = cast,
    )
    private fun cast(score: Int, fresh: Boolean = true) = ActorCastEvidence(fresh, listOf(ActorRoleEvidence(7, score, ActorRoleImportance.MAJOR, false)))

    @Test
    fun `adjustments apply before threshold while stale or missing cast retains baseline`() {
        val input = listOf(item(1, 250_000, cast(10)), item(2, 249_999, cast(10)), item(3, 449_999, cast(0)),
            item(4, 450_000, cast(0)), item(5, 400_000, cast(0, false)), item(6, 400_000),
            item(7, 400_000, ActorCastEvidence(true, emptyList())))
        val result = rankWithActors(input, null, today).associateBy { it.candidate.tmdbId }
        assertThat(result.keys).containsExactlyInAnyOrder(1L, 4L, 5L, 6L, 7L)
        assertThat(result.getValue(1).score).isEqualTo(350_000)
        assertThat(result.getValue(4).score).isEqualTo(350_000)
        assertThat(result.getValue(5).score).isEqualTo(400_000)
        assertThat(result.getValue(6).score).isEqualTo(400_000)
        assertThat(result.getValue(7).actorCast!!.fresh).isTrue()
        assertThat(result.getValue(7).actorCast!!.actors).isEmpty()
    }

    @Test
    fun `current strong audience softens penalty without overriding audience exclusion`() {
        val snapshot = ImdbRatingsSnapshot(today, mapOf(
            "tt1" to AudienceRating(BigDecimal("7.5"), 1000),
            "tt2" to AudienceRating(BigDecimal("6.4"), 1000),
        ))
        val adjusted = rankWithActors(listOf(item(1, 400_000, cast(0)), item(2, 500_000, cast(10))), snapshot, today)
        assertThat(adjusted.first { it.candidate.tmdbId == 1L }.score).isEqualTo(350_000)
        val page = buildRecommendationPage(adjusted, snapshot, today, 1, 10, true)
        assertThat(page.shortlist.map { it.candidate.tmdbId }).containsExactly(1L)
        assertThat(page.totals[AudienceDecision.SKIP]).isEqualTo(mapOf("movie" to 1))
    }

    @Test
    fun `actor ranking uses audience band then adjusted score and deterministic tie breakers across pages`() {
        val candidates = listOf(item(1, 500_000, lang = "fr"), item(2, 500_000), item(3, 900_000))
        val snapshot = ImdbRatingsSnapshot(today, mapOf(
            "tt1" to AudienceRating(BigDecimal("7.0"), 1000), "tt2" to AudienceRating(BigDecimal("7.0"), 1000),
            "tt3" to AudienceRating(BigDecimal("7.0"), 100),
        ))
        val p1 = buildRecommendationPage(candidates, snapshot, today, 1, 1, true)
        val p2 = buildRecommendationPage(candidates, snapshot, today, 2, 1, true)
        val p3 = buildRecommendationPage(candidates, snapshot, today, 3, 1, true)
        assertThat(listOf(p1, p2, p3).map { it.shortlist.single().candidate.tmdbId }).containsExactly(2L, 1L, 3L)
        assertThat(p1.totals).isEqualTo(p2.totals).isEqualTo(p3.totals)
        val baseline = buildRecommendationPage(candidates, snapshot, today, 1, 10)
        assertThat(baseline.shortlist.map { it.candidate.tmdbId }).containsExactly(1L, 2L, 3L)
    }
}
