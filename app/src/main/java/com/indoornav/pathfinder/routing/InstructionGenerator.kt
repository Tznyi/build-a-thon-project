package com.indoornav.pathfinder.routing

import com.indoornav.pathfinder.geo.GeoMath
import com.indoornav.pathfinder.model.EdgeType
import com.indoornav.pathfinder.model.NavGraph
import com.indoornav.pathfinder.model.NodeType
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import com.indoornav.pathfinder.model.Room
import kotlin.math.abs

/**
 * Turns a node path into turn-by-turn manoeuvres.
 *
 * Rules (in priority order at each intermediate point i, between edge i-1 and edge i):
 *  1. A run of vertical edges with the same connector -> one "Take Stairs A up to Floor 2" step,
 *     followed by an EXIT_CONNECTOR step where the run ends.
 *  2. A PORTAL edge -> "Enter the building through Main Entrance" / "Leave the building ...".
 *  3. Otherwise a turn if |angle| >= 25 deg (slight < 60 <= normal < 135 <= sharp < 170 <= U-turn).
 *     A turn whose next edges lead straight into the destination room says "into <room>".
 *  Straight-ahead nodes produce no step, so their distance merges into the previous step.
 */
object InstructionGenerator {

    private const val TURN_THRESHOLD_DEG = 25.0

    fun generate(points: List<RoutePoint>, edges: List<RouteEdge>, destination: Room, graph: NavGraph): List<Maneuver> {
        val cum = DoubleArray(points.size).also { for (i in 1 until points.size) it[i] = it[i - 1] + edges[i - 1].lengthM }
        val raw = mutableListOf<Maneuver>()
        fun add(type: ManeuverType, i: Int, text: String) {
            raw += Maneuver(type, i, cum[i], points[i].level, text)
        }
        fun bearing(e: Int) = GeoMath.bearingDeg(points[e].pos, points[e + 1].pos)
        fun isHorizontalMove(e: Int) = points[e].pos.dist2D(points[e + 1].pos) > 0.05
        fun place(level: Int) = if (level == OUTDOOR_LEVEL) "along the street" else "along the corridor"

        // ---- depart ------------------------------------------------------------------------------
        val firstMove = edges.indices.firstOrNull { isHorizontalMove(it) && !edges[it].type.isVertical } ?: 0
        add(ManeuverType.DEPART, 0, when {
            edges[0].type.isVertical -> "Start at ${edges[0].name ?: "the stairs"}"
            points[0].type == NodeType.ROOM -> "Leave ${points[0].name ?: "the room"} and head ${GeoMath.compass(bearing(firstMove))}"
            else -> "Head ${GeoMath.compass(bearing(firstMove))} ${place(points[0].level)}"
        })

        var i = 1
        while (i < points.size - 1) {
            val inE = edges[i - 1]
            val outE = edges[i]
            when {
                outE.type.isVertical -> {
                    var j = i
                    while (j < edges.size && edges[j].type == outE.type && edges[j].connectorId == outE.connectorId) j++
                    val fromLevel = points[i].level
                    val toLevel = points[j].level
                    val name = outE.name ?: if (outE.type == EdgeType.STAIRS) "the stairs" else "the lift"
                    val floor = graph.floorName(toLevel)
                    if (outE.type == EdgeType.STAIRS) {
                        val dir = if (toLevel > fromLevel) "up" else "down"
                        add(if (toLevel > fromLevel) ManeuverType.TAKE_STAIRS_UP else ManeuverType.TAKE_STAIRS_DOWN, i,
                            "Take $name $dir to $floor")
                    } else {
                        add(ManeuverType.TAKE_ELEVATOR, i, "Take $name to $floor")
                    }
                    if (j < points.size - 1) {
                        // Orientation after the connector: relative to the stair run, or plain for lifts.
                        val exitText = if (outE.type == EdgeType.STAIRS && isHorizontalMove(j - 1) && isHorizontalMove(j)) {
                            val turn = GeoMath.signedTurn(bearing(j - 1), bearing(j))
                            "Leave $name on $floor and ${turnPhrase(turn) ?: "continue straight"}"
                        } else "Exit $name on $floor and follow the corridor"
                        add(ManeuverType.EXIT_CONNECTOR, j, exitText)
                    }
                    i = j + 1
                    continue
                }
                outE.type == EdgeType.PORTAL -> {
                    val entering = points[i + 1].level != OUTDOOR_LEVEL
                    val door = outE.name ?: points[i + 1].name ?: "the entrance"
                    add(if (entering) ManeuverType.ENTER_BUILDING else ManeuverType.EXIT_BUILDING, i,
                        if (entering) "Enter the building through $door" else "Leave the building through $door")
                }
                // No turn calls inside stair/lift cores: those nodes are just geometry helpers.
                points[i].type == NodeType.STAIR || points[i].type == NodeType.ELEVATOR -> Unit
                isHorizontalMove(i - 1) && isHorizontalMove(i) && !inE.type.isVertical -> {
                    val turn = GeoMath.signedTurn(bearing(i - 1), bearing(i))
                    val intoDestination = leadsInto(points, i, destination)
                    if (abs(turn) >= TURN_THRESHOLD_DEG) {
                        val phrase = turnPhrase(turn)!!
                        add(turnType(turn), i, phrase.replaceFirstChar { it.uppercase() } +
                            when {
                                intoDestination -> " into ${destination.name}"
                                else -> landmarkAhead(points, edges, i)?.let { " towards $it" } ?: ""
                            })
                    } else if (intoDestination && points[i + 1].type == NodeType.DOOR) {
                        add(ManeuverType.ENTER_ROOM, i, "Continue straight into ${destination.name}")
                    }
                }
            }
            i++
        }

        add(ManeuverType.ARRIVE, points.size - 1, "You have arrived at ${destination.name} (${graph.floorName(destination.level)})")

        // distanceToNext + drop duplicates at the same point (keep the most informative = later one)
        val dedup = raw.groupBy { it.pointIndex }.map { (_, list) -> list.last() }.sortedBy { it.pointIndex }
        return dedup.mapIndexed { k, m ->
            val next = dedup.getOrNull(k + 1)
            m.copy(distanceToNextM = if (next == null) 0.0 else next.distanceAlongM - m.distanceAlongM)
        }
    }

    /** True if the remaining path from i only steps through the destination's door/room nodes. */
    private fun leadsInto(points: List<RoutePoint>, i: Int, destination: Room): Boolean =
        points.subList(i + 1, points.size).all {
            it.roomId == destination.id && (it.type == NodeType.DOOR || it.type == NodeType.ROOM)
        }

    /** Name of a stair/lift/entrance reached within the next two edges, used as "towards X". */
    private fun landmarkAhead(points: List<RoutePoint>, edges: List<RouteEdge>, i: Int): String? {
        for (k in i until minOf(i + 2, edges.size)) {
            val next = points[k + 1]
            if (next.type == NodeType.STAIR || next.type == NodeType.ELEVATOR) return next.name
            if (edges[k].type == EdgeType.PORTAL) return edges[k].name ?: next.name
        }
        return null
    }

    private fun turnPhrase(turn: Double): String? {
        val a = abs(turn)
        val side = if (turn > 0) "right" else "left"
        return when {
            a < TURN_THRESHOLD_DEG -> null
            a < 60 -> "bear $side"
            a < 135 -> "turn $side"
            a < 170 -> "turn sharp $side"
            else -> "make a U-turn"
        }
    }

    private fun turnType(turn: Double): ManeuverType {
        val a = abs(turn)
        val right = turn > 0
        return when {
            a < 60 -> if (right) ManeuverType.TURN_SLIGHT_RIGHT else ManeuverType.TURN_SLIGHT_LEFT
            a < 135 -> if (right) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT
            a < 170 -> if (right) ManeuverType.TURN_SHARP_RIGHT else ManeuverType.TURN_SHARP_LEFT
            else -> ManeuverType.U_TURN
        }
    }
}
