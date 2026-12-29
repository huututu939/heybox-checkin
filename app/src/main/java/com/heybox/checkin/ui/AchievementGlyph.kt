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
        },
    )
    .toPath()
