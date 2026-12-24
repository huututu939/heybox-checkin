package com.heybox.checkin.ui

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** 把一段文本画成白底深色的二维码位图；登录页与换机迁移共用。 */
internal fun encodeQr(text: String, size: Int = 560): Bitmap? = runCatching {
    val hints = mapOf<EncodeHintType, Any>(EncodeHintType.CHARACTER_SET to "UTF-8")
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
    val side = matrix.width
    val pixels = IntArray(side * side)
    for (y in 0 until side) {
        val offset = y * side
        for (x in 0 until side) {
            pixels[offset + x] = if (matrix.get(x, y)) 0xFF15181A.toInt() else 0xFFFFFFFF.toInt()
        }
    }
    Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, side, 0, 0, side, side)
    }
}.getOrNull()
