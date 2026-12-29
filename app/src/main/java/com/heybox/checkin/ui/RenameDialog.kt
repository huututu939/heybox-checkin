package com.heybox.checkin.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.Ink

/**
 * 改名弹窗。
 *
 * 名字只在自己这台设备上显示，用来区分同一个平台的多个账号
 * （主号 / 小号）。留空保存就恢复成平台给的昵称。
 */
@Composable
internal fun RenameDialog(
    platform: Platform,
    /** 现在的名字，作为输入框的初值。 */
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember(current) { mutableStateOf(current) }
    val keyboard = LocalSoftwareKeyboardController.current

    GlassDialog(onDismissRequest = onDismiss, scrollable = true) {
        DialogTitle("改个名字")
        Spacer(Modifier.height(8.dp))
        DialogBody(
            "这个名字只在你自己的盒签里显示，用来区分同一个平台的多个账号。",
        )
        Spacer(Modifier.height(14.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Ink.raised)
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            PlatformIcon(platform = platform, iconSize = 24)
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(20) },
                singleLine = true,
                placeholder = {
                    Text(
                        "留空则用平台昵称",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        keyboard?.hide()
                        onSave(name)
                    },
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Ink.raised,
                    unfocusedContainerColor = Ink.raised,
                    focusedBorderColor = Ink.accent,
                    unfocusedBorderColor = Ink.line,
                    focusedTextColor = Ink.ink,
                    unfocusedTextColor = Ink.ink,
                    cursorColor = Ink.accent,
                ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "最多 20 个字。留空保存就恢复成平台给的昵称。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(4.dp))
        DialogActions(
            primary = "保存",
            onPrimary = {
                keyboard?.hide()
                onSave(name)
            },
            secondary = "取消",
            onSecondary = onDismiss,
        )
    }
}
