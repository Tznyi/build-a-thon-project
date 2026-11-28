package com.indoornav.pathfinder

import com.indoornav.pathfinder.geo.LngLat
import com.indoornav.pathfinder.geo.Vec3
import com.indoornav.pathfinder.io.NavGraphParser
import com.indoornav.pathfinder.model.NavGraph
import com.indoornav.pathfinder.model.OUTDOOR_LEVEL
import com.indoornav.pathfinder.model.Room
import com.indoornav.pathfinder.routing.AStarRouter
import com.indoornav.pathfinder.routing.Route
import com.indoornav.pathfinder.routing.RouteOptions
import com.indoornav.pathfinder.routing.RouteProgress
import com.indoornav.pathfinder.routing.RouteProgressTracker
import com.indoornav.pathfinder.routing.RouteStart
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * One-stop API for the app. Works in REAL-WORLD coordinates (lat/lng + floor number), so it can be
 * fed by GPS, BLE beacons or a simulator; the 3D model is only needed if you want to draw on it.
 *
 *   val pf = Pathfinder.fromGeoJson(assets.open("nav_graph.geojson").bufferedReader().readText())
 *   val route = pf.route(fromLat, fromLng, fromFloor = 0, toRoomId = "214")
 *   route.maneuvers.forEach { println(it.text) }          // "Take Stairs A up to Floor 2", ...
 *   val tracker = pf.tracker(route)
 *   val p = pf.update(tracker, lat, lng, floor, accuracyM) // on every new position fix
 *   if (p.isOffRoute) route = pf.route(lat, lng, floor, "214")
 *
 * Floors: 0 = outdoor, 1..3 = building floors. Rooms: ids such as "105", "214", "321".
 * Thread-safety: Pathfinder is immutable and can be shared; a tracker belongs to one route.
 */
class Pathfinder private constructor(val graph: NavGraph) {

    private val router = AStarRouter(graph)

    /** Search rooms by number, name or type ("214", "lab", "toilets"). Empty query = all rooms. */
    fun rooms(query: String = ""): List<Room> = graph.searchRooms(query)

    fun room(id: String): Room? = graph.room(id)

    /** Route from a real-world position (GPS / indoor fix). Throws RoutingException if impossible. */
    fun route(fromLat: Double, fromLng: Double, fromFloor: Int, toRoomId: String, stepFree: Boolean = false): Route =
        router.route(RouteStart.AtPosition(LngLat(fromLng, fromLat), fromFloor), toRoomId, RouteOptions(avoidStairs = stepFree))

    /** Route from one room to another (e.g. "I am in room 105"). */
    fun route(fromRoomId: String, toRoomId: String, stepFree: Boolean = false): Route {
        val from = graph.room(fromRoomId) ?: throw IllegalArgumentException("Unknown room $fromRoomId")
        return router.route(RouteStart.AtNode(from.entryNodeId), toRoomId, RouteOptions(avoidStairs = stepFree))
    }

    /** Full control (walking speed, lift penalty, snap distances ...). */
    fun route(start: RouteStart, toRoomId: String, options: RouteOptions): Route = router.route(start, toRoomId, options)

    /** Live guidance: create one tracker per route, then call [update] on every position fix. */
    fun tracker(route: Route): RouteProgressTracker = RouteProgressTracker(route)

    /**
     * Map-match a real position onto the route.
     * @param floor building floor, 0 outdoors, or null if unknown (plain GPS).
     * Returns distance done/remaining, next instruction index, off-route flag, arrival flag.
     */
    fun update(tracker: RouteProgressTracker, lat: Double, lng: Double, floor: Int?, accuracyM: Double): RouteProgress =
        tracker.update(graph.frame.toLocal(LngLat(lng, lat), graph.elevationOf(floor ?: OUTDOOR_LEVEL)), floor, accuracyM)

    // ------------------------------------------------------------------------------------------
    // Bridge to the 3D model (poc_building.glb)
    // ------------------------------------------------------------------------------------------

    /**
     * Converts a route position to the model's own coordinates (glTF: x = east, y = up, z = south,
     * metres, origin = model origin). Use it to draw the route line on top of the .glb.
     * [liftM] raises the line slightly above the floor so it does not z-fight with the slab.
     */
    fun toModel(pos: Vec3, liftM: Double = 0.15): FloatArray {
        val h = graph.meta.headingDeg * PI / 180.0
        val bx = pos.x * cos(h) - pos.y * sin(h)   // ENU -> building axes
        val by = pos.x * sin(h) + pos.y * cos(h)
        return floatArrayOf(bx.toFloat(), (pos.z + liftM).toFloat(), (-by).toFloat())
    }

    /** The whole route as a 3D polyline in model coordinates, one entry per route point. */
    fun modelPolyline(route: Route, liftM: Double = 0.15): List<FloatArray> = route.points.map { toModel(it.pos, liftM) }

    /** Which model nodes to highlight: the destination room's floor patch, e.g. "F2_Room_206". */
    fun modelNodeFor(roomId: String): String? = graph.room(roomId)?.modelNode

    companion object {
        fun fromGeoJson(geojson: String): Pathfinder = Pathfinder(NavGraphParser.parse(geojson))
    }
}
