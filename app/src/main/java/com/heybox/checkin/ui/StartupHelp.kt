package com.heybox.checkin.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 自启动说明：各家 ROM 的入口都不是公开 API，App 无权直接跳进去。
 * 首页与就绪页共用这一份文案，别让两处说法慢慢漂移。
 */
@Composable
internal fun StartupHelpDialog(onDismiss: () -> Unit, onOpenSettings: () -> Unit) {
    GlassDialog(onDismissRequest = onDismiss) {
        DialogTitle("把盒签加进自启动")
        Spacer(Modifier.height(10.dp))
        DialogBody(
            "各家系统的入口不一样，App 无权直接跳过去，按机型手动开一次即可：\n\n" +
                "华为：设置 → 应用 → 应用启动管理 → 盒签 → 关掉「自动管理」，勾选自启动、后台活动\n" +
                "小米：设置 → 应用设置 → 授权管理 → 自启动 → 盒签\n" +
                "OPPO / vivo：设置 → 应用管理 → 盒签 → 自启动 / 后台运行\n\n" +
                "更完整的按机型步骤在「设置 → 工具 → 保活向导」，还能检查通知、电池优化和最近任务锁定。",
        )
        DialogActions(
            primary = "打开系统设置",
            onPrimary = onOpenSettings,
            secondary = "知道了",
            onSecondary = onDismiss,
        )
    }
}