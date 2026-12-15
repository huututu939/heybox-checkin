package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.Glass
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.LocalBackdrop
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.ui.theme.liquidGlass
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop

/**
 * 玻璃实验室（只在 debug 包里能进）。
 *
 * 同一张有结构的背景上并排摆几个样本，直观对比：
 * ① 现状（kyant 自带 lens）
 * ② 透镜预设（底栏选中块那种：透明、边缘掰弯、整圈色散）
 * ③ 胶囊预设（底栏本体那种：偏白、强饱和、一圈暗线）
 * ④ 常规玻璃预设（弹窗那种）
 * ⑤ 实色卡片（玻璃收敛之后的样子）
 */
@Composable
fun GlassLabScreen() {
    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
            LabPattern()
        }
        CompositionLocalProvider(LocalBackdrop provides backdrop) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                Text(
                    "玻璃实验室",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Ink.ink,
                )
                Text(
                    "一条完整的光学管线：折射 → 饱和度 → 上色 → 高光 → 暗线",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                )

                Sample(
                    title = "① 内容卡（实色）",
                    note = "卡片不再用玻璃：实色表面 + 1dp 细描边",
                ) {
                    Modifier.glass(shape = RoundedCornerShape(28.dp))
                }

                Sample(
                    title = "② 透镜 Lens",
                    note = "底栏选中块：透明、折射 −4.3 / bevel 5.5、整圈色散 6.5、两端压暗",
                ) {
                    Modifier.liquidGlass(
                        spec = LiquidGlassSpecs.Lens,
                        shape = RoundedCornerShape(28.dp),
                        radius = 28.dp,
                    )
                }

                Sample(
                    title = "③ 胶囊 Pill",
                    note = "底栏本体：白色 57%、饱和度 2.1、暗线 0.35、凹陷 bevel",
                ) {
                    Modifier.liquidGlass(
                        spec = LiquidGlassSpecs.Pill.copy(tint = Glass.palette.glassTint),
                        shape = RoundedCornerShape(28.dp),
                        radius = 28.dp,
                    )
                }

                Sample(
                    title = "④ 常规 Regular",
                    note = "弹窗：白色 54%、饱和度 2.08、细暗线 + 顶高光",
                ) {
                    Modifier.liquidGlass(
                        spec = LiquidGlassSpecs.Regular.copy(tint = Glass.palette.glassTint),
                        shape = RoundedCornerShape(28.dp),
                        radius = 28.dp,
                    )
                }

                Sample(
                    title = "⑤ 弹窗 Alert",
                    note = "厚玻璃：模糊 8、白色 84%，读文字优先",
                ) {
                    Modifier.liquidGlass(
                        spec = LiquidGlassSpecs.Alert,
                        shape = RoundedCornerShape(28.dp),
                        radius = 28.dp,
                    )
                }
            }
        }
    }
}

/** 一个样本：上面是玻璃块，下面写清楚这一块是什么。 */
@Composable
private fun Sample(
    title: String,
    note: String,
    glassModifier: @Composable () -> Modifier,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = glassModifier()
                .fillMaxWidth()
                .height(120.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "盒签",
                style = MaterialTheme.typography.titleLarge,
                color = Ink.ink,
            )
        }
        Text(title, style = MaterialTheme.typography.titleMedium, color = Ink.ink)
        Text(note, style = MaterialTheme.typography.bodySmall, color = Ink.muted)
    }
}

/** 有结构的背景板：条纹、圆点、色块——玻璃得有东西可弯。 */
@Composable
private fun LabPattern() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color(0xFFEDE7DC))
        // 细条纹：折射时最容易看出弯
        val step = 22.dp.toPx()
        var x = -size.height
        while (x < size.width + size.height) {
            drawLine(
                color = Color(0xFF2A2F36),
                start = Offset(x, 0f),
                end = Offset(x + size.height, size.height),
                strokeWidth = 6.dp.toPx(),
            )
            x += step
        }
        // 每 18% 高度放一个形状，保证每个样本后面都有东西可折射
        val colors = listOf(
            Color(0xFFE2574C),
            Color(0xFF2F7D57),
            Color(0xFF3A6FD8),
            Color(0xFFF2B705),
            Color(0xFF7B4BC9),
        )
        var i = 0
        while (i < 6) {
            val cy = size.height * (0.08f + 0.17f * i)
            val cx = size.width * (0.18f + 0.12f * (i % 3))
            if (i % 2 == 0) {
                drawCircle(colors[i % colors.size], radius = 44.dp.toPx(), center = Offset(cx, cy))
            } else {
                drawRect(
                    color = colors[i % colors.size],
                    topLeft = Offset(cx, cy - 24.dp.toPx()),
                    size = Size(size.width * 0.26f, 48.dp.toPx()),
                )
            }
            i++
        }
    }
}
