package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.Ink

/** 今天页右上角的收件箱入口；有未读时挂一个 5dp 琥珀点，条数在收件箱页里看。 */
@Composable
internal fun InboxButton(unread: Int, onClick: () -> Unit) {
    val label = if (unread > 0) "收件箱，$unread 条未读" else "收件箱"
    Box {
        ToolbarCircle(
            onClick = onClick,
            description = label,
        ) {
            EnvelopeGlyph(modifier = Modifier.size(19.dp), color = Ink.ink)
        }
        if (unread > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-8).dp, y = 8.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(Ink.tint)
                    .clearAndSetSemantics { },
            )
        }
    }
}

/** 线框信封；收件箱空状态也用它，保证同一个图标只有一份画法。 */
@Composable
internal fun EnvelopeGlyph(
    modifier: Modifier = Modifier,
    color: Color = Ink.ink2,
) {
    Canvas(modifier) {
        val w = size.width
        val stroke = Stroke(
            width = 1.7.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, w * 0.20f),
            size = Size(w * 0.76f, w * 0.60f),
            cornerRadius = CornerRadius(w * 0.10f),
            style = stroke,
        )
        val flap = Path().apply {
            moveTo(w * 0.18f, w * 0.28f)
            lineTo(w * 0.50f, w * 0.53f)
            lineTo(w * 0.82f, w * 0.28f)
        }
        drawPath(flap, color = color, style = stroke)
    }
}
