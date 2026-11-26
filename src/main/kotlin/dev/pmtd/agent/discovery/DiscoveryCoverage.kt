package dev.pmtd.agent.discovery

import java.time.LocalDate
import java.util.UUID

internal enum class DiscoveryUnitState { PENDING, SPLIT, COMPLETE, FAILED, CAPPED }

internal data class DiscoveryUnitSnapshot(
    val id: UUID,
    val parentId: UUID?,
    val media: TmdbMedia,
    val from: LocalDate,
    val to: LocalDate,
    val state: DiscoveryUnitState,
    val lastAttempt: java.time.Instant? = null,
)

/** Validates the entire partition before using leaves to report coverage. */
internal fun discoveryCoverageComplete(
    from: LocalDate,
    to: LocalDate,
    units: List<DiscoveryUnitSnapshot>,
): Boolean {
    validateTmdbWindow(from, to)
    require(units.map { it.id }.toSet().size == units.size) { "Duplicate discovery unit" }
    val children = units.groupBy { it.parentId }
    val visited = mutableSetOf<UUID>()
    fun checkUnit(unit: DiscoveryUnitSnapshot) {
        require(visited.add(unit.id)) { "Invalid discovery tree" }
        validateTmdbWindow(unit.from, unit.to)
        val childUnits = children[unit.id].orEmpty()
        if (unit.state == DiscoveryUnitState.SPLIT) {
            val expected = requireNotNull(splitDiscoveryWindow(unit.from, unit.to)) { "Invalid split" }
            require(childUnits.size == 2 && childUnits.all { it.media == unit.media }) { "Invalid split children" }
            val ranges = childUnits.map { it.from..it.to }.toSet()
            require(ranges == setOf(expected.first, expected.second)) { "Invalid split ranges" }
            childUnits.forEach(::checkUnit)
        } else {
            require(childUnits.isEmpty()) { "Leaf has children" }
            require(unit.state != DiscoveryUnitState.CAPPED || unit.from == unit.to) { "Invalid capped unit" }
        }
    }
    val roots = children[null].orEmpty()
    require(roots.size == TmdbMedia.entries.size && roots.map { it.media }.toSet() == TmdbMedia.entries.toSet() &&
        roots.all { it.from == from && it.to == to }) { "Invalid discovery roots" }
    roots.forEach(::checkUnit)
    require(visited.size == units.size) { "Orphan discovery unit" }
    return units.filter { it.state != DiscoveryUnitState.SPLIT }.all { it.state == DiscoveryUnitState.COMPLETE }
}
