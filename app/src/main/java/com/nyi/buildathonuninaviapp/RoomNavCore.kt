package com.nyi.buildathonuninaviapp

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// =================================================================================================
// Pure Kotlin (no Android): room layout, grid A* pathfinding, guidance text, 3D camera maths.
// Units: metres. x = across the room (west -> east), y = into the room (door -> stage), z = up.
// =================================================================================================

data class P(val x: Double, val y: Double) {
    operator fun plus(o: P) = P(x + o.x, y + o.y)
    operator fun minus(o: P) = P(x - o.x, y - o.y)
    operator fun times(s: Double) = P(x * s, y * s)
    fun len() = hypot(x, y)
    fun dist(o: P) = (this - o).len()
}

enum class Kind { WALL, STAND_TABLE, LOW_TABLE, CLASSROOM, ROOM_WALL }

data class Box(val name: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val h: Double, val kind: Kind)

/** p = where you end up; door = door opening (rooms only); approach = corridor spot in front of the door. */
data class Target(val name: String, val p: P, val door: P? = null, val approach: P? = null)

/**
 * The hall (traced from the floor-plan sketch) plus the corridor and rooms beyond it.
 * Hall: entrance on the west wall, stand-up + short tables, walking lane to the corridor.
 * Corridor: runs east between SMB100 (north) and SMB101 (south) to SMB102-SMB106.
 * MEASURE THE HALL LENGTH and set HALL_LENGTH_M; the hall part scales from it.
 */
object Room {
    const val HALL_LENGTH_M = 13.0                       // <-- measure and change this
    private const val PX0 = 49.0; private const val PY1 = 679.0; private const val PW = 932.0; private const val PH = 572.0
    private const val S = HALL_LENGTH_M / PW
    private fun mx(px: Double) = (px - PX0) * S
    private fun my(py: Double) = (PY1 - py) * S
    private fun rect(name: String, x0: Double, y0: Double, x1: Double, y1: Double, h: Double, k: Kind) =
        Box(name, mx(x0), my(y1), mx(x1), my(y0), h, k)
    private fun at(px: Double, py: Double) = P(mx(px), my(py))

    val D = PH * S                          // building depth (y)
    val W = 26.0                            // hall + east wing (x)
    const val WALL_H = 2.6
    private const val T = 0.15
    private const val RT = 0.12             // room wall thickness
    val DOOR = my(477.0) to my(333.0)       // main entrance gap on the west wall

    // corridor between the classrooms, continuing east
    val CORR_Y0 = my(456.0); val CORR_Y1 = my(343.0)
    private val corrMid = (CORR_Y0 + CORR_Y1) / 2

    /** A room off the corridor: walls with a 1 m door gap on the corridor side. */
    private class R(val name: String, val x0: Double, val x1: Double, val y0: Double, val y1: Double, val doorX: Double)

    private val rooms = listOf(
        R("SMB100", mx(675.0), 13.0, CORR_Y1, my(145.0), 10.2),
        R("SMB101", mx(675.0), 13.0, my(654.0), CORR_Y0, 10.2),
        R("SMB102", 13.0, 18.0, CORR_Y1, D, 15.4),
        R("SMB103", 18.0, 20.5, CORR_Y1, D, 19.2),
        R("SMB103a", 20.5, 23.0, CORR_Y1, D, 21.7),
        R("SMB104", 23.0, W, CORR_Y1, D, 24.4),
        R("SMB105", 13.0, 19.5, 0.0, CORR_Y0, 16.2),
        R("SMB106", 19.5, W, 0.0, CORR_Y0, 22.6),
    )

    val boxes: List<Box> = buildList {
        add(Box("Wall S", 0.0, -T, W, 0.0, WALL_H, Kind.WALL))
        add(Box("Wall N", 0.0, D, W, D + T, WALL_H, Kind.WALL))
        add(Box("Wall E", W, 0.0, W + T, D, WALL_H, Kind.WALL))
        add(Box("Wall W1", -T, 0.0, 0.0, DOOR.first, WALL_H, Kind.WALL))
        add(Box("Wall W2", -T, DOOR.second, 0.0, D, WALL_H, Kind.WALL))
        for ((i, x) in listOf(187.0, 295.0, 403.0, 511.0).withIndex()) {
            add(rect("Stand table T${i + 1}", x, 147.0, x + 56, 262.0, 1.1, Kind.STAND_TABLE))
            add(rect("Stand table B${i + 1}", x, 535.0, x + 56, 650.0, 1.1, Kind.STAND_TABLE))
        }
        for ((i, x) in listOf(181.0, 323.0, 459.0).withIndex()) {
            add(rect("Short table T${i + 1}", x, 300.0, x + 99, 343.0, 0.45, Kind.LOW_TABLE))
            add(rect("Short table B${i + 1}", x, 456.0, x + 99, 498.0, 0.45, Kind.LOW_TABLE))
        }
        for (r in rooms) {
            val north = r.y0 >= CORR_Y1 - 1e-6          // room north of corridor -> door on its south wall
            val dy = if (north) r.y0 else r.y1
            // door wall (split around the door)
            add(Box("${r.name} wall", r.x0, dy - RT / 2, r.doorX - 0.5, dy + RT / 2, WALL_H, Kind.ROOM_WALL))
            add(Box("${r.name} wall", r.doorX + 0.5, dy - RT / 2, r.x1, dy + RT / 2, WALL_H, Kind.ROOM_WALL))
            val oy = if (north) r.y1 else r.y0
            add(Box("${r.name} wall", r.x0, oy - RT / 2, r.x1, oy + RT / 2, WALL_H, Kind.ROOM_WALL))
            add(Box("${r.name} wall", r.x0 - RT / 2, r.y0, r.x0 + RT / 2, r.y1, WALL_H, Kind.ROOM_WALL))
            add(Box("${r.name} wall", r.x1 - RT / 2, r.y0, r.x1 + RT / 2, r.y1, WALL_H, Kind.ROOM_WALL))
        }
    }

    /** Floor tints for the map. */
    val roomFloors: List<Pair<String, DoubleArray>> = rooms.map { it.name to doubleArrayOf(it.x0, it.x1, it.y0, it.y1) }

    val targets: List<Target> = rooms.map { r ->
        val north = r.y0 >= CORR_Y1 - 1e-6
        val dy = if (north) r.y0 else r.y1
        val inside = P(r.doorX, if (north) dy + 1.4 else dy - 1.4)
        Target(r.name, inside, door = P(r.doorX, dy), approach = P(r.doorX, corrMid))
    } + listOf(
        Target("Short tables", at(370.0, 400.0)),
        Target("Stand tables (top)", at(621.0, 205.0)),
        Target("Stand tables (bottom)", at(621.0, 592.0)),
        Target("Entrance", at(75.0, 405.0)),
    )

    val start = at(80.0, 405.0)
    const val ENTRY_HEADING = 90.0
}

/** 8-connected A* on an occupancy grid, with clearance around obstacles and path smoothing. */
class GridPlanner(private val cell: Double = 0.2, private val clearance: Double = 0.3) {
    private val nx = (Room.W / cell).roundToInt()
    private val ny = (Room.D / cell).roundToInt()
    private val blocked = BooleanArray(nx * ny)

    init {
        for (j in 0 until ny) for (i in 0 until nx) {
            val c = center(i, j)
            blocked[j * nx + i] = isBlocked(c, clearance)
        }
    }

    private fun center(i: Int, j: Int) = P((i + 0.5) * cell, (j + 0.5) * cell)
    private fun idx(p: P) = (p.x / cell).toInt().coerceIn(0, nx - 1) to (p.y / cell).toInt().coerceIn(0, ny - 1)

    /** True if a body of radius [r] at [p] would hit a wall/obstacle (doorway gap is open). */
    fun isBlocked(p: P, r: Double = 0.25): Boolean {
        if (p.y < r || p.y > Room.D - r || p.x > Room.W - r) return true
        if (p.x < r && !(p.y > Room.DOOR.first + r && p.y < Room.DOOR.second - r && p.x > -0.3)) return true
        return Room.boxes.any { b -> b.kind != Kind.WALL && p.x > b.x0 - r && p.x < b.x1 + r && p.y > b.y0 - r && p.y < b.y1 + r }
    }

    /** Cells you can actually walk to from the entrance (flood fill, same moves as the router). */
    private val reachable: BooleanArray by lazy {
        val r = BooleanArray(nx * ny)
        val (si, sj) = idx(Room.start).let { nearestFree(it.first, it.second) } ?: return@lazy r
        val q = ArrayDeque<Int>(); q.add(sj * nx + si); r[sj * nx + si] = true
        while (q.isNotEmpty()) {
            val k = q.removeFirst(); val i = k % nx; val j = k / nx
            for ((di, dj) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val a = i + di; val b = j + dj
                if (free(a, b) && !r[b * nx + a]) { r[b * nx + a] = true; q.add(b * nx + a) }
            }
        }
        r
    }

    /** Where a tapped point should really go: itself if reachable, else the nearest reachable spot. */
    fun nearestWalkable(p: P): P? {
        val (i, j) = idx(p)
        if (p.x in 0.0..Room.W && p.y in 0.0..Room.D && reachable[j * nx + i] && !isBlocked(p, 0.2)) return p
        var best = -1; var bestD = Double.MAX_VALUE
        for (k in 0 until nx * ny) if (reachable[k]) {
            val d = center(k % nx, k / nx).dist(p)
            if (d < bestD) { bestD = d; best = k }
        }
        return if (best < 0) null else center(best % nx, best / nx)
    }

    private fun free(i: Int, j: Int) = i in 0 until nx && j in 0 until ny && !blocked[j * nx + i]

    private fun nearestFree(i0: Int, j0: Int): Pair<Int, Int>? {
        if (free(i0, j0)) return i0 to j0
        for (rad in 1..12) for (dj in -rad..rad) for (di in -rad..rad) {
            if (max(abs(di), abs(dj)) != rad) continue
            if (free(i0 + di, j0 + dj)) return (i0 + di) to (j0 + dj)
        }
        return null
    }

    /** Smoothed polyline from [from] to [to], or null if unreachable. */
    fun plan(from: P, to: P): List<P>? {
        val (si, sj) = idx(from).let { nearestFree(it.first, it.second) } ?: return null
        val (gi, gj) = idx(to).let { nearestFree(it.first, it.second) } ?: return null
        val n = nx * ny
        val g = DoubleArray(n) { Double.POSITIVE_INFINITY }
        val came = IntArray(n) { -1 }
        val closed = BooleanArray(n)
        val s = sj * nx + si
        val goal = gj * nx + gi
        fun h(k: Int): Double {
            val dx = abs(k % nx - gi).toDouble(); val dy = abs(k / nx - gj).toDouble()
            return (dx + dy + (sqrt(2.0) - 2) * min(dx, dy)) * cell // octile
        }
        val open = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        g[s] = 0.0; open.add(h(s) to s)
        while (open.isNotEmpty()) {
            val k = open.poll().second
            if (closed[k]) continue
            if (k == goal) break
            closed[k] = true
            val i = k % nx; val j = k / nx
            for (dj in -1..1) for (di in -1..1) {
                if (di == 0 && dj == 0) continue
                val a = i + di; val b = j + dj
                if (!free(a, b)) continue
                if (di != 0 && dj != 0 && (!free(i + di, j) || !free(i, j + dj))) continue // no corner cutting
                val nk = b * nx + a
                val ng = g[k] + cell * if (di != 0 && dj != 0) sqrt(2.0) else 1.0
                if (ng < g[nk]) { g[nk] = ng; came[nk] = k; open.add(ng + h(nk) to nk) }
            }
        }
        if (g[goal].isInfinite()) return null
        val cells = ArrayList<P>()
        var k = goal
        while (k != -1) { cells.add(center(k % nx, k / nx)); k = came[k] }
        cells.reverse()
        val raw = listOf(from) + cells.drop(1).dropLast(1) + listOf(to)
        return smooth(raw)
    }

    /**
     * Corridor-style route: only straight legs and right-angle turns (each turn costs [turnCost] m),
     * so it reads as "walk N steps, turn left". Returns corner points from [from] to [to].
     */
    fun planOrtho(from: P, to: P, turnCost: Double = 1.5): List<P>? {
        val (si, sj) = idx(from).let { nearestFree(it.first, it.second) } ?: return null
        val (gi, gj) = idx(to).let { nearestFree(it.first, it.second) } ?: return null
        val dx = intArrayOf(1, 0, -1, 0); val dy = intArrayOf(0, 1, 0, -1)
        val n = nx * ny * 4
        val g = DoubleArray(n) { Double.POSITIVE_INFINITY }
        val came = IntArray(n) { -1 }
        val open = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        fun h(i: Int, j: Int) = (abs(i - gi) + abs(j - gj)) * cell
        for (d in 0..3) { val st = (sj * nx + si) * 4 + d; g[st] = 0.0; open.add(h(si, sj) to st) }
        var end = -1
        while (open.isNotEmpty()) {
            val (f, st) = open.poll()
            val k = st / 4; val d = st % 4; val i = k % nx; val j = k / nx
            if (f - h(i, j) > g[st] + 1e-9) continue
            if (i == gi && j == gj) { end = st; break }
            for (nd in 0..3) {
                val a = i + dx[nd]; val b = j + dy[nd]
                if (!free(a, b)) continue
                val ns = (b * nx + a) * 4 + nd
                val ng = g[st] + cell + if (nd != d) turnCost else 0.0
                if (ng < g[ns]) { g[ns] = ng; came[ns] = st; open.add(ng + h(a, b) to ns) }
            }
        }
        if (end < 0) return null
        val cells = ArrayList<P>()
        var st = end
        while (st != -1) { val k = st / 4; cells.add(center(k % nx, k / nx)); st = came[st] }
        cells.reverse()
        // keep only the corners
        val corners = mutableListOf(cells.first())
        for (q in 1 until cells.lastIndex) {
            val a = cells[q - 1]; val b = cells[q]; val c = cells[q + 1]
            if ((b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) != 0.0) corners.add(b)
        }
        corners.add(cells.last())
        return listOf(from) + corners.drop(1).dropLast(1) + listOf(to)
    }

    private fun lineFree(a: P, b: P): Boolean {
        val steps = (a.dist(b) / 0.05).toInt() + 1
        for (k in 0..steps) {
            val p = a + (b - a) * (k.toDouble() / steps)
            val (i, j) = idx(p)
            if (!free(i, j) && p.dist(a) > cell && p.dist(b) > cell) return false
        }
        return true
    }

    /** String-pulling: keep only the corners needed to stay clear of obstacles. */
    private fun smooth(pts: List<P>): List<P> {
        if (pts.size <= 2) return pts
        val out = mutableListOf(pts.first())
        var anchor = 0
        while (anchor < pts.lastIndex) {
            var far = anchor + 1
            for (k in pts.lastIndex downTo anchor + 1) if (lineFree(pts[anchor], pts[k])) { far = k; break }
            out.add(pts[far]); anchor = far
        }
        return out
    }
}

fun pathLength(path: List<P>) = path.zipWithNext().sumOf { (a, b) -> a.dist(b) }

/** Compass-free heading in degrees: 0 = towards the stage (+y), 90 = towards +x. */
fun headingDeg(a: P, b: P) = Math.toDegrees(atan2(b.x - a.x, b.y - a.y))

fun turnDeg(fromDeg: Double, toDeg: Double): Double {
    var d = (toDeg - fromDeg) % 360.0
    if (d > 180) d -= 360.0
    if (d <= -180) d += 360.0
    return d
}

data class Guidance(val text: String, val remainingM: Double, val arrived: Boolean)

/** Turn-by-turn text for the user standing at path[0] facing [userHeading]. */
fun guidance(path: List<P>?, userHeading: Double, targetName: String): Guidance {
    if (path == null) return Guidance("No route to $targetName", 0.0, false)
    val remaining = pathLength(path)
    if (remaining < 0.5) return Guidance("You have arrived at $targetName", remaining, true)
    val first = path[1]
    val legLen = path[0].dist(first)
    val turnNow = turnDeg(userHeading, headingDeg(path[0], first))
    val face = when {
        abs(turnNow) < 30 -> "Go straight"
        abs(turnNow) > 150 -> "Turn around"
        turnNow > 0 -> "Turn right"
        else -> "Turn left"
    }
    if (path.size == 2) return Guidance("$face · $targetName in ${fmt(legLen)}", remaining, false)
    val next = turnDeg(headingDeg(path[0], first), headingDeg(first, path[2]))
    val then = when {
        abs(next) < 30 -> "continue"
        next > 0 -> "turn right"
        else -> "turn left"
    }
    return Guidance("$face, walk ${fmt(legLen)}, then $then", remaining, false)
}

fun fmt(m: Double) = if (m < 10) "%.1f m".format(m) else "${m.roundToInt()} m"

// ----------------------------------------------------------------------------------------------
// 3D camera (orbit around the room centre) - projection and floor picking for the Canvas renderer
// ----------------------------------------------------------------------------------------------
data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun times(s: Double) = V3(x * s, y * s, z * s)
    infix fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm(): V3 { val l = sqrt(this dot this); return V3(x / l, y / l, z / l) }
}

class Camera(val yawDeg: Double, val pitchDeg: Double, val dist: Double, val w: Float, val h: Float) {
    private val target = V3(Room.W / 2, Room.D / 2, 0.0)
    val eye: V3
    private val f: V3
    private val r: V3
    private val u: V3
    private val focal = min(w, h) * 1.15

    init {
        val y = Math.toRadians(yawDeg); val p = Math.toRadians(pitchDeg)
        eye = target + V3(dist * cos(p) * sin(y), -dist * cos(p) * cos(y), dist * sin(p))
        f = (target - eye).norm()
        r = (f cross V3(0.0, 0.0, 1.0)).norm()
        u = r cross f
    }

    /** Screen x, y and depth; null if behind the camera. */
    fun project(p: V3): Triple<Float, Float, Double>? {
        val d = p - eye
        val zc = d dot f
        if (zc < 0.1) return null
        return Triple((w / 2 + (d dot r) / zc * focal).toFloat(), (h / 2 - (d dot u) / zc * focal).toFloat(), zc)
    }

    fun depth(p: V3) = (p - eye) dot f

    /** Where a screen tap hits the floor (z = 0). */
    fun floorAt(sx: Float, sy: Float): P? {
        val dir = f + r * ((sx - w / 2) / focal) + u * (-(sy - h / 2) / focal)
        if (dir.z >= -1e-6) return null
        val t = -eye.z / dir.z
        return P(eye.x + dir.x * t, eye.y + dir.y * t)
    }
}

/** A filled polygon ready to draw, with depth for painter's sorting. */
data class Face(val pts: List<V3>, val kind: Kind, val shade: Double, val depth: Double)

/** Visible faces of every box (back faces culled), sorted far -> near. */
fun buildFaces(cam: Camera): List<Face> {
    val out = ArrayList<Face>()
    for (b in Room.boxes) {
        val z = b.h
        val c = listOf(V3(b.x0, b.y0, 0.0), V3(b.x1, b.y0, 0.0), V3(b.x1, b.y1, 0.0), V3(b.x0, b.y1, 0.0))
        val top = c.map { V3(it.x, it.y, z) }
        val faces = listOf(
            Triple(top, V3(0.0, 0.0, 1.0), 1.0),
            Triple(listOf(c[0], c[1], top[1], top[0]), V3(0.0, -1.0, 0.0), 0.85),
            Triple(listOf(c[1], c[2], top[2], top[1]), V3(1.0, 0.0, 0.0), 0.72),
            Triple(listOf(c[2], c[3], top[3], top[2]), V3(0.0, 1.0, 0.0), 0.62),
            Triple(listOf(c[3], c[0], top[0], top[3]), V3(-1.0, 0.0, 0.0), 0.78),
        )
        for ((pts, n, shade) in faces) {
            val centre = V3(pts.sumOf { it.x } / 4, pts.sumOf { it.y } / 4, pts.sumOf { it.z } / 4)
            if ((cam.eye - centre) dot n <= 0) continue
            out.add(Face(pts, b.kind, shade, cam.depth(centre)))
        }
    }
    return out.sortedByDescending { it.depth }
}


// ----------------------------------------------------------------------------------------------
// Stage-by-stage guidance: "Walk 10 steps" -> user taps Done -> "Turn left, then walk 6 steps" ...
// ----------------------------------------------------------------------------------------------
const val STEP_LENGTH_M = 0.7

data class Stage(val text: String, val end: P, val endHeading: Double, val turn: Double)

private fun turnWord(t: Double) = when {
    abs(t) < 30 -> null
    abs(t) > 150 -> "Turn around"
    t > 0 -> "Turn right"
    else -> "Turn left"
}

fun steps(m: Double) = maxOf(1, (m / STEP_LENGTH_M).roundToInt()).let { if (it == 1) "1 step" else "$it steps" }

fun buildStages(from: P, heading: Double, target: Target, planner: GridPlanner): List<Stage>? {
    val goal = target.approach ?: target.p
    val path = planner.planOrtho(from, goal) ?: return null
    val out = mutableListOf<Stage>()
    var h = heading
    var cur = from
    val legs = path.zipWithNext().filter { (a, b) -> a.dist(b) >= 0.3 }
    val maxChunk = 12 * STEP_LENGTH_M
    // starting inside a room? the first stage then says "out of SMB102"
    val startRoom = Room.roomFloors.firstOrNull { (_, r) -> from.x in r[0]..r[1] && from.y in r[2]..r[3] }?.first
    for ((n, leg) in legs.withIndex()) {
        val (_, b) = leg
        val sh = headingDeg(cur, b)
        val t = turnDeg(h, sh)
        val legLen = cur.dist(b)
        val chunks = maxOf(1, kotlin.math.ceil(legLen / maxChunk).toInt())
        val a0 = cur
        for (c in 1..chunks) {
            val end = if (c == chunks) b else a0 + (b - a0) * (c.toDouble() / chunks)
            val len = cur.dist(end)
            val lastOfAll = n == legs.lastIndex && c == chunks
            val tail = when {
                lastOfAll && target.door == null -> " to reach ${target.name}"
                else -> landmarkNear(end, sh, target, startRoom)?.let { ". $it" } ?: ""
            }
            val leaving = if (n == 0 && c == 1 && startRoom != null) " out of $startRoom" else ""
            val text = when {
                leaving.isNotEmpty() && turnWord(t) != null -> "${turnWord(t)}, then walk ${steps(len)}$leaving$tail"
                leaving.isNotEmpty() -> "Walk ${steps(len)}$leaving$tail"
                c == 1 && turnWord(t) != null -> "${turnWord(t)}, then walk ${steps(len)}$tail"
                c == 1 -> "Walk straight ahead ${steps(len)}$tail"
                else -> "Keep walking ${steps(len)}$tail"
            }
            out += Stage(text, end, sh, if (c == 1) t else 0.0)
            cur = end
        }
        h = sh
    }
    val door = target.door
    if (door != null) {
        val sh = headingDeg(cur, door)
        val t = turnDeg(h, sh)
        val face = turnWord(t)?.let { "$it to face the door" } ?: "The door is in front of you"
        out += Stage("$face. Open the door and enter ${target.name}", door, sh, t)
        out += Stage("Walk ${steps(door.dist(target.p))} into ${target.name}", target.p, headingDeg(door, target.p), 0.0)
    }
    return out
}

/** "Classroom A is on your left" for a room door within 1.5 m of where a stage ends. */
private fun landmarkNear(p: P, heading: Double, target: Target, exclude: String? = null): String? {
    val t = Room.targets.filter { it.door != null && it.name != target.name && it.name != exclude }
        .minByOrNull { it.door!!.dist(p) }?.takeIf { it.door!!.dist(p) < 1.5 } ?: return null
    val side = turnDeg(heading, headingDeg(p, t.door!!))
    return "${t.name} is on your ${if (side > 0) "right" else "left"}"
}

/** Human name for where a point is: "SMB102", "the hall", "the corridor". */
fun placeName(p: P): String =
    Room.roomFloors.firstOrNull { (_, r) -> p.x in r[0]..r[1] && p.y in r[2]..r[3] }?.first
        ?: if (p.x > 8.7 && p.y in Room.CORR_Y0..Room.CORR_Y1) "the corridor" else "the hall"
