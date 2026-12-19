package com.voidlysmart

import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * UI state holder for traceroute. Depends only on [TraceEngine]
 * (Cue's engine method, wired by the integrator) and, for REMOTE mode, on the
 * existing opt-in [RemoteTraceroute] client. Every engine emission is a
 * complete snapshot and replaces the previous one. [locate] may enrich hops
 * that have no location yet (for example from an offline GeoIP index); when
 * it returns null the hop simply has no known location and is not plotted.
 */
/** Single answered/silent definition for stats, rail, rows and globe. */
internal val TraceHop.answered: Boolean get() = index == 0 || address != null

/**
 * App-level traceroute state (owner report 2026-12-19: switching bottom-nav
 * tabs cleared everything). Survives tab switches; a running trace keeps
 * collecting in [scope] and returning shows the live/last result, never a
 * blank screen.
 */
internal object TraceUiState {
    val scope = CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.Main
    )
    var controller: TraceController? = null
    val mode = mutableStateOf(TraceMode.DIRECT)
    val target = mutableStateOf("")
    val remoteCity = mutableStateOf("Tehran")
    val remoteConsent = mutableStateOf(false)
    val live = mutableStateOf(false)
    val selectedHop = mutableStateOf<Int?>(null)
    val origin = mutableStateOf<OriginRecord?>(null)
    val camera = TraceCameraState()
}

/** Current IP location may only be refreshed while no tunnel is up. */
internal fun shouldRefreshCurrentOrigin(phase: Phase): Boolean =
    phase == Phase.Disconnected || phase == Phase.Failed

/** One-mode UI (owner slide approval): engine mode follows connection state. */
/** Windows masking: first two IPv4 octets, rest hidden (8.8.••.••). */
internal fun maskAddress(address: String?): String? {
    val a = address?.trim()?.ifBlank { null } ?: return null
    return if (':' in a) {
        val parts = a.split(':').filter { it.isNotEmpty() }
        if (parts.size >= 2) parts[0] + ":" + parts[1] + ":••:••" else "••:••"
    } else {
        val parts = a.split('.')
        if (parts.size == 4) parts[0] + "." + parts[1] + ".••.••" else a
    }
}

internal fun internalTraceMode(phase: Phase): TraceMode =
    if (phase == Phase.Connected) TraceMode.VPN else TraceMode.DIRECT

/** Selected-server city from a known endpoint hostname prefix, if any. */
internal fun endpointCityLabel(target: String): String? {
    val prefix = target.trim().lowercase().substringBefore('.')
    return mapOf(
        "ams" to "Amsterdam", "fra" to "Frankfurt", "lon" to "London",
        "par" to "Paris", "waw" to "Warsaw", "vie" to "Vienna",
        "sto" to "Stockholm", "hel" to "Helsinki", "zrh" to "Zurich",
        "mad" to "Madrid", "mil" to "Milan", "nyc" to "New York",
        "sfo" to "San Francisco", "sin" to "Singapore", "nrt" to "Tokyo"
    )[prefix]
}

class TraceController(
    private val engine: TraceEngine?,
    private val remoteTrace: (city: String, target: String, consent: Boolean) ->
        kotlinx.coroutines.flow.Flow<TraceMeasurement> = { city, target, consent ->
        RemoteTraceroute().trace(city, target, consent)
    },
    private val remoteReplay: (measurementId: String) ->
        kotlinx.coroutines.flow.Flow<TraceMeasurement> = { measurementId ->
        RemoteTraceroute().replay(measurementId)
    },
    private val locate: (String) -> TraceLocation? = { null }
) {
    private val _measurement = MutableStateFlow<TraceMeasurement?>(null)
    val measurement: StateFlow<TraceMeasurement?> = _measurement.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var job: Job? = null

    fun start(
        scope: CoroutineScope,
        request: TraceRequest,
        remoteTarget: String = "",
        remoteCity: String = "",
        remoteConsent: Boolean = false
    ) {
        job?.cancel()
        TraceDebugLog.log("trace start mode=${request.mode} target=$remoteTarget")
        _measurement.value = TraceMeasurement(request.mode, remoteTarget)
        _running.value = true
        job = scope.launch {
            try {
                if (request.mode == TraceMode.REMOTE) {
                    // Cumulative snapshots: fresh probe needs consent; a
                    // #ID target replays a prior public measurement (GET
                    // only, no new probe, no consent needed).
                    val flow = if (remoteTarget.startsWith("#")) {
                        remoteReplay(remoteTarget)
                    } else {
                        remoteTrace(remoteCity, remoteTarget, remoteConsent)
                    }
                    flow.collect { snapshot ->
                        _measurement.value = enrich(snapshot).also { logSnapshot(it) }
                    }
                } else if (engine == null) {
                    _measurement.value = TraceMeasurement(
                        request.mode, remoteTarget, status = TraceStatus.FAILED
                    )
                } else {
                    engine(request).collect { snapshot ->
                        _measurement.value = enrich(snapshot).also { logSnapshot(it) }
                    }
                }
            } catch (e: CancellationException) {
                _measurement.value = _measurement.value?.copy(status = TraceStatus.CANCELLED)
                throw e
            } catch (e: Exception) {
                TraceDebugLog.log(
                    "trace error cause=${e.javaClass.simpleName}: ${e.message}"
                )
                _measurement.value = _measurement.value?.copy(status = TraceStatus.FAILED)
                    ?: TraceMeasurement(request.mode, remoteTarget, status = TraceStatus.FAILED)
            } finally {
                _running.value = false
            }
        }
    }

    /**
     * Sets CANCELLED first, then cancels collection (coordination decision);
     * the engine must stop measuring on cancellation.
     */
    /** Restores a past result from history onto the globe/overlay. */
    fun restore(measurement: TraceMeasurement) {
        job?.cancel(); job = null
        _running.value = false
        _measurement.value = measurement
    }

    fun stop() {
        TraceDebugLog.log("trace stop/cancel")
        _measurement.value = _measurement.value?.copy(status = TraceStatus.CANCELLED)
        _running.value = false
        job?.cancel()
        job = null
    }

    private var lastLoggedStatus: TraceStatus? = null
    private fun logSnapshot(m: TraceMeasurement) {
        if (m.status != lastLoggedStatus || m.status != TraceStatus.RUNNING) {
            lastLoggedStatus = m.status
            TraceDebugLog.log(
                "trace ${m.mode} status=${m.status} hops=${m.hops.size} " +
                    "answered=${m.hops.count { it.index > 0 && it.answered }} " +
                    "mapped=${m.hops.count { it.location != null }} " +
                    "error=${m.error} target=${m.target}"
            )
        }
    }

    private fun enrich(measurement: TraceMeasurement): TraceMeasurement {
        if (measurement.hops.none { it.location == null && it.address != null }) {
            return measurement
        }
        return measurement.copy(
            hops = measurement.hops.map { hop ->
                when {
                    // Anycast target: never plot a GeoIP centroid for it,
                    // even if the engine supplied a location.
                    isAnycastAddress(hop.address) ->
                        if (hop.location == null) hop else hop.copy(location = null)
                    hop.location == null && hop.address != null ->
                        locate(hop.address)?.let { hop.copy(location = it) } ?: hop
                    else -> hop
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TraceScreen(
    engine: TraceEngine?,
    modifier: Modifier = Modifier,
    locate: ((String) -> TraceLocation?)? = null
) {
    val context = LocalContext.current
    val session by Session.current.collectAsState()
    var origin by TraceUiState.origin
    // Owner clarification 2026-12-19: current location must be visible on
    // the map while the VPN is off, before any trace. Show the stored
    // record immediately on screen entry, then refresh it whenever the
    // tunnel is down (including returning to Disconnected/Failed).
    LaunchedEffect(context, session.phase) {
        withContext(Dispatchers.IO) {
            TraceGeo.warmUp(context.applicationContext)
            TraceOrigin.stored(context.applicationContext)?.let { origin = it }
            if (shouldRefreshCurrentOrigin(session.phase)) {
                TraceOrigin.capture(context.applicationContext)?.let { origin = it }
            }
        }
    }
    val effectiveLocate = locate ?: remember(context) {
        { address: String -> TraceGeo.locate(context.applicationContext, address) }
    }
    val controller = remember(engine, effectiveLocate) {
        TraceUiState.controller
            ?: TraceController(engine, locate = effectiveLocate)
                .also { TraceUiState.controller = it }
    }
    val measurement by controller.measurement.collectAsState()
    val running by controller.running.collectAsState()
    // App-level scope/state: tab switches neither cancel nor clear.
    val scope = TraceUiState.scope
    var showHistory by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<TraceHistoryEntry>>(emptyList()) }
    var lastSavedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) { history = TraceHistory.load(context.applicationContext) }
    }
    var selectedHop by TraceUiState.selectedHop
    var showHopList by remember { mutableStateOf(false) }
    var showDebugLog by remember { mutableStateOf(false) }

    fun start() {
        selectedHop = null
        controller.start(scope, TraceRequest(mode = internalTraceMode(session.phase)))
    }

    // Persist each finished run once into the inline history list.
    LaunchedEffect(measurement) {
        val m = measurement ?: return@LaunchedEffect
        if (m.status == TraceStatus.RUNNING || m.hops.isEmpty()) return@LaunchedEffect
        val key = "${m.mode}|${m.target}|${m.status}|${m.hops.size}|" +
            m.hops.joinToString(",") { "${it.index}:${it.address}" }
        if (key == lastSavedKey) return@LaunchedEffect
        lastSavedKey = key
        val destination = endpointCityLabel(m.target) ?: m.target
        withContext(Dispatchers.IO) {
            history = TraceHistory.add(
                context.applicationContext,
                historyEntry(System.currentTimeMillis(), origin, destination, m)
            )
        }
    }
    Column(
        modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            stringResource(R.string.trace_one_mode_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (engine == null) {
            Text(
                stringResource(R.string.trace_engine_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (showDebugLog) {
            val clipboard = LocalClipboardManager.current
            var logText by remember { mutableStateOf(TraceDebugLog.snapshot()) }
            AlertDialog(
                onDismissRequest = { showDebugLog = false },
                title = { Text(stringResource(R.string.trace_debug_log)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.trace_debug_log_note),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            logText.ifBlank { "—" },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(logText))
                    }) { Text(stringResource(R.string.trace_debug_copy)) }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            val intent = android.content.Intent(
                                android.content.Intent.ACTION_SEND
                            ).apply {
                                type = "text/plain"
                                putExtra(android.content.Intent.EXTRA_TEXT, logText)
                            }
                            context.startActivity(
                                android.content.Intent.createChooser(intent, null)
                            )
                        }) { Text(stringResource(R.string.trace_debug_share)) }
                        TextButton(onClick = {
                            TraceDebugLog.clear(); logText = ""
                        }) { Text(stringResource(R.string.trace_debug_clear)) }
                        TextButton(onClick = { showDebugLog = false }) {
                            Text(stringResource(R.string.trace_debug_close))
                        }
                    }
                }
            )
        }
        measurement?.let { current ->
            val answered = current.hops.count { it.index > 0 && it.answered }
            val mapped = current.hops.count { it.location != null }
            Text(
                text = when {
                    current.status == TraceStatus.RUNNING && current.hops.isNotEmpty() ->
                        stringResource(R.string.trace_hop_n, current.hops.size)
                    else -> stringResource(current.status.titleRes())
                } + (current.remoteOrigin?.let {
                    " · " + stringResource(R.string.trace_origin, it)
                } ?: "") + if (current.hops.isNotEmpty()) {
                    "  ·  " + stringResource(
                        R.string.trace_stats, answered, current.hops.size, mapped
                    )
                } else {
                    ""
                },
                style = MaterialTheme.typography.titleMedium,
                color = when (current.status) {
                    TraceStatus.REACHED -> MaterialTheme.colorScheme.primary
                    TraceStatus.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            if (current.target.isNotBlank()) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        stringResource(R.string.trace_target_line, current.target),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            current.error?.let { error ->
                Text(
                    text = when (error) {
                        TraceError.NO_NETWORK ->
                            stringResource(R.string.trace_error_no_network)
                        TraceError.NO_VPN -> stringResource(R.string.trace_error_no_vpn)
                        TraceError.NO_SERVER ->
                            stringResource(R.string.trace_error_no_server)
                        TraceError.NETWORK_ERROR ->
                            stringResource(R.string.trace_error_network)
                        else -> stringResource(R.string.trace_error_generic, error.name)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (current.hops.isNotEmpty()) TraceHopRail(current.hops)
        }
        // The globe is always present: with the VPN off and before any
        // trace it shows the current (pre-connect) IP location marker;
        // after a trace the same globe carries the route. Hops use the
        // faded live-comments overlay, not prominent cards.
        val current = measurement
        Box(Modifier.fillMaxWidth().weight(1f)) {
            TraceGlobe(
                hops = current?.hops.orEmpty(),
                origin = origin?.let {
                    TraceLocation(it.country, it.latitude, it.longitude)
                },
                originLabel = origin?.let {
                    stringResource(
                        if (shouldRefreshCurrentOrigin(session.phase)) {
                            R.string.trace_current_location_marker
                        } else {
                            R.string.trace_origin_marker
                        },
                        it.country
                    )
                },
                status = current?.status ?: TraceStatus.CANCELLED,
                contentDescription = stringResource(R.string.trace_globe_desc),
                selectedIndex = selectedHop,
                camera = TraceUiState.camera,
                onSelectHop = { selectedHop = it }
            )
            current?.takeIf { it.hops.isNotEmpty() }?.let { active ->
                TraceHopOverlay(
                    hops = active.hops,
                    target = active.target,
                    activeIndex = selectedHop
                        ?: active.hops.lastOrNull { it.answered }?.index
                        ?: active.hops.last().index,
                    onExpand = { showHopList = true },
                    modifier = Modifier.align(Alignment.BottomStart)
                )
            }
            if (showHistory) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth().heightIn(max = 260.dp)
                ) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            stringResource(R.string.trace_history),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (history.isEmpty()) {
                            Text(
                                stringResource(R.string.trace_history_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        history.forEach { entry ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    controller.restore(entry.measurement)
                                    selectedHop = null
                                    showHistory = false
                                    if (entry.originCountry != null &&
                                        entry.originLatitude != null &&
                                        entry.originLongitude != null
                                    ) {
                                        origin = OriginRecord(
                                            entry.originCountry,
                                            entry.originLatitude,
                                            entry.originLongitude,
                                            entry.atMillis
                                        )
                                    }
                                }
                            ) {
                                Column(
                                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        java.text.SimpleDateFormat(
                                            "yyyy-MM-dd HH:mm", Locale.US
                                        ).format(java.util.Date(entry.atMillis)) +
                                            " · " + (entry.originCountry ?: "—") +
                                            " → " + entry.destination.ifBlank { "—" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(entry.measurement.status.titleRes()) +
                                            " · " + stringResource(
                                                R.string.trace_stats, entry.answered,
                                                entry.measurement.hops.size, entry.mapped
                                            ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        measurement?.let { current ->
            // Windows parity: selectable marker detail card.
            selectedHop?.let { index ->
                current.hops.firstOrNull { it.index == index }?.let { hop ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "#" + hop.index + "  " +
                                        (hop.location?.city ?: ""),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedButton(onClick = { selectedHop = null }) {
                                    Text("×")
                                }
                            }
                            CompositionLocalProvider(
                                LocalLayoutDirection provides LayoutDirection.Ltr
                            ) {
                                Text(
                                    maskAddress(hop.address) ?: stringResource(
                                        if (hop.index == 0) {
                                            R.string.trace_origin_hop
                                        } else {
                                            R.string.probe_silent
                                        }
                                    ),
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            Text(
                                (hop.rttMillis?.let {
                                    stringResource(
                                        R.string.trace_rtt,
                                        String.format(Locale.US, "%.1f", it)
                                    )
                                } ?: "—") + " · " + (hop.location?.let {
                                    "≈ " + it.city + " · " +
                                        stringResource(R.string.trace_approx)
                                } ?: stringResource(
                                    R.string.trace_location_unknown
                                )),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            val answeredCount = current.hops.count { it.index > 0 && it.answered }
            val mappedCount = current.hops.count { it.location != null }
            if (answeredCount > mappedCount) {
                Text(
                    stringResource(
                        R.string.trace_unmapped_note, answeredCount - mappedCount
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (showHopList) {
                AlertDialog(
                    onDismissRequest = { showHopList = false },
                    title = { Text(stringResource(R.string.trace_hop_list_title)) },
                    text = {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            current.hops.forEach { hop -> TraceHopRow(hop) }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showHopList = false }) {
                            Text(stringResource(R.string.trace_debug_close))
                        }
                    }
                )
            }
        }
        Text(
            origin?.let {
                stringResource(
                    if (shouldRefreshCurrentOrigin(session.phase)) {
                        R.string.trace_current_location_line
                    } else {
                        R.string.trace_origin_line
                    },
                    it.country
                )
            } ?: stringResource(
                if (shouldRefreshCurrentOrigin(session.phase)) {
                    R.string.trace_current_location_unknown
                } else {
                    R.string.trace_origin_unknown
                }
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showHistory = !showHistory }) {
                Text(
                    stringResource(R.string.trace_history) +
                        if (history.isNotEmpty()) " (${history.size})" else ""
                )
            }
            OutlinedButton(onClick = { showDebugLog = true }) {
                Text(stringResource(R.string.trace_debug_log))
            }
        }
        Button(
            onClick = { if (running) controller.stop() else start() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                stringResource(
                    if (running) R.string.trace_stop else R.string.trace_start
                )
            )
        }
    }
}

/** Alpha for a hop line at [distance] from the active line (live-comments fade). */
internal fun hopOverlayAlpha(distance: Int): Float = when (kotlin.math.abs(distance)) {
    0 -> 1f
    1 -> 0.55f
    2 -> 0.28f
    else -> 0f
}

/**
 * Faded hop overlay on the globe (owner direction 2026-12-19): the active
 * (latest/selected) hop line is clear, two lines above and below fade out,
 * over a subtle gradient. Auto-advances as hops arrive because the caller
 * passes the latest answered hop as active. Tap expands the full list;
 * outside this small area the globe keeps receiving drag/zoom. Reduced
 * motion (animator scale 0) disables the fade animation.
 */
@Composable
private fun TraceHopOverlay(
    hops: List<TraceHop>,
    target: String = "",
    activeIndex: Int,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val reducedMotion = remember(context) {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
    }
    val activePos = hops.indexOfFirst { it.index == activeIndex }
        .takeIf { it >= 0 } ?: hops.lastIndex
    val window = (activePos - 2..activePos + 2)
        .filter { it in hops.indices }
    Column(
        modifier
            .fillMaxWidth(0.78f)
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.38f))
                )
            )
            .clickable { onExpand() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        window.forEach { pos ->
            val hop = hops[pos]
            val targetAlpha = hopOverlayAlpha(pos - activePos)
            val alpha by animateFloatAsState(
                targetValue = targetAlpha,
                animationSpec = tween(if (reducedMotion) 0 else 350),
                label = "hopOverlayAlpha"
            )
            val address = maskAddress(hop.address) ?: stringResource(
                if (hop.index == 0) R.string.trace_origin_hop else R.string.probe_silent
            )
            val rtt = hop.rttMillis?.let {
                " · " + stringResource(
                    R.string.trace_rtt, String.format(Locale.US, "%.1f", it)
                )
            } ?: ""
            val endpointCity = if (hop.index == hops.maxOf { it.index }) {
                endpointCityLabel(target)
            } else {
                null
            }
            val city = when {
                isAnycastAddress(hop.address) ->
                    " · " + stringResource(R.string.trace_anycast)
                // Selected server city beats GeoIP country centroid
                // (Amsterdam server GeoIP-labelled France, owner report).
                endpointCity != null -> " · $endpointCity"
                hop.location != null -> " · ≈ ${hop.location.city}"
                else -> ""
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    text = "#${hop.index}  $address$rtt$city",
                    color = Color.White,
                    fontSize = if (pos == activePos) 12.sp else 11.sp,
                    fontWeight = if (pos == activePos) FontWeight.SemiBold else FontWeight.Normal,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { this.alpha = alpha }
                )
            }
        }
        Text(
            stringResource(R.string.trace_hop_list_title),
            color = Color.White.copy(alpha = 0.75f),
            fontSize = 10.sp
        )
    }
}

@Composable
private fun TraceHopRow(hop: TraceHop) {
    val silent = !hop.answered
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                hop.index.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = if (silent) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
            Column(Modifier.weight(1f)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        maskAddress(hop.address) ?: stringResource(
                            if (hop.index == 0) {
                                R.string.trace_origin_hop
                            } else {
                                R.string.probe_silent
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        softWrap = true,
                        maxLines = Int.MAX_VALUE,
                        overflow = TextOverflow.Visible,
                        color = if (silent) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
                Text(
                    if (isAnycastAddress(hop.address)) {
                        stringResource(R.string.trace_anycast)
                    } else hop.location?.let { location ->
                        "≈ " + stringResource(
                            R.string.trace_location,
                            location.city,
                            String.format(Locale.US, "%.2f", location.latitude),
                            String.format(Locale.US, "%.2f", location.longitude)
                        ) + " · " + stringResource(R.string.trace_approx)
                    } ?: stringResource(R.string.trace_location_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true,
                    maxLines = Int.MAX_VALUE,
                    overflow = TextOverflow.Visible
                )
            }
            Text(
                hop.rttMillis?.let {
                    stringResource(
                        R.string.trace_rtt,
                        String.format(Locale.US, "%.1f", it)
                    )
                } ?: "—",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private fun TraceStatus.titleRes(): Int = when (this) {
    TraceStatus.RUNNING -> R.string.trace_status_running
    TraceStatus.REACHED -> R.string.trace_status_reached
    TraceStatus.UNCONFIRMED -> R.string.trace_status_unconfirmed
    TraceStatus.CANCELLED -> R.string.trace_status_cancelled
    TraceStatus.FAILED -> R.string.trace_status_failed
}

/**
 * Windows parity hop rail: numbered circles joined by a violet wire;
 * silent hops are muted hollow circles.
 */
@Composable
private fun TraceHopRail(hops: List<TraceHop>) {
    val dark = isSystemInDarkTheme()
    val primary = if (dark) Color(0xFF00D4AA) else Color(0xFF006B57)
    val onPrimary = if (dark) Color(0xFF071B19) else Color.White
    val wire = if (dark) Color(0xFF818CF8) else Color(0xFF6366F1)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            hops.forEachIndexed { i, hop ->
                if (i > 0) {
                    androidx.compose.foundation.layout.Box(
                        Modifier.width(12.dp).height(2.dp).background(wire)
                    )
                }
                val silent = !hop.answered
                androidx.compose.foundation.layout.Box(
                    Modifier.size(22.dp).clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if (silent) Color.Transparent else primary)
                        .border(
                            1.dp,
                            if (silent) muted else primary,
                            androidx.compose.foundation.shape.CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        hop.index.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (silent) muted else onPrimary
                    )
                }
            }
        }
    }
}
