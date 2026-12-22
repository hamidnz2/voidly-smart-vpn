package com.voidlysmart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.*
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.*
import com.journeyapps.barcodescanner.CaptureActivity

class QrScanner : CaptureActivity()

internal object Qr {
    fun pixels(raw: String, size: Int): IntArray {
        require(raw.toByteArray().size <= 2900)
        val matrix = QRCodeWriter().encode(raw, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
        return IntArray(size * size) { if (matrix[it % size, it / size]) -16777216 else -1 }
    }

    fun decode(pixels: IntArray, w: Int, h: Int): String {
        val source = RGBLuminanceSource(w, h, pixels)
        val image = BinaryBitmap(HybridBinarizer(source))
        val text = try {
            QRCodeReader().decode(image, mapOf(DecodeHintType.TRY_HARDER to true)).text
        } catch (_: ReaderException) {
            // Some generated codes confuse the perspective detector. Try the
            // straight, unrotated image path used for exported QR images.
            QRCodeReader().decode(image, mapOf(DecodeHintType.PURE_BARCODE to true)).text
        }
        return Profile.singleForImport(ProfileLink.decode(text))
    }

    fun fromImage(bytes: ByteArray): String {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        require(opts.outWidth in 1..16000 && opts.outHeight in 1..16000)
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 2048)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        opts.inJustDecodeBounds = false
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts))
        try {
            val w = image.width
            val h = image.height
            val pixels = IntArray(w * h)
            image.getPixels(pixels, 0, w, 0, 0, w, h)
            return decode(pixels, w, h)
        } finally { image.recycle() }
    }
}

@Composable
internal fun ProfileCode(row: Server, activity: MainActivity, close: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, row.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val raw = activity.app.repository.read(row).render()
                Bitmap.createBitmap(Qr.pixels(raw, 900), 900, 900, Bitmap.Config.ARGB_8888)
            }.getOrNull()
        }
        if (value == null) {
            activity.ops.notices.trySend(R.string.qr_error)
            close()
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface {
            bitmap?.let {
                Image(it.asImageBitmap(), stringResource(R.string.show_qr), Modifier.fillMaxWidth().aspectRatio(1f))
            } ?: CircularProgressIndicator()
        }
    }
}
