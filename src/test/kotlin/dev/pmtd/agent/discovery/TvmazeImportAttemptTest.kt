package dev.pmtd.agent.discovery

import java.time.Instant
import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class TvmazeImportAttemptTest {
    private val day = LocalDate.parse("2026-11-01")

    @Test
    fun `successful import supplies same scope and fetched episodes to save`() {
        val episode = Episode(1, 2, "Synthetic", "Pilot", null, null)
        var saved: List<Episode>? = null
        var failureRecorded = false
        val count = importTvmazeSchedule("US", day,
            fetch = { country, date ->
                assertThat(country).isEqualTo("US")
                assertThat(date).isEqualTo(day)
                listOf(episode)
            },
            save = { country, date, episodes, started ->
                assertThat(country).isEqualTo("US")
                assertThat(date).isEqualTo(day)
                assertThat(started).isBeforeOrEqualTo(Instant.now())
                saved = episodes
                episodes.size
            },
            recordFailure = { _, _, _, _ -> failureRecorded = true },
        )
        assertThat(count).isEqualTo(1)
        assertThat(saved).containsExactly(episode)
        assertThat(failureRecorded).isFalse()
    }

    @Test
    fun `request invalid response and persistence failures are categorized`() {
        val scenarios = listOf("request", "invalid_response", "persistence")
        scenarios.forEach { expected ->
            var category: String? = null
            var saves = 0
            assertThatThrownBy {
                importTvmazeSchedule("US", day,
                    fetch = { _, _ ->
                        when (expected) {
                            "request" -> throw IllegalStateException("synthetic private provider error")
                            "invalid_response" -> throw IllegalArgumentException("synthetic private response")
                            else -> emptyList()
                        }
                    },
                    save = { _, _, _, _ -> saves++; throw IllegalStateException("synthetic database error") },
                    recordFailure = { country, date, started, reported ->
                        assertThat(country).isEqualTo("US")
                        assertThat(date).isEqualTo(day)
                        assertThat(started).isBeforeOrEqualTo(Instant.now())
                        category = reported
                    },
                )
            }.isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("failed attempt was recorded")
                .hasMessageNotContaining("synthetic")
            assertThat(category).isEqualTo(expected)
            assertThat(saves).isEqualTo(if (expected == "persistence") 1 else 0)
        }
    }

    @Test
    fun `failure recording errors are surfaced without leaking underlying details`() {
        assertThatThrownBy {
            importTvmazeSchedule("US", day,
                fetch = { _, _ -> throw IllegalStateException("private request detail") },
                save = { _, _, _, _ -> error("unexpected save") },
                recordFailure = { _, _, _, _ -> throw IllegalStateException("private persistence detail") },
            )
        }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("failure could not be recorded")
            .hasMessageNotContaining("private")
    }
}
