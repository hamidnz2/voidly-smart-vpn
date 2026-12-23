package com.voidlysmart

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.res.Configuration
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.util.Locale

fun Context.localized(lang: String): Context {
    if (lang.isEmpty()) return this
    val config = Configuration(resources.configuration)
    config.setLocale(Locale.forLanguageTag(lang))
    return createConfigurationContext(config)
}

data class Installed(val pkg: String, val label: String)

fun launcherApps(context: Context): List<Installed> {
    val pm = context.packageManager
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .distinctBy { it.activityInfo.packageName }
        .map { Installed(it.activityInfo.packageName, it.loadLabel(pm).toString()) }.sortedBy { it.label.lowercase() }
}

fun Phase.title() = when (this) {
    Phase.Disconnected -> R.string.disconnected
    Phase.Connecting -> R.string.connecting
    Phase.Connected -> R.string.connected
    Phase.Failed -> R.string.failed
    Phase.Reconnecting -> R.string.reconnecting
    Phase.Disconnecting -> R.string.disconnecting
}

fun Problem.title() = when (this) {
    Problem.Permission -> R.string.permission
    Problem.NoServer -> R.string.no_server
    Problem.MissingApps -> R.string.missing_apps
    Problem.DisabledAwg -> R.string.disabled_awg
    Problem.Dns -> R.string.dns_error
    Problem.Profile -> R.string.profile_error
    Problem.Network -> R.string.network_error
    Problem.Backend -> R.string.backend_error
    Problem.Timeout -> R.string.timeout
    Problem.Lost -> R.string.lost
    Problem.Foreground -> R.string.foreground
    Problem.Stop -> R.string.stop_error
}

class Operations : ViewModel() {
    val connectRequests = Channel<String>(Channel.CONFLATED)
    val notices = Channel<Int>(Channel.BUFFERED)
    @Volatile var stopBatch = false
    val batch = MutableStateFlow<BatchState?>(null)
    val working = MutableStateFlow(false)
    val regions = MutableStateFlow<Observation?>(null)
    var exportId by mutableStateOf<String?>(null)
    var restoreUri by mutableStateOf<Uri?>(null)
    var exportUri by mutableStateOf<Uri?>(null)

    fun run(error: Int = R.string.retry_error, task: suspend () -> Int) {
        if (!working.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val message = withContext(Dispatchers.IO) { task() }
                if (message != 0) notices.send(message)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notices.send(error) }
            finally { working.value = false }
        }
    }

    fun regions(fetch: (String) -> String = ::fetchHttps) {
        // The server sets the lifetime of a successful lookup. Failed requests can be retried.
        if (regions.value != null) return
        run {
            val result = availability(fetch("https://api.voidly.ai/v1/vpn/availability"), System.currentTimeMillis())
            regions.value = result
            viewModelScope.launch {
                delay((result.expiresAt - System.currentTimeMillis()).coerceAtLeast(0))
                regions.compareAndSet(result, null)
            }
            0
        }
    }
}

class MainActivity : ComponentActivity() {
    val app get() = application as SmartApp
    val ops by lazy { ViewModelProvider(this)[Operations::class.java] }

    private val vpnPermission = registerForActivityResult(StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) begin() else Session.fail(Problem.Permission)
    }
    private val notificationPermission = registerForActivityResult(RequestPermission()) { prepareVpn() }
    private val importer = registerForActivityResult(OpenMultipleDocuments()) { files ->
        if (files.isEmpty()) return@registerForActivityResult
        ops.run(R.string.invalid) {
            require(files.size <= 64)
            var last: String? = null
            var invalid = 0
            for (file in files) {
                try {
                    val name = contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "VPN"
                    val data = requireNotNull(contentResolver.openInputStream(file)).bounded()
                    val rows = app.repository.add(data.decodeToString(throwOnInvalidSequence = true), name.removeSuffix(".conf"))
                    last = rows.last().id
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { invalid++ }
            }
            last?.let { id -> app.change { it.copy(selected = id) } }
            when {
                invalid == 0 -> R.string.imported
                last == null -> R.string.invalid
                else -> R.string.partial
            }
        }
    }
    private val output = registerForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        ops.exportUri = uri
        if (uri == null) ops.exportId = null
    }
    private val backup = registerForActivityResult(OpenDocument()) { ops.restoreUri = it }
    private val scan = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        result.contents?.let { text -> addQr { Profile.singleForImport(ProfileLink.decode(text)) } }
    }
    private val geoFile = registerForActivityResult(OpenDocument()) { uri ->
        if (uri != null) ops.run(R.string.invalid) {
            requireNotNull(contentResolver.openInputStream(uri)).use { TraceGeo.install(app, it) }
            R.string.trace_geo_done
        }
    }
    fun importCities() = geoFile.launch(arrayOf("*/*"))

    private val imageQr = registerForActivityResult(OpenDocument()) { uri ->
        if (uri != null) addQr {
            val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.size() + n <= 12 * 1024 * 1024)
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            Qr.fromImage(bytes)
        }
    }
    private fun addQr(raw: () -> String) = ops.run(R.string.invalid) {
        val row = app.repository.add(raw(), "QR").single()
        app.change { it.copy(selected = row.id) }
        R.string.imported
    }
    fun scanQr() = scan.launch(com.journeyapps.barcodescanner.ScanOptions()
        .setCaptureActivity(QrScanner::class.java).setDesiredBarcodeFormats("QR_CODE")
        .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))
    fun chooseQr() = imageQr.launch(arrayOf("image/*"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TraceDebugLog.init(applicationContext)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { app.checkForUpdatesIfDue() }
                for (id in ops.connectRequests) {
                    if (app.settings.value.selected == id && !Session.current.value.busy) toggle()
                }
            }
        }
        app.scheduleRenewal(app.settings.value.renew)
        enableEdgeToEdge()
        setContent {
            val settings by app.settings.collectAsStateWithLifecycle()
            SmartScreen(this, settings)
        }
    }

    fun importFiles() = importer.launch(arrayOf("*/*"))
    fun importClipboard() {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
        ops.run(R.string.invalid) {
            val rows = app.repository.add(ProfileLink.decode(requireNotNull(text)), "VPN")
            app.change { it.copy(selected = rows.last().id) }
            R.string.imported
        }
    }
    fun subscribe(url: String) {
        val channel = TelegramFeed.url(url)
        ops.run(if (channel == null) R.string.invalid else R.string.tg_failed) {
            val rows = app.repository.subscribe(url)
            val first = rows.first()
            if (channel != null) {
                val names = app.getSharedPreferences("feed_names", 0)
                val group = requireNotNull(first.source)
                if (!names.contains(group)) names.edit().putString(group, "@" + url.trim()
                    .trimEnd('/').substringAfterLast('/').removePrefix("@")).apply()
                // Never activate public credentials or interrupt an established tunnel on import.
            } else app.change { it.copy(selected = first.id) }
            R.string.imported
        }
    }
    fun restore() = backup.launch(arrayOf("*/*"))
    fun export(id: String) {
        ops.exportId = id
        output.launch("Voidly.vsmart")
    }
    fun finishBackup(pass: CharArray) {
        val src = ops.restoreUri
        val dest = ops.exportUri
        val id = ops.exportId
        ops.restoreUri = null
        ops.exportUri = null
        ops.exportId = null
        ops.run(if (src != null) R.string.invalid else R.string.retry_error) {
            try {
                if (src != null) {
                    val bytes = requireNotNull(contentResolver.openInputStream(src)).bounded()
                    val rows = app.repository.add(Vault.restore(bytes, pass), "VPN")
                    app.change { it.copy(selected = rows.first().id) }
                    R.string.imported
                } else {
                    val row = requireNotNull(app.repository.dao.get(requireNotNull(id)))
                    val bytes = Vault.export(app.repository.read(row).render(), pass)
                    requireNotNull(contentResolver.openOutputStream(requireNotNull(dest), "wt")).use { it.write(bytes) }
                    R.string.saved
                }
            } finally { pass.fill(' ') }
        }
    }
    fun generator() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://voidly.ai/vpn"))) }
        catch (_: ActivityNotFoundException) { ops.notices.trySend(R.string.retry_error) }
    }

    fun toggle() {
        if (Session.current.value.busy) {
            ops.stopBatch = true
            try { startService(Intent(this, TunnelService::class.java).setAction(TunnelService.STOP)) }
            catch (_: Exception) { ops.notices.trySend(R.string.stop_error) }
            return
        }
        if (app.settings.value.selected.isBlank()) return Session.fail(Problem.NoServer)
        if (app.settings.value.showStatus && Build.VERSION.SDK_INT >= 33 && !getPreferences(MODE_PRIVATE).getBoolean("asked", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked", true).apply()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else prepareVpn()
    }

    private fun prepareVpn() {
        try {
            val permission = VpnService.prepare(this)
            if (permission == null) begin() else vpnPermission.launch(permission)
        } catch (_: Exception) { Session.fail(Problem.Permission) }
    }
    private fun begin() {
        if (Session.current.value.busy) return
        try {
            if (VpnService.prepare(this) != null) return Session.fail(Problem.Permission)
            androidx.core.content.ContextCompat.startForegroundService(this, Intent(this, TunnelService::class.java))
        } catch (_: Exception) { Session.fail(Problem.Foreground) }
    }
}
