package com.indoornav.pathfinder.routing

import com.indoornav.pathfinder.geo.LngLat
import com.indoornav.pathfinder.geo.Vec3
import com.indoornav.pathfinder.model.EdgeType
import com.indoornav.pathfinder.model.NodeType
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import com.indoornav.pathfinder.model.Room

data class RoutePoint(
    val nodeId: String,
    val type: NodeType,
    val level: Int,
    val pos: Vec3,
    val lngLat: LngLat,
    val name: String? = null,
    val roomId: String? = null,
)

/** Edge i connects points[i] -> points[i + 1]. */
data class RouteEdge(
    val type: EdgeType,
    val lengthM: Double,
    val durationS: Double,
    val connectorId: String? = null,
    val name: String? = null,
)

enum class ManeuverType {
    DEPART, CONTINUE, TURN_SLIGHT_LEFT, TURN_LEFT, TURN_SHARP_LEFT, TURN_SLIGHT_RIGHT, TURN_RIGHT, TURN_SHARP_RIGHT,
    U_TURN, ENTER_BUILDING, EXIT_BUILDING, TAKE_STAIRS_UP, TAKE_STAIRS_DOWN, TAKE_ELEVATOR, EXIT_CONNECTOR,
    ENTER_ROOM, ARRIVE,
}

data class Maneuver(
    val type: ManeuverType,
    /** Index into [Route.points] where the manoeuvre happens. */
    val pointIndex: Int,
    val distanceAlongM: Double,
    val level: Int,
    val text: String,
    /** Distance from this manoeuvre to the next one. */
    val distanceToNextM: Double = 0.0,
)

/** One drawable run of the route with a constant kind; z interpolates from z0 to z1 along the line. */
data class RenderSegment(
    val kind: Kind,
    val fromLevel: Int,
    val toLevel: Int,
    val z0: Double,
    val z1: Double,
    val coordinates: List<LngLat>,
) {
    enum class Kind { OUTDOOR, INDOOR, VERTICAL }
}

data class Route(
    val points: List<RoutePoint>,
    val edges: List<RouteEdge>,
    val destination: Room,
    val maneuvers: List<Maneuver>,
) {
    init {
        require(points.size >= 2) { "A route needs at least two points" }
        require(edges.size == points.size - 1) { "edges must be points - 1" }
    }

    /** cumulativeM[i] = distance from the start to points[i]. */
    val cumulativeM: DoubleArray = DoubleArray(points.size).also { c ->
        for (i in 1 until points.size) c[i] = c[i - 1] + edges[i - 1].lengthM
    }
    val totalDistanceM: Double get() = cumulativeM.last()
    val durationS: Double get() = edges.sumOf { it.durationS }
    val levels: Set<Int> get() = points.map { it.level }.toSet()
    val startsOutdoors: Boolean get() = points.first().level == OUTDOOR_LEVEL

    /** Position + level at a distance along the route (used by the simulator and the progress tracker). */
    fun sample(distanceM: Double): Sample {
        val d = distanceM.coerceIn(0.0, totalDistanceM)
        var i = cumulativeM.indexOfLast { it <= d }.coerceIn(0, edges.size - 1)
        while (i < edges.size - 1 && edges[i].lengthM == 0.0 && cumulativeM[i + 1] <= d) i++
        val len = edges[i].lengthM
        val t = if (len <= 1e-9) 1.0 else ((d - cumulativeM[i]) / len).coerceIn(0.0, 1.0)
        val a = points[i]
        val b = points[i + 1]
        val level = if (edges[i].type.isVertical) (if (t < 0.5) a.level else b.level)
        else if (edges[i].type == EdgeType.PORTAL) (if (t < 0.5) a.level else b.level) else a.level
        return Sample(a.pos.lerp(b.pos, t), level, i, t)
    }

    data class Sample(val pos: Vec3, val level: Int, val edgeIndex: Int, val t: Double)

    /** Merge consecutive edges into drawable segments: horizontal runs per level, one segment per vertical edge. */
    fun renderSegments(): List<RenderSegment> {
        val out = mutableListOf<RenderSegment>()
        var i = 0
        while (i < edges.size) {
            val e = edges[i]
            val a = points[i]
            val b = points[i + 1]
            if (e.type.isVertical) {
                out += RenderSegment(RenderSegment.Kind.VERTICAL, a.level, b.level, a.pos.z, b.pos.z, listOf(a.lngLat, b.lngLat))
                i++
                continue
            }
            val kind = if (a.level == OUTDOOR_LEVEL && b.level == OUTDOOR_LEVEL) RenderSegment.Kind.OUTDOOR else RenderSegment.Kind.INDOOR
            val level = maxOf(a.level, b.level)
            val coords = mutableListOf(a.lngLat, b.lngLat)
            var j = i + 1
            while (j < edges.size && !edges[j].type.isVertical) {
                val nb = points[j + 1]
                val nKind = if (points[j].level == OUTDOOR_LEVEL && nb.level == OUTDOOR_LEVEL) RenderSegment.Kind.OUTDOOR else RenderSegment.Kind.INDOOR
                if (nKind != kind || maxOf(points[j].level, nb.level) != level) break
                coords += nb.lngLat
                j++
            }
            out += RenderSegment(kind, level, level, a.pos.z, a.pos.z, coords)
            i = j
        }
        return out
    }
}
