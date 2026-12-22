package com.voidlysmart

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource as tr
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import android.text.format.Formatter
import java.util.Locale
import java.text.DateFormat
import java.util.Date

private val Night = darkColorScheme(
    background = Color(0xFF090F1B), surface = Color(0xFF101A29), surfaceContainer = Color(0xFF142133),
    primary = Color(0xFF64E7C8), onPrimary = Color(0xFF00382D), primaryContainer = Color(0xFF124C46),
    secondaryContainer = Color(0xFF1E403F), onSecondaryContainer = Color(0xFF85F5DC),
    surfaceVariant = Color(0xFF192639), onSurfaceVariant = Color(0xFFABBBD1)
)
private val Day = lightColorScheme(
    background = Color(0xFFF3F7FB), surface = Color.White, surfaceContainer = Color(0xFFE9EFF5),
    primary = Color(0xFF006B5C), onPrimary = Color.White, primaryContainer = Color(0xFFA2F5DE),
    secondaryContainer = Color(0xFFCCF2ED), onSecondaryContainer = Color(0xFF005649),
    surfaceVariant = Color(0xFFE5EEF4), onSurfaceVariant = Color(0xFF526479)
)
enum class Page(val title: Int) {
    Home(R.string.home), Servers(R.string.servers), Trace(R.string.trace_title),
    Log(R.string.log), Settings(R.string.settings),
    Apps(R.string.apps), Add(R.string.add)
}

@Composable
fun SmartScreen(activity: MainActivity, prefs: Settings) {
    val context = activity.localized(prefs.language)
    val rtl = context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
    val dark = prefs.theme == Theme.Dark || (prefs.theme == Theme.System && isSystemInDarkTheme())
    CompositionLocalProvider(
        androidx.activity.compose.LocalActivityResultRegistryOwner provides activity,
        LocalContext provides context,
        LocalConfiguration provides context.resources.configuration,
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        MaterialTheme(colorScheme = if (dark) Night else Day) {
            Dashboard(activity, prefs)
        }
    }
}

internal enum class PowerAction { Toggle, GetProfiles, Choose, Wait }

internal fun powerAction(rows: List<Server>?, selected: Server?, status: Status) = when {
    status.busy || selected != null -> PowerAction.Toggle
    rows == null -> PowerAction.Wait
    rows.isEmpty() -> PowerAction.GetProfiles
    else -> PowerAction.Choose
}

@Composable
private fun Dashboard(activity: MainActivity, prefs: Settings) {
    val app = activity.app
    val ops = activity.ops
    val repo = app.repository
    val loaded by remember { repo.dao.observe() }.collectAsStateWithLifecycle(null)
    val rows = loaded.orEmpty()
    val status by Session.current.collectAsStateWithLifecycle()
    val update by app.availableUpdate.collectAsStateWithLifecycle()
    val working by ops.working.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    val selected = rows.find { it.id == (status.id ?: prefs.selected) }
    val pages = listOf(Page.Home, Page.Servers, Page.Trace, Page.Log, Page.Settings)
    val icons = listOf(Icons.Default.Home, Icons.AutoMirrored.Filled.List, Icons.Default.Place, Icons.Default.Info, Icons.Default.Settings)
    LaunchedEffect(ops, prefs.language) {
        for (msg in ops.notices) {
            if (msg == R.string.imported || msg == R.string.partial) page = Page.Servers
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(context.getString(msg))
        }
    }
    BackHandler(page != Page.Home) {
        page = when (page) { Page.Apps -> Page.Settings; Page.Add -> Page.Servers; else -> Page.Home }
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column(Modifier.statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Image(painterResource(R.drawable.ic_vpn), null, Modifier.size(30.dp))
                    Text(tr(if (page == Page.Home) R.string.app_name else page.title),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (page == Page.Home) update?.let { item ->
                        TextButton({ page = Page.Settings }) { Text(tr(R.string.update_available, item.version)) }
                    }
                }
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        bottomBar = {
            NavigationBar {
                pages.forEachIndexed { index, item ->
                    val active = page == item || (page == Page.Apps && item == Page.Settings) ||
                        (page == Page.Add && item == Page.Servers)
                    NavigationBarItem(selected = active, onClick = { page = item },
                        icon = { Icon(icons[index], null) }, label = { Text(tr(item.title), maxLines = 1) })
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                when (page) {
                    Page.Home -> Home(activity, selected, status, (loaded != null && !working) || status.busy,
                        { when (powerAction(loaded, selected, status)) {
                            PowerAction.Toggle -> activity.toggle()
                            PowerAction.GetProfiles -> ops.downloadAll(app, connectOnFirst = true)
                            PowerAction.Choose -> page = Page.Servers
                            PowerAction.Wait -> Unit
                        } },
                        { page = Page.Servers })
                    Page.Servers -> Servers(activity, rows, selected?.id, !status.busy && !working,
                        { page = Page.Add }, { page = Page.Home })
                    Page.Trace -> TraceScreen(
                        engine = remember(activity) {
                            LocalTracerouteEngine(activity.applicationContext)::trace
                        }
                    )
                    Page.Log -> Events()
                    Page.Settings -> Preferences(app, prefs, activity::importCities) { page = Page.Apps }
                    Page.Apps -> Apps(app, prefs)
                    Page.Add -> Imports(activity, !working && !status.busy)
                }
            }
        }
        if (ops.restoreUri != null || ops.exportUri != null) BackupDialog(activity)
    }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun latency(row: Server, state: Status = Session.current.collectAsStateWithLifecycle().value): String {
    if (state.phase == Phase.Connected && state.id == row.id) {
        val result = state.probe ?: return tr(R.string.probing)
        return result.displayMs?.let { tr(result.label, it) } ?: tr(R.string.probe_silent)
    }
    return when {
    row.failed -> tr(R.string.unavailable)
    row.latency != null -> tr(R.string.ms, row.latency)
    row.measured -> tr(R.string.silent)
    else -> tr(R.string.unknown)
    }
}

@Composable
private fun Home(activity: MainActivity, row: Server?, state: Status, enabled: Boolean, toggle: () -> Unit, choose: () -> Unit) {
    val context = LocalContext.current
    val batch by activity.ops.batch.collectAsStateWithLifecycle()
    val progress = batch?.takeIf { it.running }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("homeBody")) {
        val wide = maxWidth > maxHeight * 1.25f
        val compact = wide || maxHeight < 560.dp || progress != null
        val gap = if (compact) 4.dp else 10.dp
        val powerSize = (maxHeight - when {
            wide -> 88.dp
            progress != null -> 365.dp
            compact -> 290.dp
            else -> 390.dp
        }).coerceIn(100.dp, 242.dp)
        val connection: @Composable ColumnScope.() -> Unit = {
            Box(Modifier.size(powerSize), contentAlignment = Alignment.Center) {
                Power(state.phase, enabled, toggle)
            }
            Text(tr(state.phase.title()), style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (state.problem != null) Text(tr(state.problem.title()), color = MaterialTheme.colorScheme.error)
            else Hint(tr(when (state.phase) {
                Phase.Connected -> R.string.verified
                Phase.Connecting, Phase.Reconnecting -> R.string.waiting
                Phase.Disconnecting -> R.string.disconnecting
                else -> if (row == null) R.string.empty else R.string.connect
            }))
        }
        val controls: @Composable ColumnScope.() -> Unit = {
            Surface(onClick = choose, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = if (compact) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(row?.label ?: tr(R.string.add), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium)
                        if (row != null && row.voidlyRegion == null) Hint(location(row))
                    }
                    if (row != null) {
                        Column(horizontalAlignment = Alignment.End) {
                            Hint(tr(if (state.phase == Phase.Connected) R.string.tunnel_latency else R.string.latency))
                            Text(latency(row, state))
                        }
                    } else Icon(Icons.Default.Add, null)
                }
            }
            Surface(shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(if (compact) 6.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Row(Modifier.fillMaxWidth()) {
                        listOf(R.string.download_speed to state.speed?.down, R.string.upload_speed to state.speed?.up)
                            .forEach { (label, rate) ->
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Hint(tr(label))
                                    Text(rate?.let { tr(R.string.per_second, Formatter.formatShortFileSize(context, it)) } ?: "—",
                                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        val counters = state.counters
                        val elapsed = String.format(Locale.ROOT, "%02d:%02d:%02d",
                            state.seconds / 3600, state.seconds / 60 % 60, state.seconds % 60)
                        listOf(R.string.rx to counters?.let { Formatter.formatShortFileSize(context, it.rx) },
                            R.string.time to elapsed, R.string.tx to counters?.let { Formatter.formatShortFileSize(context, it.tx) })
                            .forEach { (title, value) ->
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Hint(tr(title))
                                    Text(value ?: "—", fontWeight = FontWeight.Medium, maxLines = 1, fontSize = 14.sp)
                                }
                            }
                    }
                }
            }
            if (state.phase == Phase.Connected) {
                state.tunnelIp?.let { Hint(tr(R.string.tunnel_ip, "\u2066$it\u2069")) }
                state.exitIp?.let { Hint(tr(R.string.exit_ip, "\u2066$it\u2069")) }
            }
            if (progress != null) DownloadAll(activity, false, inline = true)
        }
        FitHome {
            val arrangement = Arrangement.spacedBy(gap)
            if (wide) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(.4f), arrangement, Alignment.CenterHorizontally, connection)
                    Column(Modifier.weight(.6f), arrangement, Alignment.CenterHorizontally, controls)
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(horizontal = if (compact) 10.dp else 18.dp),
                    arrangement, Alignment.CenterHorizontally) {
                    connection()
                    controls()
                }
            }
        }
    }
}

// Measure every section before fitting unusually small windows or large font settings.
@Composable
private fun FitHome(content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content = content, modifier = Modifier.fillMaxSize()) { children, bounds ->
        val body = children.single().measure(bounds.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        val scale = minOf(1f, bounds.maxHeight.toFloat() / body.height.coerceAtLeast(1))
        layout(bounds.maxWidth, bounds.maxHeight) {
            body.placeWithLayer((bounds.maxWidth - body.width) / 2, (bounds.maxHeight - body.height) / 2) {
                scaleX = scale
                scaleY = scale
            }
        }
    }
}

@Composable
private fun Power(phase: Phase, enabled: Boolean, onClick: () -> Unit) {
    val active = phase == Phase.Connected
    val moving = phase == Phase.Connecting || phase == Phase.Reconnecting
    val error = phase == Phase.Failed
    val night = MaterialTheme.colorScheme.background.luminance() < 0.4f
    val target = when (phase) {
        Phase.Connected -> if (night) Color(0xFF34EB9A) else Color(0xFF00874F)
        Phase.Connecting -> if (night) Color(0xFF58ABFF) else Color(0xFF176BDA)
        Phase.Reconnecting -> if (night) Color(0xFFFFAD50) else Color(0xFFC55700)
        Phase.Failed -> if (night) Color(0xFFFF646F) else Color(0xFFD12239)
        else -> if (night) Color(0xFF95A4B8) else Color(0xFF627084)
    }
    val tint by animateColorAsState(target, tween(480), label = "power")
    val opacity = remember { Animatable(1f) }
    val previousPhase = remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        val previous = previousPhase.value
        previousPhase.value = phase
        if (phase == Phase.Disconnecting || (phase == Phase.Disconnected && previous != Phase.Disconnected)) {
            opacity.animateTo(.18f, tween(280))
        }
        if (phase != Phase.Disconnecting) opacity.animateTo(1f, tween(380))
    }
    val shake = remember { Animatable(0f) }
    LaunchedEffect(phase) {
        shake.snapTo(0f)
        if (error) for (shift in listOf(-5f, 4f, -3f, 2f, 0f)) shake.animateTo(shift, tween(58))
    }
    val progress = if (moving || active || error) {
        val loop = rememberInfiniteTransition(label = "signal")
        loop.animateFloat(0f, 1f, infiniteRepeatable(tween(if (moving) 1450 else 2400,
            easing = LinearEasing)), label = "ring")
    } else null
    val title = tr(if (active || moving) R.string.disconnect else R.string.connect)
    val surface = MaterialTheme.colorScheme.surface
    Canvas(Modifier.size(242.dp).graphicsLayer { translationX = shake.value.dp.toPx(); alpha = opacity.value }
        .clip(CircleShape).clickable(enabled && phase != Phase.Disconnecting, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = title }) {
        val p = progress?.value ?: 0f
        val pulse = (1f - kotlin.math.cos(p * 6.283185f)) / 2f
        val r = size.minDimension / 2
        drawCircle(Brush.radialGradient(listOf(tint.copy(.35f),
            tint.copy((if (active) .25f else .1f) + .1f * pulse), Color.Transparent), radius = r))
        drawCircle(tint.copy(.22f), r * .82f, style = Stroke(1.dp.toPx()))
        drawCircle(surface, r * .71f)
        drawCircle(Brush.linearGradient(listOf(tint.copy(.19f), tint.copy(.025f))), r * .71f)
        drawCircle(tint.copy(if (moving) .18f else .58f + .38f * pulse), r * .71f, style = Stroke(3.dp.toPx()))
        if (moving) {
            val edge = Offset(r * .18f, r * .18f)
            drawArc(tint, p * 360f, 96f + 55f * pulse, false, edge,
                androidx.compose.ui.geometry.Size(r * 1.64f, r * 1.64f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
        }
        val s = r * .255f
        val weight = 6.dp.toPx()
        drawArc(tint, -54f, 288f, false, center - Offset(s, s),
            androidx.compose.ui.geometry.Size(2*s, 2*s), style = Stroke(weight, cap = StrokeCap.Round))
        drawLine(tint, center - Offset(0f, 1.22f*s), center - Offset(0f, .18f*s), weight, StrokeCap.Round)
    }
}

@Composable
private fun Events() {
    val context = LocalContext.current
    val notices = rememberCoroutineScope()
    val export = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) notices.launch {
            val report = Session.events.value.report()
            val ok = withContext(Dispatchers.IO) {
                try {
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(report) }
                    true
                } catch (_: java.io.IOException) { false }
                catch (_: SecurityException) { false }
                catch (_: IllegalArgumentException) { false }
            }
            android.widget.Toast.makeText(context, if (ok) R.string.saved else R.string.retry_error, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val events by Session.events.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Hint(tr(R.string.log_note)) }
        if (events.isEmpty()) item { Text(tr(R.string.empty_log)) }
        else item {
            Row {
                TextButton(onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("VPN", events.report()))
                }) { Text(tr(R.string.copy_log)) }
                TextButton(onClick = { export.launch("Voidly-debug.txt") }) { Text(tr(R.string.save)) }
                TextButton(onClick = Session::clearHistory) { Text(tr(R.string.clear)) }
            }
        }
        items(events) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(it.stage?.name ?: tr(it.phase.title()))
                    if (it.problem != null) Hint(tr(it.problem.title()))
                }
                Hint(DateFormat.getTimeInstance().format(Date(it.at)))
            }
        }
    }
}
