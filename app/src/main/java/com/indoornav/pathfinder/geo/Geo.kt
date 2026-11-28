package com.indoornav.pathfinder.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** WGS84 coordinate. Longitude first, like GeoJSON. */
data class LngLat(val lng: Double, val lat: Double)

/**
 * Local East-North-Up position in metres relative to the building anchor.
 * x = east, y = north, z = up (above Floor 1 finished-floor level).
 */
data class Vec3(val x: Double, val y: Double, val z: Double = 0.0) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    fun length() = sqrt(x * x + y * y + z * z)
    fun length2D() = hypot(x, y)
    fun dist(o: Vec3) = (this - o).length()
    fun dist2D(o: Vec3) = hypot(x - o.x, y - o.y)
    fun lerp(o: Vec3, t: Double) = Vec3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t)
}

/**
 * Equirectangular local tangent plane around an anchor. Error is millimetres within a
 * few hundred metres, which is far below indoor positioning error.
 * The Python tool (tools/build_nav_graph.py) uses exactly the same formulas.
 */
class LocalFrame(val anchor: LngLat) {
    private val phi = anchor.lat * PI / 180.0
    val metersPerDegLat = 111132.92 - 559.82 * cos(2 * phi) + 1.175 * cos(4 * phi) - 0.0023 * cos(6 * phi)
    val metersPerDegLng = 111412.84 * cos(phi) - 93.5 * cos(3 * phi) + 0.118 * cos(5 * phi)

    fun toLocal(p: LngLat, z: Double = 0.0) = Vec3(
        (p.lng - anchor.lng) * metersPerDegLng,
        (p.lat - anchor.lat) * metersPerDegLat,
        z,
    )

    fun toLngLat(v: Vec3) = LngLat(
        anchor.lng + v.x / metersPerDegLng,
        anchor.lat + v.y / metersPerDegLat,
    )

    /** Building-local (x along building +X, y along building +Y) to ENU, heading = bearing of building +Y. */
    fun buildingToEnu(x: Double, y: Double, headingDeg: Double): Vec3 {
        val h = headingDeg * PI / 180.0
        return Vec3(x * cos(h) + y * sin(h), -x * sin(h) + y * cos(h))
    }
}

object GeoMath {
    /** Compass bearing in degrees [0, 360) of the horizontal vector a -> b. */
    fun bearingDeg(a: Vec3, b: Vec3): Double {
        val d = atan2(b.x - a.x, b.y - a.y) * 180.0 / PI
        return (d + 360.0) % 360.0
    }

    /** Signed turn from heading `inDeg` to heading `outDeg`, in (-180, 180]; positive = right. */
    fun signedTurn(inDeg: Double, outDeg: Double): Double {
        var d = (outDeg - inDeg) % 360.0
        if (d <= -180.0) d += 360.0
        if (d > 180.0) d -= 360.0
        return d
    }

    fun compass(bearing: Double): String {
        val names = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
        return names[(((bearing % 360) + 360) % 360 / 45.0 + 0.5).toInt() % 8]
    }

    /** Horizontal projection of p onto segment ab: returns (t in [0,1], horizontal distance). */
    fun projectOnSegment2D(p: Vec3, a: Vec3, b: Vec3): Pair<Double, Double> {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 < 1e-12) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
        val qx = a.x + dx * t
        val qy = a.y + dy * t
        return t to hypot(p.x - qx, p.y - qy)
    }

    /** Ray-casting point-in-polygon on the horizontal plane. */
    fun contains(polygon: List<Vec3>, p: Vec3): Boolean {
        var inside = false
        var j = polygon.size - 1
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            if ((a.y > p.y) != (b.y > p.y) &&
                p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y + 1e-15) + a.x
            ) inside = !inside
            j = i
        }
        return inside
    }

    fun centroid(points: List<Vec3>): Vec3 {
        val ring = if (points.size > 1 && points.first().dist2D(points.last()) < 1e-9) points.dropLast(1) else points
        return Vec3(ring.sumOf { it.x } / ring.size, ring.sumOf { it.y } / ring.size, ring.sumOf { it.z } / ring.size)
    }

    fun nearlyEqual(a: Double, b: Double, eps: Double = 1e-6) = abs(a - b) < eps
}
