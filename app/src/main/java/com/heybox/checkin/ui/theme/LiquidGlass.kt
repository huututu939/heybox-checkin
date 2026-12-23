package com.heybox.checkin.ui.theme

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/**
 * 液态玻璃的光学参数。
 *
 * 取值照 iOS 27 与 FlClash 的实测（事实性参数，非代码）：他们是把一整条光学管线
 * 写进一个 shader 里——折射 → 饱和度/亮度 → 两端压暗 → 上色 → 高光 → 暗线。
 * 只搬折射那一条，剩下的都会缺，玻璃就会「雾白、发灰、像塑料」。
 */
@Immutable
data class LiquidGlassSpec(
    /** 折射位移（dp）。负值是凸起透镜，正值是凹陷。 */
    val refraction: Float,
    /** 凸起带宽（dp）：从边缘往里多少 dp 达到最强折射。 */
    val bevel: Float,
    /** 色散（dp）：沿法线把 R/B 分开多远。 */
    val dispersion: Float = 0f,
    /** 直通上色（含透明度）：玻璃自带的色，压在内容之上。 */
    val tint: Color = Color.Transparent,
    /** 饱和度。玻璃会把自己看到的东西调亮、调艳，这一项是关键。 */
    val saturation: Float = 1f,
    /** 亮度。 */
    val brightness: Float = 1f,
    /** 顶/底高光强度，0 表示不要高光。 */
    val rim: Float = 0f,
    /** 高光向内衰减的宽度（dp）。 */
    val rimWidth: Float = 1.2f,
    /** 高光的尾巴（dp）：再往里渐渐消失。 */
    val rimTail: Float = 0f,
    /** 高光按「叠加光」而不是「屏白」的份额，0..1。 */
    val rimAdded: Float = 0f,
    /** 高光按 |normal.y| 的幂次衰减：底栏 2（宽），控件 16（窄）。 */
    val rimPower: Float = 2f,
    /** 深色背景上 tint 自动加厚的强度，0 表示不启用。 */
    val contrast: Float = 0f,
    /** 最外一圈压暗的强度；0 表示不要暗线。 */
    val hairline: Float = 0f,
    /** 侧边的暗线强度：iOS 的透镜两侧比上下更暗。 */
    val hairlineSide: Float = 0f,
    /** 透镜左右两端的压暗，让圆头像被掰弯的一截。 */
    val endShade: Float = 0f,
    /** 模糊（dp）。玻璃是「磨」不是「糊成一片」，别开大。 */
    val blur: Float = 2.5f,
    /**
     * 宽模糊（haze）的混合比例，0~1。
     *
     * 上游的胶囊是「清晰 + 宽模糊」两份采样按比例混：清晰的那份保住内容的形状，
     * 宽模糊的那份把背景抹匀。只做宽模糊就成了磨砂片，没有玻璃的通透。
     */
    val haze: Float = 0f,
    /** 宽模糊的半径（dp）。 */
    val hazeBlur: Dp = 0.dp,
)

/**
 * 三个常用预设，参数与上游同名样式对齐。
 *
 * 想调观感先从这里改，别去 shader 里改系数——系数是物理量，预设才是设计量。
 */
object LiquidGlassSpecs {
    /** 透镜：底栏选中块。透明、清晰、边缘掰弯、两端压暗、色散最强。 */
    val Lens = LiquidGlassSpec(
        refraction = -4.3f,
        bevel = 5.5f,
        dispersion = 6.5f,
        tint = Color.Transparent,
        saturation = 1f,
        brightness = 1f,
        rim = 0.6f,
        rimWidth = 1.1f,
        rimTail = 4.5f,
        hairline = 0.42f,
        hairlineSide = 0.42f,
        endShade = 0.045f,
        blur = 0f,
    )

    /** 胶囊：底栏本体。偏白、强饱和、无高光，只留一圈暗线。 */
    val Pill = LiquidGlassSpec(
        // 上游的胶囊是凹陷厚玻璃（refraction 正值），不是凸起透镜：
        // 边缘往里拉，把最外一圈的内容挤着映出来，栏体像一块有厚度的玻璃
        refraction = 60f,
        bevel = 20f,
        dispersion = 0f,
        tint = Color(0xA8F4F4F4),
        saturation = 1.2f,
        brightness = 1f,
        contrast = 0.22f,
        rim = 0f,
        hairline = 0.35f,
        hairlineSide = 0.35f,
        // 上游的胶囊是 blur 0 + haze 0.72：28% 清晰 + 72% 宽模糊。
        // 他们的底栏后面是均匀的列表，所以干净；咱们后面是白卡片和卡片间隙，
        // 清晰的那份会把卡片文字露出来（看着脏），所以改成先糊 5dp 再混一点宽模糊。
        //
        // 模糊半径 8 → 5：底栏是常驻控件，这层模糊每帧都要铺满整条栏。
        blur = 5f,
        haze = 0.4f,
        hazeBlur = 12.dp,
    )

    /** 弹窗：比常规玻璃厚得多。读文字优先，模糊给足。 */
    val Alert = LiquidGlassSpec(
        refraction = 60f,
        bevel = 20f,
        dispersion = 0f,
        // 模糊 8 → 4：弹窗是全 App 最大的一块玻璃（能占掉半屏），
        // 模糊半径减一半，直通色补一点，文字照样压得住。
        tint = Color(0xE0F9F9F9),
        saturation = 1.35f,
        brightness = 1.1f,
        rimPower = 16f,
        contrast = 0.15f,
        rim = 0f,
        hairline = 0.2f,
        hairlineSide = 0.2f,
        blur = 4f,
    )

    /** 常规玻璃：弹窗、面板。偏白、有饱和度、细暗线加一点顶高光。 */
    val Regular = LiquidGlassSpec(
        refraction = 60f,
        bevel = 20f,
        dispersion = 0f,
        tint = Color(0x8AFDFDFD),
        saturation = 1.35f,
        brightness = 1f,
        rim = 0.28f,
        rimPower = 16f,
        contrast = 0.18f,
        rimWidth = 1.2f,
        rimTail = 4.5f,
        rimAdded = 0.38f,
        hairline = 0.25f,
        hairlineSide = 0.75f,
        blur = 2.5f,
    )
}

/**
 * 降级档：形状不变，光学链路砍一半。
 *
 * 砍掉的是最贵的两处：宽模糊（haze，每像素多 4 次取样）和色散（再 2 次）。
 * 模糊半径收一半——模糊一少，背后的内容就透得更明显，
 * 所以直通色要补实一点（+0.28），不然底栏下面的字会清清楚楚地露出来。
 */
fun LiquidGlassSpec.lite(): LiquidGlassSpec = copy(
    dispersion = dispersion * 0.5f,
    haze = 0f,
    hazeBlur = 0.dp,
    blur = (blur * 0.5f).coerceAtLeast(0f),
    tint = if (tint.alpha > 0f) tint.copy(alpha = (tint.alpha + 0.28f).coerceAtMost(1f)) else tint,
)

/**
 * 液态玻璃 shader（AGSL）。
 *
 * 顺序就是光学顺序，别随意调换：
 * 1. 距边缘的距离场 → 凸起 profile → 折射取样；
 * 2. 色散：沿法线镜像分 R/B，靠内全量、10dp 外收掉，上下边比侧边窄；
 * 3. 饱和度与亮度：玻璃会把看到的东西调艳，缺了这一步就是一块灰雾；
 * 4. 透镜两端压暗：圆头看起来才像被掰弯的一截；
 * 5. 上色：按 tint 的 alpha 压一层；
 * 6. 高光：只出现在上下（法线接近竖直处），加在合成之后；
 * 7. 暗线：最外一圈用「没折射过的背景」压暗，侧边更狠，留有下限不发黑。
 */
private const val LIQUID_GLASS_AGSL = """
uniform shader content;

uniform float2 size;
uniform float radius;
uniform float2 optics;        // 折射位移(px, 负=凸起)、凸起带宽(px)
uniform float3 look;          // 饱和度、亮度、tint 透明度
uniform float4 tint;          // 直通色
uniform float3 edge;          // 暗线强度、色散(px)、两端压暗
uniform float3 light;         // 高光强度、高光宽(px)、高光尾(px)
uniform float rimPower;       // 高光按 |normal.y| 的幂次衰减
uniform float contrast;       // 深色背景上的 tint 加厚强度
uniform float2 rim;           // 叠加份额、侧边暗线强度
uniform float hairlinePx;     // 暗线宽度(px)
uniform float texel;          // 1 个设备像素折合多少 shader 坐标
uniform float hazeAmount;     // 宽模糊的混合比例
uniform float hazeRadius;     // 宽模糊半径(px)

const vec3 kLuma = vec3(0.2126, 0.7152, 0.0722);

float sdRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float2 gradRoundRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    if (q.x >= 0.0 || q.y >= 0.0) {
        return sign(p) * normalize(max(q, 0.0));
    }
    float gx = step(q.y, q.x);
    return sign(p) * float2(gx, 1.0 - gx);
}

// 宽模糊：黄金角螺旋上取样，分布和上游的 Vogel disc 一样。
//
// 点数是 4 不是 8：底栏的玻璃每帧要铺满整条栏，这一层每多一个点就是多一遍全屏取样。
// 我们的背景是近白的中性底，4 个点已经看不出星芒。
half4 wideBlur(float2 coord, float radius) {
    if (radius <= 0.5) return content.eval(coord);
    half4 sum = content.eval(coord);
    float total = 1.0;
    float angle = 2.39996322973;
    vec2 ray = vec2(1.0, 0.0);
    for (int i = 0; i < 4; i++) {
        float t = (float(i) + 0.5) / 4.0;
        sum += content.eval(coord + ray * (radius * sqrt(t)));
        total += 1.0;
        ray = vec2(
            ray.x * cos(angle) - ray.y * sin(angle),
            ray.x * sin(angle) + ray.y * cos(angle)
        );
    }
    return sum / total;
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float halfMinor = min(halfSize.x, halfSize.y);
    float2 centered = coord - halfSize;
    float r = min(radius, halfMinor);

    float inset = -sdRoundRect(centered, halfSize, r);
    if (inset < 0.0) {
        return content.eval(coord);
    }

    // 法线用大一圈的半径算：圆角与直边交接处方向会突变，放大半径过渡就平了
    float2 normal = gradRoundRect(centered, halfSize, min(r * 1.5, halfMinor));

    // ---- 1. 折射
    float bevel = max(min(optics.y, halfMinor * 0.5), 1.0);
    float2 shift;
    if (optics.x < 0.0) {
        // 凸起：边缘 0 → bevel 处最强 → 中心回落
        float profile = smoothstep(0.0, bevel, inset) * (1.0 - smoothstep(bevel, halfMinor, inset));
        shift = normal * (-optics.x) * profile;
    } else {
        // 凹陷：边缘最深，向内衰减
        float rise = 1.0 - clamp(inset / bevel, 0.0, 1.0);
        shift = -normal * min(optics.x, halfMinor) * (1.0 - sqrt(1.0 - rise * rise));
    }

    half4 base = content.eval(coord + shift);

    // 宽模糊（haze）：和清晰的那份按比例混，玻璃才有「透」而不只是「磨」
    if (hazeAmount > 0.001 && hazeRadius > 0.5) {
        base = mix(base, wideBlur(coord + shift, hazeRadius), hazeAmount);
    }

    // ---- 2. 色散：沿法线镜像分 R/B，靠内全量、10px 外收掉，上下边比侧边窄
    if (edge.y > 0.0 && inset < 10.0) {
        float narrow = 0.6 + 0.4 * abs(normal.y) * max(1.0 - inset / 7.0, 0.0);
        float2 part = normal.yx * 0.5 * edge.y * narrow
            * (1.0 - smoothstep(7.0, 10.0, inset));
        half4 red = content.eval(coord + shift + part);
        half4 blue = content.eval(coord + shift - part);
        base = half4(red.r, base.g, blue.b, base.a);
    }

    // ---- 3. 饱和度与亮度：去预乘再算，玻璃看到的东西是被调艳的
    float alpha = base.a;
    vec3 color = base.rgb / max(alpha, 1e-4);
    color = mix(vec3(dot(color, kLuma)), color, look.x) * look.y;

    // ---- 4. 透镜两端压暗
    color *= 1.0 - edge.z * abs(normal.x) * exp(-inset / 3.0);

    // ---- 5. 上色：深色背景上 tint 自动加厚，保证文字压得住
    float tintAlpha = look.z;
    if (contrast > 0.001 && look.z > 0.001) {
        half4 bg = content.eval(coord);
        float bgLuma = dot(bg.rgb / max(bg.a, 1e-4), kLuma);
        tintAlpha *= 1.0 + contrast * (1.0 - smoothstep(0.15, 0.75, bgLuma));
    }
    float cover = clamp(tintAlpha, 0.0, 1.0);
    float coverage = alpha * (1.0 - cover) + cover;
    vec3 glass = color * alpha * (1.0 - cover) + tint.rgb * cover;

    // ---- 6. 高光：只在上下（法线接近竖直）出现，加在合成之后
    if (light.x > 0.0) {
        float facing = pow(clamp(abs(normal.y), 0.0, 1.0), max(rimPower, 0.001));
        float band = clamp(1.0 - max(inset - hairlinePx, 0.0) / max(light.y, 1e-3), 0.0, 1.0);
        float tail = light.z > 0.0
            ? clamp(1.0 - max(inset - hairlinePx, 0.0) / light.z, 0.0, 1.0)
            : band;
        float shine = min(light.x * facing * tail, 1.0);
        glass += (vec3(coverage) - (1.0 - rim.x) * glass) * shine;
    }

    // ---- 7. 暗线：画在「没折射过的背景」上，侧边更狠，留有下限
    if (edge.x > 0.0 || rim.y > 0.0) {
        float line = clamp((hairlinePx - inset) / max(texel, 1e-4) + 0.5, 0.0, 1.0);
        if (line > 0.0) {
            half4 under = content.eval(coord);
            float ua = under.a;
            vec3 dark = max(under.rgb - 0.298 * ua, 0.22 * under.rgb);
            float side = abs(normal.x);
            float darken = mix(edge.x, rim.y, side * side * side);
            glass = mix(glass, mix(under.rgb, dark, darken), line);
            coverage = mix(coverage, ua, line);
        }
    }

    return half4(min(glass, vec3(coverage)), coverage);
}
"""

/**
 * 把自写 shader 挂到 backdrop 的效果链上。
 *
 * 模糊也在这里挂——之前放在 Modifier 里，内联用这个函数的调用点（底栏）就漏了模糊，
 * 背后的卡片间隙会原样透出来，看着像一条脏带子。
 */
fun BackdropEffectScope.liquidGlass(spec: LiquidGlassSpec, radiusPx: Float) {
    if (spec.blur > 0f) blur(spec.blur.dp.toPx())
    val width = size.width
    val height = size.height
    // 设备像素折合多少 shader 坐标：暗线宽度按 0.67dp 算，得换算成这里的单位
    val texel = 1f / density
    runtimeShaderEffect(
        key = "HeyboxLiquidGlass",
        shaderString = LIQUID_GLASS_AGSL,
        uniformShaderName = "content",
    ) {
        setFloatUniform("size", width, height)
        setFloatUniform("radius", radiusPx)
        setFloatUniform("optics", spec.refraction.dp.toPx(), spec.bevel.dp.toPx())
        setFloatUniform(
            "look",
            spec.saturation,
            spec.brightness,
            spec.tint.alpha,
        )
        setFloatUniform("tint", spec.tint.red, spec.tint.green, spec.tint.blue, spec.tint.alpha)
        setFloatUniform(
            "edge",
            spec.hairline,
            spec.dispersion.dp.toPx(),
            spec.endShade,
        )
        setFloatUniform("light", spec.rim, spec.rimWidth.dp.toPx(), spec.rimTail.dp.toPx())
        setFloatUniform("rimPower", spec.rimPower)
        setFloatUniform("contrast", spec.contrast)
        setFloatUniform("rim", spec.rimAdded, spec.hairlineSide)
        setFloatUniform("hairlinePx", 0.67f.dp.toPx())
        setFloatUniform("texel", texel)
        setFloatUniform("hazeAmount", spec.haze)
        setFloatUniform("hazeRadius", spec.hazeBlur.toPx())
    }
}

/**
 * 无 RuntimeShader 的静态仿玻璃：顶高光 + 底部内阴影 + 左右压暗。
 *
 * API 31/32 只剩 RenderEffect 模糊，AGSL 的折射、暗线和高光全都不生效；
 * 这里用纯渐变把「玻璃的厚度」补回来，保证低版本不是一块透明塑料。
 * [fill] 是可选底色（如 `Modifier.liquidGlass` 的 veil、弹窗的 glassTint）。
 */
@Composable
internal fun Modifier.staticGlassFallback(
    shape: Shape,
    spec: LiquidGlassSpec,
    fill: Color? = null,
): Modifier {
    val palette = Glass.palette
    val topAlpha = (if (palette.isDark) 0.10f else 0.22f) * (0.65f + spec.rim.coerceIn(0f, 1f))
    val bottomAlpha = if (palette.isDark) 0.18f else 0.08f
    val sideAlpha = if (palette.isDark) 0.08f else 0.04f
    return this
        .clip(shape)
        .drawWithContent {
            if (fill != null && fill.alpha > 0f) drawRect(fill)
            // 顶部高光：从顶边向内淡出
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = topAlpha),
                    0.55f to Color.Transparent,
                ),
            )
            // 底部内阴影
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.62f to Color.Transparent,
                    1f to Color.Black.copy(alpha = bottomAlpha),
                ),
            )
            // 左右边缘压暗
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = sideAlpha),
                    0.10f to Color.Transparent,
                    0.90f to Color.Transparent,
                    1f to Color.Black.copy(alpha = sideAlpha),
                ),
            )
            drawContent()
        }
}

/**
 * 按当前明暗取玻璃参数：tint 跟 palette 走，深色主题再把高光和暗线收一档。
 *
 * 深色主题的物理量和亮色完全不同：白底上的高光、暗线直接搬到黑底会过曝或发脏，
 * 所以这里按同一套预设做一次缩放，具体数值在 GlassLab 里做亮/暗对比后微调。
 */
@Composable
fun LiquidGlassSpec.withTheme(): LiquidGlassSpec {
    val palette = Glass.palette
    val tinted = if (tint == Color.Transparent) {
        this
    } else {
        copy(tint = palette.glassTint.copy(alpha = tint.alpha))
    }
    if (!palette.isDark) return tinted
    return tinted.copy(
        rim = rim * 0.65f,
        rimAdded = rimAdded * 0.7f,
        hairline = hairline * 0.55f,
        hairlineSide = hairlineSide * 0.55f,
        endShade = endShade * 0.7f,
        dispersion = dispersion * 0.85f,
    )
}

/**
 * 一块液态玻璃：模糊 + 上面那套光学。
 *
 * @param radius 圆角（px 换算用 dp）：跟 shape 保持一致，不影响裁剪，只影响光学
 */
@Composable
fun Modifier.liquidGlass(
    spec: LiquidGlassSpec,
    shape: Shape = RoundedCornerShape(24.dp),
    radius: Dp = 24.dp,
): Modifier {
    val backdrop = LocalBackdrop.current
    if (backdrop == null) return this
    // 机器扛不住的时候自动换便宜的玻璃（见 [ProvideGlassQuality]）
    val quality = LocalGlassQuality.current
    val themed = (if (quality == GlassQuality.Lite) spec.lite() else spec).withTheme()
    val layer = drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            liquidGlass(themed, radius.toPx())
        },
        // 暗线和高光都在 shader 里做，不要 kyant 那圈亮描边
        highlight = { Highlight(alpha = 0f) },
        shadow = { Shadow(alpha = 0f) },
    )
    // Android 13 以下没有 RuntimeShader：折射、色散、rim 全都做不了，
    // 但玻璃的「面」不能没有——不然底栏在 Android 12 上会变成页面上的一个洞。
    // 用静态高光/内阴影 + 半透明表面兜住，并保留一点描边。
    val legacy = if (com.kyant.backdrop.isRuntimeShaderSupported()) {
        Modifier
    } else {
        val boost = if (com.kyant.backdrop.isRenderEffectSupported()) 0f else 0.12f
        val veil = if (themed.tint.alpha > 0f) {
            themed.tint.copy(alpha = (themed.tint.alpha + boost).coerceAtMost(1f))
        } else {
            Ink.surface.copy(alpha = 0.28f + boost)
        }
        val borderColor = if (Glass.palette.isDark) {
            Color.White.copy(alpha = 0.14f)
        } else {
            Ink.line
        }
        Modifier
            .staticGlassFallback(shape, themed, fill = veil)
            .border(1.dp, borderColor, shape)
    }
    return this.then(layer).then(legacy)
}