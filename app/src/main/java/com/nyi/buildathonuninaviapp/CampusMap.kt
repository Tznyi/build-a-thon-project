package com.nyi.buildathonuninaviapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker

data class CampusBuilding(val name: String, val lat: Double, val lng: Double, val hasIndoorMap: Boolean = false)

/**
 * University of Plymouth city-centre campus.
 * Verified (Wikipedia infobox coordinates): Babbage, Roland Levinsky, Francis Drake Hall.
 * APPROXIMATE (placed from the campus map layout; adjust after checking on the map): the rest.
 */
object Campus {
    val center = GeoPoint(50.3755, -4.1395)
    val buildings = listOf(
        CampusBuilding("Smeaton", 50.37560, -4.13930, hasIndoorMap = true),   // approx: James St, by the library
        CampusBuilding("Babbage", 50.3754, -4.1408),
        CampusBuilding("Roland Levinsky", 50.374121, -4.138512),
        CampusBuilding("Charles Seale-Hayne Library", 50.37530, -4.13890),     // approx
        CampusBuilding("Portland Square", 50.37660, -4.14000),                  // approx
        CampusBuilding("Nancy Astor", 50.37700, -4.13830),                      // approx
        CampusBuilding("Francis Drake Hall", 50.376308, -4.139249),
    )
}

@Composable
fun CampusMap(modifier: Modifier, focus: CampusBuilding?, onTap: (CampusBuilding) -> Unit) {
    val ctx = LocalContext.current
    val map = remember {
        Configuration.getInstance().userAgentValue = ctx.packageName   // required by the OSM tile policy
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(17.6)
            controller.setCenter(Campus.center)
            for (b in Campus.buildings) {
                overlays.add(Marker(this).apply {
                    position = GeoPoint(b.lat, b.lng)
                    title = b.name
                    snippet = if (b.hasIndoorMap) "Indoor navigation available" else "Indoor map coming soon"
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                    setOnMarkerClickListener { m, _ -> m.showInfoWindow(); onTap(b); true }
                })
            }
        }
    }
    LaunchedEffect(focus) { focus?.let { map.controller.animateTo(GeoPoint(it.lat, it.lng)) } }
    DisposableEffect(Unit) { map.onResume(); onDispose { map.onPause(); map.onDetach() } }
    AndroidView(factory = { map }, modifier = modifier)
}
