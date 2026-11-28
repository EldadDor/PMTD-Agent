package dev.pmtd.agent.recommendation

internal enum class ActorRoleImportance { MAJOR, SUPPORTING, UNKNOWN }

internal data class ActorPreferenceCredit(val score: Int, val role: ActorRoleImportance)

internal data class ActorPreferenceResult(val score: Int, val adjustment: Int, val hasUnknown: Boolean)

/** Synthetic scoring model. Credit prominence and audience strength must be established by the caller. */
internal object ActorPreferenceScore {
    private const val SCALE = 1_000_000
    private const val MAX_ADJUSTMENT = 100_000

    fun adjust(baseScore: Int, credits: List<ActorPreferenceCredit>, strongAudience: Boolean): ActorPreferenceResult {
        require(baseScore in 0..SCALE) { "Base score must be between 0 and 1000000" }
        require(credits.all { it.score in 0..10 }) { "Actor preference must be between 0 and 10" }

        var strongestPositive = 0
        var strongestNegative = 0
        for (credit in credits) {
            // Kotlin integer division truncates toward zero at each step.
            var value = (credit.score - 5) * MAX_ADJUSTMENT / 5
            value = when (credit.role) {
                ActorRoleImportance.MAJOR -> value
                ActorRoleImportance.SUPPORTING -> value / 2
                ActorRoleImportance.UNKNOWN -> 0
            }
            if (value < 0 && strongAudience) value /= 2
            strongestPositive = maxOf(strongestPositive, value)
            strongestNegative = minOf(strongestNegative, value)
        }
        val adjustment = (strongestPositive + strongestNegative).coerceIn(-MAX_ADJUSTMENT, MAX_ADJUSTMENT)
        return ActorPreferenceResult(
            score = (baseScore + adjustment).coerceIn(0, SCALE),
            adjustment = adjustment,
            hasUnknown = credits.isEmpty() || credits.any { it.role == ActorRoleImportance.UNKNOWN },
        )
    }
}
