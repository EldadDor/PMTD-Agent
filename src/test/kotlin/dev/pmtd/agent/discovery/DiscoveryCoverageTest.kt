package dev.pmtd.agent.discovery

import java.time.LocalDate
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class DiscoveryCoverageTest {
    private val from = LocalDate.parse("2026-11-01")
    private val to = LocalDate.parse("2026-11-04")

    private fun unit(media: TmdbMedia, state: DiscoveryUnitState = DiscoveryUnitState.COMPLETE,
                     start: LocalDate = from, end: LocalDate = to, parent: UUID? = null) =
        DiscoveryUnitSnapshot(UUID.randomUUID(), parent, media, start, end, state)

    @Test
    fun `complete partition of both roots is complete regardless of unit order`() {
        val movie = unit(TmdbMedia.MOVIE, DiscoveryUnitState.SPLIT)
        val movieLeft = unit(TmdbMedia.MOVIE, DiscoveryUnitState.SPLIT, from, from.plusDays(1), movie.id)
        val movieDayOne = unit(TmdbMedia.MOVIE, start = from, end = from, parent = movieLeft.id)
        val movieDayTwo = unit(TmdbMedia.MOVIE, start = from.plusDays(1), end = from.plusDays(1), parent = movieLeft.id)
        val movieRight = unit(TmdbMedia.MOVIE, start = from.plusDays(2), end = to, parent = movie.id)
        val tv = unit(TmdbMedia.TV)
        assertThat(discoveryCoverageComplete(from, to, listOf(movieDayTwo, tv, movieLeft, movieRight, movie, movieDayOne))).isTrue()
    }

    @Test
    fun `pending failed and single day capped leaves do not complete coverage`() {
        for (state in listOf(DiscoveryUnitState.PENDING, DiscoveryUnitState.FAILED)) {
            assertThat(discoveryCoverageComplete(from, to, listOf(unit(TmdbMedia.MOVIE, state), unit(TmdbMedia.TV)))).isFalse()
        }
        assertThat(discoveryCoverageComplete(from, from, listOf(
            unit(TmdbMedia.MOVIE, DiscoveryUnitState.CAPPED, from, from),
            unit(TmdbMedia.TV, start = from, end = from),
        ))).isFalse()
    }

    @Test
    fun `missing duplicated wrong media and incorrectly scoped roots are rejected`() {
        val movie = unit(TmdbMedia.MOVIE)
        val tv = unit(TmdbMedia.TV)
        val invalid = listOf(
            listOf(movie), listOf(movie, movie), listOf(movie, unit(TmdbMedia.MOVIE)),
            listOf(movie, tv.copy(to = to.minusDays(1))), listOf(movie, tv, unit(TmdbMedia.TV)),
        )
        invalid.forEach { units ->
            assertThatThrownBy { discoveryCoverageComplete(from, to, units) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `missing overlapping wrong media and misplaced split children are rejected`() {
        val movie = unit(TmdbMedia.MOVIE, DiscoveryUnitState.SPLIT)
        val tv = unit(TmdbMedia.TV)
        val left = unit(TmdbMedia.MOVIE, start = from, end = from.plusDays(1), parent = movie.id)
        val right = unit(TmdbMedia.MOVIE, start = from.plusDays(2), end = to, parent = movie.id)
        val invalidChildren = listOf(
            listOf(left), listOf(left, right.copy(from = from.plusDays(1))),
            listOf(left, right.copy(media = TmdbMedia.TV)), listOf(left, right.copy(parentId = UUID.randomUUID())),
            listOf(left, right, unit(TmdbMedia.MOVIE, start = to, end = to, parent = movie.id)),
        )
        invalidChildren.forEach { children ->
            assertThatThrownBy { discoveryCoverageComplete(from, to, listOf(movie, tv) + children) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `orphans children of leaves and invalid caps are rejected`() {
        val movie = unit(TmdbMedia.MOVIE)
        val tv = unit(TmdbMedia.TV)
        val orphan = unit(TmdbMedia.TV, parent = UUID.randomUUID())
        val leafChild = unit(TmdbMedia.MOVIE, start = from, end = from, parent = movie.id)
        val invalid = listOf(listOf(movie, tv, orphan), listOf(movie, tv, leafChild),
            listOf(movie.copy(state = DiscoveryUnitState.CAPPED), tv),
            listOf(movie.copy(state = DiscoveryUnitState.SPLIT, to = from), tv))
        invalid.forEach { units ->
            assertThatThrownBy { discoveryCoverageComplete(from, to, units) }.isInstanceOf(IllegalArgumentException::class.java)
        }
    }
}
