package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.KeepAliveItem
import com.heybox.checkin.data.KeepAliveSnapshot
import com.heybox.checkin.data.KeepAliveStatus
import com.heybox.checkin.data.RECENT_TASK_ID
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.keepAliveSnapshot
import com.heybox.checkin.data.romGuide
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle

/**
 * 保活向导：把「为什么后台不跑」拆成当前机型能照着做的一页。
 *
 * 系统能查的四项自动显示状态；自启动、最近任务锁定没有公开接口可查，
 * 由用户按机型步骤设置后手动确认，确认结果保存在本地。
 */
@Composable
internal fun KeepAliveScreen(
    resumeTick: Int,
    preview: Boolean = false,
    previewRom: String? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SessionStore(context) }
    var selfCheckOpen by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val snapshot = remember(resumeTick, revision, preview, previewRom) {
        if (preview) previewKeepAliveSnapshot(previewRom) else keepAliveSnapshot(context, store)
    }

    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("保活向导", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "按当前机型把后台限制过一遍，设置一次即可。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        GroupLabel("当前状态", first = true)
        Card {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    if (snapshot.pendingCount == 0) "已就绪" else "${snapshot.pendingCount}",
                    style = NumberStyle,
                    color = if (snapshot.pendingCount == 0) Ink.success else Ink.ink,
                    fontSize = 30.sp,
                )
                if (snapshot.pendingCount > 0) {
                    Spacer(Modifier.width(7.dp))
                    Text("项待处理", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "${snapshot.guide.label} · ${snapshot.readyCount}/${snapshot.total} 项已就绪",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = { revision++ }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("重新检查", style = MaterialTheme.typography.bodySmall, color = Ink.accent)
            }
        }

        GroupLabel("系统权限")
        Card {
            snapshot.items.filterNot { it.manual }.forEachIndexed { index, item ->
                if (index > 0) Spacer(Modifier.height(2.dp))
                KeepAliveGuideRow(
                    item = item,
                    glyph = when (item.id) {
                        "notify" -> PermGlyph.Bell
                        "battery" -> PermGlyph.Battery
                        "alarm" -> PermGlyph.Alarm
                        else -> PermGlyph.Power
                    },
                    onClick = {
                        when (item.id) {
                            "notify" -> (context as? MainActivity)?.askNotificationPermission()
                            "battery" -> requestIgnoreBattery(context)
                            "alarm" -> requestExactAlarm(context)
                            else -> openAppSettings(context)
                        }
                    },
                )
            }
        }

        GroupLabel("${snapshot.guide.label} 的设置")
        Card {
            Text(
                "不同系统版本路径可能略有差异；系统升级或换机后建议再检查一次。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            Spacer(Modifier.height(8.dp))
            snapshot.guide.steps.forEachIndexed { index, step ->
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        "${index + 1}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.accent,
                        fontSize = 12.sp,
                        modifier = Modifier.width(18.dp),
                    )
                    Text(
                        step,
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.ink,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (index != snapshot.guide.steps.lastIndex) Spacer(Modifier.height(6.dp))
            }
        }

        GroupLabel("需要手动确认")
        Card {
            snapshot.items.filter { it.manual }.forEachIndexed { index, item ->
                if (index > 0) Spacer(Modifier.height(4.dp))
                val confirmed = item.status == KeepAliveStatus.READY
                KeepAliveManualRow(
                    item = item,
                    confirmed = confirmed,
                    onOpenSettings = if (item.id == "autostart") {
                        { openStartupSettings(context) }
                    } else {
                        null
                    },
                    onToggle = { checked ->
                        if (item.id == "autostart") {
                            store.setStartupConfirmed(checked)
                        } else {
                            if (checked) store.setKeepAliveConfirmed(RECENT_TASK_ID)
                            else store.clearKeepAliveConfirmed(RECENT_TASK_ID)
                        }
                        revision++
                    },
                )
            }
        }

        GroupLabel("值守")
        Card {
            val watchdog = remember(resumeTick, revision) { com.heybox.checkin.data.watchdogRegistered(context) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("值守看门狗", style = MaterialTheme.typography.bodyMedium, color = Ink.ink, modifier = Modifier.weight(1f))
                Text(
                    if (watchdog) "已注册" else "未注册",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (watchdog) Ink.success else Ink.error,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "打开 App 会自动重排；如果长期显示未注册，按上面机型设置检查自启动。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { selfCheckOpen = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                Text("运行完整自检", style = MaterialTheme.typography.bodySmall, color = Ink.accent)
            }
        }

        Spacer(Modifier.height(30.dp))
    }

    if (selfCheckOpen) {
        SelfCheckDialog(context = context, onClose = { selfCheckOpen = false })
    }
}

@Composable
private fun KeepAliveGuideRow(
    item: KeepAliveItem,
    glyph: PermGlyph,
    onClick: () -> Unit,
) {
    val ok = item.status == KeepAliveStatus.READY
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f, enabled = !ok)
            .clip(RoundedCornerShape(10.dp))
            .clickable(interactionSource = source, enabled = !ok, onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PermIcon(glyph, if (ok) true else null)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(item.detail, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
        }
        if (!ok) {
            Text("›", style = MaterialTheme.typography.titleMedium, color = Ink.accent, fontSize = 16.sp)
        }
    }
}

@Composable
private fun KeepAliveManualRow(
    item: KeepAliveItem,
    confirmed: Boolean,
    onOpenSettings: (() -> Unit)?,
    onToggle: (Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(source, pressedScale = 0.975f, enabled = onOpenSettings != null)
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (onOpenSettings != null) {
                    Modifier.clickable(interactionSource = source, onClick = onOpenSettings)
                } else {
                    Modifier
                },
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PermIcon(PermGlyph.Power, if (confirmed) true else null)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(item.detail, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
        }
        Switch(
            checked = confirmed,
            onCheckedChange = onToggle,
            colors = switchColors(),
            modifier = Modifier.semantics { contentDescription = item.title },
        )
    }
}

/** 走查用：不读系统状态，造出「2 项待处理」的固定画面，方便检查明暗和 ROM 文案。 */
private fun previewKeepAliveSnapshot(rom: String?): KeepAliveSnapshot {
    val (manufacturer, brand) = when (rom?.lowercase()) {
        "xiaomi" -> "Xiaomi" to "Redmi"
        "huawei" -> "HUAWEI" to "HONOR"
        "oppo" -> "OPPO" to "OnePlus"
        "vivo" -> "vivo" to "iQOO"
        "samsung" -> "samsung" to "samsung"
        "meizu" -> "Meizu" to "Meizu"
        else -> "Google" to "Pixel"
    }
    val guide = romGuide(manufacturer, brand)
    return KeepAliveSnapshot(
        guide = guide,
        items = listOf(
            KeepAliveItem("notify", "通知权限", "已允许", KeepAliveStatus.READY),
            KeepAliveItem("battery", "忽略电池优化", "未忽略，夜间容易被系统清理", KeepAliveStatus.TODO),
            KeepAliveItem("alarm", "精确闹钟", "已允许", KeepAliveStatus.READY),
            KeepAliveItem("background", "后台活动", "未限制", KeepAliveStatus.READY),
            KeepAliveItem(
                "autostart",
                "自启动 / 后台运行",
                "按上面机型步骤设置后，在这里打开开关",
                KeepAliveStatus.CONFIRM,
                manual = true,
            ),
            KeepAliveItem(
                RECENT_TASK_ID,
                "最近任务锁定",
                "最近任务里长按盒签卡片并锁定",
                KeepAliveStatus.CONFIRM,
                manual = true,
            ),
        ),
    )
}
