package com.heybox.checkin.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import com.heybox.checkin.data.Platform
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink

/**
 * 改名弹窗（Native）：一行玻璃输入面板 + 保存 / 取消。
 *
 * 名字只在自己这台设备上显示，用来区分同一个平台的多个账号
 * （主号 / 小号）。输入框的 placeholder 直接说明「留空 = 平台昵称」。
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp), contentAlignment = Alignment.CenterStart) {
                PlatformIcon(platform = platform, iconSize = 20, description = null, boxed = false)
            }
            Spacer(Modifier.padding(start = 8.dp))
            DialogTitle("改个名字")
        }
        Spacer(Modifier.height(12.dp))
        ListPanel {
            NativeFieldRow(
                value = name,
                onValueChange = { name = it.take(20) },
                label = "名字",
                placeholder = "留空 = 平台昵称",
                imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                onImeDone = {
                    keyboard?.hide()
                    onSave(name)
                },
            )
        }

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
