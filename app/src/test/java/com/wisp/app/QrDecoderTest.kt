package com.wisp.app

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.wisp.app.feature.profiles.QrDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Proves the camera luminance path (the same code the analyzer runs) decodes real QR codes. */
class QrDecoderTest {
    private fun qrBits(text: String, size: Int = 480): Array<BooleanArray> {
        val hints = mapOf(EncodeHintType.MARGIN to 2)
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        return Array(size) { y -> BooleanArray(size) { x -> matrix.get(x, y) } }
    }

    private fun luma(bits: Array<BooleanArray>): ByteArray {
        val h = bits.size
        val w = bits[0].size
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) out[y * w + x] = if (bits[y][x]) 0 else 255.toByte()
        return out
    }

    /** Rotates the bitmap so the QR appears rotated; the decoder must still recover the text. */
    private fun rotateClockwise(bits: Array<BooleanArray>): Array<BooleanArray> {
        val h = bits.size
        val w = bits[0].size
        return Array(w) { y -> BooleanArray(h) { x -> bits[h - 1 - x][y] } }
    }

    @Test
    fun luminanceDecodesUprightQr() {
        val text = "https://sub.example.com/api?token=SECRET"
        val bits = qrBits(text)
        val decoded = QrDecoder.decodeLuminance(luma(bits), bits[0].size, bits.size, 0)
        assertEquals(text, decoded)
    }

    @Test
    fun luminanceDecodesRotatedQr() {
        val text = "vless://11111111-2222-3333-4444-555555555555@example.com:443#node"
        val bits = qrBits(text)
        val rotated = rotateClockwise(bits)
        val decoded = QrDecoder.decodeLuminance(luma(rotated), rotated[0].size, rotated.size, 90)
        assertEquals(text, decoded)
    }

    @Test
    fun emptyFrameReturnsNull() {
        val blank = ByteArray(120 * 120) { 255.toByte() }
        assertNull(QrDecoder.decodeLuminance(blank, 120, 120, 0))
    }
}
