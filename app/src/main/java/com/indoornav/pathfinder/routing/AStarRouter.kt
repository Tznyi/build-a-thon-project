package com.indoornav.pathfinder.routing

import com.indoornav.pathfinder.geo.GeoMath
import com.indoornav.pathfinder.geo.LngLat
import com.indoornav.pathfinder.model.EdgeType
import com.indoornav.pathfinder.model.NavEdge
import com.indoornav.pathfinder.model.NavGraph
import com.indoornav.pathfinder.model.NavNode
import com.indoornav.pathfinder.model.NodeType
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.max

data class RouteOptions(
    /** Step-free routing: never use STAIRS edges or edges flagged accessible=false. */
    val avoidStairs: Boolean = false,
    /** Cost multiplier for stairs (> 1 makes lifts competitive for short hops). */
    val stairsPenalty: Double = 1.25,
    /** Cost (in metre-equivalents) charged once when boarding a lift. */
    val elevatorBoardingCostM: Double = 15.0,
    /** Max horizontal snap distance when starting from a free position (outdoor / indoor). */
    val maxSnapOutdoorM: Double = 60.0,
    val maxSnapIndoorM: Double = 15.0,
    val walkingSpeedMps: Double = 1.3,
    val stairsSpeedMps: Double = 0.6,
    val elevatorWaitS: Double = 30.0,
    val elevatorSpeedMps: Double = 1.0,
)

sealed interface RouteStart {
    data class AtNode(val nodeId: String) : RouteStart
    /** A free position (GPS / indoor fix). [level] = 0 outdoors. */
    data class AtPosition(val lngLat: LngLat, val level: Int) : RouteStart
}

class RoutingException(message: String, val reason: Reason) : Exception(message) {
    enum class Reason { UNKNOWN_DESTINATION, OFF_NETWORK, NO_PATH }
}

/**
 * A* over the multi-floor graph.
 *
 * Heuristic: straight-line 3D distance to the goal. Every edge cost is clamped to be >= its
 * 3D length, so the heuristic is admissible and consistent -> the first time the goal is
 * popped, the path is optimal.
 */
class AStarRouter(private val graph: NavGraph) {

    /** Pure CPU work (~1 ms for this building); safe on any thread, no shared mutable state. */
    fun route(start: RouteStart, destinationRoomId: String, options: RouteOptions = RouteOptions()): Route {
        val room = graph.room(destinationRoomId)
            ?: throw RoutingException("Unknown room $destinationRoomId", RoutingException.Reason.UNKNOWN_DESTINATION)
        val overlay = Overlay()
        val startId = when (start) {
            is RouteStart.AtNode -> start.nodeId.also { graph.node(it) }
            is RouteStart.AtPosition -> overlay.attachFreePosition(start, options)
        }
        val path = search(startId, room.entryNodeId, options, overlay)
            ?: throw RoutingException("No path to ${room.name}${if (options.avoidStairs) " without stairs" else ""}",
                RoutingException.Reason.NO_PATH)

        val points = ArrayList<RoutePoint>(path.size + 1)
        val edges = ArrayList<RouteEdge>(path.size)
        val first = overlay.node(path.firstOrNull()?.from ?: startId)
        points += first.toRoutePoint()
        for (e in path) {
            val b = overlay.node(e.to)
            points += b.toRoutePoint()
            edges += RouteEdge(e.type, e.lengthM, durationOf(e, overlay, options), e.connectorId, e.name)
        }
        if (points.size == 1) { // already at the destination node
            points += points[0]
            edges += RouteEdge(EdgeType.VIRTUAL, 0.0, 0.0)
        }
        return Route(points, edges, room, InstructionGenerator.generate(points, edges, room, graph))
    }

    // ---------------------------------------------------------------------------------------------

    private fun search(startId: String, goalId: String, opt: RouteOptions, overlay: Overlay): List<NavEdge>? {
        val goal = overlay.node(goalId).pos
        val g = HashMap<String, Double>().apply { put(startId, 0.0) }
        val cameFrom = HashMap<String, NavEdge>()
        val closed = HashSet<String>()
        data class QItem(val id: String, val f: Double, val g: Double)
        val open = PriorityQueue<QItem>(compareBy { it.f })
        open += QItem(startId, overlay.node(startId).pos.dist(goal), 0.0)

        while (open.isNotEmpty()) {
            val cur = open.poll()
            if (cur.id in closed) continue // stale entry (lazy deletion)
            if (cur.id == goalId) return reconstruct(cameFrom, startId, goalId)
            closed += cur.id
            for (e in overlay.edgesFrom(cur.id)) {
                if (e.to in closed) continue
                val c = cost(e, overlay, opt) ?: continue
                val ng = cur.g + c
                if (ng < (g[e.to] ?: Double.POSITIVE_INFINITY)) {
                    g[e.to] = ng
                    cameFrom[e.to] = e
                    open += QItem(e.to, ng + overlay.node(e.to).pos.dist(goal), ng)
                }
            }
        }
        return null
    }

    private fun reconstruct(cameFrom: Map<String, NavEdge>, startId: String, goalId: String): List<NavEdge> {
        val out = ArrayDeque<NavEdge>()
        var cur = goalId
        while (cur != startId) {
            val e = cameFrom.getValue(cur)
            out.addFirst(e)
            cur = e.from
        }
        return out.toList()
    }

    /** Returns null when the edge is forbidden under [opt]. */
    private fun cost(e: NavEdge, overlay: Overlay, opt: RouteOptions): Double? {
        if (opt.avoidStairs && (e.type == EdgeType.STAIRS || !e.accessible)) return null
        val to = overlay.node(e.to)
        val from = overlay.node(e.from)
        val c = when (e.type) {
            EdgeType.STAIRS -> e.lengthM * opt.stairsPenalty
            EdgeType.ELEVATOR -> abs(to.pos.z - from.pos.z)
            else -> e.lengthM + if (to.type == NodeType.ELEVATOR && from.type != NodeType.ELEVATOR) opt.elevatorBoardingCostM else 0.0
        }
        return max(c, from.pos.dist(to.pos)) // keep heuristic admissible
    }

    private fun durationOf(e: NavEdge, overlay: Overlay, opt: RouteOptions): Double = when (e.type) {
        EdgeType.STAIRS -> e.lengthM / opt.stairsSpeedMps
        EdgeType.ELEVATOR -> abs(overlay.node(e.to).pos.z - overlay.node(e.from).pos.z) / opt.elevatorSpeedMps
        else -> e.lengthM / opt.walkingSpeedMps +
            if (overlay.node(e.to).type == NodeType.ELEVATOR && overlay.node(e.from).type != NodeType.ELEVATOR) opt.elevatorWaitS else 0.0
    }

    private fun NavNode.toRoutePoint() = RoutePoint(id, type, level, pos, lngLat, name, roomId)

    /** Adds temporary nodes/edges (free start position) without mutating the shared graph. */
    private inner class Overlay {
        private val extraNodes = HashMap<String, NavNode>()
        private val extraEdges = HashMap<String, MutableList<NavEdge>>()

        fun node(id: String): NavNode = extraNodes[id] ?: graph.node(id)
        fun edgesFrom(id: String): List<NavEdge> = graph.edgesFrom(id) + extraEdges[id].orEmpty()

        fun attachFreePosition(start: RouteStart.AtPosition, opt: RouteOptions): String {
            val p = graph.frame.toLocal(start.lngLat, graph.elevationOf(start.level))
            var best: NavGraph.AuthoredEdge? = null
            var bestT = 0.0
            var bestD = Double.POSITIVE_INFINITY
            for (ae in graph.authoredEdges) {
                val e = ae.edge
                if (e.type.isVertical || e.type == EdgeType.PORTAL) continue
                val a = graph.node(e.from)
                val b = graph.node(e.to)
                if (a.level != start.level || b.level != start.level) continue
                if (opt.avoidStairs && !e.accessible) continue
                val (t, d) = GeoMath.projectOnSegment2D(p, a.pos, b.pos)
                if (d < bestD) { bestD = d; bestT = t; best = ae }
            }
            val limit = if (start.level == OUTDOOR_LEVEL) opt.maxSnapOutdoorM else opt.maxSnapIndoorM
            val ae = best ?: throw RoutingException("No walkable network on level ${start.level}", RoutingException.Reason.OFF_NETWORK)
            if (bestD > limit) throw RoutingException(
                "Start is %.0f m from the nearest path (limit %.0f m)".format(bestD, limit), RoutingException.Reason.OFF_NETWORK)

            val e = ae.edge
            val a = graph.node(e.from)
            val b = graph.node(e.to)
            val snapPos = a.pos.lerp(b.pos, bestT)
            val snap = NavNode("__SNAP", NodeType.VIRTUAL, start.level, graph.frame.toLngLat(snapPos), snapPos)
            extraNodes[snap.id] = snap
            fun link(from: NavNode, to: NavNode, type: EdgeType) {
                extraEdges.getOrPut(from.id) { mutableListOf() } +=
                    NavEdge("__${from.id}->${to.id}", from.id, to.id, type, from.pos.dist(to.pos), e.accessible, e.connectorId, e.name)
            }
            if (ae.bidirectional) link(snap, a, e.type)
            link(snap, b, e.type)

            if (bestD < 0.5) return snap.id
            val startNode = NavNode("__START", NodeType.VIRTUAL, start.level, start.lngLat, p)
            extraNodes[startNode.id] = startNode
            link(startNode, snap, EdgeType.VIRTUAL)
            return startNode.id
        }
    }
}
