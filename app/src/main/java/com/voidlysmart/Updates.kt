package com.voidlysmart

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.net.Network
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as tr
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal fun updateDue(now: Long, lastCheck: Long) =
    lastCheck <= 0L || now < lastCheck || now - lastCheck >= 86_400_000L

internal data class ReleaseAsset(val version: String, val name: String, val size: Long, val sha: String)

// Reuse the same version, ABI, size and digest validation after a process restart.
internal fun ReleaseAsset.releaseJson(): String = JSONObject()
    .put("tag_name", "v$version").put("draft", false).put("prerelease", false)
    .put("assets", org.json.JSONArray().put(JSONObject()
        .put("name", name).put("size", size).put("digest", "sha256:$sha"))).toString()

internal object Updates {
    private const val cert = "3324cd4ad7550aa3e4c3e7dbdf0c59a1f03d11064cb8ceca46fcbfc13d2230bf"
    private const val repo = "hamidnz2/voidly-smart-vpn"
    private val lock = Mutex()

    private fun parts(v: String): List<Int> {
        require(v.matches(Regex("[0-9]{1,6}([.][0-9]{1,6}){2}")))
        return v.split('.').map { it.toInt() }
    }

    fun select(raw: String, current: String, abis: List<String>): ReleaseAsset? {
        val root = JSONObject(raw)
        require(!root.getBoolean("draft") && !root.getBoolean("prerelease"))
        val tag = root.getString("tag_name")
        require(tag.startsWith("v"))
        val next = tag.drop(1)
        val change = parts(next).zip(parts(current)).firstOrNull { it.first != it.second } ?: return null
        if (change.first < change.second) return null
        val assets = root.getJSONArray("assets")
        val available = (0 until assets.length()).map { assets.getJSONObject(it) }
        val supported = abis.filter { it in setOf("arm64-v8a","armeabi-v7a","x86","x86_64") }
        for (abi in supported + "universal-android7plus") {
            val name = "Voidly-Smart-VPN-$tag-$abi.apk"
            val asset = available.singleOrNull { it.getString("name") == name } ?: continue
            val size = asset.getLong("size")
            val digest = asset.getString("digest")
            require(size in 1..134217728L && digest.matches(Regex("sha256:[0-9a-f]{64}")))
            return ReleaseAsset(next, name, size, digest.substringAfter(':'))
        }
        error("Missing compatible APK")
    }

    private fun open(url: URL, network: Network?): HttpsURLConnection {
        require(url.protocol == "https" && url.userInfo == null && url.port in listOf(-1,443))
        require(url.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
        return ((network?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection).apply {
            connectTimeout = 9000
            readTimeout = 30000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent","VoidlySmart-Android")
            setRequestProperty("Accept-Encoding","identity")
        }
    }

    internal fun releaseTag(location: String): String {
        val prefix = "https://github.com/$repo/releases/tag/v"
        require(location.startsWith(prefix))
        return location.removePrefix(prefix).also { parts(it) }
    }

    private fun fetch(url: URL, network: Network?, headersOnly: Boolean = false): Pair<Long, String> {
        var next = url
        repeat(5) {
            val c = open(next, network)
            try {
                if (headersOnly) c.requestMethod = "HEAD"
                when (c.responseCode) {
                    301, 302, 303, 307, 308 -> next = URL(next, requireNotNull(c.getHeaderField("Location")))
                    200 -> return c.contentLengthLong to if (headersOnly) "" else c.inputStream.bounded().decodeToString()
                    else -> throw IOException()
                }
            } finally { c.disconnect() }
        }
        throw IOException()
    }

    // Public releases also work when the API quota is exhausted on a shared VPN exit.
    private fun viaReleasePage(version: String, network: Network?): ReleaseAsset? {
        val base = "https://github.com/$repo/releases"
        val c = open(URL("$base/latest"), network)
        val next = try {
            if (c.responseCode !in listOf(301,302,303,307,308)) throw IOException()
            releaseTag(URL(c.url, requireNotNull(c.getHeaderField("Location"))).toString())
        } finally { c.disconnect() }
        val diff = parts(next).zip(parts(version)).firstOrNull { it.first != it.second } ?: return null
        if (diff.first < diff.second) return null
        val root = "$base/download/v$next"
        val sums = fetch(URL("$root/SHA256SUMS.txt"), network).second.lines()
        for (abi in Build.SUPPORTED_ABIS.filter { it in setOf("arm64-v8a","armeabi-v7a","x86","x86_64") } + "universal-android7plus") {
            val name = "Voidly-Smart-VPN-v$next-$abi.apk"
            val line = sums.singleOrNull { it.endsWith("  $name") } ?: continue
            val hash = line.removeSuffix("  $name")
            require(hash.matches(Regex("[0-9a-f]{64}")))
            val size = fetch(URL("$root/$name"), network, true).first
            require(size in 1..134217728L)
            return ReleaseAsset(next, name, size, hash)
        }
        error("Missing compatible APK")
    }

    fun check(version: String, network: Network?): ReleaseAsset? {
        return try {
            val raw = fetch(URL("https://api.github.com/repos/$repo/releases/latest"), network).second
            select(raw, version, Build.SUPPORTED_ABIS.toList())
        } catch (_: IOException) {
            viaReleasePage(version, network)
        }
    }

    @Suppress("DEPRECATION")
    fun directNetwork(context: Context): Network {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager.allNetworks.filter { n ->
            val caps = manager.getNetworkCapabilities(n) ?: return@filter false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.maxByOrNull {
            if (manager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true) 1 else 0
        } ?: throw IOException()
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    @Suppress("DEPRECATION")
    fun verify(context: Context, file: File, asset: ReleaseAsset) {
        require(file.length() == asset.size)
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                hash.update(buf,0,n)
            }
        }
        require(hash.digest().hex() == asset.sha)
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags))
        require(apk.packageName == installed.packageName && apk.versionName == asset.version)
        require(PackageInfoCompat.getLongVersionCode(apk) > PackageInfoCompat.getLongVersionCode(installed))
        require(requireNotNull(apk.applicationInfo).minSdkVersion <= Build.VERSION.SDK_INT)
        for (info in listOf(installed,apk)) {
            val signers = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
            val signer = requireNotNull(signers?.singleOrNull())
            require(hash.digest(signer.toByteArray()).hex() == cert)
        }
    }

    suspend fun download(context: Context, asset: ReleaseAsset, network: Network?, progress: (Float) -> Unit): File = lock.withLock {
        val dir = File(context.cacheDir,"updates").apply { mkdirs() }
        val file = File(dir,asset.name)
        if (file.exists() && runCatching { verify(context,file,asset) }.isSuccess) return@withLock file
        val tmp = File.createTempFile("download", ".part",context.cacheDir)
        try {
            var url = URL("https://github.com/$repo/releases/download/v${asset.version}/${asset.name}")
            repeat(4) {
                val c = open(url, network)
                try {
                    if (c.responseCode in listOf(301,302,303,307,308)) {
                        url = URL(url,requireNotNull(c.getHeaderField("Location")))
                        return@repeat
                    }
                    require(c.responseCode == 200)
                    c.inputStream.use { input -> tmp.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= asset.size)
                            output.write(buffer,0,n)
                            progress(total.toFloat()/asset.size)
                        }
                    } }
                    require(tmp.renameTo(file))
                    try { verify(context,file,asset) } catch (e: Exception) { file.delete(); throw e }
                    return@withLock file
                } finally { c.disconnect() }
            }
            error("Redirect limit")
        } finally { tmp.delete() }
    }
}

@Composable
internal fun UpdateButton(app: SmartApp, version: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val automatic by app.availableUpdate.collectAsState()
    var asset by remember(automatic) { mutableStateOf(automatic) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    var direct by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(false) }
    val item = asset
    if (item != null && app.packageName.endsWith(".preview")) {
        Hint(tr(R.string.preview_update, item.version))
        OutlinedButton(onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/hamidnz2/voidly-smart-vpn/releases/latest"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                android.widget.Toast.makeText(app, R.string.update_error, android.widget.Toast.LENGTH_SHORT).show()
            }
        }, modifier = Modifier.fillMaxWidth()) { Text(tr(R.string.view_release)) }
        return
    }
    if (item != null) Hint(tr(R.string.update_note))
    if (message != 0) Hint(tr(message))
    if (busy && item != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    if (direct) Hint(tr(R.string.direct_used))
    fun runUpdate(outside: Boolean) {
        direct = outside
        retry = false
        busy = true
        message = 0
        scope.launch {
            try {
                val network = if (outside) Updates.directNetwork(app) else null
                if (item == null) {
                    asset = withContext(Dispatchers.IO) { Updates.check(version, network) }
                    if (asset == null) message = R.string.update_latest
                } else {
                    val file = withContext(Dispatchers.IO) { Updates.download(app,item,network) { progress = it } }
                    ready = true
                    if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
                        message = R.string.update_access
                        context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } else {
                        val uri = FileProvider.getUriForFile(app,app.packageName + ".update",file)
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val manager = app.getSystemService(ConnectivityManager::class.java)
                retry = !outside && e is IOException && Session.current.value.phase == Phase.Connected &&
                    manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                message = R.string.update_error
                direct = false
                asset = null
                ready = false
                progress = 0f
            }
            finally { busy = false }
        }
    }
    if (retry) {
        Hint(tr(R.string.direct_note))
        TextButton(onClick = { runUpdate(true) }) { Text(tr(R.string.direct_retry)) }
    }
    OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(),
        onClick = { runUpdate(item != null && direct) }) {
        Text(when {
            busy && item == null -> tr(R.string.update_checking)
            busy -> tr(R.string.update_download)
            item == null -> tr(R.string.update_check)
            ready -> tr(R.string.update_install)
            else -> tr(R.string.update_get,item.version,(item.size+999999)/1000000)
        })
    }
}
