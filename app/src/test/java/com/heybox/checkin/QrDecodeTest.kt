package com.heybox.checkin

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.heybox.checkin.data.QrDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecodeTest {

    private fun qrLuminance(text: String, size: Int = 280): ByteArray {
        val hints = mapOf<EncodeHintType, Any>(EncodeHintType.CHARACTER_SET to "UTF-8")
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val y = ByteArray(matrix.width * matrix.height) { 255.toByte() }
        for (row in 0 until matrix.height) {
            for (col in 0 until matrix.width) {
                if (matrix.get(col, row)) y[row * matrix.width + col] = 0
            }
        }
        return y
    }

    @Test
    fun `相机亮度源能解出迁移二维码`() {
        val text = "heybox-migrate://v1?host=192.168.1.23&port=51234&token=abcdef1234567890&key=0123456789abcdefghijklmnopqrstuvwxyzABCDEFG"
        val y = qrLuminance(text)

        assertEquals(text, QrDecoder.decodeLuminance(y, 280, 280, 0))
    }

    @Test
    fun `旋转九十度后也能解出`() {
        val text = "heybox-migrate://v1?host=10.0.0.5&port=40000&token=fedcba0987654321&key=0123456789abcdefghijklmnopqrstuvwxyzABCDEFG"
        val size = 280
        val original = qrLuminance(text, size)
        val rotated = ByteArray(size * size)
        for (row in 0 until size) {
            for (col in 0 until size) {
                val newRow = col
                val newCol = size - 1 - row
                rotated[newRow * size + newCol] = original[row * size + col]
            }
        }

        assertEquals(text, QrDecoder.decodeLuminance(rotated, size, size, 90))
    }

    @Test
    fun `不是二维码的画面返回空`() {
        assertNull(QrDecoder.decodeLuminance(ByteArray(280 * 280) { 255.toByte() }, 280, 280, 0))
        assertNull(QrDecoder.decodeLuminance(ByteArray(10), 280, 280, 0))
        assertNull(QrDecoder.decodeLuminance(ByteArray(0), 0, 0, 0))
    }
}
