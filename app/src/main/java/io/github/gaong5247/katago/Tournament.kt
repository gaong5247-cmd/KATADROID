package io.github.gaong5247.katago

import kotlin.math.log10
import kotlin.math.sqrt

enum class TournamentFormat { RoundRobin, Gauntlet }

data class TournamentPlan(
    val models: List<Model>,
    val format: TournamentFormat,
    val gamesPerPair: Int,
    val maxMoves: Int,
)

data class TournamentRow(
    val name: String,
    val wins: Int = 0,
    val losses: Int = 0,
    val draws: Int = 0,
    val unfinished: Int = 0,
    val searches: Int = 0,
    val seconds: Double = 0.0,
    val visits: Double = 0.0,
) {
    val games get() = wins + losses + draws
    val rate get() = if (games > 0) (wins + draws / 2.0) / games else null
    val secondsPerMove get() = if (searches > 0) seconds / searches else null
    val visitsPerSecond get() = if (seconds > 0) visits / seconds else null
    val estimatedElo get() = rate?.let { if (it in 0.0000001..0.9999999) 400 * log10(it / (1 - it)) else null }

    // Wilson score interval with ties counted as half a point.
    fun interval(): Pair<Double, Double>? {
        val p = rate ?: return null
        val z = 1.96
        val z2 = z * z
        val center = (p + z2 / (2 * games)) / (1 + z2 / games)
        val radius = z * sqrt((p * (1 - p) + z2 / (4 * games)) / games) / (1 + z2 / games)
        return (center - radius).coerceAtLeast(0.0) to (center + radius).coerceAtMost(1.0)
    }
}

data class TournamentSummary(
    val rows: List<TournamentRow>,
    val completed: Int,
    val scheduled: Int,
    val running: Boolean,
    val recordingDirectory: String,
)
