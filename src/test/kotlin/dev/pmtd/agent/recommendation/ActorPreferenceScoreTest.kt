package dev.pmtd.agent.recommendation

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ActorPreferenceScoreTest {
    private fun credit(score: Int, role: ActorRoleImportance) = ActorPreferenceCredit(score, role)
    private val major = ActorRoleImportance.MAJOR
    private val supporting = ActorRoleImportance.SUPPORTING
    private val unknown = ActorRoleImportance.UNKNOWN

    @Test
    fun `all scores use symmetric fixed point role weights and strong audience softens only negatives`() {
        for (preference in 0..10) {
            for (role in listOf(major, supporting)) {
                for (strong in listOf(false, true)) {
                    val perPoint = if (role == major) 20_000 else 10_000
                    val ordinary = (preference - 5) * perPoint
                    val expected = if (strong && ordinary < 0) ordinary / 2 else ordinary
                    val result = ActorPreferenceScore.adjust(500_000, listOf(credit(preference, role)), strong)
                    assertThat(result.adjustment).describedAs("score $preference, role $role, strong $strong").isEqualTo(expected)
                    assertThat(result.score).isEqualTo(500_000 + expected)
                    assertThat(result.hasUnknown).isFalse()
                }
            }
        }
    }

    @Test
    fun `missing credits and unknown roles are reported without numeric penalty`() {
        val empty = ActorPreferenceScore.adjust(400_001, emptyList(), false)
        assertThat(empty.score).isEqualTo(400_001)
        assertThat(empty.adjustment).isZero()
        assertThat(empty.hasUnknown).isTrue()
        val uncertain = ActorPreferenceScore.adjust(400_001, listOf(credit(0, unknown)), false)
        assertThat(uncertain.score).isEqualTo(400_001)
        assertThat(uncertain.adjustment).isZero()
        assertThat(uncertain.hasUnknown).isTrue()
        val mixed = ActorPreferenceScore.adjust(400_001, listOf(credit(10, major), credit(0, unknown)), false)
        assertThat(mixed.score).isEqualTo(500_001)
        assertThat(mixed.hasUnknown).isTrue()
    }

    @Test
    fun `multiple actors use only strongest positive and negative contributions independent of order`() {
        val credits = listOf(credit(10, major), credit(9, major), credit(1, major), credit(0, supporting), credit(5, major))
        val result = ActorPreferenceScore.adjust(500_000, credits, false)
        assertThat(result.adjustment).isEqualTo(20_000)
        assertThat(result.score).isEqualTo(520_000)
        assertThat(result.hasUnknown).isFalse()
        assertThat(ActorPreferenceScore.adjust(500_000, credits.reversed(), false)).isEqualTo(result)
        val softened = ActorPreferenceScore.adjust(500_000, credits, true)
        assertThat(softened.adjustment).isEqualTo(60_000)
        assertThat(softened.score).isEqualTo(560_000)
        val opposing = ActorPreferenceScore.adjust(500_000, listOf(credit(10, major), credit(0, major)), false)
        assertThat(opposing.adjustment).isZero()
        assertThat(opposing.score).isEqualTo(500_000)
    }

    @Test
    fun `adjusted relevance is clamped while contribution remains inspectable`() {
        val high = ActorPreferenceScore.adjust(999_999, listOf(credit(10, major)), false)
        assertThat(high.score).isEqualTo(1_000_000)
        assertThat(high.adjustment).isEqualTo(100_000)
        val low = ActorPreferenceScore.adjust(1, listOf(credit(0, major)), false)
        assertThat(low.score).isZero()
        assertThat(low.adjustment).isEqualTo(-100_000)
        assertThat(ActorPreferenceScore.adjust(0, listOf(credit(0, major)), false).score).isZero()
        assertThat(ActorPreferenceScore.adjust(1_000_000, listOf(credit(10, major)), false).score).isEqualTo(1_000_000)
    }

    @Test
    fun `invalid preference and relevance values are rejected`() {
        for (score in listOf(-1, 11, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertThatThrownBy { ActorPreferenceScore.adjust(500_000, listOf(credit(score, major)), false) }
                .isInstanceOf(IllegalArgumentException::class.java)
            assertThatThrownBy { ActorPreferenceScore.adjust(500_000, listOf(credit(score, unknown)), false) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
        for (base in listOf(-1, 1_000_001, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertThatThrownBy { ActorPreferenceScore.adjust(base, emptyList(), false) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}
