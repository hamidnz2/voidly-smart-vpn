package com.voidlysmart

import androidx.compose.foundation.layout.*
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
internal fun relativeLon(lon: Double, center: Double) = (lon - center + 540.0) % 360.0 - 180.0

/** Refresh on default-network changes, only while the disconnected dashboard is visible. */
@Composable
private fun idleOrigin(): OriginRecord? {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val origin by produceState<OriginRecord?>(null, owner) {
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
                value = null
                if (network != null) value = withContext(Dispatchers.IO) {
                    TraceGeo.warmUp(context)
                    TraceOrigin.capture(context, network)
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

/** Only the observed underlay contributes line segments. Egress is an independent marker. */
@Composable
internal fun HomeMap(route: ConnectionRoute?, exitIp: String?, slot: Rect, dark: Boolean, idle: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val snapshot = route?.measurement?.collectAsStateWithLifecycle()?.value
    val origin = if (idle) idleOrigin() else route?.origin
    val rings by produceState<List<List<Pair<Double,Double>>>>(emptyList(), context) {
        value = withContext(Dispatchers.IO) {
            context.assets.open("countries110.txt").bufferedReader().use { parseLandRings(it.readText()) }
        }
    }
    val exit by key(route, exitIp) {
        produceState<TraceLocation?>(null) {
            if (exitIp != null) value = withContext(Dispatchers.IO) {
                runCatching { TraceGeo.locate(context, exitIp) }.getOrNull()
            }
        }
    }
    val points = remember(snapshot, origin) {
        buildList {
            if (origin != null) add(MapPoint(0, TraceLocation(origin.city ?: origin.country, origin.latitude, origin.longitude)))
            snapshot?.hops?.forEach { hop ->
                if (hop.address != null) hop.location?.let { add(MapPoint(hop.index, it)) }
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
    Box(Modifier.fillMaxSize().testTag("geoBackground").drawWithCache {
        val frame = if (slot.width > 0 && slot.height > 0) slot else Rect(0f,size.height*.37f,size.width,size.height*.62f)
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
        val mint = if (dark) Color(0xFF49F6CC) else Color(0xFF007568)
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
            points.zipWithNext().forEach { (a,b) ->
                val from = point(a.place)
                val to = point(b.place)
                val gap = b.index > a.index+1
                val path = Path().apply {
                    moveTo(from.x,from.y)
                    quadraticTo((from.x+to.x)/2,min(from.y,to.y)-min(frame.height*.09f,(to-from).getDistance()*.1f),to.x,to.y)
                }
                val dash = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), (if(gap) 8 else 4).dp.toPx()))
                drawPath(path,mint.copy(if(gap) .5f else 1f),style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,pathEffect=dash))
            }
            fun dot(loc: TraceLocation, tint: Color, radius: Float) {
                val pos = point(loc)
                drawCircle(Brush.radialGradient(listOf(tint.copy(.65f),Color.Transparent),pos,radius*3),radius*3,pos)
                drawCircle(tint,radius,pos)
                drawCircle(if(radius > 4.dp.toPx()) ocean else Color.White,radius*.53f,pos)
            }
            points.filter { it.index > 0 }.forEach { dot(it.place,mint,3.dp.toPx()) }
            fun marker(loc: TraceLocation, tint: Color, above: Boolean) {
                dot(loc,tint,6.dp.toPx())
                val pos = point(loc)
                if (pos.x !in 0f..size.width) return
                val name = loc.city.take(26)
                val width = caption.measureText(name)
                val left = (pos.x-width/2).coerceIn(8.dp.toPx(),max(8.dp.toPx(),size.width-width-8.dp.toPx()))
                val baseline = pos.y + if(above) -11.dp.toPx() else 22.dp.toPx()
                val pad = 4.dp.toPx()
                drawContext.canvas.nativeCanvas.apply {
                    drawRoundRect(left-pad,baseline+caption.ascent()-pad/2,left+width+pad,baseline+caption.descent()+pad/2,pad,pad,labelBg)
                    drawText(name,left,baseline,caption)
                }
            }
            points.firstOrNull { it.index==0 }?.let { marker(it.place,Color(0xFFB77AFF),false) }
            exit?.let { marker(it,Color(0xFFFFB342),true) }
        }
    })
}
