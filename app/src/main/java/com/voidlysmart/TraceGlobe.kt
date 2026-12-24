package com.voidlysmart

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.provider.Settings
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Interactive orthographic globe for traceroute hops.
 *
 * Only hops that carry a real [TraceLocation] are plotted; hops without a
 * known location are never given invented coordinates and appear only in the
 * hop list. A segment that spans unlocated hops is dashed, because the path
 * between the two located points is not actually known. This is a geographic
 * visualization, not a claim about physical cable routing.
 *
 * Drag to rotate. New hops reveal with a smooth segment animation.
 */
/** Camera state hoisted so tab switches keep the framed route. */
class TraceCameraState {
    var centerLat by mutableStateOf(20.0)
    var centerLon by mutableStateOf(0.0)
    var zoom by mutableStateOf(1f)
    var userMoved by mutableStateOf(false)
}

@Composable
fun TraceGlobe(
    hops: List<TraceHop>,
    origin: TraceLocation? = null,
    originLabel: String? = null,
    exit: TraceLocation? = null,
    camera: TraceCameraState? = null,
    status: TraceStatus = TraceStatus.RUNNING,
    modifier: Modifier = Modifier,
    contentDescription: String = "Traceroute globe",
    selectedIndex: Int? = null,
    onSelectHop: (Int?) -> Unit = {}
) {
    val located = hops.filter { it.location != null }
    val context = LocalContext.current
    // Respect reduced motion: when the system animator scale is off, hops
    // appear immediately instead of animating.
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }
    val progress by animateFloatAsState(
        targetValue = located.size.toFloat(),
        animationSpec = tween(if (reducedMotion) 0 else 650),
        label = "trace reveal"
    )
    var landRings by remember { mutableStateOf<List<List<Pair<Double, Double>>>>(emptyList()) }
    LaunchedEffect(context) {
        landRings = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open("land110.txt").bufferedReader().use {
                    parseLandRings(it.readText())
                }
            }.getOrDefault(emptyList())
        }
    }
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    // Windows parity palette (design tokens): primary mint, muted slate.
    val accent = if (dark) Color(0xFF00D4AA) else Color(0xFF006B57)
    val onAccent = if (dark) Color(0xFF071B19) else Color.White
    val noReply = MaterialTheme.colorScheme.error
    val sphere = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textMeasurer = rememberTextMeasurer()

    val cam = camera ?: remember { TraceCameraState() }
    var centerLat by cam::centerLat
    var centerLon by cam::centerLon
    var zoom by cam::zoom
    var userMoved by cam::userMoved
    // Projected marker centres from the last draw, for tap selection.
    // Plain holder, not snapshot state: writing state during Canvas draw
    // can loop recomposition and crash after Trace (owner report).
    val markerPoints = remember { mutableListOf<Pair<Int, Offset>>() }
    val firstLocation = located.firstOrNull()?.location
    // New run (empty RUNNING snapshot): reset camera so a previous route's
    // zoom/polar centre never leaks into a 0-mapped run (owner VPN test).
    LaunchedEffect(status, hops.isEmpty()) {
        if (status == TraceStatus.RUNNING && hops.isEmpty()) {
            centerLat = 20.0; centerLon = 0.0; zoom = 1f; userMoved = false
        }
    }
    LaunchedEffect(firstLocation) {
        if (!userMoved && firstLocation != null) {
            centerLat = firstLocation.latitude.coerceIn(-55.0, 55.0)
            centerLon = firstLocation.longitude
        }
    }
    // Before any trace (or with no mapped hops yet) frame the current /
    // pre-connect origin so its marker is actually visible on entry,
    // unless the user has taken over the camera.
    LaunchedEffect(origin, located.isEmpty(), exit) {
        if (!userMoved && located.isEmpty() && origin != null && exit == null) {
            val (lat, lon, targetZoom) = currentLocationCamera(origin)
            centerLat = lat; centerLon = lon; zoom = targetZoom
        }
    }
    // Once the route is found, frame its region: animate centre + zoom to
    // fit all located hops, unless the user has taken over the camera.
    val routeFound = status == TraceStatus.REACHED || status == TraceStatus.UNCONFIRMED
    // Windows parity: remote refits as hops arrive; fit during the run too.
    LaunchedEffect(routeFound, located.size, exit, origin) {
        if (userMoved || (located.isEmpty() && exit == null)) return@LaunchedEffect
        val fit = fitRouteCamera(
            listOfNotNull(origin?.let { it.latitude to it.longitude }, exit?.let { it.latitude to it.longitude }) +
                located.mapNotNull { it.location?.let { loc -> loc.latitude to loc.longitude } }
        ) ?: return@LaunchedEffect
        val (targetLat, targetLon, targetZoom) = fit
        if (reducedMotion) {
            centerLat = targetLat
            centerLon = targetLon
            zoom = targetZoom
        } else {
            val startLat = centerLat
            val startLon = centerLon
            val startZoom = zoom
            val anim = androidx.compose.animation.core.Animatable(0f)
            anim.animateTo(1f, tween(if (routeFound) 900 else 600)) {
                val t = value
                centerLat = startLat + (targetLat - startLat) * t
                centerLon = startLon + (targetLon - startLon) * t
                zoom = startZoom + (targetZoom - startZoom) * t
            }
        }
    }

    Canvas(
        modifier
            .fillMaxSize()
            .semantics { this.contentDescription = contentDescription }
            .pointerInput(Unit) {
                // Drag rotates, pinch zooms; redraws happen only on state
                // change, so an idle globe costs no GPU/battery.
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    userMoved = true
                    centerLon -= pan.x * 0.3 / zoom
                    centerLat = (centerLat + pan.y * 0.3 / zoom).coerceIn(-80.0, 80.0)
                    zoom = (zoom * gestureZoom).coerceIn(0.7f, 6f)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onTap = { tap ->
                    val hit = markerPoints.minByOrNull { (_, pt) ->
                        (pt - tap).getDistance()
                    }
                    onSelectHop(
                        if (hit != null && (hit.second - tap).getDistance() < 36.dp.toPx()) {
                            hit.first
                        } else {
                            null
                        }
                    )
                }, onDoubleTap = {
                    userMoved = false
                    val home = firstLocation ?: origin
                    if (home != null) {
                        val (lat, lon, targetZoom) = currentLocationCamera(home)
                        centerLat = lat; centerLon = lon; zoom = targetZoom
                    } else {
                        centerLat = 20.0; centerLon = 0.0; zoom = 1f
                    }
                })
            }
    ) {
        val radius = min(size.width, size.height) * 0.46f * zoom
        val center = Offset(size.width / 2, size.height / 2)
        val lat0 = Math.toRadians(centerLat)
        val lon0 = Math.toRadians(centerLon)

        fun project(latDeg: Double, lonDeg: Double): Offset? {
            val lat = Math.toRadians(latDeg)
            val lon = Math.toRadians(lonDeg) - lon0
            val depth = sin(lat0) * sin(lat) + cos(lat0) * cos(lat) * cos(lon)
            if (depth < 0) return null
            return center + Offset(
                (radius * cos(lat) * sin(lon)).toFloat(),
                (-radius * (cos(lat0) * sin(lat) - sin(lat0) * cos(lat) * cos(lon))).toFloat()
            )
        }

        drawCircle(sphere, radius, center)
        // Natural Earth land polygons (public domain), clipped at the limb.
        val landFill = accent.copy(alpha = 0.16f)
        val landStroke = accent.copy(alpha = 0.38f)
        for (ring in landRings) {
            val clipped = clipToVisibleHemisphere(
                ring.map { (lon, lat) -> toCameraPoint(lon, lat, centerLat, centerLon) }
            )
            if (clipped.size < 3) continue
            val path = Path()
            clipped.forEachIndexed { i, point ->
                val px = center.x + (radius * point.x).toFloat()
                val py = center.y - (radius * point.y).toFloat()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            drawPath(path, landFill)
            drawPath(path, landStroke, style = Stroke(1.dp.toPx()))
        }
        for (lat in -60..60 step 30) {
            var last: Offset? = null
            for (lon in -180..180 step 3) {
                val next = project(lat.toDouble(), lon.toDouble())
                val prev = last
                if (prev != null && next != null) drawLine(grid, prev, next, 1.dp.toPx())
                last = next
            }
        }
        for (lon in -180..150 step 30) {
            var last: Offset? = null
            for (lat in -90..90 step 3) {
                val next = project(lat.toDouble(), lon.toDouble())
                val prev = last
                if (prev != null && next != null) drawLine(grid, prev, next, 1.dp.toPx())
                last = next
            }
        }
        drawCircle(grid, radius, center, style = Stroke(1.dp.toPx()))

        // Pre-connect origin (approximate country position): violet marker
        // + dashed segment to the first mapped hop. The dashed style marks
        // that the exact path from the device is not measured.
        val firstMapped = located.firstOrNull()?.location
        if (origin != null && firstMapped != null) {
            var last: Offset? = null
            for (s in 0..48) {
                val point = greatCirclePoint(origin, firstMapped, s / 48.0)
                val next = project(point.first, point.second)
                val prev = last
                if (prev != null && next != null) {
                    drawLine(
                        color = Color(0xFF818CF8).copy(alpha = 0.85f),
                        start = prev, end = next, strokeWidth = 1.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f, 8f))
                    )
                }
                last = next
            }
        }
        if (origin != null) {
            project(origin.latitude, origin.longitude)?.let { point ->
                drawCircle(Color(0xFF818CF8).copy(alpha = 0.3f), 11.dp.toPx(), point)
                drawCircle(Color(0xFF6366F1), 7.dp.toPx(), point)
                drawCircle(Color.White, 2.5.dp.toPx(), point)
                // Label the marker itself (current location while VPN off,
                // pre-connect origin while connected), edge-safe like the
                // hop labels: explicit size, clamped, skipped if no room.
                originLabel?.let { label ->
                    val style = TextStyle(color = labelColor, fontSize = 10.sp)
                    val measured = textMeasurer.measure(label, style)
                    val desiredY = if (point.y > size.height * 0.72f) {
                        point.y - 11.dp.toPx() - measured.size.height - 6.dp.toPx()
                    } else {
                        point.y + 11.dp.toPx() + 4.dp.toPx()
                    }
                    safeLabelTopLeft(
                        point.x - measured.size.width / 2f, desiredY,
                        measured.size.width.toFloat(), measured.size.height.toFloat(),
                        size.width, size.height
                    )?.let { topLeft ->
                        drawRoundRect(
                            color = sphere.copy(alpha = 0.92f),
                            topLeft = Offset(topLeft.x - 4.dp.toPx(), topLeft.y - 2.dp.toPx()),
                            size = androidx.compose.ui.geometry.Size(
                                measured.size.width + 8.dp.toPx(),
                                measured.size.height + 4.dp.toPx()
                            ),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                        )
                        drawText(
                            textMeasurer = textMeasurer,
                            text = label,
                            topLeft = topLeft,
                            style = style,
                            size = androidx.compose.ui.geometry.Size(
                                measured.size.width.toFloat(),
                                measured.size.height.toFloat()
                            )
                        )
                    }
                }
            }
        }

        // Path segments along great circles between consecutive located hops.
        for (i in 1 until located.size) {
            val from = located[i - 1]
            val to = located[i]
            val fraction = (progress - i).coerceIn(0f, 1f)
            if (fraction <= 0f) continue
            val dashed = to.index - from.index > 1
            val steps = 48
            var last: Offset? = null
            val visibleSteps = (steps * fraction).toInt().coerceAtLeast(1)
            for (s in 0..visibleSteps) {
                val point = greatCirclePoint(from.location!!, to.location!!, s.toDouble() / steps)
                val next = project(point.first, point.second)
                val prev = last
                if (prev != null && next != null) {
                    drawLine(
                        color = accent.copy(alpha = 0.18f),
                        start = prev,
                        end = next,
                        strokeWidth = 5.dp.toPx()
                    )
                    // Windows parity: dashed primary route line; wider dash
                    // where it spans hops with unknown location.
                    drawLine(
                        color = accent,
                        start = prev,
                        end = next,
                        strokeWidth = 1.6.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(
                            if (dashed) floatArrayOf(2f, 10f) else floatArrayOf(6f, 4f)
                        )
                    )
                }
                last = next
            }
        }

        // Windows parity reveal head + fading trail (skipped reduced motion
        // because progress snaps instantly there).
        if (!reducedMotion && located.size > 1 && progress > 1f &&
            progress < located.size.toFloat()
        ) {
            val seg = progress.toInt().coerceIn(1, located.lastIndex)
            val frac = (progress - seg).coerceIn(0f, 1f)
            for (k in 8 downTo 0) {
                val t = frac - k * 0.03f
                if (t < 0f) continue
                val gp = greatCirclePoint(
                    located[seg - 1].location!!, located[seg].location!!, t.toDouble()
                )
                val pt = project(gp.first, gp.second) ?: continue
                if (k == 0) {
                    drawCircle(Color.White, 3.dp.toPx(), pt)
                } else {
                    drawCircle(
                        accent.copy(alpha = 1f - k / 9f), 1.8.dp.toPx(), pt
                    )
                }
            }
        }

        // Hop markers: hops sharing (near-)identical approximate coordinates
        // are clustered into one marker with a combined label (e.g. "12·13")
        // so points and numbers never overlap. Coordinates are never moved.
        val clusters = clusterLocatedHops(located)
        val drawnPoints = mutableListOf<Pair<Int, Offset>>()
        clusters.forEachIndexed { ci, cluster ->
            val point = project(cluster.latitude, cluster.longitude) ?: return@forEachIndexed
            drawnPoints.add(cluster.hops.first().index to point)
            val fraction = (progress - cluster.firstOrder).coerceIn(0f, 1f)
            if (fraction <= 0f) return@forEachIndexed
            val silent = cluster.hops.none { it.answered }
            // Windows parity: 14dp numbered primary circle.
            val markerRadius = (7 + min(cluster.hops.size - 1, 3)).dp.toPx()
            if (silent) {
                drawCircle(noReply.copy(alpha = fraction), markerRadius + 1.dp.toPx(), point, style = Stroke(2.dp.toPx()))
                val d = 4.dp.toPx()
                drawLine(noReply.copy(alpha = fraction), point + Offset(-d, -d), point + Offset(d, d), 2.dp.toPx())
                drawLine(noReply.copy(alpha = fraction), point + Offset(-d, d), point + Offset(d, -d), 2.dp.toPx())
            } else {
                // Windows parity: origin violet, endpoint mint with ring,
                // intermediate primary.
                val isOrigin = cluster.hops.any { it.index == 0 }
                val isEndpoint = ci == clusters.lastIndex
                val fill = if (isOrigin) {
                    if (dark) Color(0xFF818CF8) else Color(0xFF6366F1)
                } else {
                    accent
                }
                drawCircle(fill.copy(alpha = fraction * 0.3f), markerRadius + 4.dp.toPx(), point)
                drawCircle(fill.copy(alpha = fraction), markerRadius, point)
                if (isEndpoint) {
                    drawCircle(
                        accent.copy(alpha = fraction),
                        markerRadius + 3.dp.toPx(), point,
                        style = Stroke(1.5.dp.toPx())
                    )
                    drawCircle(Color.White.copy(alpha = fraction), 2.5.dp.toPx(), point)
                }
                if (selectedIndex != null &&
                    cluster.hops.any { it.index == selectedIndex }
                ) {
                    drawCircle(
                        Color.White.copy(alpha = fraction),
                        markerRadius + 7.dp.toPx(), point,
                        style = Stroke(1.5.dp.toPx())
                    )
                }
            }
            if (markerPoints != drawnPoints) {
                markerPoints.clear()
                markerPoints.addAll(drawnPoints)
            }
            if (cluster.hops.size > 1) {
                drawCircle(accent.copy(alpha = fraction * 0.7f), markerRadius + 8.dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
            }
            val label = cluster.hops.joinToString("·") { it.index.toString() }
            val numStyle = TextStyle(
                color = (if (silent) labelColor else onAccent).copy(alpha = fraction),
                fontSize = if (cluster.hops.size > 2) 7.sp else 8.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
            )
            val measured = textMeasurer.measure(label, numStyle)
            // Explicit size + clamped topLeft: the size-less drawText
            // overload derives maxWidth/maxHeight from remaining canvas
            // space, which goes negative (crash 2026-12-19) when a zoomed
            // marker sits at/beyond the canvas edge.
            safeLabelTopLeft(
                point.x - measured.size.width / 2f,
                point.y - measured.size.height / 2f,
                measured.size.width.toFloat(), measured.size.height.toFloat(),
                size.width, size.height
            )?.let { topLeft ->
                drawText(
                    textMeasurer = textMeasurer,
                    text = label,
                    topLeft = topLeft,
                    style = numStyle,
                    size = androidx.compose.ui.geometry.Size(
                        measured.size.width.toFloat(),
                        measured.size.height.toFloat()
                    )
                )
            }
            // Windows parity: city label on first/last located hop.
            val isEdge = ci == 0 || ci == clusters.lastIndex
            val city = cluster.hops.first().location?.city
            if (isEdge && city != null) {
                val cityStyle = TextStyle(color = labelColor.copy(alpha = fraction), fontSize = 10.sp)
                val cm = textMeasurer.measure(city, cityStyle)
                val desiredCy = if (point.y > size.height * 0.72f) {
                    point.y - markerRadius - cm.size.height - 6.dp.toPx()
                } else {
                    point.y + markerRadius + 4.dp.toPx()
                }
                // Same edge safety as the number label: clamp inside the
                // canvas, skip when the label cannot fit at all, and pass
                // an explicit size so constraints never go negative.
                safeLabelTopLeft(
                    point.x - cm.size.width / 2f, desiredCy,
                    cm.size.width.toFloat(), cm.size.height.toFloat(),
                    size.width, size.height
                )?.let { topLeft ->
                    drawRoundRect(
                        color = sphere.copy(alpha = fraction * 0.92f),
                        topLeft = Offset(topLeft.x - 4.dp.toPx(), topLeft.y - 2.dp.toPx()),
                        size = androidx.compose.ui.geometry.Size(
                            cm.size.width + 8.dp.toPx(), cm.size.height + 4.dp.toPx()
                        ),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                    )
                    drawText(
                        textMeasurer = textMeasurer,
                        text = city,
                        topLeft = topLeft,
                        style = cityStyle,
                        size = androidx.compose.ui.geometry.Size(
                            cm.size.width.toFloat(), cm.size.height.toFloat()
                        )
                    )
                }
            }
        }
        // A public egress can differ from the peer. Never draw an unmeasured hop to it.
        exit?.let { place ->
            project(place.latitude, place.longitude)?.let { point ->
                drawCircle(Color(0xFFFFB545), 12.dp.toPx(), point, style = Stroke(3.dp.toPx()))
                drawCircle(Color.White, 15.dp.toPx(), point, style = Stroke(1.dp.toPx()))
            }
        }
    }
}


/**
 * Camera framing for a lone current/pre-connect origin marker: centred on
 * the approximate country position at a modest zoom, latitude clamped so
 * the view is never polar.
 */
internal fun currentLocationCamera(
    origin: TraceLocation
): Triple<Double, Double, Float> = Triple(
    origin.latitude.coerceIn(-55.0, 55.0), origin.longitude, 1.35f
)

/**
 * Clamps a label's top-left so the whole label stays inside the canvas.
 * Returns null when the label is larger than the canvas (caller skips
 * drawing). Guarantees the remaining-space constraints Compose derives
 * for drawText can never be negative, even for markers projected at or
 * beyond the canvas edge while zoomed.
 */
internal fun safeLabelTopLeft(
    desiredX: Float, desiredY: Float,
    labelWidth: Float, labelHeight: Float,
    canvasWidth: Float, canvasHeight: Float
): Offset? {
    if (labelWidth < 0f || labelHeight < 0f) return null
    if (labelWidth > canvasWidth || labelHeight > canvasHeight) return null
    if (!desiredX.isFinite() || !desiredY.isFinite()) return null
    return Offset(
        desiredX.coerceIn(0f, canvasWidth - labelWidth),
        desiredY.coerceIn(0f, canvasHeight - labelHeight)
    )
}

/** Spherical interpolation between two locations; returns (latitude, longitude). */
internal fun greatCirclePoint(
    from: TraceLocation,
    to: TraceLocation,
    t: Double
): Pair<Double, Double> {
    val lat1 = Math.toRadians(from.latitude)
    val lon1 = Math.toRadians(from.longitude)
    val lat2 = Math.toRadians(to.latitude)
    val lon2 = Math.toRadians(to.longitude)
    val x1 = cos(lat1) * cos(lon1); val y1 = cos(lat1) * sin(lon1); val z1 = sin(lat1)
    val x2 = cos(lat2) * cos(lon2); val y2 = cos(lat2) * sin(lon2); val z2 = sin(lat2)
    val dot = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
    val angle = acos(dot)
    if (angle < 1e-9) return from.latitude to from.longitude
    val a = sin((1 - t) * angle) / sin(angle)
    val b = sin(t * angle) / sin(angle)
    val x = a * x1 + b * x2
    val y = a * y1 + b * y2
    val z = a * z1 + b * z2
    val lat = Math.toDegrees(atan2(z, sqrt(x * x + y * y)))
    val lon = Math.toDegrees(atan2(y, x))
    return lat to lon
}

/** A group of located hops sharing (near-)identical approximate coordinates. */
internal data class HopCluster(
    val latitude: Double,
    val longitude: Double,
    val hops: List<TraceHop>,
    val firstOrder: Int
)

/**
 * Groups hops whose approximate coordinates coincide (country centroids are
 * identical for same-country hops) so markers/labels do not overlap.
 * Coordinates themselves are never altered or invented.
 */
internal fun clusterLocatedHops(located: List<TraceHop>): List<HopCluster> {
    val groups = LinkedHashMap<Pair<Long, Long>, MutableList<Pair<Int, TraceHop>>>()
    located.forEachIndexed { order, hop ->
        val loc = hop.location ?: return@forEachIndexed
        val key = Math.round(loc.latitude * 20) to Math.round(loc.longitude * 20)
        groups.getOrPut(key) { mutableListOf() }.add(order to hop)
    }
    return groups.values.map { entries ->
        val first = entries.first().second.location!!
        HopCluster(first.latitude, first.longitude, entries.map { it.second }, entries.first().first)
    }
}
