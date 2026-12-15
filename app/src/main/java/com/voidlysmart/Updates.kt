package com.voidlysmart

import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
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

internal data class ReleaseAsset(val version: String, val name: String, val size: Long, val sha: String)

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

    private fun open(url: URL): HttpsURLConnection {
        require(url.protocol == "https" && url.userInfo == null && url.port in listOf(-1,443))
        require(url.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"))
        return (url.openConnection() as HttpsURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent","VoidlySmart-Android")
            setRequestProperty("Accept-Encoding","identity")
        }
    }

    fun check(version: String): ReleaseAsset? {
        val c = open(URL("https://api.github.com/repos/$repo/releases/latest"))
        return try {
            require(c.responseCode == 200)
            select(c.inputStream.bounded().decodeToString(),version,Build.SUPPORTED_ABIS.toList())
        } finally { c.disconnect() }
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

    suspend fun download(context: Context, asset: ReleaseAsset, progress: (Float) -> Unit): File = lock.withLock {
        val dir = File(context.cacheDir,"updates").apply { mkdirs() }
        val file = File(dir,asset.name)
        if (file.exists() && runCatching { verify(context,file,asset) }.isSuccess) return@withLock file
        val tmp = File.createTempFile("download", ".part",context.cacheDir)
        try {
            var url = URL("https://github.com/$repo/releases/download/v${asset.version}/${asset.name}")
            repeat(4) {
                val c = open(url)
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
    var asset by remember { mutableStateOf<ReleaseAsset?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    val item = asset
    if (item != null) Hint(tr(R.string.update_note))
    if (message != 0) Hint(tr(message))
    if (busy && item != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
    OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
        busy = true
        message = 0
        scope.launch {
            try {
                if (item == null) {
                    asset = withContext(Dispatchers.IO) { Updates.check(version) }
                    if (asset == null) message = R.string.update_latest
                } else {
                    val file = withContext(Dispatchers.IO) { Updates.download(app,item) { progress = it } }
                    ready = true
                    if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
                        message = R.string.update_access
                        context.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } else {
                        val uri = FileProvider.getUriForFile(app,"com.voidlysmart.update",file)
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = R.string.update_error; asset = null; ready = false; progress = 0f }
            finally { busy = false }
        }
    }) {
        Text(when {
            busy && item == null -> tr(R.string.update_checking)
            busy -> tr(R.string.update_download)
            item == null -> tr(R.string.update_check)
            ready -> tr(R.string.update_install)
            else -> tr(R.string.update_get,item.version,(item.size+999999)/1000000)
        })
    }
}
