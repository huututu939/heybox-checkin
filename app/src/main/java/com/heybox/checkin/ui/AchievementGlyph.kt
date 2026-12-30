package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import com.heybox.checkin.data.AchievementGlyph

/**
 * 成就勋章里的手绘线稿。
 *
 * 图形全部按 32×32 的 viewBox 写死；绘制时等比缩放到目标尺寸。
 * 线宽用 dp 固定，避免大卡和小卡上的图形一个细一个粗。
 */
@Composable
internal fun AchievementGlyphIcon(
    glyph: AchievementGlyph,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val path = remember(glyph) { pathFor(glyph) }
    Canvas(modifier) {
        val scale = minOf(size.width, size.height) / 32f
        withTransform({
            scale(scale, scale, pivot = androidx.compose.ui.geometry.Offset.Zero)
        }) {
            drawPath(
                path = path,
                color = color,
                style = Stroke(
                    width = 1.65.dp.toPx() / scale,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
    }
}

private fun pathFor(glyph: AchievementGlyph): Path = PathParser()
    .parsePathString(
        when (glyph) {
            AchievementGlyph.SEED, AchievementGlyph.SPROUT ->
                "M16 27V14 M16 17c-5.6 0-8.5-3.1-8.5-7.4C12.3 9.6 16 12.4 16 17Z M16 21c5.6 0 8.5-3.1 8.5-7.4C19.7 13.6 16 16.4 16 21Z"
            AchievementGlyph.CALENDAR, AchievementGlyph.CALENDAR_CHECK, AchievementGlyph.CALENDAR_STAR ->
                "M5.5 8h21v18h-21z M10 5v5 M22 5v5 M5.5 13h21 M11 18h2 M16 18h2 M21 18h.01 M11 22h2 M16 22h2"
            AchievementGlyph.MOUNTAIN ->
                "M4 26 12.5 10l5 9.5L20 15l8 11H4Z M10 18h3 M18 19h2"
            AchievementGlyph.CROWN ->
                "M5 24h22 M6 24 4.5 9l7 6L16 5l4.5 10 7-6L26 24 M8 20h16"
            AchievementGlyph.FLAME ->
                "M16 28c5.2 0 8.6-3.4 8.6-7.8 0-3.3-1.9-5.9-4.9-8.6-.7 2.1-1.9 3.5-3.6 4.4.2-4.3-2-7.4-4.4-9.4.1 4.7-4.3 6.3-4.3 12.3C7.4 24.1 10.7 28 16 28Z M16 25c-2.2 0-3.6-1.5-3.6-3.4 0-1.4.8-2.5 2.1-3.6.3 1 .8 1.6 1.6 2 .1-1.9.9-3.2 2-4.1.1 2.1 1.9 2.8 1.9 5.3 0 2.1-1.5 3.8-4 3.8Z"
            AchievementGlyph.BOLT -> "M18 3 7 18h7l-1 11 12-16h-7l0-10Z"
            AchievementGlyph.LOOP -> "M16 6a10 10 0 1 1-8.1 4.1 M16 11v5l3.5 2 M6.5 5.5 8 10l4.4-.6"
            AchievementGlyph.MEDAL ->
                "M11 13 8 4h6l2 6 M21 13l3-9h-6l-2 6 M16 11.5a7.5 7.5 0 1 1 0 15 7.5 7.5 0 1 1 0-15Z M16 16l1.1 2.3 2.5.3-1.8 1.7.5 2.5-2.3-1.2-2.3 1.2.5-2.5-1.8-1.7 2.5-.3L16 16Z"
            AchievementGlyph.CHECK_RING -> "M16 5a11 11 0 1 1 0 22 11 11 0 1 1 0-22Z M10.5 16l3.7 3.7 7.4-8"
            AchievementGlyph.STAMP ->
                "M11 6h10a5 5 0 1 0-10 0v6a5 5 0 0 0-4 4.9V22h18v-5.1a5 5 0 0 0-4-4.9V6 M10 21 21 10 M10 13.5v3 M18.5 15h3"
            AchievementGlyph.SHIELD ->
                "M16 3.5 26 7v7.5c0 6.7-4.2 11.4-10 14-5.8-2.6-10-7.3-10-14V7l10-3.5Z M11 15.5l3.4 3.4 6.6-7"
            AchievementGlyph.FULL_MOON ->
                "M16 5.5a10.5 10.5 0 1 1 0 21 10.5 10.5 0 1 1 0-21Z M16 9.5a6.5 6.5 0 1 1 0 13"
            AchievementGlyph.PILLAR ->
                "M7 27h18 M9 27V9h14v18 M6 9h20 M12 9V5h8v4 M12 14h8 M12 19h8 M12 24h8"
            AchievementGlyph.COMPASS ->
                "M16 5a11 11 0 1 1 0 22 11 11 0 1 1 0-22Z M20.5 11.5l-2.7 6.3-6.3 2.7 2.7-6.3 6.3-2.7Z M16 15l1 1"
            AchievementGlyph.GLOBE ->
                "M16 5a11 11 0 1 1 0 22 11 11 0 1 1 0-22Z M5 16h22 M16 5c3 3.3 4.5 7 4.5 11S19 23.7 16 27c-3-3.3-4.5-7-4.5-11S13 8.3 16 5Z"
            AchievementGlyph.MAP ->
                "M4.5 7.5 12 4l8 4 7.5-3.5v20L20 28l-8-4-7.5 3.5v-20Z M12 4v20 M20 8v20"
            AchievementGlyph.FLAG, AchievementGlyph.FLAG_TWO ->
                "M8 28V4 M8 5h15l-2.5 5L23 15H8"
            AchievementGlyph.RINGS ->
                "M11 9.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 1 1 0-13Z M21 9.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 1 1 0-13Z M15.5 10.5c1.5 1.4 2.4 3.3 2.4 5.5s-.9 4.1-2.4 5.5"
            AchievementGlyph.TWO ->
                "M11 8a4 4 0 1 1 0 8 4 4 0 1 1 0-8Z M21 16a4 4 0 1 1 0 8 4 4 0 1 1 0-8Z M5 26c0-3.4 2.7-6 6-6 M15 10c0-2.2 1.8-4 4-4s4 1.8 4 4-1.8 4-4 4"
            AchievementGlyph.GRID ->
                "M4.5 4.5h9v9h-9z M18.5 4.5h9v9h-9z M4.5 18.5h9v9h-9z M18.5 18.5h9v9h-9z"
            AchievementGlyph.GIFT ->
                "M4.5 11h23v16h-23z M3.5 11h25v5h-25z M16 11v16 M16 11c-2.5-4.5-9-4.4-9-1 0 1.5 1.2 2.5 3 2.5 M16 11c2.5-4.5 9-4.4 9-1 0 1.5-1.2 2.5-3 2.5"
            AchievementGlyph.BASKET, AchievementGlyph.BASKET_TWO ->
                "M5 14h22l-2.5 11H7.5L5 14Z M4 10h24 M10 10c0-4 2.2-6 6-6s6 2 6 6 M12 18v3 M20 18v3"
            AchievementGlyph.COINS ->
                "M8 8.5a8 3.5 0 1 1 16 0 8 3.5 0 1 1-16 0Z M8 8.5v7c0 1.9 3.6 3.5 8 3.5s8-1.6 8-3.5v-7 M8 15.5v7c0 1.9 3.6 3.5 8 3.5s8-1.6 8-3.5v-7"
            AchievementGlyph.SPARK ->
                "M16 3v8 M16 21v8 M3 16h8 M21 16h8 M6.8 6.8l5.7 5.7 M19.5 19.5l5.7 5.7 M25.2 6.8l-5.7 5.7 M12.5 19.5l-5.7 5.7 M13 16a3 3 0 1 1 6 0 3 3 0 1 1-6 0Z"
            AchievementGlyph.FIREWORK ->
                "M16 3v6 M16 23v6 M3 16h6 M23 16h6 M6.8 6.8l4.2 4.2 M21 21l4.2 4.2 M25.2 6.8 21 11 M11 21l-4.2 4.2 M12.5 16a3.5 3.5 0 1 1 7 0 3.5 3.5 0 1 1-7 0Z"
            AchievementGlyph.MOON ->
                "M21.5 20.8A9.5 9.5 0 0 1 11.2 6.3 9.5 9.5 0 1 0 21.5 20.8Z"
            AchievementGlyph.SUN ->
                "M13 16a3 3 0 1 1 6 0 3 3 0 1 1-6 0Z M16 2.5v4 M16 25.5v4 M2.5 16h4 M25.5 16h4 M6.4 6.4l2.8 2.8 M22.8 22.8l2.8 2.8 M25.6 6.4l-2.8 2.8 M9.2 22.8l-2.8 2.8"
            AchievementGlyph.CONSTELLATION ->
                "M7 7.2a1.8 1.8 0 1 1 0 3.6 1.8 1.8 0 1 1 0-3.6Z M16 3.5a1.5 1.5 0 1 1 0 3 1.5 1.5 0 1 1 0-3Z M25 9.2a1.8 1.8 0 1 1 0 3.6 1.8 1.8 0 1 1 0-3.6Z M9 18.5a1.5 1.5 0 1 1 0 3 1.5 1.5 0 1 1 0-3Z M22 21.2a1.8 1.8 0 1 1 0 3.6 1.8 1.8 0 1 1 0-3.6Z M8.4 7.5l6.2-1.6 M17.2 6.4l6.4 3.4 M24.2 12.4l-2 8 M21 23.3l-10.5-.8 M8.4 18.7 7.6 10.8"
            AchievementGlyph.STEPS -> "M5 27h7v-6h7v-6h7V9"
            AchievementGlyph.TWIN_MOONS ->
                "M12 22a7 7 0 0 1-3.4-13.2A7.5 7.5 0 1 0 12 22Z M21 24a6 6 0 0 1-2.9-11.3A6.5 6.5 0 1 0 21 24Z"
            AchievementGlyph.TRAIL ->
                "M5 27c4.5-1 3.5-6.5 8-8s3.2-8.8 8.5-9.8 3-3.7 5.5-4.2 M13 19h.01 M21.5 9.2h.01"
            AchievementGlyph.UMBRELLA ->
                "M4 16a12 12 0 0 1 24 0H4Z M16 16v7.5a2.6 2.6 0 0 1-5.2 0 M8 16a8 8 0 0 1 16 0"
            AchievementGlyph.DIAMOND ->
                "M16 4 27 13l-11 15L5 13 16 4Z M5 13h22M11 13l5-9 5 9M16 28l-5-15M16 28l5-15"
            AchievementGlyph.CASTLE ->
                "M6 27h20M8 27V12l4-4v4l4-4v4l4-4v4l4-4v19 M12 27v-6a4 4 0 0 1 8 0v6M8 18h16"
            AchievementGlyph.EIGHT -> "M16 4a5.5 5.5 0 1 1 0 11 5.5 5.5 0 1 1 0-11Z M16 15a6 6 0 1 1 0 12 6 6 0 1 1 0-12Z"
            AchievementGlyph.ANCHOR ->
                "M16 5.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 1 1 0-5Z M16 10.5V27M8 17h16M5 19c1.5 5.2 5.5 8 11 8s9.5-2.8 11-8"
            AchievementGlyph.WORLD ->
                "M16 5a11 11 0 1 1 0 22 11 11 0 1 1 0-22Z M5 16h22M16 5c3.2 3.4 5 7.2 5 11s-1.8 7.6-5 11c-3.2-3.4-5-7.2-5-11s1.8-7.6 5-11Z M16 16h.01"
            AchievementGlyph.CANDY -> "M16 11a5 5 0 1 1 0 10 5 5 0 1 1 0-10Z M8 9l4 4-4 4V9ZM24 9l-4 4 4 4V9Z"
            AchievementGlyph.CHEST ->
                "M5 14h22v13H5z M5 14c0-4 4-7 11-7s11 3 11 7M16 7v20 M13 16h6v4h-6z"
            AchievementGlyph.TROPHY ->
                "M10 5h12v8a6 6 0 0 1-12 0V5Z M10 8H6a3 3 0 0 0 3 5h1M22 8h4a3 3 0 0 1-3 5h-1M16 19v5M11 27h10M13 24h6"
            AchievementGlyph.PALM ->
                "M16 27V14 M16 14c-5-1-8-4-9-8 4 1 8 3 9 8Z M16 14c5-1 8-4 9-8-4 1-8 3-9 8Z M16 14c-4 1-6 3-7 6 3 0 5-2 7-6Z M16 14c4 1 6 3 7 6-3 0-5-2-7-6Z"
            AchievementGlyph.CALENDAR_ONE ->
                "M5.5 8h21v18h-21z M10 5v5M22 5v5M5.5 13h21M16 15v8M13 17.5l3-2.5"
            AchievementGlyph.TRAIN ->
                "M6 8a4 4 0 0 1 4-4h12a4 4 0 0 1 4 4v11a4 4 0 0 1-4 4H10a4 4 0 0 1-4-4V8Z M6 13h20M10 18h.01M22 18h.01M8 23l-2 5M24 23l2 5M13 23v5M19 23v5"
            AchievementGlyph.BOWL ->
                "M5 16h22a11 11 0 0 1-22 0Z M8 23c2 2 6 3 8 3s6-1 8-3M10 13c0-3 1-4 1-6M15 13c0-3 1-4 1-6M20 13c0-3 1-4 1-6"
            AchievementGlyph.FINGER ->
                "M12 17V7a2 2 0 0 1 4 0v7M16 14V5a2 2 0 0 1 4 0v9M20 13V8a2 2 0 0 1 4 0v9c0 5-3 9-8 9h-1c-3 0-5-1-7-4l-3-4a2 2 0 0 1 3-2l2 2"
            AchievementGlyph.BRIEFCASE ->
                "M4.5 13a3 3 0 0 1 3-3h17a3 3 0 0 1 3 3v9a3 3 0 0 1-3 3h-17a3 3 0 0 1-3-3v-9Z M9 10V7a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2v3M4.5 16h23M13 15h6v4h-6z"
            AchievementGlyph.ROCKET ->
                "M16 4c4 3 6.5 8 6.5 14L16 24l-6.5-6C9.5 12 12 7 16 4Z M16 4v20M9.5 18 6 19l1-5M22.5 18l3.5 1-1-5 M16 13a2 2 0 1 1 0 4 2 2 0 1 1 0-4Z M13 24l-1 4 4-2 4 2-1-4"
            AchievementGlyph.BUS ->
                "M5 9a4 4 0 0 1 4-4h14a4 4 0 0 1 4 4v9a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4V9Z M5 12h22M10 18h.01M22 18h.01M7 22l-1 4M25 22l1 4M12 22v4M20 22v4"
            AchievementGlyph.KOI ->
                "M5 16c5-6 13-7 19-2l3-4v12l-3-4c-6 5-14 4-19-2Z M10.5 14.2a1.3 1.3 0 1 1 0 2.6 1.3 1.3 0 1 1 0-2.6Z M13 11l2-4 2 4M14 21l1 4 2-4"
            AchievementGlyph.HEART ->
                "M16 26C9 21 6 17 6 13A5.3 5.3 0 0 1 16 9.5 5.3 5.3 0 0 1 26 13c0 4-3 8-10 13Z M13.5 15h5M16 12.5v5"
            AchievementGlyph.LEAVES ->
                "M16 16c-1-7 1-11 5-12-1 5-1 10-5 12Z M16 16c7-1 11 1 12 5-5-1-10-1-12-5Z M16 16c1 7-1 11-5 12 1-5 1-10 5-12Z M16 16c-7 1-11-1-12-5 5 1 10 1 12 5Z"
            AchievementGlyph.RAIN ->
                "M8 18a5 5 0 0 1 .6-9.9A7 7 0 0 1 22 9a4.5 4.5 0 0 1 .5 9H8Z M10 22l-1 3M16 22l-1 3M22 22l-1 3M13 26l-.5 2M19 26l-.5 2"
            AchievementGlyph.JOKER ->
                "M8 24 4 9l7 4 5-7 5 7 7-4-4 15H8Z M8 24h16M12 16l1 2M20 16l-1 2M16 12v2"
            AchievementGlyph.HEART_V ->
                "M16 26C9 21 6 17 6 13A5.3 5.3 0 0 1 16 9.5 5.3 5.3 0 0 1 26 13c0 4-3 8-10 13Z M21 8l5-4M22.5 4H26v3.5"
            AchievementGlyph.BALLOON ->
                "M16 4a7 7 0 0 1 7 7c0 4.5-3.5 8-7 8s-7-3.5-7-8a7 7 0 0 1 7-7Z M16 19v3c0 2-2 2.5-2 4.5 0 1.2 1 2 2 2.5M13.5 10c0-2 1.5-3 3-3.5"
            AchievementGlyph.TERMINAL ->
                "M5 6h22v20H5z M9 12l4 3.5L9 19M16 19h7"
            AchievementGlyph.BAG ->
                "M7 10h18l2 17H5L7 10Z M11 10V7a5 5 0 0 1 10 0v3M9 15c2 2 4 3 7 3s5-1 7-3"
            AchievementGlyph.CLOCK ->
                "M16 4a12 12 0 1 1 0 24 12 12 0 1 1 0-24Z M16 8v8l5 3M24 5v4M22 7h4"
            AchievementGlyph.STOPWATCH ->
                "M16 8a9 9 0 1 1 0 18 9 9 0 1 1 0-18Z M16 13v5l3 2M13 4h6M16 4v4M23 7l2 2"
            AchievementGlyph.CAMPFIRE ->
                "M16 5c4 4 7 7 7 11a7 7 0 0 1-14 0c0-2 1-4 2-6 1 2 2 3 3 4 .5-3 1-6 2-9Z M9 24l14 4M23 24l-14 4"
            AchievementGlyph.PILLOW ->
                "M5 9c4-2 18-2 22 0v14c-4 2-18 2-22 0V9Z M8 12c4-1 12-1 16 0M9 20c3 1 11 1 14 0M23 4h5l-5 7h5"
        },
    )
    .toPath()
