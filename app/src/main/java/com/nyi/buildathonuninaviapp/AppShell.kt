package com.nyi.buildathonuninaviapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.LifecycleOwner

// ---- design tokens (from the Figma frames) ---------------------------------------------------
val UopBlue = Color(0xFF1A4F9C)
val UopYellow = Color(0xFFF2DE96)
val UopRed = Color(0xFFD2281C)
val CreamTop = Color(0xFFEFE4CF)
val GoldBottom = Color(0xFFF1D188)
private val Bg = Brush.verticalGradient(listOf(CreamTop, CreamTop, GoldBottom))
private val Font = FontFamily.SansSerif

private enum class Screen { MENU, CAMPUS, BUILDING, PICK, NAV }

@Composable
fun AppShell(lifecycleOwner: LifecycleOwner) {
    var screen by remember { mutableStateOf(Screen.MENU) }
    var dest by remember { mutableStateOf<Target?>(null) }
    var startP by remember { mutableStateOf(Room.start) }
    var startLabel by remember { mutableStateOf("Entrance") }
    BackHandler(enabled = screen != Screen.MENU) {
        screen = when (screen) { Screen.NAV, Screen.PICK -> Screen.BUILDING; Screen.BUILDING -> Screen.CAMPUS; else -> Screen.MENU }
    }
    when (screen) {
        Screen.MENU -> MenuScreen { screen = Screen.CAMPUS }
        Screen.CAMPUS -> CampusScreen { screen = Screen.BUILDING }
        Screen.BUILDING -> BuildingScreen(
            startLabel = startLabel,
            onChangeStart = { screen = Screen.PICK },
            onBack = { screen = Screen.CAMPUS },
        ) { dest = it; screen = Screen.NAV }
        Screen.PICK -> LocationPicker(startP, onBack = { screen = Screen.BUILDING }) { p, label ->
            startP = p; startLabel = label; screen = Screen.BUILDING
        }
        Screen.NAV -> LiveNavScreen(lifecycleOwner, dest, onBack = { screen = Screen.BUILDING }, startAt = startP, startLabel = startLabel)
    }
}

// ---- reusable pieces ------------------------------------------------------------------------------
@Composable
fun PillButton(text: String, bg: Color, fg: Color, big: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.shadow(4.dp, RoundedCornerShape(10.dp)).background(bg, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = if (big) 28.dp else 10.dp, vertical = if (big) 12.dp else 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, fontWeight = FontWeight.Bold, fontSize = if (big) 24.sp else 14.sp, fontFamily = Font)
    }
}

@Composable
private fun SearchBar(query: String, onQuery: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.shadow(3.dp, RoundedCornerShape(24.dp)).background(UopYellow, RoundedCornerShape(24.dp))
            .border(1.dp, Color(0x33000000), RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PinIcon(Modifier.size(width = 18.dp, height = 24.dp))
        Spacer(Modifier.size(8.dp))
        Box(Modifier.weight(1f)) {
            if (query.isEmpty()) Text("Search here", color = UopBlue, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            BasicTextField(query, onQuery, singleLine = true,
                textStyle = TextStyle(color = UopBlue, fontWeight = FontWeight.Bold, fontSize = 15.sp), modifier = Modifier.fillMaxWidth())
        }
        MicIcon(Modifier.size(width = 14.dp, height = 24.dp))
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp)) { content() }
    }
}

// ---- 1. Menu -----------------------------------------------------------------------------------------
@Composable
private fun MenuScreen(onStart: () -> Unit) {
    Page {
        Spacer(Modifier.weight(1f))
        Text(
            "Plymouth\nAccessibility\nMap", color = UopBlue, fontSize = 38.sp, fontWeight = FontWeight.Bold,
            lineHeight = 44.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(), fontFamily = Font,
        )
        Spacer(Modifier.height(28.dp))
        Image(
            painterResource(R.drawable.uop_logo), contentDescription = "University of Plymouth",
            modifier = Modifier.fillMaxWidth().height(190.dp),
        )
        Spacer(Modifier.height(32.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PillButton("START", UopRed, Color.White, big = true, onClick = onStart)
        }
        Spacer(Modifier.weight(1.3f))
    }
}

// ---- 2. Campus: real map (OpenStreetMap via osmdroid), buildings as markers ----------------------------
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CampusScreen(onBuilding: () -> Unit) {
    var q by remember { mutableStateOf("") }
    var focus by remember { mutableStateOf<CampusBuilding?>(null) }
    val shown = Campus.buildings.filter { q.isBlank() || it.name.lowercase().contains(q.trim().lowercase()) ||
        (it.hasIndoorMap && q.trim().lowercase().startsWith("smb")) }
    Page {
        SearchBar(q, { q = it }, Modifier.fillMaxWidth())
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            shown.forEach { b ->
                PillButton(b.name, if (b.hasIndoorMap) UopBlue else UopYellow, if (b.hasIndoorMap) Color.White else UopBlue) {
                    if (b.hasIndoorMap) onBuilding() else focus = b
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().weight(1f).shadow(4.dp, RoundedCornerShape(12.dp))
            .background(Color(0xFFFAF6EC), RoundedCornerShape(12.dp))) {
            CampusMap(Modifier.fillMaxSize(), focus) { b -> if (b.hasIndoorMap) onBuilding() else focus = b }
        }
        Text(
            focus?.let { if (it.hasIndoorMap) "${it.name}: tap again to open the indoor map" else "${it.name}: indoor map coming soon" }
                ?: "Tap a blue building to open its indoor map",
            color = UopBlue, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

// ---- 3. Building: pick a room ---------------------------------------------------------------------------
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BuildingScreen(startLabel: String, onChangeStart: () -> Unit, onBack: () -> Unit, onRoom: (Target) -> Unit) {
    var q by remember { mutableStateOf("") }
    val rooms = Room.targets.filter { it.name.startsWith("SMB") }
    val others = Room.targets.filter { !it.name.startsWith("SMB") }
    Page {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackCircle(onBack)
            Spacer(Modifier.size(10.dp))
            SearchBar(q, { q = it }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        Box(Modifier.fillMaxWidth().height(170.dp).shadow(4.dp, RoundedCornerShape(12.dp))
            .background(Color(0xFFFAF6EC), RoundedCornerShape(12.dp)).padding(6.dp)) {
            MiniMap(Room.start, Room.ENTRY_HEADING, null, null, Modifier.fillMaxSize(), labels = true) { }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PinIcon(Modifier.size(width = 14.dp, height = 20.dp))
            Spacer(Modifier.size(6.dp))
            Text("Starting from: $startLabel", color = UopBlue, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            PillButton("Change", UopRed, Color.White, onClick = onChangeStart)
        }
        Spacer(Modifier.height(10.dp))
        Text("Where to? Smeaton rooms", color = UopBlue, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rooms.filter { q.isBlank() || it.name.lowercase().contains(q.trim().lowercase()) }.forEach { t ->
                PillButton(t.name, UopBlue, UopYellow) { onRoom(t) }
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("In the hall", color = UopBlue, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            others.filter { q.isBlank() || it.name.lowercase().contains(q.trim().lowercase()) }.forEach { t ->
                PillButton(t.name, UopYellow, UopBlue) { onRoom(t) }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("Start at the main entrance, facing into the hall.", color = UopBlue, fontSize = 14.sp)
    }
}


// ---- prototype icons, drawn as vectors (no icon library needed) -------------------------------------
@Composable
fun PinIcon(modifier: Modifier) = Canvas(modifier) {
    val w = size.width; val h = size.height
    val pin = Path().apply {
        moveTo(w / 2, h)
        cubicTo(w * 0.05f, h * 0.55f, 0f, h * 0.42f, 0f, w / 2)
        cubicTo(0f, w * 0.2f, w * 0.22f, 0f, w / 2, 0f)
        cubicTo(w * 0.78f, 0f, w, w * 0.2f, w, w / 2)
        cubicTo(w, h * 0.42f, w * 0.95f, h * 0.55f, w / 2, h)
        close()
    }
    drawPath(pin, UopBlue)
    drawCircle(UopYellow, w * 0.2f, Offset(w / 2, w / 2))
}

@Composable
fun MicIcon(modifier: Modifier) = Canvas(modifier) {
    val w = size.width; val h = size.height
    drawRoundRect(UopBlue, Offset(w * 0.22f, 0f), Size(w * 0.56f, h * 0.6f), CornerRadius(w * 0.28f))
    drawArc(UopBlue, 0f, 180f, false, Offset(0f, h * 0.22f), Size(w, h * 0.55f), style = Stroke(w * 0.14f, cap = StrokeCap.Round))
    drawLine(UopBlue, Offset(w / 2, h * 0.77f), Offset(w / 2, h * 0.95f), w * 0.14f)
    drawLine(UopBlue, Offset(w * 0.25f, h * 0.96f), Offset(w * 0.75f, h * 0.96f), w * 0.14f, StrokeCap.Round)
}

@Composable
fun BackCircle(onClick: () -> Unit) {
    Box(Modifier.size(34.dp).shadow(3.dp, CircleShape).background(UopBlue, CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(14.dp)) {
            val w = size.width; val h = size.height
            drawLine(Color.White, Offset(w * 0.7f, h * 0.1f), Offset(w * 0.3f, h * 0.5f), w * 0.2f, StrokeCap.Round)
            drawLine(Color.White, Offset(w * 0.3f, h * 0.5f), Offset(w * 0.7f, h * 0.9f), w * 0.2f, StrokeCap.Round)
        }
    }
}


// ---- 3b. Where are you? (tap the plan, or pick a place from the list — works with TalkBack) ----------
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocationPicker(current: P, onBack: () -> Unit, onConfirm: (P, String) -> Unit) {
    val planner = remember { GridPlanner() }
    var picked by remember { mutableStateOf(current) }
    var label by remember { mutableStateOf<String?>(null) }
    Page {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackCircle(onBack)
            Spacer(Modifier.size(10.dp))
            Column {
                Text("Where are you?", color = UopBlue, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(label ?: "Tap anywhere on the plan", color = UopBlue, fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        // big plan, rotated so the building fills the phone; tap anywhere to drop your pin
        Box(Modifier.fillMaxWidth().weight(1f).shadow(4.dp, RoundedCornerShape(12.dp))
            .background(Color(0xFFFAF6EC), RoundedCornerShape(12.dp)).padding(6.dp)) {
            MiniMap(picked, Room.ENTRY_HEADING, if (label == null) null else emptyList(), null, Modifier.fillMaxSize(),
                labels = true, rotated = true) { p ->
                planner.nearestWalkable(p)?.let { q -> picked = q; label = "My spot in ${placeName(q)}" }
            }
        }
        Spacer(Modifier.height(8.dp))
        // fallback for screen-reader users: named places
        var showList by remember { mutableStateOf(false) }
        Text(if (showList) "Hide list ▲" else "Or choose a named place ▼", color = UopBlue, fontWeight = FontWeight.Bold,
            fontSize = 15.sp, modifier = Modifier.clickable { showList = !showList }.padding(vertical = 4.dp))
        if (showList) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val places = listOf("Entrance" to Room.start) + Room.targets.filter { it.name != "Entrance" }.map { it.name to it.p }
                places.forEach { (name, p) ->
                    val sel = label == name
                    PillButton(name, if (sel) UopBlue else UopYellow, if (sel) Color.White else UopBlue) { picked = p; label = name }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PillButton(if (label == null) "Tap the plan first" else "Start from here", UopRed, Color.White, big = true) {
                label?.let { onConfirm(picked, it) }
            }
        }
    }
}
