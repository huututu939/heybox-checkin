package com.heybox.checkin.data

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.ChecksumException
import com.google.zxing.DecodeHintType
import com.google.zxing.FormatException
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/** 相机 Y 平面 → ZXing 解码；纯 JVM，便于单测。 */
internal object QrDecoder {

    fun decodeLuminance(
        data: ByteArray,
        width: Int,
        height: Int,
        rotationDegrees: Int = 0,
    ): String? {
        if (width <= 0 || height <= 0 || data.size < width * height) return null
        val rotated = rotate(data, width, height, rotationDegrees)
        val source = PlanarYUVLuminanceSource(
            rotated.first,
            rotated.second,
            rotated.third,
            0,
            0,
            rotated.second,
            rotated.third,
            false,
        )
        val reader = MultiFormatReader()
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
        )
        return try {
            reader.setHints(hints)
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source)))?.text
        } catch (e: NotFoundException) {
            null
        } catch (e: FormatException) {
            null
        } catch (e: ChecksumException) {
            null
        } finally {
            reader.reset()
        }
    }

    /** 按逆时针角度旋转 Y 平面，返回 (数据, 宽, 高)。ZXing 的 PlanarYUVLuminanceSource 不支持旋转。 */
    private fun rotate(data: ByteArray, width: Int, height: Int, degrees: Int): Triple<ByteArray, Int, Int> {
        return when (((degrees % 360) + 360) % 360) {
            90 -> {
                val out = ByteArray(width * height)
                for (y in 0 until height) {
                    for (x in 0 until width) {
                        val nx = y
                        val ny = width - 1 - x
                        out[ny * height + nx] = data[y * width + x]
                    }
                }
                Triple(out, height, width)
            }
            180 -> {
                val out = ByteArray(width * height)
                for (y in 0 until height) {
                    for (x in 0 until width) {
                        out[(height - 1 - y) * width + (width - 1 - x)] = data[y * width + x]
                    }
                }
                Triple(out, width, height)
            }
            270 -> {
                val out = ByteArray(width * height)
                for (y in 0 until height) {
                    for (x in 0 until width) {
                        val nx = height - 1 - y
                        val ny = x
                        out[ny * height + nx] = data[y * width + x]
                    }
                }
                Triple(out, height, width)
            }
            else -> Triple(data, width, height)
        }
    }
}
