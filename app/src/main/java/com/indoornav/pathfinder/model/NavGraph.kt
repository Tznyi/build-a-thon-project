package com.indoornav.pathfinder.model

import com.indoornav.pathfinder.geo.LngLat
import com.indoornav.pathfinder.geo.LocalFrame
import com.indoornav.pathfinder.geo.Vec3

/** Level 0 is always "outdoor". Building storeys are 1..N. */
const val OUTDOOR_LEVEL = 0

enum class NodeType {
    OUTDOOR, ENTRANCE, HALLWAY, DOOR, STAIR, ELEVATOR, ROOM, VIRTUAL;

    companion object {
        fun parse(s: String) = valueOf(s.trim().uppercase())
    }
}

enum class EdgeType {
    WALKWAY, CORRIDOR, DOOR, PORTAL, STAIRS, ELEVATOR, VIRTUAL;

    val isVertical get() = this == STAIRS || this == ELEVATOR

    companion object {
        fun parse(s: String) = valueOf(s.trim().uppercase())
    }
}

data class NavNode(
    val id: String,
    val type: NodeType,
    val level: Int,
    val lngLat: LngLat,
    /** Local ENU metres; z = finished-floor elevation of [level] (0 outdoors). */
    val pos: Vec3,
    val name: String? = null,
    val connectorId: String? = null,
    val roomId: String? = null,
)

/** Directed edge (bidirectional GeoJSON edges are expanded into two of these). */
data class NavEdge(
    val id: String,
    val from: String,
    val to: String,
    val type: EdgeType,
    /** 3D length in metres (stairs include the rise). */
    val lengthM: Double,
    val accessible: Boolean = true,
    val connectorId: String? = null,
    val name: String? = null,
)

data class FloorInfo(val level: Int, val name: String, val elevationM: Double, val heightM: Double)

data class Room(
    val id: String,
    val name: String,
    val level: Int,
    val category: String,
    val entryNodeId: String,
    val polygon: List<LngLat>,
    val centroid: LngLat,
    val searchable: Boolean = true,
    /** Name of the matching node in poc_building.glb (e.g. "F2_Room_206"), null for stairs/lifts. */
    val modelNode: String? = null,
)

data class BuildingMeta(
    val id: String,
    val name: String,
    val anchor: LngLat,
    val anchorAltM: Double,
    val headingDeg: Double,
    /** Footprint ring in WGS84 (closed not required). */
    val footprint: List<LngLat>,
)

class NavGraph(
    val meta: BuildingMeta,
    val frame: LocalFrame,
    val floors: List<FloorInfo>,
    val nodes: Map<String, NavNode>,
    /** Authored (undirected-or-directed) edges as listed in the file, for rendering and snapping. */
    val authoredEdges: List<AuthoredEdge>,
    private val adjacency: Map<String, List<NavEdge>>,
    val rooms: List<Room>,
) {
    data class AuthoredEdge(val edge: NavEdge, val bidirectional: Boolean)

    private val roomsById = rooms.associateBy { it.id }
    private val floorsByLevel = floors.associateBy { it.level }

    val buildingLevels: List<Int> = floors.map { it.level }.filter { it != OUTDOOR_LEVEL }.sorted()
    val footprintLocal: List<Vec3> by lazy { meta.footprint.map { frame.toLocal(it) } }

    fun edgesFrom(nodeId: String): List<NavEdge> = adjacency[nodeId].orEmpty()
    fun node(id: String): NavNode = nodes[id] ?: error("Unknown node $id")
    fun room(id: String): Room? = roomsById[id]
    fun floor(level: Int): FloorInfo? = floorsByLevel[level]
    fun elevationOf(level: Int): Double = floorsByLevel[level]?.elevationM ?: 0.0
    fun floorName(level: Int): String = floorsByLevel[level]?.name ?: if (level == OUTDOOR_LEVEL) "Outdoor" else "Floor $level"

    fun searchRooms(query: String): List<Room> {
        val q = query.trim().lowercase()
        val all = rooms.filter { it.searchable }
        if (q.isEmpty()) return all.sortedWith(compareBy({ it.level }, { it.id }))
        return all.filter { it.id.lowercase().contains(q) || it.name.lowercase().contains(q) || it.category.lowercase().contains(q) }
            .sortedWith(compareBy({ !it.id.lowercase().startsWith(q) }, { it.level }, { it.id }))
    }
}
