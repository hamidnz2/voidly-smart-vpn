package com.voidlysmart

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.*

/** Geographic hop visualization, not a claim about physical cable routing. */
@Composable
fun TraceGlobe(hops: List<TraceHop>, modifier: Modifier = Modifier) {
    val points = hops.mapNotNull { it.location }
    val progress by animateFloatAsState(points.size.toFloat(), tween(650), label = "trace reveal")
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(250.dp)) {
        val radius = min(size.width, size.height) * .44f
        val center = Offset(size.width / 2, size.height / 2)
        val origin = points.firstOrNull()
        val lon0 = Math.toRadians(origin?.longitude ?: 0.0)
        val lat0 = Math.toRadians(origin?.latitude ?: 20.0)
        fun project(lat: Double, lon: Double): Offset? {
            val a = Math.toRadians(lat)
            val b = Math.toRadians(lon) - lon0
            val depth = sin(lat0)*sin(a) + cos(lat0)*cos(a)*cos(b)
            if (depth < 0) return null
            return center + Offset((radius*cos(a)*sin(b)).toFloat(),
                (-radius*(cos(lat0)*sin(a)-sin(lat0)*cos(a)*cos(b))).toFloat())
        }
        drawCircle(Color(0xFF101F35), radius, center)
        val grid = Color(0xFF314963)
        for (lat in -60..60 step 30) {
            var last: Offset? = null
            for (lon in -180..180 step 3) {
                val next = project(lat.toDouble(), lon.toDouble())
                last?.let { p -> next?.let { drawLine(grid, p, it, 1.dp.toPx()) } }
                last = next
            }
        }
        for (lon in -180..150 step 30) {
            var last: Offset? = null
            for (lat in -90..90 step 3) {
                val next = project(lat.toDouble(), lon.toDouble())
                last?.let { p -> next?.let { drawLine(grid, p, it, 1.dp.toPx()) } }
                last = next
            }
        }
        drawCircle(grid, radius, center, style = Stroke(1.dp.toPx()))
        var previous: Offset? = null
        points.forEachIndexed { index, point ->
            val next = project(point.latitude, point.longitude)
            val fraction = (progress - index).coerceIn(0f, 1f)
            if (next != null && fraction > 0f) {
                previous?.let { p -> drawLine(accent, p, p + (next-p)*fraction, 2.dp.toPx()) }
                drawCircle(accent.copy(alpha = fraction), 4.dp.toPx(), next)
            }
            previous = next
        }
    }
}
