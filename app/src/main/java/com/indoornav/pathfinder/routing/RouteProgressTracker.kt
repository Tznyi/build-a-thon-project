package com.indoornav.pathfinder.routing

import com.indoornav.pathfinder.geo.GeoMath
import com.indoornav.pathfinder.geo.Vec3
import com.indoornav.pathfinder.model.EdgeType
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import kotlin.math.abs
import kotlin.math.max

data class RouteProgress(
    val distanceAlongM: Double,
    val remainingM: Double,
    val snappedPos: Vec3,
    /** Level of the snapped position (drives automatic floor switching). */
    val level: Int,
    val edgeIndex: Int,
    val nextManeuverIndex: Int,
    val distanceToNextManeuverM: Double,
    val offRouteDistanceM: Double,
    val isOffRoute: Boolean,
    val arrived: Boolean,
)

/**
 * Map-matches noisy fixes onto the active route and decides when the user is off-route.
 *
 * - Candidate edges must match the fix level (vertical edges match both of their levels);
 *   unknown level (plain GPS) matches anything.
 * - Searching is windowed around the last progress so a corridor running parallel to an
 *   earlier part of the route cannot make progress jump backwards.
 * - Off-route needs [offRouteConfirmations] consecutive bad fixes (debounce GPS/BLE jitter).
 */
class RouteProgressTracker(
    private val route: Route,
    private val indoorToleranceM: Double = 3.5,
    private val outdoorToleranceM: Double = 12.0,
    private val offRouteConfirmations: Int = 3,
    private val arrivalRadiusM: Double = 2.0,
    private val backtrackWindowM: Double = 15.0,
    private val lookaheadWindowM: Double = 60.0,
) {
    private var lastAlong = 0.0
    private var badFixes = 0

    fun update(fix: Vec3, fixLevel: Int?, accuracyM: Double): RouteProgress {
        var best: Candidate? = null
        var bestWindowed: Candidate? = null
        for (i in route.edges.indices) {
            val a = route.points[i]
            val b = route.points[i + 1]
            val e = route.edges[i]
            val levelOk = fixLevel == null || a.level == fixLevel || b.level == fixLevel ||
                (e.type == EdgeType.PORTAL && fixLevel in setOf(a.level, b.level))
            if (!levelOk) continue
            val (t, d) = GeoMath.projectOnSegment2D(fix, a.pos, b.pos)
            val along = route.cumulativeM[i] + e.lengthM * t
            val c = Candidate(i, t, d, along)
            if (best == null || d < best.dist) best = c
            if (along in (lastAlong - backtrackWindowM)..(lastAlong + lookaheadWindowM)) {
                // Prefer close candidates but break ties towards forward progress.
                val score = d + 0.02 * abs(along - lastAlong)
                if (bestWindowed == null || score < bestWindowed.dist + 0.02 * abs(bestWindowed.along - lastAlong)) bestWindowed = c
            }
        }
        val chosen = bestWindowed ?: best
        val level = fixLevel ?: chosen?.let { route.sample(it.along).level } ?: route.points.first().level
        val tolerance = max(if (level == OUTDOOR_LEVEL) outdoorToleranceM else indoorToleranceM, accuracyM * 1.2)

        val offDistance = chosen?.dist ?: Double.POSITIVE_INFINITY
        badFixes = if (offDistance > tolerance) badFixes + 1 else 0
        val isOffRoute = badFixes >= offRouteConfirmations

        if (chosen != null && offDistance <= tolerance) lastAlong = max(lastAlong - backtrackWindowM, chosen.along)
        val along = lastAlong
        val sample = route.sample(along)
        val nextIdx = route.maneuvers.indexOfFirst { it.distanceAlongM > along + 0.5 }.let { if (it < 0) route.maneuvers.lastIndex else it }
        val remaining = route.totalDistanceM - along
        return RouteProgress(
            distanceAlongM = along,
            remainingM = remaining,
            snappedPos = sample.pos,
            level = fixLevel ?: sample.level,
            edgeIndex = sample.edgeIndex,
            nextManeuverIndex = nextIdx,
            distanceToNextManeuverM = (route.maneuvers[nextIdx].distanceAlongM - along).coerceAtLeast(0.0),
            offRouteDistanceM = offDistance,
            isOffRoute = isOffRoute,
            arrived = remaining <= arrivalRadiusM && !isOffRoute,
        )
    }

    private data class Candidate(val edgeIndex: Int, val t: Double, val dist: Double, val along: Double)
}
