package com.heybox.checkin.ui.theme

import android.app.ActivityManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext

/**
 * 玻璃档位。
 *
 * 液态玻璃是整个 App 最贵的东西：底栏每帧要铺满一整条栏，
 * 弹窗能占掉半屏。机器扛不住的时候不能只是「卡着」，
 * 要自动换一份便宜的玻璃——形状还在，光学链路砍一半。
 */
enum class GlassQuality {
    /** 完整光学管线。 */
    Full,

    /** 降级：砍掉宽模糊与色散，模糊半径收一半，靠更实的直通色补通透感。 */
    Lite,
}

/** 当前档位。 */
val LocalGlassQuality = staticCompositionLocalOf { GlassQuality.Full }

/**
 * 帧率哨兵：掉帧就降档，回稳了再升回去。
 *
 * 判据是「最近一帧的间隔」：
 * - 连续 20 帧超过 22ms（60fps 的 1.3 倍）→ 降档；
 * - 连续 120 帧低于 13ms → 升回满档。
 *
 * 迟滞是必须的，不然在临界点会来回抖，一抖就重建玻璃效果链。
 * 超过 150ms 的间隔不算「慢」——那是 App 闲着没人画，不是掉帧。
 */
@Composable
internal fun ProvideGlassQuality(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(initialQuality(context)) }
    LaunchedEffect(Unit) {
        var slow = 0
        var fast = 0
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val frameMs = (now - last) / 1_000_000
            last = now
            when {
                frameMs > 22 && frameMs < 150 -> { slow++; fast = 0 }
                frameMs < 13 -> { fast++; slow = 0 }
                else -> slow = 0
            }
            if (slow >= 20 && quality == GlassQuality.Full) {
                quality = GlassQuality.Lite
                slow = 0
            } else if (fast >= 120 && quality == GlassQuality.Lite) {
                quality = GlassQuality.Full
                fast = 0
            }
        }
    }
    CompositionLocalProvider(LocalGlassQuality provides quality, content = content)
}

/**
 * 起始档位。
 *
 * 内存紧张的机器直接降档：这种机子上跑满档只会一路卡。
 * debug 包可以用 `--es glass_quality lite` 强制指定，方便验收两档的观感。
 */
private fun initialQuality(context: Context): GlassQuality {
    val forced = (context as? ComponentActivity)?.intent?.getStringExtra("glass_quality")
    if (forced.equals("lite", ignoreCase = true)) return GlassQuality.Lite
    if (forced.equals("full", ignoreCase = true)) return GlassQuality.Full
    val manager = context.getSystemService(ActivityManager::class.java)
    return if (manager?.isLowRamDevice == true) GlassQuality.Lite else GlassQuality.Full
}
