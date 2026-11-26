package dev.pmtd.agent.discovery

import java.time.LocalDate
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class DiscoveryWindowTest {
    @Test
    fun `single day cannot be split and two days produce one day children`() {
        val day = LocalDate.parse("2026-11-01")
        assertThat(splitDiscoveryWindow(day, day)).isNull()
        val (left, right) = checkNotNull(splitDiscoveryWindow(day, day.plusDays(1)))
        assertThat(left).isEqualTo(day..day)
        assertThat(right).isEqualTo(day.plusDays(1)..day.plusDays(1))
    }

    @Test
    fun `midpoint splitting preserves inclusive dates over leap day and year boundary`() {
        val leap = checkNotNull(splitDiscoveryWindow(LocalDate.parse("2024-02-27"), LocalDate.parse("2024-03-02")))
        assertThat(leap.first).isEqualTo(LocalDate.parse("2024-02-27")..LocalDate.parse("2024-02-29"))
        assertThat(leap.second).isEqualTo(LocalDate.parse("2024-03-01")..LocalDate.parse("2024-03-02"))
        val year = checkNotNull(splitDiscoveryWindow(LocalDate.parse("2026-12-30"), LocalDate.parse("2027-01-02")))
        assertThat(year.first).isEqualTo(LocalDate.parse("2026-12-30")..LocalDate.parse("2026-12-31"))
        assertThat(year.second).isEqualTo(LocalDate.parse("2027-01-01")..LocalDate.parse("2027-01-02"))
    }

    @Test
    fun `recursive splitting covers every day exactly once for all allowed window lengths`() {
        val start = LocalDate.parse("2024-02-15")
        fun leaves(from: LocalDate, to: LocalDate): List<LocalDate> {
            val split = splitDiscoveryWindow(from, to) ?: return listOf(from)
            assertThat(split.first.start).isEqualTo(from)
            assertThat(split.first.endInclusive.plusDays(1)).isEqualTo(split.second.start)
            assertThat(split.second.endInclusive).isEqualTo(to)
            return leaves(split.first.start, split.first.endInclusive) +
                leaves(split.second.start, split.second.endInclusive)
        }
        for (days in 1L..31L) {
            assertThat(leaves(start, start.plusDays(days - 1)))
                .containsExactlyElementsOf((0L until days).map(start::plusDays))
        }
    }

    @Test
    fun `reversed and more than 31 day windows are rejected`() {
        val day = LocalDate.parse("2026-11-01")
        assertThatThrownBy { splitDiscoveryWindow(day, day.minusDays(1)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { splitDiscoveryWindow(day, day.plusDays(31)) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
