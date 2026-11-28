package com.nyi.buildathonuninaviapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

// =================================================================================================
// 1) INTEGRATION POINT FOR THE COMPUTER-VISION MODEL
// =================================================================================================

/** One thing the camera sees. centerX: 0 = left edge of the image, 1 = right edge. */
data class Detection(
    val label: String,
    val confidence: Float,
    val centerX: Float = 0.5f,
    val distanceM: Float? = null,
    /** Fraction of the camera frame covered by the object's box (0..1); big = close. */
    val coverage: Float? = null,
    /** Bottom edge of the box, 0 = top of the image, 1 = bottom. Near 1 = at your feet. */
    val bottom: Float? = null,
)

object VisionBridge {
    /**
     * Optional: give the CV model every camera frame. Set this BEFORE the screen opens, e.g. in
     * MainActivity.onCreate:  VisionBridge.analyzer = ImageAnalysis.Analyzer { image -> ...; image.close() }
     * The analyzer MUST call image.close() when done.
     */
    @Volatile var analyzer: ImageAnalysis.Analyzer? = null

    private val _latest = MutableStateFlow<List<Detection>>(emptyList())
    val latest: StateFlow<List<Detection>> = _latest.asStateFlow()

    /** The CV model calls this (any thread) with what it currently sees. */
    fun publish(detections: List<Detection>) { _latest.value = detections }
}

// =================================================================================================
// 2) SENSORS: compass heading (phone held upright, camera forward) + step detector
// =================================================================================================

class MotionTracker(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    var azimuthDeg by mutableStateOf(0.0); private set
    var steps by mutableStateOf(0); private set
    val hasStepDetector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
    private val r = FloatArray(9)
    private val rr = FloatArray(9)
    private val o = FloatArray(3)

    fun start() {
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    fun stop() = sm.unregisterListener(this)

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(r, e.values)
                // phone upright in portrait, camera pointing forward
                SensorManager.remapCoordinateSystem(r, SensorManager.AXIS_X, SensorManager.AXIS_Z, rr)
                SensorManager.getOrientation(rr, o)
                val az = Math.toDegrees(o[0].toDouble())
                azimuthDeg += turnDeg(azimuthDeg, az) * 0.2 // smoothing
            }
            Sensor.TYPE_STEP_DETECTOR -> steps++
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

// =================================================================================================
// 3) VOICE (built-in Android TextToSpeech)
// =================================================================================================

class Voice(context: Context) {
    private var ready = false
    private lateinit var tts: TextToSpeech
    private val lastSaid = HashMap<String, Long>()

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) tts.language = Locale.UK
        }
    }

    /** Speak; [key] + [minGapMs] stop the same message repeating too often. */
    fun say(text: String, flush: Boolean = true, key: String = text, minGapMs: Long = 0) {
        if (!ready) return
        val now = System.currentTimeMillis()
        if (now - (lastSaid[key] ?: 0L) < minGapMs) return
        lastSaid[key] = now
        tts.speak(text, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, key)
    }

    fun busy() = ready && tts.isSpeaking

    fun shutdown() { tts.stop(); tts.shutdown() }
}

// =================================================================================================
// 4) THE LIVE NAVIGATION SCREEN
// =================================================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveNavScreen(
    lifecycleOwner: LifecycleOwner,
    initialTarget: Target? = null,
    onBack: (() -> Unit)? = null,
    startAt: P = Room.start,
    startLabel: String = "Entrance",
) {
    val ctx = LocalContext.current
    val planner = remember { GridPlanner() }
    val voice = remember { Voice(ctx) }
    val motion = remember { MotionTracker(ctx) }
    DisposableEffect(Unit) { motion.start(); onDispose { motion.stop(); voice.shutdown() } }
    // compass offset -> room frame; saved on the phone so you only calibrate once (at the entrance)
    val prefs = remember { ctx.getSharedPreferences("indoor_nav", Context.MODE_PRIVATE) }
    var calib by remember { mutableStateOf(if (prefs.contains("calib")) prefs.getFloat("calib", 0f).toDouble() else null) }

    var camOk by remember { mutableStateOf(granted(ctx, Manifest.permission.CAMERA)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        camOk = granted(ctx, Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { launcher.launch(arrayOf(Manifest.permission.CAMERA)) }

    var user by remember(startAt) { mutableStateOf(startAt) }
    var heading by remember { mutableStateOf(Room.ENTRY_HEADING) }
    var target by remember { mutableStateOf<Target?>(null) }
    var stages by remember { mutableStateOf<List<Stage>>(emptyList()) }
    var idx by remember { mutableStateOf(0) }
    var routeStart by remember { mutableStateOf(startAt) }
    var routeHeading by remember { mutableStateOf(Room.ENTRY_HEADING) }
    // ---- settings
    var voiceOn by remember { mutableStateOf(true) }        // speak stages
    var blindMode by remember { mutableStateOf(false) }     // keep saying "turn right" until facing correctly
    var obstaclesOn by remember { mutableStateOf(true) }    // camera obstacle warnings
    var vibrationOn by remember { mutableStateOf(true) }
    var veryCloseOnly by remember { mutableStateOf(true) }  // obstacle threshold: very close vs close
    var closeFrames by remember { mutableStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    val detections by VisionBridge.latest.collectAsState()

    // where the phone is actually pointing, in room coordinates (needs one calibration)
    val phoneHeading = calib?.let { norm360(motion.azimuthDeg - it) }
    /** Stand in the entrance facing into the hall, then call this. Saved for next time. */
    fun calibrate() {
        val c = motion.azimuthDeg - Room.ENTRY_HEADING
        calib = c
        prefs.edit().putFloat("calib", c.toFloat()).apply()
    }

    val arrived = target != null && idx >= stages.size
    val stage = stages.getOrNull(idx)

    fun speak(text: String) { if (voiceOn) voice.say(text) }
    fun announceStage(i: Int, list: List<Stage>, t: Target) {
        val st = list.getOrNull(i)
        if (st == null) speak("You have arrived at ${t.name}.")
        else speak("Stage ${i + 1} of ${list.size}. ${st.text}. Tap done when you get there.")
    }
    fun startRoute(t: Target) {
        val atEntrance = user.dist(Room.start) < 1.0
        if (calib == null && atEntrance) calibrate()   // first time at the entrance: calibrate automatically
        // which way are you facing? compass if calibrated, otherwise assume you face along the first leg
        val compass = calib?.let { norm360(motion.azimuthDeg - it) }
        heading = compass ?: if (atEntrance) Room.ENTRY_HEADING else
            planner.planOrtho(user, t.approach ?: t.p)?.takeIf { it.size >= 2 }?.let { headingDeg(it[0], it[1]) } ?: heading
        if (!atEntrance) speak("You are in ${if (startLabel.startsWith("SMB")) startLabel else placeName(user)}.")
        if (calib == null && !atEntrance) speak("Tip: calibrate the compass once at the entrance in Settings for turn guidance.")
        val list = buildStages(user, heading, t, planner)
        if (list == null) { speak("Sorry, I can't find a route to ${t.name}."); return }
        target = t; stages = list; idx = 0; routeStart = user; routeHeading = heading
        if (voiceOn) voice.say("Route to ${t.name}: ${list.size} stages.", flush = false)
        announceStage(0, list, t)
    }
    // wait for the first compass readings before planning (otherwise heading would read 0)
    LaunchedEffect(initialTarget) { initialTarget?.let { delay(800); startRoute(it) } }

    fun done() {
        val st = stage ?: return
        user = st.end; heading = st.endHeading
        idx += 1
        target?.let { announceStage(idx, stages, it) }
    }
    fun back() {
        if (idx == 0) return
        idx -= 1
        val prev = if (idx == 0) null else stages[idx - 1]
        user = prev?.end ?: routeStart
        heading = prev?.endHeading ?: routeHeading
        target?.let { announceStage(idx, stages, it) }
    }

    // Obstacle warnings: ONLY for something in your path that you are about to walk into.
    //  - in the middle of the frame (not off to the side)
    //  - big in the frame (close) or reaching the bottom edge (at your feet)
    //  - seen in 3 frames in a row (ignores one-frame flickers)
    LaunchedEffect(detections, voiceOn, obstaclesOn) {
        if (!voiceOn || !obstaclesOn) return@LaunchedEffect
        val minCover = if (veryCloseOnly) 0.40f else 0.28f
        val danger = detections.filter { d ->
            val cov = d.coverage ?: 0f
            d.confidence >= 0.55f && d.centerX in 0.25f..0.75f &&
                (cov >= minCover || ((d.bottom ?: 0f) >= 0.92f && cov >= minCover * 0.5f) || (d.distanceM ?: 99f) < 1.0f)
        }.maxByOrNull { it.coverage ?: 0f }
        if (danger == null) { closeFrames = 0; return@LaunchedEffect }
        closeFrames += 1
        if (closeFrames < 3) return@LaunchedEffect
        voice.say("Stop. ${danger.label} ahead", flush = true, key = "stop-${danger.label}", minGapMs = 3500)
        if (vibrationOn) vibrate(ctx, 400)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (camOk) CameraPreview(lifecycleOwner, Modifier.fillMaxSize())
        else Text("Camera permission needed", color = Color.White, modifier = Modifier.align(Alignment.Center))

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            // ---- stage banner
            Card(
                Modifier.fillMaxWidth().padding(10.dp),
                colors = CardDefaults.cardColors(containerColor = if (arrived) Color(0xE61B7F4B) else Color(0xE61A4F9C)),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            target == null -> "Where do you want to go?"
                            arrived -> "You have arrived at ${target!!.name}"
                            else -> "Stage ${idx + 1} of ${stages.size}"
                        },
                        color = Color(0xFFCFE0FF), fontSize = 15.sp, modifier = Modifier.weight(1f),
                    )
                    Text(
                        "⚙ Settings", color = Color(0xFF1A4F9C), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.background(Color(0xFFF2DE96), RoundedCornerShape(14.dp))
                            .clickable { showSettings = !showSettings }.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                    }
                    Text(
                        stage?.text ?: if (target == null) "Stand in the entrance facing into the hall and pick a destination" else "Destination reached",
                        color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (detections.isNotEmpty()) {
                Row(Modifier.padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    detections.take(4).forEach { d ->
                        Text(
                            "${d.label} ${(d.confidence * 100).toInt()}%", color = Color.White, fontSize = 13.sp,
                            modifier = Modifier.background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            // ---- arrow for the turn at the start of this stage
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (stage != null) {
                    val rel = if (phoneHeading != null) turnDeg(phoneHeading, stage.endHeading) else stage.turn
                    val ok = phoneHeading != null && abs(rel) < 20
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        DirectionArrow(rel, Modifier.size(150.dp), if (ok) Color(0xE612B886) else Color(0xE6F59E0B))
                        Text(
                            when {
                                phoneHeading == null -> "Press Restart at the entrance to calibrate"
                                ok -> "✓ Right direction, walk forward"
                                abs(rel) > 150 -> "Turn around"
                                rel > 0 -> "Turn right ${abs(rel).toInt()}°"
                                else -> "Turn left ${abs(rel).toInt()}°"
                            },
                            color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.background(Color(0xAA000000), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                    // validation feedback: buzz + voice once when you turn to face the right way
                    LaunchedEffect(ok, idx) {
                        if (ok) {
                            delay(500)
                            if (vibrationOn) vibrate(ctx, 80)
                            if (voiceOn) voice.say("Good. Walk forward.", flush = false, key = "ok-$idx", minGapMs = 6000)
                        }
                    }
                    // Spoken direction corrections whenever the phone faces the wrong way.
                    // Normal: every 4 s.  Blind-user mode: every 2 s with finer "slightly left/right".
                    val relNow by rememberUpdatedState(rel)
                    val okNow by rememberUpdatedState(ok)
                    val blindNow by rememberUpdatedState(blindMode)
                    LaunchedEffect(idx, voiceOn, phoneHeading != null) {
                        if (!voiceOn || phoneHeading == null) return@LaunchedEffect
                        delay(1200)
                        while (true) {
                            if (!okNow && !voice.busy()) {
                                val a = abs(relNow)
                                val w = when {
                                    a > 150 -> "Wrong way. Turn around"
                                    blindNow && a < 45 -> if (relNow > 0) "Slightly right" else "Slightly left"
                                    else -> if (relNow > 0) "Turn right" else "Turn left"
                                }
                                voice.say(w, flush = true, key = "correction")
                                if (vibrationOn) vibrate(ctx, 40)
                            }
                            delay(if (blindNow) 2000L else 4000L)
                        }
                    }
                }
            }

            // ---- mini map
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.End) {
                val route = if (target == null) null else listOf(user) + stages.drop(idx).map { it.end }
                MiniMap(user, phoneHeading ?: heading, route, target, Modifier.size(width = 330.dp, height = 110.dp)) { p ->
                    planner.nearestWalkable(p)?.let { user = it }
                }
            }

            // ---- destinations
            LazyRow(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(Room.targets) { t ->
                    FilterChip(
                        selected = target == t,
                        onClick = { startRoute(t) },
                        label = { Text(t.name) },
                        colors = FilterChipDefaults.filterChipColors(containerColor = Color(0xCCFFFFFF)),
                    )
                }
            }

            if (showSettings) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        SettingRow("Voice guidance", voiceOn) { voiceOn = it }
                        SettingRow("Blind-user mode (faster, finer turn directions)", blindMode) {
                            blindMode = it
                            if (it) { voiceOn = true; speak("Blind user mode on. I will keep telling you which way to turn.") }
                        }
                        SettingRow("Obstacle warnings (camera)", obstaclesOn) { obstaclesOn = it }
                        SettingRow("Warn only when very close", veryCloseOnly) { veryCloseOnly = it }
                        SettingRow("Vibration", vibrationOn) { vibrationOn = it }
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (calib == null) "Compass not calibrated" else "Compass calibrated ✓",
                                Modifier.weight(1f), fontSize = 15.sp,
                            )
                            OutlinedButton(onClick = {
                                calibrate(); speak("Compass calibrated. Make sure you are at the entrance facing into the hall.")
                            }) { Text("Calibrate at entrance") }
                        }
                    }
                }
            }

            // ---- big DONE button (easy to hit without looking) + helpers
            Button(
                onClick = { done() },
                enabled = stage != null,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFD2281C), contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(72.dp),
            ) { Text(if (stage == null) "Done" else "Done ✓  (stage ${idx + 1}/${stages.size})", fontSize = 22.sp) }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (onBack != null) OutlinedButton(onClick = onBack, colors = light()) { Text("‹ Rooms") }
                OutlinedButton(onClick = { back() }, colors = light()) { Text("Back") }
                OutlinedButton(onClick = { target?.let { announceStage(idx, stages, it) } }, colors = light()) { Text("Repeat") }
                OutlinedButton(onClick = {
                    user = startAt; target = null; stages = emptyList(); idx = 0
                    speak("Back at your starting point.")
                }, colors = light()) { Text("Restart") }
                OutlinedButton(onClick = {   // demo the warning without walking into anything
                    voice.say("Stop. Chair ahead", flush = true); if (vibrationOn) vibrate(ctx, 400)
                }, colors = light()) { Text("Test") }
            }
        }
    }
}

@Composable
private fun SettingRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun light() = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(containerColor = Color(0xCCFFFFFF))

private fun granted(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

private fun vibrate(ctx: Context, ms: Long = 200L) {
    val v = if (Build.VERSION.SDK_INT >= 31)
        (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
    else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator)
    if (Build.VERSION.SDK_INT >= 26) v.vibrate(android.os.VibrationEffect.createOneShot(ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    else @Suppress("DEPRECATION") v.vibrate(ms)
}

private fun norm360(d: Double) = ((d % 360.0) + 360.0) % 360.0

// ---- camera ----------------------------------------------------------------------------------------
@Composable
fun CameraPreview(lifecycleOwner: LifecycleOwner, modifier: Modifier) {
    val ctx = LocalContext.current
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    DisposableEffect(lifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        val analysisExecutor = Executors.newSingleThreadExecutor()
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val useCases = mutableListOf<UseCase>(preview)
            VisionBridge.analyzer?.let { a ->
                useCases += ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    .also { it.setAnalyzer(analysisExecutor, a) }
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, *useCases.toTypedArray())
            } catch (e: Exception) {
                Log.e("LiveNav", "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            runCatching { future.get().unbindAll() }
            analysisExecutor.shutdown()
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

// ---- arrow: 0 = straight ahead, positive = turn right ------------------------------------------
@Composable
fun DirectionArrow(turnDegrees: Double, modifier: Modifier, color: Color = Color(0xE612B886)) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        rotate(turnDegrees.toFloat(), Offset(w / 2, h / 2)) {
            val arrow = Path().apply {
                moveTo(w * 0.5f, h * 0.05f)
                lineTo(w * 0.9f, h * 0.5f)
                lineTo(w * 0.64f, h * 0.5f)
                lineTo(w * 0.64f, h * 0.95f)
                lineTo(w * 0.36f, h * 0.95f)
                lineTo(w * 0.36f, h * 0.5f)
                lineTo(w * 0.1f, h * 0.5f)
                close()
            }
            drawPath(arrow, color)
            drawPath(arrow, Color.White, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 6f))
        }
    }
}

// ---- top-down floor plan: room floors, walls, door swings, furniture with chairs, labels -----------------
private val planText = android.graphics.Paint().apply {
    isAntiAlias = true; textAlign = android.graphics.Paint.Align.CENTER
    color = android.graphics.Color.rgb(26, 79, 156); isFakeBoldText = true
}

@Composable
fun MiniMap(
    user: P, heading: Double, path: List<P>?, target: Target?, modifier: Modifier,
    labels: Boolean = false, rotated: Boolean = false, onTap: (P) -> Unit,
) {
    // rotated = plan turned 90° (entrance at the bottom) to fill a tall phone screen
    fun scale(w: Float, h: Float) =
        (if (rotated) min(w / Room.D, h / Room.W) else min(w / Room.W, h / Room.D)).toFloat() * 0.94f
    Canvas(
        modifier.background(Color(0xF2FFFBF2), RoundedCornerShape(10.dp))
            .pointerInput(rotated) {
                detectTapGestures { o ->
                    val w = size.width.toFloat(); val h = size.height.toFloat()
                    val s = scale(w, h)
                    if (rotated) {
                        val ox = (w - Room.D.toFloat() * s) / 2; val oy = (h - Room.W.toFloat() * s) / 2
                        onTap(P(Room.W - ((o.y - oy) / s).toDouble(), ((o.x - ox) / s).toDouble()))
                    } else {
                        val ox = (w - Room.W.toFloat() * s) / 2; val oy = (h - Room.D.toFloat() * s) / 2
                        onTap(P(((o.x - ox) / s).toDouble(), Room.D - ((o.y - oy) / s).toDouble()))
                    }
                }
            },
    ) {
        val s = scale(size.width, size.height)
        val ox = (size.width - (if (rotated) Room.D else Room.W).toFloat() * s) / 2
        val oy = (size.height - (if (rotated) Room.W else Room.D).toFloat() * s) / 2
        fun m(p: P) = if (rotated) Offset(ox + p.y.toFloat() * s, oy + (Room.W - p.x).toFloat() * s)
                      else Offset(ox + p.x.toFloat() * s, oy + (Room.D - p.y).toFloat() * s)
        fun rect(x0: Double, y0: Double, x1: Double, y1: Double, c: Color) {
            val a = m(P(x0, y0)); val b = m(P(x1, y1))
            val tl = Offset(min(a.x, b.x), min(a.y, b.y))
            drawRect(c, tl, androidx.compose.ui.geometry.Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y)))
        }
        val wallC = Color(0xFF3A3F4B)

        // floors: hall (warm), corridor (light grey), rooms (tinted)
        rect(0.0, 0.0, Room.W, Room.D, Color(0xFFF4EBD9))
        rect(8.7, Room.CORR_Y0, Room.W, Room.CORR_Y1, Color(0xFFE6E2DA))
        val tints = listOf(Color(0xFFD7E3F7), Color(0xFFDDEFE0), Color(0xFFF7E3C8), Color(0xFFE9DDF5))
        for ((i, rf) in Room.roomFloors.withIndex()) { val r = rf.second; rect(r[0], r[2], r[1], r[3], tints[i % tints.size]) }
        // corridor centre line
        var x = 9.0
        while (x < Room.W - 0.5) {
            val cy = (Room.CORR_Y0 + Room.CORR_Y1) / 2
            drawLine(Color(0x55FFFFFF), m(P(x, cy)), m(P(x + 0.5, cy)), 2f); x += 1.0
        }

        // furniture
        for (b in Room.boxes) {
            when (b.kind) {
                Kind.STAND_TABLE -> {
                    rect(b.x0, b.y0, b.x1, b.y1, Color(0xFFC53A36))
                }
                Kind.LOW_TABLE -> {
                    rect(b.x0, b.y0, b.x1, b.y1, Color(0xFFAAAA2A))
                    // chairs along both long sides
                    var cx = b.x0 + 0.3
                    while (cx < b.x1 - 0.1) {
                        drawCircle(Color(0xFF8C7B55), 0.16f * s, m(P(cx, b.y1 + 0.22)))
                        drawCircle(Color(0xFF8C7B55), 0.16f * s, m(P(cx, b.y0 - 0.22)))
                        cx += 0.5
                    }
                }
                else -> Unit
            }
        }
        // walls (outer thick, room walls thinner)
        for (b in Room.boxes) {
            if (b.kind == Kind.WALL || b.kind == Kind.ROOM_WALL) {
                val pad = if (b.kind == Kind.WALL) 0.05 else 0.03
                rect(b.x0 - pad, b.y0 - pad, b.x1 + pad, b.y1 + pad, wallC)
            }
        }
        // door swings (quarter circles) for every room, drawn as short polylines so rotation works
        for (t in Room.targets) {
            val d = t.door ?: continue
            val inward = if (t.p.y > d.y) 1.0 else -1.0
            val hinge = P(d.x - 0.5, d.y)
            drawLine(wallC, m(hinge), m(P(hinge.x, d.y + inward * 1.0)), 2f)
            var prev = m(P(hinge.x + 1.0, d.y))
            for (k in 1..8) {
                val a = Math.toRadians(90.0 * k / 8)
                val q = m(P(hinge.x + cos(a), d.y + inward * sin(a)))
                drawLine(wallC, prev, q, 1.2f); prev = q
            }
        }
        // entrance
        rect(-0.3, Room.DOOR.first, 0.0, Room.DOOR.second, Color(0xFF1A4F9C))

        // labels
        val nc = drawContext.canvas.nativeCanvas
        planText.textSize = (if (labels) 0.62f else 0.5f) * s
        if (labels || s > 10f) {
            for (rf in Room.roomFloors) {
                val r = rf.second
                val c = m(P((r[0] + r[1]) / 2, (r[2] + r[3]) / 2))
                nc.drawText(rf.first, c.x, c.y + planText.textSize / 3, planText)
            }
            nc.drawText("Hall", m(P(4.0, 4.0)).x, m(P(4.0, 4.0)).y, planText)
            val ent = m(P(0.9, (Room.DOOR.first + Room.DOOR.second) / 2))
            planText.textSize *= 0.75f
            if (rotated) nc.drawText("Entrance", ent.x, ent.y + 1.4f * s, planText)
            else nc.drawText("Entrance", ent.x + 0.8f * s, ent.y + planText.textSize / 3, planText)
        }

        // route, destination, you
        path?.let { pts ->
            for ((a, b) in pts.zipWithNext()) drawLine(Color(0xFF12B886), m(a), m(b), 0.28f * s, StrokeCap.Round)
        }
        target?.let { drawCircle(Color(0xFFD2281C), 0.3f * s, m(it.p)) }
        if (path != null || !labels) {
            val u = m(user); val hr = Math.toRadians(heading)
            drawLine(Color(0xFF1D4ED8), u, m(user + P(sin(hr), cos(hr)) * 1.0), 0.18f * s, StrokeCap.Round)
            drawCircle(Color.White, 0.32f * s, u)
            drawCircle(Color(0xFF2563EB), 0.24f * s, u)
        }
    }
}
