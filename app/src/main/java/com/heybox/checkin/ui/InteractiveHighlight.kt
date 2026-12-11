package com.heybox.checkin.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.isRuntimeShaderSupported

/**
 * 跟手高光：按住玻璃时，洒一团跟着手指走的柔光。
 *
 * 用 AGSL 画，衰减是 smoothstep 而不是线性渐变，边缘收得更紧，
 * 才有「光斑贴在玻璃面上」的感觉，而不是糊一层白雾。
 * 思路照搬上游 AndroidLiquidGlass 的 `InteractiveHighlight`。
 */
private val highlightShader: RuntimeShader? = if (isRuntimeShaderSupported()) {
    RuntimeShader(
        """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.5, dist);
    return color * intensity;
}"""
    )
} else {
    null
}

/**
 * 挂到玻璃面上。progress 是按压力度（0~1），touch 是手指位置。
 *
 * 高光画在玻璃之下、内容之上：光贴在玻璃面，图标和文字仍然压在最上层。
 */
internal fun Modifier.interactiveHighlight(
    progress: () -> Float,
    touch: () -> Offset,
): Modifier = drawWithContent {
    val p = progress()
    val pos = touch()
    if (p > 0.01f && pos.isSpecified) {
        val shader = highlightShader
        if (shader != null) {
            drawRect(Color.White.copy(alpha = 0.08f * p), blendMode = BlendMode.Plus)
            shader.apply {
                setFloatUniform("size", size.width, size.height)
                setColorUniform("color", Color.White.copy(alpha = 0.15f * p))
                setFloatUniform("radius", size.minDimension * 1.5f)
                setFloatUniform("position", pos.x, pos.y)
            }
            drawRect(ShaderBrush(shader.asComposeShader()), blendMode = BlendMode.Plus)
        } else {
            // 没有 AGSL 的老机器（Android 13 以下）退回径向渐变：
            // 至少还跟着手指走，比糊一层死白强
            val glow = size.minDimension * 1.5f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.12f * p), Color.Transparent),
                    center = pos,
                    radius = glow,
                ),
                radius = glow,
                center = pos,
                blendMode = BlendMode.Plus,
            )
        }
    }
    drawContent()
}
