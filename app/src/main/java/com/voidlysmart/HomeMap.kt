package com.voidlysmart

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.*
import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

internal data class MapPoint(val index: Int, val place: TraceLocation)

/** One land or water run of a cable-routed leg, in unwrapped lon/lat. */
private data class CableRun(
    val from: Pair<Double,Double>, val to: Pair<Double,Double>, val land: Boolean)

private fun lerpLonLat(
    a: Pair<Double,Double>, b: Pair<Double,Double>, t: Float
) = (a.first + (b.first - a.first) * t) to (a.second + (b.second - a.second) * t)

/** Refresh on default-network changes, only while the disconnected dashboard is visible. */
@Composable
private fun idleOrigin(): OriginRecord? {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    // Seed from the last stored origin and keep it visible while a recapture
    // runs or fails; only a successful capture replaces it.
    val origin by produceState<OriginRecord?>(TraceOrigin.stored(context), owner) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            callbackFlow {
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) { trySend(network) }
                    override fun onLost(network: Network) { trySend(cm.activeNetwork) }
                }
                val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
                trySend(cm.activeNetwork)
                awaitClose { if (registered) runCatching { cm.unregisterNetworkCallback(callback) } }
            }.distinctUntilChanged().collectLatest { network ->
                if (network != null) {
                    val captured = withContext(Dispatchers.IO) {
                        TraceGeo.warmUp(context)
                        TraceOrigin.capture(context, network)
                    }
                    value = retainOrigin(value, captured)
                }
            }
        }
    }
    return origin
}

private fun landPath(rings: List<List<Pair<Double,Double>>>) = Path().apply {
    fillType = PathFillType.EvenOdd
    for (ring in rings) {
        var previous = ring.first().first
        ring.forEachIndexed { index, (lon, lat) ->
            previous += relativeLon(lon, previous)
            if (index == 0) moveTo(previous.toFloat(), -lat.toFloat())
            else lineTo(previous.toFloat(), -lat.toFloat())
        }
        close()
    }
}

private val seaBlue = Color(0xFF28DAFF)
private val landGreen = Color(0xFF49F6B4)

@Composable
private fun RouteLegend(modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.background(Color(0xE5071C30),shape).border(1.dp,Color(0x6659A0C0),shape)
        .padding(horizontal=10.dp, vertical=4.dp).testTag("routeLegend"),
        verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.estimated_path), color=Color.White, fontSize=11.sp, maxLines=1)
        Canvas(Modifier.size(16.dp,3.dp)) {
            drawLine(landGreen, Offset(0f,center.y), Offset(size.width,center.y), 2.dp.toPx(), StrokeCap.Round)
        }
        Text(stringResource(R.string.route_land), color=Color.White, fontSize=11.sp, maxLines=1)
        Canvas(Modifier.size(16.dp,3.dp)) {
            drawLine(seaBlue, Offset(0f,center.y), Offset(size.width,center.y), 2.dp.toPx(),
                pathEffect=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),2.dp.toPx())))
        }
        Text(stringResource(R.string.route_water), color=Color.White, fontSize=11.sp, maxLines=1)
        // Real geotraced reply hops are ringed dots; the line is estimated.
        Canvas(Modifier.size(10.dp)) {
            drawCircle(landGreen, size.minDimension/2)
            drawCircle(Color.White, size.minDimension/2, style=Stroke(1.5.dp.toPx()))
        }
        Text(stringResource(R.string.route_real_hop), color=Color.White, fontSize=11.sp, maxLines=1)
    }
}

/** Only reply markers represent transit probes. Lines, including the link to the exit, are estimates. */
@Composable
internal fun HomeMap(route: ConnectionRoute?, exitIp: String?, slot: Rect, dark: Boolean, idle: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val snapshot = route?.measurement?.collectAsStateWithLifecycle()?.value
    val capturedOrigin = if (idle) idleOrigin() else route?.origin
    // A new tunnel attempt may start before its origin is known; keep the
    // last known origin marker instead of letting it vanish between routes.
    var lastOrigin by remember { mutableStateOf(TraceOrigin.stored(context)) }
    LaunchedEffect(capturedOrigin) { if (capturedOrigin != null) lastOrigin = capturedOrigin }
    val origin = capturedOrigin ?: lastOrigin
    val rings by produceState<List<List<Pair<Double,Double>>>>(emptyList(), context) {
        value = withContext(Dispatchers.IO) {
            context.assets.open("countries110.txt").bufferedReader().use { parseLandRings(it.readText()) }
        }
    }
    val exit by key(route, exitIp) {
        produceState<TraceLocation?>(null) {
            // Fall back to the server endpoint when the public exit IP is
            // not known yet; otherwise wrong-continent hops cannot be
            // filtered and drag the route across the world.
            val target = exitIp ?: route?.endpoint
            if (target != null) value = withContext(Dispatchers.IO) {
                runCatching { TraceGeo.locate(context, target) }.getOrNull()
            }
        }
    }
    val points = remember(snapshot, origin, exit) {
        buildList {
            val originPlace = origin?.let { TraceLocation(it.city ?: it.country, it.latitude, it.longitude) }
            val exitPlace = exit
            if (originPlace != null) add(MapPoint(0, originPlace))
            snapshot?.hops?.forEach { hop ->
                if (hop.address != null) hop.location?.let { place ->
                    // Drop hops GeoIP placed on the wrong continent.
                    if (originPlace == null || exitPlace == null || plausibleHop(originPlace, exitPlace, place)) {
                        add(MapPoint(hop.index, place))
                    }
                }
            }
        }
    }
    val land = remember(rings) { landPath(rings) }
    // Keep the camera still while a replacement tunnel starts, without retaining its old markers.
    val visible = points.map { it.place } + listOfNotNull(exit)
    var lastFrame by remember { mutableStateOf(emptyList<TraceLocation>()) }
    LaunchedEffect(visible) { if (visible.isNotEmpty()) lastFrame = visible }
    val locations = visible.ifEmpty { lastFrame }
    val ref = locations.firstOrNull()?.longitude ?: 33.0
    val x = locations.map { relativeLon(it.longitude, ref) }.ifEmpty { listOf(0.0) }
    val y = locations.map { it.latitude }.ifEmpty { listOf(42.0) }
    val longitude = remember { Animatable(ref.toFloat()) }
    val target = ref + (x.max()+x.min())/2
    LaunchedEffect(target) {
        val start = longitude.value
        longitude.animateTo(start + relativeLon(target,start.toDouble()).toFloat(), tween(850))
    }
    val lat by animateFloatAsState(((y.max()+y.min())/2).toFloat(), tween(850), label="latitude")
    val lonSpan by animateFloatAsState((x.max()-x.min()).toFloat(), tween(850), label="longitude span")
    val latSpan by animateFloatAsState((y.max()-y.min()).toFloat(), tween(850), label="latitude span")
    val surface = remember(rings) { RouteSurface(rings) }
    val router = remember(rings) { CableRouter(rings) }
    // While the trace runs, show one faint dashed provisional cable leg
    // origin -> exit so the map is not empty during a long trace. When
    // the trace finishes, replace it once with the route through the
    // real hops (e.g. Tehran -> Europe -> Singapore -> Tokyo).
    val traceDone = snapshot == null || snapshot.status != TraceStatus.RUNNING
    val provisional = !traceDone
    val legs = remember(points, exit, traceDone, origin) {
        if (traceDone) (points + listOfNotNull(exit?.let { MapPoint(Int.MAX_VALUE, it) })).zipWithNext()
        else {
            val from = origin?.let { MapPoint(0, TraceLocation(it.city ?: it.country, it.latitude, it.longitude)) }
            val to = exit?.let { MapPoint(Int.MAX_VALUE, it) }
            if (from != null && to != null) listOf(from to to) else emptyList()
        }
    }
    // Cable-routed polylines (land corridor / submarine crossing), computed
    // off the main thread and tagged with the legs they belong to. A leg
    // whose routed polyline is not ready yet draws NO line at all: a
    // straight-chord placeholder would flash first and then be replaced by
    // the real cable path, which reads as a fake route.
    val routedState by produceState<Pair<List<Pair<MapPoint,MapPoint>>,List<List<Pair<Double,Double>>>>?>(
        null, router, legs) {
        if (legs.isNotEmpty()) {
            val computed = withContext(Dispatchers.Default) {
                legs.map { (a,b) -> router.route(a.place, b.place) }
            }
            value = legs to computed
        }
    }
    // Cache per leg so unchanged legs keep their cable path while a changed
    // leg recomputes; only a leg never routed yet shows nothing.
    var routedCache by remember {
        mutableStateOf<Map<Pair<MapPoint,MapPoint>,List<Pair<Double,Double>>>>(emptyMap())
    }
    LaunchedEffect(routedState) {
        routedState?.let { (routedLegs, polylines) ->
            routedCache = (routedCache + routedLegs.zip(polylines)).entries.toList()
                .takeLast(64).associate { it.key to it.value }
        }
    }
    val routedReady = legs.all { it in routedCache }
    // Each leg split into land/water runs along its routed polyline, using
    // the same coastline intersection as before for honest coloring.
    val parts = remember(surface, legs, routedCache) {
        legs.map { leg ->
            // No routed polyline yet -> no runs -> nothing drawn for this leg.
            val polyline = routedCache[leg] ?: return@map emptyList()
            buildList {
                for ((p,q) in polyline.zipWithNext()) {
                    val from = TraceLocation("", p.second.coerceIn(-90.0,90.0), relativeLon(p.first,0.0))
                    val to = TraceLocation("", q.second.coerceIn(-90.0,90.0), relativeLon(q.first,0.0))
                    val spans = surface.spans(from, to)
                    if (spans.isEmpty()) {
                        add(CableRun(p, q, land=true))
                    } else for (span in spans) {
                        add(CableRun(
                            lerpLonLat(p, q, span.start), lerpLonLat(p, q, span.end), span.land))
                    }
                }
            }
        }
    }
    val reveal = remember(route) { Animatable(0f) }
    LaunchedEffect(legs, surface, routedReady) {
        // Reveal is monotonic for one connection: hops arriving (or the
        // exit resolving) change the leg list, and rewinding to the shared
        // prefix redraws the whole route again and again. New legs simply
        // continue from the current progress; a new route resets it.
        // Advance only once the cable polylines exist, so the animation
        // draws the routed path itself instead of finishing invisibly
        // (or on a placeholder) before routing completes.
        if (rings.isNotEmpty() && routedReady && legs.isNotEmpty())
            reveal.animateTo(legs.size.toFloat(), tween(950, easing=LinearOutSlowInEasing))
    }
    val density = LocalDensity.current
    val legendHeight = with(density) { (30 * fontScale.coerceAtLeast(1f)).dp }
    val showLegend = parts.any { it.isNotEmpty() } && with(density) {
        slot.height >= legendHeight.toPx() + 85.dp.toPx() && slot.width >= 300.dp.toPx()*fontScale
    }
    val inset = if (showLegend) with(density) { legendHeight.toPx() } else 0f
    Box(Modifier.fillMaxSize().testTag("geoBackground").drawWithCache {
        val frame = if (slot.width > 0 && slot.height > 0) slot.copy(bottom=slot.bottom-inset)
            else Rect(0f,size.height*.37f,size.width,size.height*.62f)
        val center = relativeLon(longitude.value.toDouble(),0.0)
        val midY = lat.toDouble()
        val stretch = cos(Math.toRadians(midY)).coerceAtLeast(.4)
        val scale = min(frame.width*.73 / max(30.0, lonSpan*stretch),
            frame.height*.60 / max(10.0, latSpan.toDouble()))
        val sx = scale*stretch
        fun project(lon: Double, latitude: Double) = Offset(
            frame.center.x + (relativeLon(lon,center)*sx).toFloat(),
            frame.center.y - ((latitude-midY)*scale).toFloat())
        fun point(loc: TraceLocation) = project(loc.longitude, loc.latitude)
        val sea = if (dark) seaBlue else Color(0xFF0067AE)
        val mint = if (dark) landGreen else Color(0xFF007568)
        val ocean = if (dark) Color(0xFF031427) else Color(0xFFE7F4FC)
        val edge = if (dark) Color(0xFF030D1B) else Color(0xFFF6FAFF)
        val coast = if (dark) Color(0xFF70BCD9) else Color(0xFF47819C)
        val caption = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12.sp.toPx()
            isFakeBoldText = true
            color = android.graphics.Color.WHITE
            setShadowLayer(5f,0f,1f,android.graphics.Color.BLACK)
        }
        val labelBg = android.graphics.Paint().apply { color = 0xD5071C30.toInt() }
        val stroke = Stroke((.65.dp.toPx()/scale).toFloat())
        val step = max(10, (26.dp.toPx()/sx).toInt())
        val dash = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(),4.dp.toPx()))
        onDrawBehind {
            drawRect(ocean)
            // Transform cached geometry instead of rebuilding the coastlines every frame.
            for (wrap in -1..1) {
                val canvas = drawContext.canvas
                canvas.save()
                canvas.translate(frame.center.x + ((wrap*360-center)*sx).toFloat(),
                    frame.center.y + (midY*scale).toFloat())
                canvas.scale(sx.toFloat(),scale.toFloat())
                drawPath(land, if (dark) Color(0xFF113754) else Color(0xFFB5D9EA))
                drawPath(land, coast.copy(.68f),style=stroke)
                canvas.restore()
            }
            for (i in -180..180 step step) {
                val p = project(i.toDouble(),i.toDouble())
                drawLine(coast.copy(.13f),Offset(p.x,0f),Offset(p.x,size.height))
                drawLine(coast.copy(.13f),Offset(0f,p.y),Offset(size.width,p.y))
            }
            drawRect(Brush.verticalGradient(0f to edge, .30f to edge.copy(.60f),
                .49f to edge.copy(.04f), .61f to edge.copy(.12f), .81f to edge.copy(.33f), 1f to edge))
            val progress = reveal.value
            legs.forEachIndexed { index, (a,b) ->
                val shown = (progress-index).coerceIn(0f,1f)
                if (shown == 0f) return@forEachIndexed
                val opacity = (if (b.index > a.index+1) .65f else 1f) * if (provisional) .38f else 1f
                val runs = parts.getOrNull(index).orEmpty()
                // Reveal by routed length, not by straight-line fraction.
                val lengths = runs.map {
                    (project(it.to.first, it.to.second) - project(it.from.first, it.from.second))
                        .getDistance()
                }
                val total = lengths.sum()
                if (total <= 0f) return@forEachIndexed
                var remaining = total * shown
                var travelled = 0f
                var lastShore = -9.dp.toPx()
                runs.forEachIndexed { runIndex, run ->
                    if (remaining <= 0f) return@forEachIndexed
                    val from = project(run.from.first, run.from.second)
                    val to = project(run.to.first, run.to.second)
                    // Never draw a chord through the whole viewport at the wrap seam.
                    if (abs(to.x-from.x) > 180*sx) return@forEachIndexed
                    val fraction = (remaining / lengths[runIndex]).coerceIn(0f,1f)
                    val end = lerp(from, to, fraction)
                    val ink = if (run.land) mint else sea
                    val effect = if (run.land && !provisional) null else dash
                    drawLine(ink.copy(.13f*opacity),from,end,6.dp.toPx(),StrokeCap.Round,effect)
                    drawLine(ink.copy(opacity),from,end,2.4.dp.toPx(),StrokeCap.Round,effect)
                    // A coast crossing is not a router or a verified landing
                    // station; mark it only where land meets a real sea run.
                    val next = runs.getOrNull(runIndex+1)
                    if (next != null && next.land != run.land && fraction == 1f &&
                        travelled + lengths[runIndex] - lastShore >= 9.dp.toPx() &&
                        total - travelled - lengths[runIndex] >= 9.dp.toPx()) {
                        drawCircle(Color.White,3.8.dp.toPx(),to)
                        drawCircle(Color(0xFF071C30),2.4.dp.toPx(),to)
                        lastShore = travelled + lengths[runIndex]
                    }
                    remaining -= lengths[runIndex]
                    travelled += lengths[runIndex]
                }
            }
            fun dot(loc: TraceLocation, tint: Color, radius: Float) {
                val pos = point(loc)
                drawCircle(Brush.radialGradient(listOf(tint.copy(.65f),Color.Transparent),pos,radius*3),radius*3,pos)
                drawCircle(tint,radius,pos)
                drawCircle(if(radius > 4.dp.toPx()) ocean else Color.White,radius*.53f,pos)
            }
            // Real reply hops: ringed dots, clustered when they would overlap
            // so nearby hops stay readable instead of hiding each other.
            val hopPositions = points.mapIndexedNotNull { i, hop ->
                if (hop.index > 0 && (provisional || i <= progress)) point(hop.place) else null
            }
            val clusters = mutableListOf<Pair<Offset,Int>>()
            for (pos in hopPositions) {
                val near = clusters.indexOfFirst { (it.first-pos).getDistance() < 14.dp.toPx() }
                if (near >= 0) {
                    val (center,count) = clusters[near]
                    clusters[near] = Offset(
                        (center.x*count+pos.x)/(count+1), (center.y*count+pos.y)/(count+1)) to count+1
                } else clusters.add(pos to 1)
            }
            for ((pos,count) in clusters) {
                val radius = (3.5f + min(count-1,4)*0.8f).dp.toPx()
                drawCircle(Brush.radialGradient(listOf(mint.copy(.65f),Color.Transparent),pos,radius*3),radius*3,pos)
                drawCircle(mint,radius,pos)
                drawCircle(Color.White,radius,style=Stroke(1.6.dp.toPx()))
                if (count > 1) {
                    val text = count.toString()
                    val width = caption.measureText(text)
                    drawContext.canvas.nativeCanvas.drawText(
                        text, pos.x-width/2, pos.y-caption.ascent()/2, caption)
                }
            }
            // Full city names, wrapped instead of truncated.
            fun labelLines(name: String): List<String> {
                val maxWidth = size.width * 0.44f
                if (caption.measureText(name) <= maxWidth) return listOf(name)
                val lines = mutableListOf<String>()
                var current = ""
                for (word in name.split(' ')) {
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (caption.measureText(candidate) <= maxWidth || current.isEmpty()) {
                        current = candidate
                    } else { lines.add(current); current = word }
                }
                if (current.isNotEmpty()) lines.add(current)
                return lines
            }
            fun marker(loc: TraceLocation, tint: Color, above: Boolean, extra: Float = 0f) {
                dot(loc,tint,6.dp.toPx())
                val pos = point(loc)
                if (pos.x !in 0f..size.width) return
                val lines = labelLines(loc.city)
                val width = lines.maxOf { caption.measureText(it) }
                val lineHeight = caption.descent() - caption.ascent()
                val left = (pos.x-width/2).coerceIn(8.dp.toPx(),max(8.dp.toPx(),size.width-width-8.dp.toPx()))
                val firstBaseline = pos.y + if (above) {
                    -11.dp.toPx() - extra - (lines.size-1)*lineHeight
                } else 22.dp.toPx() + extra
                val pad = 4.dp.toPx()
                drawContext.canvas.nativeCanvas.apply {
                    drawRoundRect(left-pad,firstBaseline+caption.ascent()-pad/2,
                        left+width+pad,firstBaseline+(lines.size-1)*lineHeight+caption.descent()+pad/2,
                        pad,pad,labelBg)
                    lines.forEachIndexed { i, line ->
                        drawText(line,left+(width-caption.measureText(line))/2,
                            firstBaseline+i*lineHeight,caption)
                    }
                }
            }
            val originPoint = points.firstOrNull { it.index==0 }?.place
            val exitPoint = exit
            // Keep origin/exit labels apart when the markers are close.
            val labelClash = originPoint != null && exitPoint != null &&
                (point(originPoint)-point(exitPoint)).getDistance() < 90.dp.toPx()
            originPoint?.let { marker(it,Color(0xFFB77AFF),false,if (labelClash) 16.dp.toPx() else 0f) }
            exitPoint?.let { marker(it,Color(0xFFFFB342),true,if (labelClash) 16.dp.toPx() else 0f) }
        }
    }) {
        if (showLegend) {
            Box(Modifier.absoluteOffset(y=with(density) { slot.bottom.toDp() } - legendHeight)
                .fillMaxWidth().height(legendHeight), contentAlignment=Alignment.Center) {
                RouteLegend(Modifier)
            }
        }
    }
}
