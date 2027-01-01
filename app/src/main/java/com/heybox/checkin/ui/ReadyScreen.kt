package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.LiquidGlassSpecs
import com.heybox.checkin.ui.theme.liquidGlass
import com.heybox.checkin.ui.theme.glass
import com.heybox.checkin.work.CheckInService
import com.heybox.checkin.work.RunLock
import com.heybox.checkin.work.RunState
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** 就绪页上一次试跑的状态。失败也留在页面上，用户能看到原因再决定要不要重试。 */
private sealed interface Trial {
    data object Idle : Trial
    data object Running : Trial
    data class Done(val ok: Boolean, val text: String) : Trial
}

/**
 * 第一个账号登录后的就绪仪式。
 *
 * 四件系统权限 + 自启动确认 + 「每天自动签到」开关，最后真的签一次：
 * 装完不靠猜，跑通才算准备好。任何一步都可以跳过，跳过就退回首页原来的权限提醒。
 *
 * @param ref 刚登录的那个账号。多平台之后不能假定是小黑盒槽位——
 *   首账号是 B 站/贴吧/米游社时也要走完这套权限与试跑，否则那些用户
 *   装完就只剩一句「首页会提醒权限」。
 */
@Composable
internal fun ReadyScreen(
    context: Context,
    store: SessionStore,
    ref: AccountRef,
    resumeTick: Int,
    preview: Boolean = false,
    onDone: (autoSign: Boolean) -> Unit,
) {
    var permissions by remember {
        mutableStateOf(if (preview) Permissions(true, true, true) else readPermissions(context))
    }
    var startupConfirmed by remember {
        mutableStateOf(if (preview) true else store.startupConfirmed())
    }
    // 新装默认替用户打开：就绪页出现的意义就是把「值守」真正开起来。
    // 老用户已经设置过，保持他自己的选择。
    var autoSign by remember {
        mutableStateOf(
            when {
                preview -> true
                !store.scheduledConfigured() -> true
                else -> store.scheduledEnabled()
            },
        )
    }
    var showStartupHelp by remember { mutableStateOf(false) }
    var trial by remember { mutableStateOf<Trial>(Trial.Idle) }

    val running by RunState.running.collectAsStateWithLifecycle()
    val runningAccount by RunState.account.collectAsStateWithLifecycle()
    val stage by RunState.stage.collectAsStateWithLifecycle()
    val mine = running && runningAccount == ref

    fun settleTrial() {
        if (trial !is Trial.Running) return
        val text = AccountRegistry.lastResult(context, ref) ?: "没有留下执行结果"
        val today = AccountRegistry.todayRecord(context, ref)
        val ok = today?.signed == true &&
            !text.startsWith("失败") &&
            !text.startsWith("登录已过期")
        trial = Trial.Done(ok, text)
    }

    val startTrial: () -> Unit = {
        when {
            // 走查数据：小黑盒报 H 币，其它平台报各自的一句话摘要
            preview -> trial = Trial.Done(
                true,
                if (ref.platform == com.heybox.checkin.data.Platform.HEYBOX) {
                    "经验 +90 · H币 +300 · 电池 +1"
                } else {
                    "${ref.platform.label} 签到成功"
                },
            )
            RunLock.isBusy() -> trial = Trial.Done(false, "另一个账号正在执行，等这次跑完再试")
            else -> {
                trial = Trial.Running
                runCatching { CheckInService.start(context, ref, force = true) }
                    .onFailure {
                        trial = Trial.Done(false, "无法启动执行服务：${describe(it)}")
                    }
            }
        }
    }

    BackHandler { onDone(autoSign) }

    LaunchedEffect(resumeTick) {
        if (preview) return@LaunchedEffect
        permissions = readPermissions(context)
        startupConfirmed = store.startupConfirmed()
    }
    LaunchedEffect(mine) {
        if (preview) return@LaunchedEffect
        if (mine) {
            trial = Trial.Running
        } else {
            settleTrial()
        }
    }
    // 服务没真正跑起来（启动被拦、进程刚起来就退出）时别让按钮永远停在「正在试跑」。
    // 真正执行中的签到通常要几十秒，这里只是兜底。
    LaunchedEffect(trial) {
        if (preview || trial !is Trial.Running) return@LaunchedEffect
        delay(4_000)
        var waited = 4_000L
        while (waited < 240_000L) {
            if (trial !is Trial.Running) return@LaunchedEffect
            if (!RunState.isRunning(ref) && !RunLock.isBusy()) {
                settleTrial()
                return@LaunchedEffect
            }
            delay(800)
            waited += 800
        }
    }

    val trialDone = trial as? Trial.Done

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolbarPill(
                text = "盒签",
                icon = { RowIcon(RowGlyph.Shield, iconSize = 14.dp) },
            )
            TextAction(
                text = "跳过",
                onClick = { onDone(autoSign) },
                color = Ink.ink2,
            )
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "就绪检查",
            style = AppType.pageTitle,
            color = Ink.ink,
            modifier = Modifier.padding(start = 2.dp),
        )

        Spacer(Modifier.height(14.dp))
        ListPanel {
            ReadyRow(
                title = "通知权限",
                note = "结果与失败提醒",
                ok = permissions.notify,
                onAction = { (context as? MainActivity)?.askNotificationPermission() },
            )
            RowDivider(inset = 18.dp)
            ReadyRow(
                title = "忽略电池优化",
                note = "防止夜间被系统清理",
                ok = permissions.battery,
                onAction = { requestIgnoreBattery(context) },
            )
            RowDivider(inset = 18.dp)
            ReadyRow(
                title = "精确闹钟",
                note = null,
                ok = permissions.exactAlarm,
                onAction = { requestExactAlarm(context) },
            )
            RowDivider(inset = 18.dp)
            ReadyRow(
                title = "自启动 / 后台运行",
                note = "开完后回来手动打开",
                ok = startupConfirmed,
                onAction = { showStartupHelp = true },
                clickableWhenOk = true,
                trailing = {
                    AppSwitch(
                        checked = startupConfirmed,
                        onCheckedChange = {
                            startupConfirmed = it
                            if (!preview) store.setStartupConfirmed(it)
                        },
                        contentDescription = "自启动 / 后台运行",
                    )
                },
            )
            RowDivider(inset = 18.dp)
            ReadyRow(
                title = "每天自动签到",
                note = null,
                ok = autoSign,
                trailing = {
                    AppSwitch(
                        checked = autoSign,
                        onCheckedChange = { autoSign = it },
                        contentDescription = "每天自动签到",
                    )
                },
            )
        }

        trialDone?.let { done ->
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(AppRadius.Panel, raised = true)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                TrialMark(done.ok)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (done.ok) "试跑完成，今天已签到" else "这次没有跑通",
                        style = AppType.rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = Ink.ink,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        done.text,
                        style = AppType.rowSub,
                        color = Ink.ink2,
                        lineHeight = 20.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))
        GlowButton(
            text = when {
                trial is Trial.Running -> stage.ifEmpty { "正在试跑…" }
                trialDone?.ok == true -> "进入盒签"
                trialDone != null -> "再试一次"
                else -> "试跑一次"
            },
            onClick = {
                if (trialDone?.ok == true) {
                    onDone(autoSign)
                } else {
                    startTrial()
                }
            },
            enabled = trial !is Trial.Running,
        )
        if (trialDone?.ok != true) {
            Spacer(Modifier.height(8.dp))
            Text(
                "试跑会真的签到一次，今天就不用再签。",
                style = AppType.caption,
                color = Ink.ink2,
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    if (showStartupHelp) {
        StartupHelpDialog(
            onDismiss = { showStartupHelp = false },
            onOpenSettings = {
                showStartupHelp = false
                openStartupSettings(context)
            },
        )
    }
}

@Composable
private fun ReadyDivider() {
    RowDivider(inset = 18.dp)
}

/**
 * 就绪页一行：左边是状态，中间是名称与后果，右边要么是箭头入口，
 * 要么是一个开关（自启动确认 / 自动签到）。
 */
@Composable
private fun ReadyRow(
    title: String,
    note: String?,
    ok: Boolean,
    onAction: (() -> Unit)? = null,
    clickableWhenOk: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    // 就绪后不再挂入口：状态已经说明一切，再留一个箭头只会让人以为还要点
    val effectiveAction = if (ok && !clickableWhenOk) null else onAction
    val rowSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(rowSource, pressedScale = 0.975f, enabled = effectiveAction != null)
            .then(
                if (effectiveAction != null) {
                    Modifier.clickable(interactionSource = rowSource, onClick = effectiveAction, role = Role.Button)
                } else {
                    Modifier
                },
            )
            .heightIn(min = 54.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ReadyMark(ok)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                style = AppType.rowTitle,
                color = Ink.ink,
            )
            if (note != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    note,
                    style = AppType.rowSub,
                    color = Ink.ink2,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        } else if (effectiveAction != null) {
            Spacer(Modifier.width(8.dp))
            ChevronIcon(Modifier.size(13.dp), color = Ink.accentText, strokeWidth = 1.8.dp)
        }
    }
}

@Composable
private fun ReadyMark(ok: Boolean) {
    val color = if (ok) Ink.success else Ink.accentText
    Box(
        modifier = Modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (ok) {
            Canvas(Modifier.size(14.dp)) {
                val path = Path().apply {
                    moveTo(size.width * 0.15f, size.height * 0.56f)
                    lineTo(size.width * 0.38f, size.height * 0.8f)
                    lineTo(size.width * 0.85f, size.height * 0.24f)
                }
                drawPath(
                    path,
                    color = color,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        } else {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

@Composable
private fun TrialMark(ok: Boolean) {
    val color = if (ok) Ink.success else Ink.error
    Box(
        modifier = Modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(14.dp)) {
            if (ok) {
                val path = Path().apply {
                    moveTo(size.width * 0.15f, size.height * 0.56f)
                    lineTo(size.width * 0.38f, size.height * 0.8f)
                    lineTo(size.width * 0.85f, size.height * 0.24f)
                }
                drawPath(
                    path,
                    color = color,
                    style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            } else {
                val stroke = 1.8.dp.toPx()
                drawLine(
                    color = color,
                    start = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.18f),
                    end = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.62f),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = color,
                    radius = stroke / 2,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height * 0.86f),
                )
            }
        }
    }
}