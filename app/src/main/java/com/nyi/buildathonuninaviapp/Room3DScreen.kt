package com.nyi.buildathonuninaviapp

import android.graphics.Paint
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.sin

private const val WALK_SPEED = 1.2   // m/s in "Simulate walk"
private const val TICK_MS = 50L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomNavScreen() {
    val planner = remember { GridPlanner() }
    var user by remember { mutableStateOf(Room.start) }
    var heading by remember { mutableStateOf(Room.ENTRY_HEADING) }
    var target by remember { mutableStateOf<Target?>(null) }
    var walking by remember { mutableStateOf(false) }
    var yaw by remember { mutableStateOf(25.0) }
    var pitch by remember { mutableStateOf(55.0) }

    val path = remember(user, target) { target?.let { planner.plan(user, it.p) } }
    val guide = target?.let { guidance(path, heading, it.name) }

    // Simulated walking: re-plans every tick, so it always follows the current best route.
    LaunchedEffect(walking, target) {
        val t = target ?: return@LaunchedEffect
        if (!walking) return@LaunchedEffect
        while (isActive) {
            delay(TICK_MS)
            val p = planner.plan(user, t.p) ?: break
            if (pathLength(p) < 0.3) break
            val next = p[1]
            val d = user.dist(next)
            val step = WALK_SPEED * TICK_MS / 1000.0
            heading = headingDeg(user, next)
            user = if (d <= step) next else user + (next - user) * (step / d)
        }
        walking = false
    }

    fun stepForward(m: Double) {
        val h = Math.toRadians(heading)
        val np = user + P(sin(h), cos(h)) * m
        if (!planner.isBlocked(np, 0.2)) user = np
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        // ---- instruction banner --------------------------------------------------------------
        Card(
            Modifier.fillMaxWidth().padding(10.dp),
            colors = CardDefaults.cardColors(containerColor = if (guide?.arrived == true) Color(0xFF1B7F4B) else Color(0xFF173B6C)),
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    guide?.text ?: "Choose a destination below",
                    color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (guide == null) "Drag to rotate the room · tap the floor to set where you are"
                    else if (guide.arrived) "Destination reached" else "${fmt(guide.remainingM)} to go",
                    color = Color(0xFFCFE0FF), fontSize = 14.sp,
                )
            }
        }

        // ---- 3D room ---------------------------------------------------------------------------
        Canvas(
            Modifier.weight(1f).fillMaxWidth().background(Color(0xFFEFF3F7))
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        yaw += drag.x * 0.3
                        pitch = (pitch - drag.y * 0.2).coerceIn(15.0, 88.0)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { o ->
                        val cam = Camera(yaw, pitch, 24.0, size.width.toFloat(), size.height.toFloat())
                        cam.floorAt(o.x, o.y)?.let { p ->
                            if (!planner.isBlocked(p, 0.2)) { user = p; walking = false }
                        }
                    }
                },
        ) {
            val cam = Camera(yaw, pitch, 24.0, size.width, size.height)
            drawRoom(cam, path, user, heading, target)
        }

        // ---- destinations ------------------------------------------------------------------------
        LazyRow(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(Room.targets) { t ->
                FilterChip(
                    selected = target == t,
                    onClick = { target = t; walking = false },
                    label = { Text(t.name) },
                )
            }
        }

        // ---- controls ------------------------------------------------------------------------------
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = { walking = !walking }, enabled = target != null && guide?.arrived != true) {
                Text(if (walking) "Pause" else "Simulate walk")
            }
            OutlinedButton(onClick = { heading -= 45.0 }) { Text("⟲") }
            OutlinedButton(onClick = { stepForward(0.5) }) { Text("↑") }
            OutlinedButton(onClick = { heading += 45.0 }) { Text("⟳") }
            OutlinedButton(onClick = { user = Room.start; heading = Room.ENTRY_HEADING; walking = false }) { Text("Reset") }
        }
    }
}

// =================================================================================================
// Rendering (plain Compose Canvas, no 3D library)
// =================================================================================================

private fun kindColor(k: Kind) = when (k) {
    Kind.WALL -> Color(0xFFCFC8BC)
    Kind.STAND_TABLE -> Color(0xFFC53A36)
    Kind.LOW_TABLE -> Color(0xFFAAAA2A)
    Kind.CLASSROOM -> Color(0xFF2B4FC7)
    Kind.ROOM_WALL -> Color(0xFF7D93D9)
}

private fun shade(c: Color, s: Double, alpha: Float) =
    Color(c.red * s.toFloat(), c.green * s.toFloat(), c.blue * s.toFloat(), alpha)

private fun DrawScope.poly(cam: Camera, pts: List<V3>, color: Color) {
    val sp = pts.map { cam.project(it) ?: return }
    val path = Path().apply {
        moveTo(sp[0].first, sp[0].second)
        for (p in sp.drop(1)) lineTo(p.first, p.second)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.at(cam: Camera, x: Double, y: Double, z: Double): Offset? =
    cam.project(V3(x, y, z))?.let { Offset(it.first, it.second) }

private val labelPaint = Paint().apply {
    isAntiAlias = true; textSize = 30f; textAlign = Paint.Align.CENTER
    color = android.graphics.Color.rgb(20, 30, 45); isFakeBoldText = true
}

private fun DrawScope.drawRoom(cam: Camera, path: List<P>?, user: P, heading: Double, target: Target?) {
    // floor + 1 m grid
    poly(cam, listOf(V3(0.0, 0.0, 0.0), V3(Room.W, 0.0, 0.0), V3(Room.W, Room.D, 0.0), V3(0.0, Room.D, 0.0)), Color(0xFFFAF8F3))
    for (i in 0..Room.W.toInt()) {
        val a = at(cam, i.toDouble(), 0.0, 0.0); val b = at(cam, i.toDouble(), Room.D, 0.0)
        if (a != null && b != null) drawLine(Color(0x22000000), a, b, 1.5f)
    }
    for (j in 0..Room.D.toInt()) {
        val a = at(cam, 0.0, j.toDouble(), 0.0); val b = at(cam, Room.W, j.toDouble(), 0.0)
        if (a != null && b != null) drawLine(Color(0x22000000), a, b, 1.5f)
    }
    // door marker
    poly(cam, listOf(V3(-0.6, Room.DOOR.first, 0.0), V3(0.0, Room.DOOR.first, 0.0),
        V3(0.0, Room.DOOR.second, 0.0), V3(-0.6, Room.DOOR.second, 0.0)), Color(0xFF1A0505))

    // route on the floor (drawn before furniture so tables hide it correctly)
    if (path != null && path.size >= 2) {
        val pts = path.mapNotNull { at(cam, it.x, it.y, 0.03) }
        for ((a, b) in pts.zipWithNext()) drawLine(Color(0xFF12B886), a, b, 14f, StrokeCap.Round)
        for ((a, b) in pts.zipWithNext()) drawLine(Color.White, a, b, 4f, StrokeCap.Round)
    }

    // furniture & walls, far -> near
    for (f in buildFaces(cam)) {
        val alpha = if (f.kind == Kind.WALL) 0.55f else 1f
        poly(cam, f.pts, shade(kindColor(f.kind), f.shade, alpha))
    }

    // destination pins
    for (t in Room.targets) {
        val base = at(cam, t.p.x, t.p.y, 0.0) ?: continue
        val top = at(cam, t.p.x, t.p.y, 1.5) ?: continue
        val sel = t == target
        drawLine(Color(0xFF555555), base, top, 3f)
        drawCircle(if (sel) Color(0xFFE5484D) else Color(0xFFF59E0B), if (sel) 16f else 11f, top)
        drawContext.canvas.nativeCanvas.drawText(t.name, top.x, top.y - 22f, labelPaint)
    }

    // user: blue dot with heading arrow
    val u = at(cam, user.x, user.y, 0.05) ?: return
    val h = Math.toRadians(heading)
    val tip = at(cam, user.x + sin(h) * 0.7, user.y + cos(h) * 0.7, 0.05)
    if (tip != null) drawLine(Color(0xFF1D4ED8), u, tip, 8f, StrokeCap.Round)
    drawCircle(Color.White, 20f, u)
    drawCircle(Color(0xFF2563EB), 14f, u)
    drawContext.canvas.nativeCanvas.drawText("You", u.x, u.y + 50f, labelPaint)
}
