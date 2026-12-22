package com.voidlysmart

import android.content.*
import android.database.MatrixCursor
import android.net.Uri
import android.os.*
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import java.io.FileNotFoundException
import kotlin.io.encoding.Base64
import java.util.UUID

internal object ProfileLink {
    private const val prefix = "voidly://profile/v1#"
    private val codec = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
    fun encode(config: String) = prefix + codec.encode(config.toByteArray())
    fun decode(text: String): String {
        val input = text.trim()
        if (!input.startsWith(prefix)) return text
        require(input.length <= 180000)
        val raw = codec.decode(input.removePrefix(prefix)).decodeToString(throwOnInvalidSequence = true)
        return Profile.batch(raw).single().render()
    }
}

// Only the encrypted row lives between opening the chooser and a recipient reading it.
internal object ConfGrant {
    private data class Grant(val uri: Uri, val row: Server, val expires: Long, val size: Long)
    @Volatile private var current: Grant? = null
    fun create(row: Server, now: Long, size: Long): Uri {
        val uri = Uri.parse("content://${BuildConfig.APPLICATION_ID}.share/" + UUID.randomUUID() + "/Voidly.conf")
        current = Grant(uri, row, now + 120000, size)
        return uri
    }
    private fun valid(uri: Uri, now: Long) = current?.takeIf { it.uri == uri && now < it.expires }
    fun find(uri: Uri, now: Long) = valid(uri, now)?.row
    fun size(uri: Uri, now: Long) = valid(uri, now)?.size
}

class ConfProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val columns = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns.toTypedArray()).apply {
            ConfGrant.size(uri, SystemClock.elapsedRealtime())?.let { length ->
                addRow(columns.map { when (it) {
                    OpenableColumns.DISPLAY_NAME -> "Voidly.conf"
                    OpenableColumns.SIZE -> length
                    else -> null
                } })
            }
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val row = ConfGrant.find(uri, SystemClock.elapsedRealtime()) ?: throw FileNotFoundException()
        val app = requireNotNull(context).applicationContext as SmartApp
        return openPipeHelper(uri, getType(uri), null, row) { fd, _, _, _, server ->
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(fd).use {
                    it.write(app.repository.read(requireNotNull(server)).render().toByteArray())
                }
            }
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = throw UnsupportedOperationException()
}

internal enum class ShareFormat(val action: Int, val warning: Int) {
    Conf(R.string.share_conf, R.string.warn_conf),
    Internal(R.string.copy_link, R.string.warn_link),
    V2ray(R.string.copy_v2ray, R.string.warn_v2ray)
}

internal fun MainActivity.share(row: Server, format: ShareFormat) {
    val activity = this
    ops.run {
        val profile = app.repository.read(row)
        val config = when (format) {
            ShareFormat.Conf -> profile.render()
            ShareFormat.Internal -> ProfileLink.encode(profile.render())
            ShareFormat.V2ray -> profile.v2rayLink(row.label)
        }
        withContext(Dispatchers.Main) {
            check(!activity.isFinishing && !activity.isDestroyed)
            if (format != ShareFormat.Conf) {
                val clip = ClipData.newPlainText("VPN", config)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                R.string.link_copied
            } else {
                val uri = ConfGrant.create(row, SystemClock.elapsedRealtime(), config.toByteArray().size.toLong())
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/octet-stream"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri("Voidly.conf", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, null))
                0
            }
        }
    }
}
