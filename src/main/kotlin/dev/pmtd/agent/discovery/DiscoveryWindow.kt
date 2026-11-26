package dev.pmtd.agent.discovery

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Splits an inclusive discovery window into adjacent inclusive windows. */
internal fun splitDiscoveryWindow(
    from: LocalDate,
    to: LocalDate,
): Pair<ClosedRange<LocalDate>, ClosedRange<LocalDate>>? {
    validateTmdbWindow(from, to)
    val daysBetween = ChronoUnit.DAYS.between(from, to)
    if (daysBetween == 0L) return null
    val midpoint = from.plusDays(daysBetween / 2)
    return (from..midpoint) to (midpoint.plusDays(1)..to)
}
