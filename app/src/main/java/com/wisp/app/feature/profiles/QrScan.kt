package com.wisp.app.feature.profiles

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.content.Context
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Local QR decoding (zxing). Nothing leaves the device and no image is stored. */
object QrDecoder {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    /** Decodes a QR code from a bitmap (gallery image, screenshot). Returns null when none is found. */
    fun decodeBitmap(bitmap: Bitmap): String? {
        return try {
            val scaled = scaleForScan(bitmap)
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val source = RGBLuminanceSource(w, h, pixels)
            MultiFormatReader().apply { setHints(hints) }.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleForScan(bitmap: Bitmap): Bitmap {
        val max = 1600
        if (bitmap.width <= max && bitmap.height <= max) return bitmap
        val ratio = max.toFloat() / maxOf(bitmap.width, bitmap.height)
        val w = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, false)
    }

    /**
     * Decodes a luminance plane straight from the camera analyzer, rotated to upright.
     * `PlanarYUVLuminanceSource` cannot rotate itself, so the byte array is rotated here:
     * 90/270 swap width and height, 180 keeps them.
     */
    fun decodeLuminance(data: ByteArray, width: Int, height: Int, rotationDegrees: Int): String? {
        if (width <= 0 || height <= 0 || data.size < width * height) return null
        return try {
            val rotatedData: ByteArray
            val w: Int
            val h: Int
            when (rotationDegrees) {
                90 -> {
                    w = height
                    h = width
                    rotatedData = ByteArray(w * h)
                    for (y in 0 until height) for (x in 0 until width) {
                        rotatedData[x * w + (height - 1 - y)] = data[y * width + x]
                    }
                }
                180 -> {
                    w = width
                    h = height
                    rotatedData = ByteArray(w * h)
                    for (y in 0 until height) for (x in 0 until width) {
                        rotatedData[(height - 1 - y) * w + (width - 1 - x)] = data[y * width + x]
                    }
                }
                270 -> {
                    w = height
                    h = width
                    rotatedData = ByteArray(w * h)
                    for (y in 0 until height) for (x in 0 until width) {
                        rotatedData[(width - 1 - x) * w + y] = data[y * width + x]
                    }
                }
                else -> {
                    w = width
                    h = height
                    rotatedData = data
                }
            }
            val source = PlanarYUVLuminanceSource(rotatedData, w, h, 0, 0, w, h, false)
            MultiFormatReader().apply { setHints(hints) }.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: Throwable) {
            null
        }
    }

    /** Loads a picked image with a sane upper bound and decodes any QR inside. */
    suspend fun decodeUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        val bitmap = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val raw = input.readBytes()
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                val opts = BitmapFactory.Options()
                var sample = 1
                while (bounds.outWidth / sample > 2000 || bounds.outHeight / sample > 2000) sample *= 2
                opts.inSampleSize = sample
                BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
            }
        }.getOrNull() ?: return@withContext null
        decodeBitmap(bitmap)
    }
}

/**
 * Camera analyzer: decodes one frame at a time off the main thread and reports the first hit.
 * Empty frames are normal and ignored; [onHit] is invoked once.
 */
class QrAnalyzer(
    private val onHit: (String) -> Unit,
    private val onFrame: (() -> Unit)? = null,
) : ImageAnalysis.Analyzer {
    @Volatile
    private var done = false

    override fun analyze(image: ImageProxy) {
        try {
            if (done) return
            val plane = image.planes.firstOrNull() ?: return
            val data = plane.buffer
            val bytes = ByteArray(data.remaining())
            data.get(bytes)
            val rotation = image.imageInfo.rotationDegrees
            val text = QrDecoder.decodeLuminance(bytes, image.width, image.height, rotation)
            if (!text.isNullOrBlank()) {
                done = true
                onHit(text)
            } else {
                onFrame?.invoke()
            }
        } finally {
            image.close()
        }
    }
}
