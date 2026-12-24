package com.heybox.checkin.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.liquidGlass

/** 今日页右上角的收件箱入口；有未读时挂一个小红点，条数在收件箱页里看。 */
@Composable
internal fun InboxButton(unread: Int, onClick: () -> Unit) {
    val label = if (unread > 0) "收件箱，$unread 条未读" else "收件箱"
    val source = remember { MutableInteractionSource() }
    Box {
        Box(
            modifier = Modifier
                .size(42.dp)
                .pressScale(source, pressedScale = 0.90f)
                .liquidGlass(
                    spec = LiquidGlassSpecs.Regular,
                    shape = RoundedCornerShape(15.dp),
                    radius = 15.dp,
                )
                .semantics { contentDescription = label }
                .clickable(interactionSource = source, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            EnvelopeGlyph(modifier = Modifier.size(20.dp), color = Ink.ink)
        }
        if (unread > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Ink.error)
                    .border(1.5.dp, Ink.surface.copy(alpha = 0.9f), CircleShape)
                    .clearAndSetSemantics { },
            )
        }
    }
}

/** 线框信封；收件箱空状态也用它，保证同一个图标只有一份画法。 */
@Composable
internal fun EnvelopeGlyph(
    modifier: Modifier = Modifier,
    color: Color = Ink.muted,
) {
    Canvas(modifier) {
        val w = size.width
        val stroke = Stroke(
            width = 1.5.dp.toPx(),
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