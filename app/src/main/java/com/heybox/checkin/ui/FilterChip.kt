package com.heybox.checkin.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink

/**
 * Native 筛选胶囊：28dp 视觉（48dp 触控区），13/500。
 *
 * 未选中 well 底 + ink-2 字；选中白胶囊 + 小阴影（深色 #48484C）+ ink 字。
 * 记录页按账号筛、今天页按状态筛、全局搜索筛平台，都用这一颗。
 */
@Composable
internal fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tag: String? = null,
    /** 前面的图形：记录页的账号胶囊用它标平台，不然同名账号分不出来。 */
    leading: (@Composable () -> Unit)? = null,
) {
    val scale = rememberMotionScale()
    val source = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = if (selected) Ink.selected else Ink.well,
        animationSpec = MotionToken.Control.spec(scale),
        label = "chipBackground",
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) Ink.ink else Ink.ink2,
        animationSpec = MotionToken.Control.spec(scale),
        label = "chipText",
    )
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = modifier
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .heightIn(min = 48.dp)
            .pressScale(source, pressedScale = 0.94f)
            .selectable(
                selected = selected,
                interactionSource = source,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .then(
                    if (selected) {
                        Modifier.shadow(
                            1.dp,
                            shape,
                            clip = false,
                            ambientColor = Color.Black.copy(alpha = 0.12f),
                            spotColor = Color.Black.copy(alpha = 0.12f),
                        )
                    } else {
                        Modifier
                    },
                )
                .clip(shape)
                .background(bg)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(6.dp))
            }
            Text(
                label,
                style = AppType.toolbarPill.copy(
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
