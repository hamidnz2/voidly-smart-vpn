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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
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
    Home(R.string.home), Servers(R.string.servers),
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
    val updateState by app.updateState.collectAsStateWithLifecycle()
    val update = updateState.asset
    val working by ops.working.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var page by rememberSaveable { mutableStateOf(Page.Home) }
    val selected = rows.find { it.id == (status.id ?: prefs.selected) }
    val pages = listOf(Page.Home, Page.Servers, Page.Log, Page.Settings)
    val icons = listOf(Icons.Default.Home, Icons.AutoMirrored.Filled.List, Icons.Default.Info, Icons.Default.Settings)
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
    var mapBounds by remember { mutableStateOf(Rect.Zero) }
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    Box(Modifier.fillMaxSize()) {
        if (page == Page.Home) HomeMap(status.route, status.exitIp, mapBounds, dark,
            idle = status.phase == Phase.Disconnected || status.phase == Phase.Failed)
        if (page == Page.Settings) {
            HomeMap(null, null, Rect.Zero, dark)
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background.copy(.73f)))
        }
        Scaffold(
            containerColor = if (page == Page.Home || page == Page.Settings) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                Column(Modifier.statusBarsPadding()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (page == Page.Settings) Icon(Icons.Default.Settings, null, Modifier.size(28.dp), tint=MaterialTheme.colorScheme.primary)
                        else Image(painterResource(R.drawable.ic_vpn), null, Modifier.size(30.dp))
                        Text(tr(if (page == Page.Home) R.string.app_name else page.title),
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    // Prominent update announcement on Home: version, live
                    // download progress, tap goes to Settings to install.
                    if (page == Page.Home && update != null) {
                        Surface(onClick = { page = Page.Settings },
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Default.Refresh, null,
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                    Column(Modifier.weight(1f)) {
                                        Text(tr(if (updateState.ready) R.string.update_ready_banner
                                                else R.string.update_banner, update.version),
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                                        Text(tr(when {
                                                updateState.busy -> R.string.update_downloading_percent
                                                updateState.ready -> R.string.update_ready_note
                                                else -> R.string.update_banner_tap
                                            }, (updateState.progress * 100).toInt()),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    Text("›", fontSize = 22.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                if (updateState.busy) LinearProgressIndicator(
                                    progress = { updateState.progress },
                                    modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.background.copy(.68f), tonalElevation = 0.dp) {
                    pages.forEachIndexed { index, item ->
                        val active = page == item || (page == Page.Apps && item == Page.Settings) ||
                            (page == Page.Add && item == Page.Servers)
                        NavigationBarItem(selected = active, onClick = { page = item },
                            icon = {
                                if (item == Page.Settings && update != null) {
                                    BadgedBox(badge = { Badge() }) { Icon(icons[index], null) }
                                } else Icon(icons[index], null)
                            }, label = { Text(tr(item.title), maxLines = 1) })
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
                            { page = Page.Servers }, { mapBounds = it })
                        Page.Servers -> Servers(activity, rows, selected?.id, !status.busy && !working,
                            { page = Page.Add }, { page = Page.Home })
                        Page.Log -> Events(selected,status)
                        Page.Settings -> Preferences(app, prefs, activity::importCities) { page = Page.Apps }
                        Page.Apps -> Apps(app, prefs)
                        Page.Add -> Imports(activity, !working && !status.busy)
                    }
                }
            }
            if (ops.restoreUri != null || ops.exportUri != null) BackupDialog(activity)
        }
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
private fun Home(activity: MainActivity, row: Server?, state: Status, enabled: Boolean, toggle: () -> Unit, choose: () -> Unit, onMapBounds: (Rect) -> Unit) {
    val context = LocalContext.current
    val batch by activity.ops.batch.collectAsStateWithLifecycle()
    val progress = batch?.running == true
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val glass = if (dark) Color(0x95071D2F) else Color(0xA6FFFFFF)
    val border = BorderStroke(1.dp, if (dark) Color(0x5259A0C0) else Color(0x40337C9B))
    val measurement = state.route?.measurement?.collectAsStateWithLifecycle()?.value
    var showHops by remember(state.route) { mutableStateOf(false) }
    if (showHops && measurement != null) {
        AlertDialog(onDismissRequest = { showHops = false },
            title = { Text(tr(R.string.route_auto)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Hint(tr(R.string.route_detail))
                    LazyColumn(Modifier.heightIn(max=320.dp)) {
                        items(measurement.hops) { hop ->
                            Row(Modifier.fillMaxWidth().padding(vertical=5.dp)) {
                                Text("#${hop.index}  ", color=MaterialTheme.colorScheme.primary)
                                Text(hop.location?.city ?: tr(if (hop.address == null) R.string.silent else R.string.place_unknown),
                                    Modifier.weight(1f))
                                hop.rttMillis?.let { Text(tr(R.string.ms, it.toLong())) }
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton({ showHops = false }) { Text(tr(R.string.ok)) } })
    }
    val units = remember(context) { context.localized("en") }
    val samples by Session.samples.collectAsStateWithLifecycle()
    BoxWithConstraints(Modifier.fillMaxSize().testTag("homeBody")) {
        val wide = maxWidth > maxHeight * 1.25f
        val compact = wide || maxHeight < 540.dp || progress
        val gap = if (compact) 3.dp else 8.dp
        val powerSize = (maxHeight * (if (wide) .43f else .265f)).coerceIn(72.dp,192.dp)
        val mapHeight = (maxHeight - powerSize - (if (wide) 40.dp else if (compact) 218.dp else 276.dp)
            - (if (progress) 54.dp else 0.dp)).coerceAtLeast(if (wide) 48.dp else 84.dp)
        val connection: @Composable ColumnScope.() -> Unit = {
            Box(Modifier.size(powerSize).testTag("power"), contentAlignment = Alignment.Center) {
                Power(state.phase, enabled, toggle)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (state.phase == Phase.Connected) Box(Modifier.size(8.dp).background(Color(0xFF30DE76),CircleShape))
                Text(tr(state.phase.title()), fontSize = if(compact) 16.sp else 20.sp,
                    fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (state.problem != null) Text(tr(state.problem.title()),color=MaterialTheme.colorScheme.error,maxLines=2)
            Spacer(Modifier.fillMaxWidth().height(mapHeight).testTag("routeArea")
                .onGloballyPositioned { onMapBounds(it.boundsInRoot()) })
        }
        val controls: @Composable ColumnScope.() -> Unit = {
            // Keep the IP, charts and numerical units in a stable order in both locales.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                if (state.phase == Phase.Connected) {
                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        val ip = state.exitIp
                        Text(if (ip == null) tr(R.string.exit_ip,"—") else "⧉   IP  \u2066$ip\u2069",
                            Modifier.weight(1f).clickable(enabled=ip!=null) {
                                if(ip!=null) context.getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("IP",ip))
                            }.padding(vertical=6.dp),fontWeight=FontWeight.Bold,maxLines=1)
                        measurement?.let {
                            Text(tr(R.string.home_hops,it.hops.count { h -> h.address != null }) + "  ›",
                                Modifier.clickable { showHops = true }.padding(6.dp),
                                color=MaterialTheme.colorScheme.primary,fontSize=12.sp)
                        }
                    }
                }
                Surface(onClick = choose, shape = RoundedCornerShape(16.dp), color = glass, border=border) {
                    Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=if(compact) 5.dp else 9.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(row?.let { location(it) } ?: tr(R.string.add),maxLines=1,overflow=TextOverflow.Ellipsis,
                                style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                            if(row!=null) Text(row.label,maxLines=1,overflow=TextOverflow.Ellipsis,
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if(row!=null) {
                            state.probe?.ms?.let { ms ->
                                val bars = when { ms < 80 -> 4; ms < 160 -> 3; ms < 300 -> 2; else -> 1 }
                                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    repeat(4) { i ->
                                        Box(Modifier.size(2.dp,(4+i*3).dp).background(
                                            MaterialTheme.colorScheme.primary.copy(if(i<bars) 1f else .25f), CircleShape))
                                    }
                                }
                            }
                            Text(latency(row,state),fontWeight=FontWeight.SemiBold,maxLines=1,fontSize=13.sp)
                            Text("›",fontSize=22.sp)
                        } else Icon(Icons.Default.Add,null)
                    }
                }
                Surface(shape=RoundedCornerShape(16.dp),color=glass,border=border,modifier=Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(vertical=if(compact) 5.dp else 10.dp,horizontal=4.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        for (down in listOf(true,false)) {
                            val rate = if(down) state.speed?.down else state.speed?.up
                            val total = if(down) state.counters?.rx else state.counters?.tx
                            val tint = if(down) MaterialTheme.colorScheme.primary else if(dark) Color(0xFF79D4FF) else Color(0xFF126893)
                            Column(Modifier.weight(1f).padding(horizontal=3.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                Text(tr(if(down) R.string.download_speed else R.string.upload_speed),fontSize=11.sp,maxLines=1)
                                Text(rate?.let { Formatter.formatShortFileSize(units,it) + "/s" } ?: "—",
                                    fontSize=13.sp,lineHeight=16.sp,maxLines=1,fontWeight=FontWeight.Bold)
                                SpeedGraph(samples,down,tint,if(compact) 14.dp else 22.dp)
                                Text(tr(if(down) R.string.rx else R.string.tx)+" "+(total?.let { "\u2066" + Formatter.formatShortFileSize(units,it) + "\u2069" } ?: "—"),
                                    maxLines=1,fontSize=11.sp,lineHeight=16.sp)
                            }
                            VerticalDivider(Modifier.height(46.dp),color=MaterialTheme.colorScheme.outline.copy(.35f))
                        }
                        Column(Modifier.weight(.85f),horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(tr(R.string.time),fontSize=11.sp,maxLines=1)
                            Text(String.format(Locale.ROOT,"%02d:%02d:%02d",state.seconds/3600,state.seconds/60%60,state.seconds%60),
                                fontWeight=FontWeight.Bold,maxLines=1,fontSize=13.sp)
                        }
                    }
                }
            }
            if(progress) DownloadAll(activity,false,inline=true)
        }
        FitHome {
            val arrangement = Arrangement.spacedBy(gap)
            if (wide) {
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(.4f),arrangement,Alignment.CenterHorizontally,connection)
                    Column(Modifier.weight(.6f),arrangement,Alignment.CenterHorizontally,controls)
                }
            } else Column(Modifier.fillMaxWidth().padding(horizontal=if(compact) 10.dp else 14.dp),
                arrangement,Alignment.CenterHorizontally) { connection(); controls() }
        }
    }
}

@Composable
private fun SpeedGraph(samples: List<Speed>, down: Boolean, tint: Color, height: Dp) {
    Canvas(Modifier.fillMaxWidth().height(height)) {
        val values = samples.map { if(down) it.down else it.up }
        val peak = (values.maxOrNull() ?: 0L).coerceAtLeast(1)
        val line = Path()
        val base = size.height*.9f
        line.moveTo(0f,base)
        values.forEachIndexed { index, value ->
            line.lineTo(size.width*(31-values.size+index)/30f,base-size.height*.76f*value/peak)
        }
        if(values.isEmpty()) line.lineTo(size.width,base)
        drawPath(line,tint,style=Stroke(1.6.dp.toPx(),join=StrokeJoin.Round))
        line.lineTo(size.width,size.height)
        line.lineTo(0f,size.height)
        line.close()
        drawPath(line,Brush.verticalGradient(listOf(tint.copy(.36f),Color.Transparent)))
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
        drawCircle(Brush.radialGradient(listOf(tint.copy(.20f), tint.copy(.04f), tint.copy(.32f)), radius = r * .71f), r * .71f)
        if (active) drawCircle(tint.copy(.17f), r * .70f, style = Stroke(8.dp.toPx()))
        drawCircle(tint.copy(if (moving) .18f else .78f + .22f * pulse), r * .71f, style = Stroke(3.dp.toPx()))
        if (moving) {
            val edge = Offset(r * .18f, r * .18f)
            drawArc(tint, p * 360f, 96f + 55f * pulse, false, edge,
                androidx.compose.ui.geometry.Size(r * 1.64f, r * 1.64f), style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
        }
        val s = r * .255f
        val weight = (r*.06f).coerceIn(3.dp.toPx(),6.dp.toPx())
        drawArc(tint, -54f, 288f, false, center - Offset(s, s),
            androidx.compose.ui.geometry.Size(2*s, 2*s), style = Stroke(weight, cap = StrokeCap.Round))
        drawLine(tint, center - Offset(0f, 1.22f*s), center - Offset(0f, .18f*s), weight, StrokeCap.Round)
    }
}

@Composable
private fun Events(row: Server?,status: Status) {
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
    var filter by rememberSaveable { mutableStateOf(0) }
    val shown = events.filter { when(filter) {
        1 -> it.problem == null
        2 -> it.problem != null
        else -> true
    } }
    val clock = remember { java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (row != null) item {
            Panel {
                Text(location(row),fontWeight=FontWeight.Bold)
                Text(row.label,maxLines=1,overflow=TextOverflow.Ellipsis)
                status.tunnelEngine?.let { Hint(if(it==TraceTunnelEngine.AMNEZIAWG) "AmneziaWG" else "WireGuard") }
                status.tunnelIp?.let { Hint(tr(R.string.tunnel_ip,"\u2066$it\u2069")) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(R.string.log_all,R.string.home,R.string.log_errors).forEachIndexed { index, label ->
                    FilterChip(selected=filter==index,onClick={ filter=index },modifier=Modifier.weight(1f),
                        label={ Text(tr(label),maxLines=1) })
                }
            }
        }
        if(events.isNotEmpty()) item {
            Row {
                TextButton(onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("VPN", events.report()))
                }) { Text(tr(R.string.copy_log)) }
                TextButton(onClick = { export.launch("Voidly-debug.txt") }) { Text(tr(R.string.save)) }
                TextButton(onClick = Session::clearHistory) { Text(tr(R.string.clear)) }
            }
        }
        if (shown.isEmpty()) item { Text(tr(R.string.empty_log)) }
        items(shown) { event ->
            val stage = event.stage
            val title = when(stage) {
                Stage.AWG -> "AmneziaWG"
                Stage.WG -> "WG"
                Stage.ResolveEndpoint -> tr(R.string.log_resolve)
                Stage.DnsConfigured -> tr(R.string.log_dns)
                Stage.WaitHandshake -> tr(R.string.log_wait)
                Stage.HandshakeVerified -> tr(R.string.verified)
                Stage.Retry -> tr(R.string.log_retry)
                Stage.NetworkChanged -> tr(R.string.log_network)
                Stage.Route -> tr(R.string.log_route)
                null -> tr(event.phase.title())
            }
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).padding(vertical=4.dp)) {
                    Text(title,fontWeight=FontWeight.SemiBold)
                    event.problem?.let { Hint(tr(it.title())) }
                    val details = event.details()
                    if(details.isNotEmpty()) Text("\u2066$details\u2069",fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace,
                        color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=12.sp)
                }
                Box(Modifier.fillMaxHeight(),contentAlignment=Alignment.Center) {
                    VerticalDivider()
                    Box(Modifier.size(10.dp).background(if(event.problem != null) Color(0xFFFFAA42)
                        else MaterialTheme.colorScheme.primary,CircleShape))
                }
                Text(clock.format(Date(event.at)),fontSize=13.sp,fontFamily=androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            HorizontalDivider(color=MaterialTheme.colorScheme.outline.copy(.22f))
        }
        item { Hint(tr(R.string.log_note)) }
    }
}
