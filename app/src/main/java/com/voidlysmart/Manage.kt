package com.voidlysmart

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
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

internal fun serverGroups(rows: List<Server>) = rows.groupBy {
    it.source ?: if (it.regionId() != null) "voidly" else "manual"
}.toSortedMap(compareBy<String> { it != "voidly" }.thenBy { it })

@Composable
private fun serverLocation(row: Server): String {
    // Channels often reuse one title for every link. A stable suffix distinguishes the rows.
    val suffix = if (row.source?.startsWith("tg_") == true) " · #" + row.id.take(6) else ""
    return location(row) + suffix
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfirmSwitch(current: Server, target: Server, dismiss: () -> Unit, confirm: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr(R.string.switch_title), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.CenterHorizontally))
            for (row in listOf(current, target)) {
                val next = row.id == target.id
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(.28f))) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(serverLocation(row), fontWeight = FontWeight.Bold)
                            Text(row.label, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(tr(if (next) R.string.switch_target else R.string.switch_current),
                            color = if (next) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Hint(tr(R.string.switch_warning))
            Button(confirm, Modifier.fillMaxWidth()) { Text(tr(R.string.switch_connect)) }
            OutlinedButton(dismiss, Modifier.fillMaxWidth()) { Text(tr(R.string.cancel)) }
        }
    }
}

@Composable
private fun TelegramImport(activity: MainActivity, enabled: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    var link by rememberSaveable { mutableStateOf(TelegramFeed.SAMPLE) }
    OutlinedButton({ open = !open }, Modifier.fillMaxWidth(), enabled = enabled) {
        Icon(Icons.AutoMirrored.Filled.Send, null)
        Spacer(Modifier.width(8.dp))
        Text(tr(R.string.tg_title))
    }
    if (open) {
        val valid = TelegramFeed.url(link) != null
        Panel {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(link, { if (it.length <= 128) link = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(tr(R.string.tg_link)) },
                    trailingIcon = { IconButton({ link = "" }) { Icon(Icons.Default.Close, tr(R.string.clear)) } })
            }
            if (!valid) Text(tr(R.string.tg_invalid), color = MaterialTheme.colorScheme.error)
            SettingNote(tr(R.string.tg_limit))
            SettingNote(tr(R.string.tg_support))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    activity.subscribe(link)
                    open = false
                }, Modifier.weight(1f), enabled = enabled && valid) { Text(tr(R.string.tg_import)) }
                TextButton({ open = false }) { Text(tr(R.string.cancel)) }
            }
        }
    }
}

@Composable
fun Servers(activity: MainActivity, rows: List<Server>, selected: String?, enabled: Boolean,
            add: () -> Unit, home: () -> Unit) {
    val app = activity.app
    val repo = app.repository
    val ops = activity.ops
    val stale by remember { repo.dao.stale() }.collectAsStateWithLifecycle(emptyList())
    val working by ops.working.collectAsStateWithLifecycle()
    val status by Session.current.collectAsStateWithLifecycle()
    val active = rows.firstOrNull { it.id == status.id && status.switchable }
    var requested by remember(active?.id) { mutableStateOf<String?>(null) }
    val target = rows.firstOrNull { it.id == requested }
    if (active != null && target != null) {
        ConfirmSwitch(active, target, { requested = null }) {
            requested = null
            if (target.awg && !app.settings.value.allowsAwg) ops.notices.trySend(R.string.disabled_awg)
            else if (!working && Session.current.value.canSwitch(active.id, target.id)) {
                try {
                    activity.startService(android.content.Intent(activity, TunnelService::class.java)
                        .setAction(TunnelService.SWITCH).putExtra("from", active.id).putExtra("target", target.id))
                    home()
                } catch (_: Exception) { ops.notices.trySend(R.string.retry_error) }
            }
        }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var removing by remember(status.id, status.busy) { mutableStateOf<Server?>(null) }
    var sharing by remember { mutableStateOf<Pair<Server, ShareFormat>?>(null) }
    var qr by remember { mutableStateOf<Server?>(null) }
    var displayQr by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<String?>(null) }
    val names = remember { app.getSharedPreferences("feed_names", 0) }
    var titles by remember(working) { mutableStateOf(names.all.toMap()) }
    var collapsed by remember(search) { mutableStateOf(emptySet<String>()) }
    val shown = rows.filter { row ->
        (!favorites || row.favorite) && (row.label.contains(search.trim(), true) ||
            row.voidlyRegion.orEmpty().contains(search.trim(), true))
    }
    val removable = shown.filter { !working && status.canRemove(it.id) }.mapTo(mutableSetOf()) { it.id }
    var selecting by remember(enabled, favorites, status.id, working) { mutableStateOf(false) }
    var marked by remember(selecting, status.id) { mutableStateOf(emptySet<String>()) }
    var confirm by remember(selecting) { mutableStateOf(false) }
    fun mark(id: String) {
        if (id in removable) marked = if (id in marked) marked - id else marked + id
    }
    val canDelete = marked.isNotEmpty() && removable.containsAll(marked)
    BackHandler(selecting) { selecting = false }
    if (selecting) {
        androidx.compose.material3.Surface {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton({ selecting = false }) { Text(tr(R.string.cancel)) }
                TextButton({ marked = removable }, enabled = removable.isNotEmpty()) { Text(tr(R.string.select_all)) }
                TextButton({ confirm = true }, enabled = canDelete) {
                    Text(tr(R.string.remove) + " (" + marked.size + ")", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false },
            title = { Text(tr(R.string.remove)) }, text = { Text(tr(R.string.multi_warning, marked.size)) },
            confirmButton = { TextButton({
                val ids = marked
                selecting = false
                ops.run {
                    repo.removeSelected(ids)
                    app.change { if (it.selected in ids) it.copy(selected = "") else it }
                    0
                }
            }, enabled = canDelete) { Text(tr(R.string.remove)) } },
            dismissButton = { TextButton({ confirm = false }) { Text(tr(R.string.cancel)) } })
    }
    LazyColumn(Modifier.padding(top = if (selecting) 56.dp else 0.dp), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (!selecting) item {
            DownloadAll(activity, enabled)
            TelegramImport(activity, !working && (enabled || status.phase == Phase.Connected))
            OutlinedButton(onClick = add, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Add, null)
                Text(tr(R.string.add))
            }
            if (active != null && !working) Hint(tr(R.string.switch_note))
            if (rows.isNotEmpty()) {
                if (rows.size > 4 || search.isNotEmpty()) OutlinedTextField(search, { search = it.take(100) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(tr(R.string.search_profiles)) },
                    trailingIcon = { if (search.isNotEmpty()) IconButton({ search = "" }) {
                        Icon(Icons.Default.Close, tr(R.string.cancel))
                    } })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        ops.run {
                            repo.measure { row, ip -> Countries.rememberAddress(app, row, ip) }
                            R.string.measured
                        }
                    },
                        enabled = enabled, modifier = Modifier.weight(1f)) { Text(tr(R.string.measure)) }
                    if (rows.any { it.source != null }) OutlinedButton(
                        onClick = { ops.run { if (repo.refreshAll()) R.string.refreshed else R.string.stale } },
                        enabled = enabled, modifier = Modifier.weight(1f)) { Text(tr(R.string.refresh)) }
                }
                val settings by app.settings.collectAsStateWithLifecycle()
                val best = fastest(shown, settings)
                if (best != null) OutlinedButton(onClick = {
                    app.change { it.copy(selected = best.id) }
                    Session.clearFailure()
                    home()
                }, enabled = enabled) { Text(tr(R.string.pick_best)) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(favorites, { favorites = !favorites }, { Text(tr(R.string.favorites)) })
                    TextButton({ selecting = true }, enabled = removable.isNotEmpty()) { Text(tr(R.string.multi)) }
                }
                Hint(tr(R.string.latency_note))
            }
            if (stale.isNotEmpty()) Text(tr(R.string.stale), color = MaterialTheme.colorScheme.error)
        }
        if (shown.isEmpty()) item { Hint(tr(if (rows.isEmpty()) R.string.guide else R.string.none)) }
        serverGroups(shown).forEach { (group, members) ->
            item(key = "group-$group") {
                val title = when (group) {
                    "manual" -> tr(R.string.manual_group)
                    "voidly" -> "Voidly"
                    else -> titles[group] as? String ?: tr(R.string.feed_group, group.take(8))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable {
                        collapsed = if (group in collapsed) collapsed - group else collapsed + group
                    }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (group in collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, null)
                        Text(title, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Hint(members.size.toString())
                    }
                    if (!selecting && group.startsWith("tg_")) {
                        IconButton({
                            ops.run { if (repo.refresh(group)) R.string.refreshed else R.string.tg_failed }
                        }, enabled = !working && (enabled || status.phase == Phase.Connected)) {
                            Icon(Icons.Default.Refresh, tr(R.string.tg_refresh), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (selecting) {
                        val ids = members.map { it.id }.intersect(removable)
                        Checkbox(ids.isNotEmpty() && marked.containsAll(ids),
                            { marked = if (it) marked + ids else marked - ids }, enabled = ids.isNotEmpty())
                    } else if (members.first().source != null) IconButton({ naming = group }) {
                        Icon(Icons.Default.Edit, tr(R.string.name_feed))
                    }
                }
            }
            if (group !in collapsed) items(members, key = { it.id }) { row ->
                var menu by remember { mutableStateOf(false) }
                val chosen = selected == row.id
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
                    border = if (chosen) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) Checkbox(row.id in marked, { mark(row.id) }, enabled = row.id in removable)
                        else IconButton(onClick = { ops.run { repo.dao.star(row.id); 0 } }) {
                            Icon(Icons.Default.Star, tr(R.string.star),
                                tint = if (row.favorite) Color(0xFFEEA42C) else MaterialTheme.colorScheme.outline.copy(.45f))
                        }
                        Column(Modifier.weight(1f).clickable(enabled || (active != null && !working && !chosen)) {
                            if (selecting) return@clickable mark(row.id)
                            if (active != null) {
                                requested = row.id
                                return@clickable
                            }
                            app.change { it.copy(selected = row.id) }
                            Session.clearFailure()
                            home()
                        }.padding(vertical = 5.dp)) {
                            Text(row.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(serverLocation(row), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = 100.dp)) {
                            Text(latency(row), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(if (row.awg) "AmneziaWG" else "WireGuard",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (chosen) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                        if (!selecting) Box {
                            IconButton({ menu = true }, enabled = !working) { Icon(Icons.Default.MoreVert, tr(R.string.more)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text(tr(R.string.show_qr)) }, { menu = false; qr = row })
                                ShareFormat.entries.forEach { format ->
                                    if (format != ShareFormat.V2ray || !row.awg) {
                                        DropdownMenuItem({ Text(tr(format.action)) }, { menu = false; sharing = row to format })
                                    }
                                }
                                DropdownMenuItem({ Text(tr(R.string.export)) }, { menu = false; activity.export(row.id) })
                                DropdownMenuItem({ Text(tr(R.string.remove)) }, { menu = false; removing = row }, enabled = row.id in removable)
                            }
                        }
                    }
                }
            }
        }
    }
    qr?.let { row ->
        if (displayQr) ProfileCode(row, activity) { displayQr = false; qr = null }
        else AlertDialog(onDismissRequest = { qr = null }, title = { Text(tr(R.string.show_qr)) },
            text = { Text(tr(R.string.warn_qr)) },
            confirmButton = { TextButton({ displayQr = true }) { Text(tr(R.string.show_qr)) } },
            dismissButton = { TextButton({ qr = null }) { Text(tr(R.string.cancel)) } })
    }
    naming?.let { id ->
        var title by remember(id) { mutableStateOf(names.getString(id, "").orEmpty()) }
        AlertDialog(onDismissRequest = { naming = null }, title = { Text(tr(R.string.name_feed)) },
            text = { OutlinedTextField(title, { if (it.length <= 36 && !it.contains("://")) title = it }, singleLine = true) },
            confirmButton = { TextButton({
                names.edit().putString(id, title.trim().ifEmpty { null }).apply()
                titles = names.all.toMap()
                naming = null
            }) { Text(tr(R.string.save)) } },
            dismissButton = { TextButton({ naming = null }) { Text(tr(R.string.cancel)) } })
    }
    sharing?.let { (row, format) ->
        AlertDialog(onDismissRequest = { sharing = null }, title = { Text(tr(format.action)) },
            text = { Text(tr(format.warning)) },
            confirmButton = { TextButton({ sharing = null; activity.share(row, format) }) { Text(tr(format.action)) } },
            dismissButton = { TextButton({ sharing = null }) { Text(tr(R.string.cancel)) } })
    }
    removing?.let { row ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(tr(R.string.remove)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.label, fontWeight = FontWeight.Bold)
                    Text(serverLocation(row))
                    Text(tr(when {
                        row.source == null -> R.string.remove_note
                        rows.any { it.source == row.source && it.id != row.id } -> R.string.remove_member
                        else -> R.string.remove_last
                    }))
                }
            },
            confirmButton = { TextButton({
                removing = null
                ops.run {
                    repo.remove(row)
                    if (app.settings.value.selected == row.id)
                        app.change { if (it.selected == row.id) it.copy(selected = "") else it }
                    0
                }
            }, enabled = row.id in removable) { Text(tr(R.string.remove)) } },
            dismissButton = { TextButton({ removing = null }) { Text(tr(R.string.cancel)) } })
    }
}

@Composable
fun Imports(activity: MainActivity, enabled: Boolean) {
    var url by remember { mutableStateOf("") }
    val observation by activity.ops.regions.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel {
            Text(tr(R.string.voidly), style = MaterialTheme.typography.titleMedium)
            DownloadAll(activity, enabled)
            Hint(tr(R.string.voidly_note))
            Button({ activity.ops.regions() }, enabled = enabled && observation == null,
                modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.check_regions)) }
            TextButton(activity::generator) { Text(tr(R.string.voidly)) }
            observation?.let { result ->
                Hint(tr(R.string.regions))
                if (result.cities.isEmpty()) Text(tr(R.string.none))
                result.cities.forEachIndexed { index, city ->
                    val id = result.ids[index]
                    OutlinedButton(onClick = {
                        activity.ops.run(R.string.issue_failed) {
                            if (System.currentTimeMillis() >= result.expiresAt) {
                                activity.ops.regions.compareAndSet(result, null)
                                return@run R.string.regions_expired
                            }
                            try {
                                val row = activity.app.repository.issueVoidly(id, city)
                                activity.app.change { it.copy(selected = row.id) }
                                activity.ops.regions.value = null
                                R.string.imported
                            } catch (e: IssuanceError) {
                                when (e.status) {
                                    401, 403 -> R.string.issue_login
                                    429 -> R.string.issue_limit
                                    else -> R.string.issue_failed
                                }
                            }
                        }
                    }, enabled = enabled && id.isNotEmpty()) { Text(tr(R.string.issue_region, flag(places[id]?.first) + " " + city)) }
                }
            }
        }
        TelegramImport(activity, enabled)
        Panel {
            Hint(tr(R.string.guide))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(activity::scanQr, Modifier.weight(1f), enabled) { Text(tr(R.string.scan_qr)) }
                OutlinedButton(activity::chooseQr, Modifier.weight(1f), enabled) { Text(tr(R.string.qr_image)) }
            }
            Button(activity::importFiles, Modifier.fillMaxWidth(), enabled) { Text(tr(R.string.files)) }
            OutlinedButton(activity::importClipboard, Modifier.fillMaxWidth(), enabled) { Text(tr(R.string.clipboard)) }
            Hint(tr(R.string.clipboard_note))
            TextButton(activity::restore, enabled = enabled) { Text(tr(R.string.restore)) }
        }
        Panel {
            Text(tr(R.string.source), style = MaterialTheme.typography.titleMedium)
            Hint(tr(R.string.hint))
            OutlinedTextField(url, { if (it.length <= 4096) url = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("https://") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password))
            Button({ activity.subscribe(url); url = "" }, enabled = enabled && url.isNotBlank()) { Text(tr(R.string.subscribe)) }
        }
    }
}

@Composable
fun BackupDialog(activity: MainActivity) {
    var pass by remember { mutableStateOf("") }
    val ops = activity.ops
    val cancel: () -> Unit = { ops.restoreUri = null; ops.exportUri = null; ops.exportId = null }
    AlertDialog(onDismissRequest = cancel,
        title = { Text(tr(if (ops.restoreUri == null) R.string.export else R.string.restore)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint(tr(R.string.backup_note))
                OutlinedTextField(pass, { if (it.length <= 256) pass = it }, singleLine = true,
                    label = { Text(tr(R.string.passphrase)) }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton({ activity.finishBackup(pass.toCharArray()); pass = "" },
            enabled = pass.length >= 12) { Text(tr(R.string.ok)) } },
        dismissButton = { TextButton(cancel) { Text(tr(R.string.cancel)) } })
}

@Composable
private fun SettingsGroup(title: Int, icon: androidx.compose.ui.graphics.vector.ImageVector,
                          content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = colors.surface.copy(.76f), border = BorderStroke(1.dp, colors.primary.copy(.25f))) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(19.dp), tint = colors.primary)
                Text(tr(title), color = colors.primary, fontWeight = FontWeight.Bold)
            }
            HorizontalDivider(color = colors.outline.copy(.2f))
            content()
        }
    }
}

@Composable
private fun SettingNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(label: Int, note: Int, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(tr(label), fontWeight = FontWeight.Medium)
            SettingNote(tr(note))
        }
        Switch(checked, null)
    }
}

@Composable
fun Preferences(app: SmartApp, s: Settings, importCities: () -> Unit, apps: () -> Unit) {
    var dns by rememberSaveable(s.dns) { mutableStateOf(s.dns) }
    val valid = remember(dns) { runCatching { dnsServers(dns) }.isSuccess }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsGroup(R.string.display_options, Icons.Default.Settings) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.appearance), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                val (symbol, label) = when (s.theme) {
                    Theme.System -> "◐" to R.string.system
                    Theme.Light -> "☀" to R.string.light
                    Theme.Dark -> "☾" to R.string.dark
                }
                TextButton({
                    app.change { it.copy(theme = Theme.entries[(it.theme.ordinal + 1) % Theme.entries.size]) }
                }, Modifier.testTag("cycleTheme")) {
                    Text(symbol, fontSize = 21.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(tr(label))
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(.18f))
            Text(tr(R.string.language), style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("" to R.string.system, "en" to R.string.en, "fa" to R.string.fa).forEach { (code, label) ->
                    FilterChip(s.language == code, { app.change { it.copy(language = code) } }, { Text(tr(label)) })
                }
            }
        }
        SettingsGroup(R.string.connection_settings, Icons.Default.Refresh) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.engine), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box {
                    var expanded by remember { mutableStateOf(false) }
                    TextButton({ expanded = true }) {
                        Text(if (s.engine == EngineMode.Auto) tr(R.string.engine_auto) else s.engine.name, maxLines = 1)
                        Icon(Icons.Default.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        EngineMode.entries.forEach { mode ->
                            DropdownMenuItem(text = {
                                Text(if (mode == EngineMode.Auto) tr(R.string.engine_auto) else mode.name)
                            }, onClick = {
                                app.change { it.copy(engine = mode, awg = mode != EngineMode.WireGuard) }
                                expanded = false
                            })
                        }
                    }
                }
            }
            SettingNote(tr(R.string.engine_note))
            Option(R.string.auto, R.string.auto_note, s.reconnect) { v -> app.change { it.copy(reconnect = v) } }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(.18f))
            TextButton(apps, Modifier.fillMaxWidth()) {
                Text(tr(R.string.apps), Modifier.weight(1f))
                Text("›", fontSize = 22.sp)
            }
            SettingNote(tr(R.string.next))
        }
        val version = remember { app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty() }
        SettingsGroup(R.string.application_options, Icons.Default.Email) {
            Option(R.string.update_auto, R.string.update_auto_note, s.autoUpdate) { enabled ->
                app.change { it.copy(autoUpdate = enabled) }
            }

            UpdateButton(app, version)
            val context = LocalContext.current
            OutlinedButton(onClick = {
                val intent = android.content.Intent(android.content.Intent.ACTION_SENDTO,
                    android.net.Uri.parse("mailto:h.nejati1991@gmail.com"))
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "Voidly Smart VPN Android $version")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(intent) }
                catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, "h.nejati1991@gmail.com", android.widget.Toast.LENGTH_LONG).show()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.feedback)) }
            var askedHere by rememberSaveable { mutableStateOf(false) }
            val permission = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
            ) { granted -> app.change { it.copy(showStatus = granted) } }
            val manager = app.getSystemService(android.app.NotificationManager::class.java)
            var allowed by remember { mutableStateOf(manager.areNotificationsEnabled()) }
            androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
                allowed = manager.areNotificationsEnabled() && (android.os.Build.VERSION.SDK_INT < 26 ||
                    manager.getNotificationChannel("tunnel")?.importance != android.app.NotificationManager.IMPORTANCE_NONE)
                onPauseOrDispose { }
            }
            Option(R.string.show_status, R.string.status_note, s.showStatus && allowed) { enabled ->
                if (enabled && !askedHere && android.os.Build.VERSION.SDK_INT >= 33 &&
                    app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    askedHere = true
                    permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else if (enabled && !allowed) {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + app.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (intent.resolveActivity(app.packageManager) != null) app.startActivity(intent)
                    app.change { it.copy(showStatus = true) }
                } else app.change { it.copy(showStatus = enabled) }
            }
        }
        SettingsGroup(R.string.advanced_options, Icons.Default.Edit) {
            Option(R.string.failover, R.string.failover_note, s.failover) { v -> app.change { it.copy(failover = v) } }
            Option(R.string.renew_auto, R.string.renew_note, s.renew) { v -> app.change { it.copy(renew = v) } }
            Option(R.string.refresh_auto, R.string.refresh_note, s.refresh) { v -> app.change { it.copy(refresh = v) } }
            Option(R.string.ipv6, R.string.ipv6_note, s.ipv6) { v -> app.change { it.copy(ipv6 = v) } }
            OutlinedTextField(dns, { if (it.length < 200) dns = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(tr(R.string.dns)) }, isError = !valid)
            SettingNote(tr(if (valid) R.string.dns_note else R.string.dns_error))
            OutlinedButton({ app.change { it.copy(dns = dns.trim()) } }, enabled = valid && s.dns != dns) {
                Text(tr(R.string.save))
            }
            Text(tr(R.string.kill_switch), style = MaterialTheme.typography.titleMedium)
            SettingNote(tr(R.string.kill_hint))
            val context = LocalContext.current
            OutlinedButton({
                try {
                    app.startActivity(android.content.Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, R.string.retry_error, android.widget.Toast.LENGTH_SHORT).show()
                }
            }) { Text(tr(R.string.vpn_settings)) }
            SettingNote(tr(R.string.place_note))
            OutlinedButton(onClick = importCities, modifier = Modifier.fillMaxWidth()) {
                Text(tr(R.string.trace_geo_import))
            }
            SettingNote(tr(R.string.trace_city_note))
        }
        SettingsGroup(R.string.about, Icons.Default.Info) {
            Text(tr(R.string.developer_name))
            Text(tr(R.string.app_name))
            SettingNote(tr(R.string.version_label, version))
        }
    }
}

@Composable
fun Apps(app: SmartApp, s: Settings) {
    val installed by produceState<List<Installed>?>(null) { value = withContext(Dispatchers.IO) { launcherApps(app) } }
    var query by rememberSaveable { mutableStateOf("") }
    val list = installed.orEmpty()
    val missing = s.apps - list.map { it.pkg }.toSet()
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Hint(tr(R.string.next))
            Split.entries.forEach { mode ->
                val label = listOf(R.string.all, R.string.include, R.string.exclude)[mode.ordinal]
                Row(Modifier.fillMaxWidth().clickable { app.change { it.copy(mode = mode) } }.heightIn(min = 50.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RadioButton(s.mode == mode, null)
                    Text(tr(label))
                }
            }
            if (installed == null) CircularProgressIndicator()
            else if (missing.isNotEmpty()) TextButton({ app.change { it.copy(apps = it.apps - missing) } }) {
                Text(tr(R.string.missing))
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(tr(R.string.search)) })
        }
        items(list.filter { it.label.contains(query, true) || it.pkg.contains(query, true) }, key = { it.pkg }) { item ->
            val selected = item.pkg in s.apps
            Row(Modifier.fillMaxWidth().clickable(s.mode != Split.Disabled) {
                app.change { it.copy(apps = if (selected) it.apps - item.pkg else it.apps + item.pkg) }
            }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Checkbox(selected, null, enabled = s.mode != Split.Disabled)
                Column {
                    Text(item.label)
                    Hint(item.pkg)
                }
            }
        }
    }
}
