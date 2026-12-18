package com.voidlysmart

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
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
class TraceController(
    private val engine: TraceEngine?,
    private val remoteMeasure: suspend (city: String, target: String, consent: Boolean) ->
        TraceMeasurement = { city, target, consent ->
        RemoteTraceroute().measure(city, target, consent)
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
        _measurement.value = TraceMeasurement(request.mode, remoteTarget)
        _running.value = true
        job = scope.launch {
            try {
                if (request.mode == TraceMode.REMOTE) {
                    _measurement.value = enrich(
                        remoteMeasure(remoteCity, remoteTarget, remoteConsent)
                    )
                } else if (engine == null) {
                    _measurement.value = TraceMeasurement(
                        request.mode, remoteTarget, status = TraceStatus.FAILED
                    )
                } else {
                    engine(request).collect { snapshot ->
                        _measurement.value = enrich(snapshot)
                    }
                }
            } catch (e: CancellationException) {
                _measurement.value = _measurement.value?.copy(status = TraceStatus.CANCELLED)
                throw e
            } catch (e: Exception) {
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
    fun stop() {
        _measurement.value = _measurement.value?.copy(status = TraceStatus.CANCELLED)
        _running.value = false
        job?.cancel()
        job = null
    }

    private fun enrich(measurement: TraceMeasurement): TraceMeasurement {
        if (measurement.hops.none { it.location == null && it.address != null }) {
            return measurement
        }
        return measurement.copy(
            hops = measurement.hops.map { hop ->
                if (hop.location == null && hop.address != null) {
                    locate(hop.address)?.let { hop.copy(location = it) } ?: hop
                } else {
                    hop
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
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) { TraceGeo.warmUp(context.applicationContext) }
    }
    val effectiveLocate = locate ?: remember(context) {
        { address: String -> TraceGeo.locate(context.applicationContext, address) }
    }
    val controller = remember(engine, effectiveLocate) {
        TraceController(engine, locate = effectiveLocate)
    }
    val measurement by controller.measurement.collectAsState()
    val running by controller.running.collectAsState()
    val scope = rememberCoroutineScope()

    var target by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(TraceMode.DIRECT) }
    var remoteCity by remember { mutableStateOf("Tehran") }
    var remoteConsent by remember { mutableStateOf(false) }
    var targetError by remember { mutableStateOf(false) }

    fun start() {
        if (mode == TraceMode.REMOTE && target.isBlank()) {
            targetError = true
            return
        }
        targetError = false
        controller.start(
            scope,
            TraceRequest(mode = mode),
            remoteTarget = target.trim(),
            remoteCity = remoteCity.trim(),
            remoteConsent = remoteConsent
        )
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            stringResource(R.string.trace_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        if (mode == TraceMode.DIRECT) {
            Text(
                stringResource(R.string.trace_direct_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (mode == TraceMode.VPN) {
            Text(
                stringResource(R.string.trace_vpn_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (mode == TraceMode.REMOTE) OutlinedTextField(
            value = target,
            onValueChange = { target = it; targetError = false },
            label = { Text(stringResource(R.string.trace_target)) },
            placeholder = { Text(stringResource(R.string.trace_target_hint)) },
            isError = targetError,
            supportingText = if (targetError) {
                { Text(stringResource(R.string.trace_target_required)) }
            } else {
                null
            },
            singleLine = true,
            enabled = !running,
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == TraceMode.DIRECT,
                onClick = { mode = TraceMode.DIRECT },
                enabled = !running,
                label = { Text(stringResource(R.string.trace_mode_direct)) }
            )
            FilterChip(
                selected = mode == TraceMode.VPN,
                onClick = { mode = TraceMode.VPN },
                enabled = !running,
                label = { Text(stringResource(R.string.trace_mode_vpn)) }
            )
            FilterChip(
                selected = mode == TraceMode.REMOTE,
                onClick = { mode = TraceMode.REMOTE },
                enabled = !running,
                label = { Text(stringResource(R.string.trace_mode_remote)) }
            )
        }
        if (mode == TraceMode.REMOTE) {
            OutlinedTextField(
                value = remoteCity,
                onValueChange = { remoteCity = it },
                label = { Text(stringResource(R.string.trace_remote_city)) },
                singleLine = true,
                enabled = !running,
                modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = remoteConsent,
                    onCheckedChange = { remoteConsent = it },
                    enabled = !running
                )
                Text(
                    stringResource(R.string.trace_remote_consent),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(
                stringResource(R.string.trace_remote_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { start() },
                enabled = !running && (mode != TraceMode.REMOTE || remoteConsent)
            ) {
                Text(stringResource(R.string.trace_start))
            }
            OutlinedButton(onClick = { controller.stop() }, enabled = running) {
                Text(stringResource(R.string.trace_stop))
            }
            OutlinedButton(
                onClick = { start() },
                enabled = !running && measurement != null &&
                    (mode != TraceMode.REMOTE || remoteConsent)
            ) {
                Text(stringResource(R.string.trace_rerun))
            }
        }
        if (engine == null && mode != TraceMode.REMOTE) {
            Text(
                stringResource(R.string.trace_engine_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        measurement?.let { current ->
            Text(
                text = stringResource(current.status.titleRes()) +
                    (current.remoteOrigin?.let {
                        " · " + stringResource(R.string.trace_origin, it)
                    } ?: ""),
                style = MaterialTheme.typography.titleMedium,
                color = when (current.status) {
                    TraceStatus.REACHED -> MaterialTheme.colorScheme.primary
                    TraceStatus.FAILED -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurface
                }
            )
            TraceGlobe(
                hops = current.hops,
                status = current.status,
                contentDescription = stringResource(R.string.trace_globe_desc)
            )
            Text(
                stringResource(R.string.trace_drag_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                current.hops.forEach { hop -> TraceHopRow(hop) }
            }
        }
    }
}

@Composable
private fun TraceHopRow(hop: TraceHop) {
    val silent = hop.address == null && hop.index > 0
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
                        hop.address ?: stringResource(R.string.probe_silent),
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        softWrap = true,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        color = if (silent) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
                Text(
                    hop.location?.let { location ->
                        stringResource(
                            R.string.trace_location,
                            location.city,
                            String.format(Locale.US, "%.2f", location.latitude),
                            String.format(Locale.US, "%.2f", location.longitude)
                        ) + " · " + stringResource(R.string.trace_approx)
                    } ?: stringResource(R.string.trace_location_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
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
