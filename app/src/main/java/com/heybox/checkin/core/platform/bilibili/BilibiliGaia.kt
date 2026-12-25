package com.heybox.checkin.core.platform.bilibili

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.UUID
import kotlin.math.roundToInt

/**
 * 这台设备在 B 站网页眼里的样子。
 *
 * 设备档案（buvid3 对应的服务端记录）是 B 站写接口风控的一部分，
 * 而扫码登录拿到的 buvid3 是没有档案的。补档案时要让 payload 与真实请求身份一致：
 * UA 用登录页 WebView 的 UA，屏幕尺寸用 CSS 像素，语言/时区取本机。
 */
internal data class BilibiliDeviceInfo(
    val screenWidth: Int = 393,
    val screenHeight: Int = 873,
    val language: String = "zh-CN",
    val timeZone: String = "Asia/Shanghai",
) {
    companion object {
        fun from(context: Context): BilibiliDeviceInfo {
            val metrics = context.resources.displayMetrics
            val density = metrics.density.takeIf { it > 0f } ?: 1f
            val width = (metrics.widthPixels / density).roundToInt().coerceAtLeast(320)
            val height = (metrics.heightPixels / density).roundToInt().coerceAtLeast(480)
            val language = runCatching { Locale.getDefault().toLanguageTag() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "zh-CN"
            val zone = runCatching { TimeZone.getDefault().id }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "Asia/Shanghai"
            return BilibiliDeviceInfo(
                screenWidth = width,
                screenHeight = height,
                language = language,
                timeZone = zone,
            )
        }
    }
}

/**
 * B 站网页设备档案上报（`gaia-gateway/ExClimbWuzhi`）的 payload。
 *
 * 字段名来自 B 站网页自己上报的那份公开抓包（bilibili-API-collect #933），
 * 值按本机 WebView 的身份重新生成。这里没有复制 BiliBiliToolPro（GPL-3.0）的模板文件。
 *
 * payload 是一层套一层的混淆 JSON：顶层是字符串字段，`3c43` 是浏览器指纹，
 * `54ef` 里再放一段字符串化的 AB 配置。B 站只要求形状真实，具体值可以按设备生成。
 */
internal object BilibiliGaia {

    fun payload(
        userAgent: String,
        deviceUuid: String,
        device: BilibiliDeviceInfo,
        now: Long = System.currentTimeMillis(),
        random: Random = Random(),
    ): String {
        val width = device.screenWidth
        val height = device.screenHeight
        val inner = JSONObject().apply {
            put("2673", 0)
            put("5766", 24)
            put("6527", 0)
            put("7003", 1)
            put("807e", 1)
            put("b8ce", userAgent)
            put("641c", 0)
            put("07a4", device.language)
            put("1c57", 32)
            put("0bd0", 6)
            put("748e", JSONArray().put(width).put(height))
            put("d61f", JSONArray().put(width).put((height - 48).coerceAtLeast(1)))
            put("fc9d", -480)
            put("6aa9", device.timeZone)
            put("75b8", 1)
            put("3b21", 1)
            put("8a1c", 0)
            put("d52f", "not available")
            put("adca", "Linux armv8l")
            put("80c9", JSONArray())
            put("13ab", canvas(random))
            put("bfe9", canvas(random))
            put("a3c1", JSONArray().put("WebGL").put("experimental-webgl").put("WebGL2"))
            put("6bc5", "Adreno (TM) 730")
            put("ed31", 0)
            put("72bd", 0)
            put("097b", 0)
            put("52cd", JSONArray().put(10).put(0).put(0))
            put("a658", JSONArray().put("Roboto").put("Noto Sans CJK SC").put("sans-serif"))
            put("d02f", "%.17f".format(Locale.US, random.nextDouble()))
        }
        val ab = JSONObject().apply {
            put("b_ut", 7)
            put("home_version", "V8")
            put("in_new_ab", true)
            put("ab_version", JSONObject().apply {
                put("for_ai_home_version", "1")
                put("rcmd_timeout_config", "1")
            })
            put("ab_split_num", JSONObject().apply {
                put("for_ai_home_version", 1)
            })
            put("uniq_page_id", UUID.randomUUID().toString())
            put("is_modern", true)
        }
        return JSONObject().apply {
            put("3064", 1)
            put("5062", now.toString())
            put("03bf", "https%3A%2F%2Fwww.bilibili.com%2F")
            put("39c8", "333.1007.fp.risk")
            put("34f1", "")
            put("d402", "")
            put("654a", "")
            put("6e7c", "${width}x$height")
            put("3c43", inner)
            put("54ef", ab.toString())
            put("8b94", "")
            put("df35", deviceUuid)
            put("07a4", device.language)
            put("5f45", JSONObject.NULL)
            put("db46", 0)
        }.toString()
    }

    private fun canvas(random: Random): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }
}
