package com.indoornav.pathfinder.io

import com.indoornav.pathfinder.geo.GeoMath
import com.indoornav.pathfinder.geo.LngLat
import com.indoornav.pathfinder.geo.LocalFrame
import com.indoornav.pathfinder.model.BuildingMeta
import com.indoornav.pathfinder.model.EdgeType
import com.indoornav.pathfinder.model.FloorInfo
import com.indoornav.pathfinder.model.NavEdge
import com.indoornav.pathfinder.model.NavGraph
import com.indoornav.pathfinder.model.NavNode
import com.indoornav.pathfinder.model.NodeType
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import com.indoornav.pathfinder.model.Room
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class NavGraphFormatException(val problems: List<String>) :
    IllegalArgumentException("Invalid nav graph:\n - " + problems.joinToString("\n - "))

/**
 * Parses the multi-floor navigation GeoJSON (schema_version 1, see README §3).
 * Uses the kotlinx.serialization JSON *tree* API only, so no compiler plugin is needed.
 */
object NavGraphParser {

    fun parse(geojson: String): NavGraph {
        val root = Json.parseToJsonElement(geojson).jsonObject
        val problems = mutableListOf<String>()
        require(root.str("type") == "FeatureCollection") { "Root must be a FeatureCollection" }

        val meta = root["nav_meta"]?.jsonObject ?: throw NavGraphFormatException(listOf("Missing nav_meta"))
        val schema = meta["schema_version"]?.jsonPrimitive?.int ?: 0
        if (schema != 1) problems += "Unsupported schema_version $schema (expected 1)"

        val anchorObj = meta["anchor"]!!.jsonObject
        val anchor = LngLat(anchorObj["lng"]!!.jsonPrimitive.double, anchorObj["lat"]!!.jsonPrimitive.double)
        val frame = LocalFrame(anchor)
        val heading = meta["heading_deg"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val floors = meta["floors"]!!.jsonArray.map {
            val o = it.jsonObject
            FloorInfo(o["level"]!!.jsonPrimitive.int, o.str("name") ?: "", o["elevation_m"]!!.jsonPrimitive.double,
                o["height_m"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
        }.let { list -> if (list.none { it.level == OUTDOOR_LEVEL }) list + FloorInfo(0, "Outdoor", 0.0, 0.0) else list }
        val elevation = floors.associate { it.level to it.elevationM }

        val footprint = meta["footprint_local_m"]?.jsonArray?.map {
            val xy = it.jsonArray
            frame.toLngLat(frame.buildingToEnu(xy[0].jsonPrimitive.double, xy[1].jsonPrimitive.double, heading))
        }.orEmpty()

        val buildingMeta = BuildingMeta(
            id = meta.str("building_id") ?: "BUILDING",
            name = meta.str("building_name") ?: "Building",
            anchor = anchor,
            anchorAltM = anchorObj["alt_m"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            headingDeg = heading,
            footprint = footprint,
        )

        val features = root["features"]!!.jsonArray.map { it.jsonObject }
        val nodes = LinkedHashMap<String, NavNode>()
        val rawEdges = mutableListOf<JsonObject>()
        val rawRooms = mutableListOf<JsonObject>()

        for (f in features) {
            val p = f["properties"]!!.jsonObject
            when (p.str("feature_type")) {
                "node" -> {
                    val id = p.str("id")
                    if (id == null) { problems += "node without id"; continue }
                    val level = p["level"]!!.jsonPrimitive.int
                    val c = f["geometry"]!!.jsonObject["coordinates"]!!.jsonArray
                    val ll = LngLat(c[0].jsonPrimitive.double, c[1].jsonPrimitive.double)
                    if (level !in elevation) problems += "node $id uses undeclared level $level"
                    val z = p["z_m"]?.jsonPrimitive?.doubleOrNull ?: (elevation[level] ?: 0.0)
                    if (nodes.containsKey(id)) problems += "duplicate node id $id"
                    nodes[id] = NavNode(
                        id = id,
                        type = runCatching { NodeType.parse(p.str("node_type")!!) }
                            .getOrElse { problems += "node $id: bad node_type"; NodeType.HALLWAY },
                        level = level,
                        lngLat = ll,
                        pos = frame.toLocal(ll, z),
                        name = p.str("name"),
                        connectorId = p.str("connector_id"),
                        roomId = p.str("room_id"),
                    )
                }
                "edge" -> rawEdges += f
                "room" -> rawRooms += f
                null -> problems += "feature without feature_type"
                else -> Unit // forward compatible: ignore unknown feature types (pois, beacons, ...)
            }
        }

        val adjacency = HashMap<String, MutableList<NavEdge>>()
        val authored = mutableListOf<NavGraph.AuthoredEdge>()
        for (f in rawEdges) {
            val p = f["properties"]!!.jsonObject
            val id = p.str("id") ?: "edge#${authored.size}"
            val a = nodes[p.str("from")]
            val b = nodes[p.str("to")]
            if (a == null || b == null) {
                problems += "edge $id references unknown node(s) ${p.str("from")} -> ${p.str("to")}"; continue
            }
            val type = runCatching { EdgeType.parse(p.str("edge_type")!!) }.getOrNull()
            if (type == null) { problems += "edge $id: bad edge_type"; continue }
            if (type.isVertical && a.level == b.level) problems += "vertical edge $id must change level"
            if (!type.isVertical && type != EdgeType.PORTAL && a.level != b.level) problems += "edge $id changes level but is $type"
            val bidirectional = p["bidirectional"]?.jsonPrimitive?.booleanOrNull ?: true
            val e = NavEdge(
                id = id, from = a.id, to = b.id, type = type,
                lengthM = p["length_m"]?.jsonPrimitive?.doubleOrNull ?: a.pos.dist(b.pos),
                accessible = p["accessible"]?.jsonPrimitive?.booleanOrNull ?: (type != EdgeType.STAIRS),
                connectorId = p.str("connector_id"),
                name = p.str("name"),
            )
            authored += NavGraph.AuthoredEdge(e, bidirectional)
            adjacency.getOrPut(a.id) { mutableListOf() } += e
            if (bidirectional) adjacency.getOrPut(b.id) { mutableListOf() } += e.copy(id = "$id~r", from = b.id, to = a.id)
        }

        val rooms = rawRooms.mapNotNull { f ->
            val p = f["properties"]!!.jsonObject
            val id = p.str("id") ?: return@mapNotNull null.also { problems += "room without id" }
            val entry = p.str("entry_node")
            if (entry == null || entry !in nodes) {
                problems += "room $id: entry_node '$entry' not found"; return@mapNotNull null
            }
            val ring = f["geometry"]!!.jsonObject["coordinates"]!!.jsonArray[0].jsonArray.map {
                val c = it.jsonArray
                LngLat(c[0].jsonPrimitive.double, c[1].jsonPrimitive.double)
            }
            val cLocal = GeoMath.centroid(ring.map { frame.toLocal(it) })
            Room(
                id = id, name = p.str("name") ?: id, level = p["level"]!!.jsonPrimitive.int,
                category = p.str("category") ?: "room", entryNodeId = entry, polygon = ring,
                centroid = frame.toLngLat(cLocal), searchable = p["searchable"]?.jsonPrimitive?.booleanOrNull ?: true,
                modelNode = p.str("model_node"),
            )
        }

        // Connectivity sanity: every node should have at least one edge.
        nodes.keys.filter { adjacency[it].isNullOrEmpty() && authored.none { e -> e.edge.to == it } }
            .forEach { problems += "node $it is isolated" }

        if (problems.isNotEmpty()) throw NavGraphFormatException(problems)
        return NavGraph(buildingMeta, frame, floors.sortedBy { it.level }, nodes, authored, adjacency, rooms)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonElement)?.takeIf { it !is JsonNull && it !is JsonArray && it !is JsonObject }?.jsonPrimitive?.content
}
