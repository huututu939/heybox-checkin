package com.heybox.checkin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.LocalAccount
import com.heybox.checkin.data.MigrationAccount
import com.heybox.checkin.data.MigrationCrypto
import com.heybox.checkin.data.MigrationHeyboxCredential
import com.heybox.checkin.data.MigrationImport
import com.heybox.checkin.data.MigrationImportResult
import com.heybox.checkin.data.MigrationInvite
import com.heybox.checkin.data.MigrationLan
import com.heybox.checkin.data.MigrationPackage
import com.heybox.checkin.data.MigrationPayload
import com.heybox.checkin.data.MigrationPlan
import com.heybox.checkin.data.MigrationPlanner
import com.heybox.checkin.data.MigrationPush
import com.heybox.checkin.data.MigrationSettings
import com.heybox.checkin.data.MigrationSnapshot
import com.heybox.checkin.data.MigrationTransfer
import com.heybox.checkin.data.MigrationUri
import com.heybox.checkin.data.PlannedAccount
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.PushKind
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.SharedSettings
import com.heybox.checkin.data.localMigrationAccounts
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberStyle
import com.heybox.checkin.ui.theme.NumberTiny
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface MigrationStage {
    data object Home : MigrationStage
    data object PreparingSend : MigrationStage
    data class Send(
        val host: MigrationTransfer.Host,
        val invite: String,
        val startedAt: Long,
    ) : MigrationStage
    data object Scan : MigrationStage
    data class Receiving(val invite: MigrationInvite) : MigrationStage
    data class Preview(val payload: MigrationPayload, val plan: MigrationPlan) : MigrationStage
    data class Result(val result: MigrationImportResult, val payload: MigrationPayload) : MigrationStage
}

private data class MigrationSummary(val accounts: Int, val days: Int, val pushChannels: Int)

private class ImportPassphrase(val container: ByteArray, val error: String?)

private enum class SendUi { Waiting, Done, Expired }

/**
 * 换机迁移：把账号登录态、历史、选项与设置加密带到新手机。
 *
 * 旧机可以出示局域网二维码让新机扫码直传，也可以导出带口令的迁移包文件；
 * 新机扫码或选文件后先看预览，确认后才写进本机。
 */
@Composable
internal fun MigrationScreen(
    preview: String? = null,
    onBack: () -> Unit,
    onImported: (SharedSettings) -> Unit,
    onDone: () -> Unit,
) {
    if (preview != null) {
        MigrationPreview(preview, onBack)
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<MigrationStage>(MigrationStage.Home) }
    var message by remember { mutableStateOf<String?>(null) }
    var exportDialog by remember { mutableStateOf(false) }
    var importDialog by remember { mutableStateOf<ImportPassphrase?>(null) }
    var busyText by remember { mutableStateOf<String?>(null) }
    var pendingExportPass by remember { mutableStateOf<CharArray?>(null) }
    var sendTicket by remember { mutableStateOf(0) }

    val summary by produceState<MigrationSummary?>(initialValue = null) {
        value = withContext(Dispatchers.IO) {
            val entries = AccountRegistry.all(context)
            val days = entries.sumOf { AccountRegistry.history(context, it.ref).size }
            MigrationSummary(entries.size, days, SessionStore(context).enabledPushCount())
        }
    }

    val createDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val pass = pendingExportPass
        pendingExportPass = null
        if (uri == null) {
            pass?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        if (pass == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyText = "正在生成迁移包…"
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val payload = MigrationSnapshot.capture(context)
                    if (payload.accounts.isEmpty()) throw IllegalStateException("本机还没有登录账号，没有可迁移的内容。")
                    val text = MigrationPackage.encode(payload)
                    val plain = text.toByteArray(Charsets.UTF_8)
                    try {
                        val sealed = MigrationCrypto.sealWithPassphrase(plain, pass)
                        context.contentResolver.openOutputStream(uri)?.use { it.write(sealed) }
                            ?: throw IOException("无法写入文件")
                    } finally {
                        plain.fill(0)
                    }
                }
            }
            pass.fill('\u0000')
            busyText = null
            message = if (outcome.isSuccess) {
                "迁移包已保存。口令只用于本次导入，盒签不会保存。"
            } else {
                "保存迁移包失败：${outcome.exceptionOrNull()?.message ?: "请重试"}"
            }
        }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyText = "正在读取迁移包…"
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = readBytesLimited(context, uri, MigrationCrypto.MAX_CONTAINER_BYTES)
                    MigrationCrypto.modeOf(bytes) to bytes
                }
            }
            busyText = null
            val pair = outcome.getOrNull()
            if (pair == null) {
                message = "读取迁移包失败：${outcome.exceptionOrNull()?.message ?: "无法读取文件"}"
                return@launch
            }
            val (mode, bytes) = pair
            when (mode) {
                null -> message = "这不是盒签迁移包，或文件已损坏。"
                MigrationCrypto.MODE_RAW_KEY -> message = "这个迁移包需要通过旧手机的局域网直传接收。"
                MigrationCrypto.MODE_PASSPHRASE -> importDialog = ImportPassphrase(bytes, null)
                else -> message = "迁移包格式不支持。"
            }
        }
    }

    fun pickFileFromUi() {
        stage = MigrationStage.Home
        MainActivity.skipHideOnLeave = true
        pickFile.launch(arrayOf("*/*"))
    }

    fun startLanSend() {
        val ticket = ++sendTicket
        stage = MigrationStage.PreparingSend
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val ip = MigrationLan.preferred()?.address
                        ?: throw IllegalStateException("这台手机没有连接 Wi-Fi 或热点，请改用迁移包文件。")
                    val payload = MigrationSnapshot.capture(context)
                    if (payload.accounts.isEmpty()) throw IllegalStateException("本机还没有登录账号，没有可迁移的内容。")
                    val plain = MigrationPackage.encode(payload).toByteArray(Charsets.UTF_8)
                    val key = MigrationCrypto.randomKey()
                    val ciphertext = try {
                        MigrationCrypto.sealWithKey(plain, key)
                    } finally {
                        plain.fill(0)
                    }
                    val token = MigrationUri.randomToken()
                    val host = MigrationTransfer.Host(ciphertext, token)
                    val invite = try {
                        MigrationUri.build(ip, host.port, token, key)
                    } catch (e: Exception) {
                        host.close()
                        throw e
                    } finally {
                        key.fill(0)
                    }
                    MigrationStage.Send(host, invite, System.currentTimeMillis())
                }
            }
            if (ticket != sendTicket) {
                (outcome.getOrNull() as? MigrationStage.Send)?.host?.close()
                return@launch
            }
            val send = outcome.getOrNull()
            if (send == null) {
                stage = MigrationStage.Home
                message = outcome.exceptionOrNull()?.message ?: "准备迁移包失败。"
            } else {
                stage = send
            }
        }
    }

    fun unlockImport(container: ByteArray, passphrase: String) {
        val chars = passphrase.toCharArray()
        scope.launch {
            busyText = "正在解密迁移包…"
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val plain = MigrationCrypto.openWithPassphrase(container, chars)
                    val text = try {
                        String(plain, Charsets.UTF_8)
                    } finally {
                        plain.fill(0)
                    }
                    when (val inspected = MigrationPackage.inspect(text)) {
                        is MigrationPackage.Inspection.Valid -> inspected.payload
                        is MigrationPackage.Inspection.Unsupported ->
                            throw IllegalStateException("迁移包来自更新版本的盒签（schema ${inspected.schema}），请先升级。")
                        MigrationPackage.Inspection.Invalid ->
                            throw IllegalStateException("迁移包内容不完整或已损坏。")
                    }
                }
            }
            chars.fill('\u0000')
            busyText = null
            val payload = outcome.getOrNull()
            if (payload != null) {
                importDialog = null
                stage = MigrationStage.Preview(payload, MigrationPlanner.build(localMigrationAccounts(context), payload))
            } else {
                val error = outcome.exceptionOrNull()
                val text = error?.message ?: "口令不对或文件已损坏"
                if (error is MigrationCrypto.MigrationCryptoException) {
                    importDialog = ImportPassphrase(container, text)
                } else {
                    importDialog = null
                    message = text
                }
            }
        }
    }

    fun confirmImport(payload: MigrationPayload, plan: MigrationPlan) {
        scope.launch {
            busyText = "正在导入迁移包…"
            val outcome = runCatching {
                withContext(Dispatchers.IO) { MigrationImport.apply(context, payload, plan) }
            }
            busyText = null
            val result = outcome.getOrNull()
            if (result == null) {
                message = "导入失败：${outcome.exceptionOrNull()?.message ?: "请重试"}"
            } else {
                onImported(payload.toSharedSettings())
                stage = MigrationStage.Result(result, payload)
            }
        }
    }

    when (val current = stage) {
        MigrationStage.Home -> MigrationHomeContent(
            summary = summary,
            onBack = onBack,
            onSendLan = { startLanSend() },
            onExportFile = { exportDialog = true },
            onScan = { stage = MigrationStage.Scan },
            onPickFile = { pickFileFromUi() },
        )

        MigrationStage.PreparingSend -> PreparingSendScreen(
            onCancel = {
                sendTicket++
                stage = MigrationStage.Home
            },
        )

        is MigrationStage.Send -> SendLanScreen(
            host = current.host,
            invite = current.invite,
            startedAt = current.startedAt,
            onCancel = { stage = MigrationStage.Home },
            onRegenerate = { startLanSend() },
            onPickFile = { pickFileFromUi() },
            onDone = onBack,
        )

        MigrationStage.Scan -> QrScannerScreen(
            preview = false,
            onBack = { stage = MigrationStage.Home },
            onScanned = { raw ->
                val invite = MigrationUri.parse(raw)
                if (invite == null) {
                    stage = MigrationStage.Home
                    message = "不是盒签迁移码，请对准旧手机上的二维码。"
                } else {
                    stage = MigrationStage.Receiving(invite)
                }
            },
            onPickFile = { pickFileFromUi() },
        )

        is MigrationStage.Receiving -> ReceivingScreen(
            invite = current.invite,
            onCancel = { stage = MigrationStage.Home },
            onReceived = { payload ->
                stage = MigrationStage.Preview(payload, MigrationPlanner.build(localMigrationAccounts(context), payload))
            },
            onError = { text ->
                stage = MigrationStage.Home
                message = text
            },
        )

        is MigrationStage.Preview -> MigrationPreviewContent(
            payload = current.payload,
            plan = current.plan,
            onCancel = { stage = MigrationStage.Home },
            onConfirm = { confirmImport(current.payload, current.plan) },
        )

        is MigrationStage.Result -> MigrationResultContent(
            result = current.result,
            payload = current.payload,
            onDone = onDone,
        )
    }

    if (exportDialog) {
        ExportPassphraseDialog(
            onDismiss = { exportDialog = false },
            onConfirm = { passphrase ->
                exportDialog = false
                pendingExportPass = passphrase.toCharArray()
                MainActivity.skipHideOnLeave = true
                createDoc.launch(defaultMigrationFileName())
            },
        )
    }

    importDialog?.let { dialog ->
        ImportPassphraseDialog(
            dialog = dialog,
            onDismiss = { importDialog = null },
            onConfirm = { passphrase -> unlockImport(dialog.container, passphrase) },
        )
    }

    busyText?.let { text ->
        GlassDialog(onDismissRequest = {}) {
            DialogTitle("换机迁移")
            Spacer(Modifier.height(8.dp))
            DialogBody(text)
        }
    }

    message?.let { text ->
        GlassDialog(onDismissRequest = { message = null }) {
            DialogTitle("换机迁移")
            Spacer(Modifier.height(8.dp))
            DialogBody(text)
            DialogActions(
                primary = "知道了",
                onPrimary = { message = null },
                secondary = null,
            )
        }
    }
}

/* ------------------------------------------------------------------ 各屏 */

@Composable
private fun MigrationHomeContent(
    summary: MigrationSummary?,
    onBack: () -> Unit,
    onSendLan: () -> Unit,
    onExportFile: () -> Unit,
    onScan: () -> Unit,
    onPickFile: () -> Unit,
) {
    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("换机迁移", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "把账号登录态、签到记录和设置带到新手机。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(14.dp))
        Card {
            Row(verticalAlignment = Alignment.Bottom) {
                SummaryStat(summary?.accounts?.toString() ?: "…", "账号", Modifier.weight(1f))
                SummaryStat(summary?.days?.toString() ?: "…", "天记录", Modifier.weight(1f))
                SummaryStat(summary?.pushChannels?.toString() ?: "…", "推送渠道", Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                "登录态、历史和设置会一起加密带走，新手机不用逐个平台重新登录。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
        }

        GroupLabel("旧手机")
        Card {
            ChevronRow("局域网直传", RowGlyph.Migration, note = "两台手机连同一个 Wi-Fi，扫码直传", onClick = onSendLan)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导出迁移包", RowGlyph.Export, note = "保存加密文件，用数据线或网盘中转", onClick = onExportFile)
        }

        GroupLabel("新手机")
        Card {
            ChevronRow("扫码接收", RowGlyph.Scanner, note = "扫描旧手机的迁移码", onClick = onScan)
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("选择迁移包文件", RowGlyph.Import, note = "导入 .hbkm 文件", onClick = onPickFile)
        }

        Spacer(Modifier.height(14.dp))
        WarnNote("迁移包包含账号登录态，请只在自己的设备间传输，用完删除。迁移口令不会被盒签保存。")
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun SummaryStat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(value, style = NumberStyle, color = Ink.ink, fontSize = 27.sp)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 10.5.sp)
    }
}

@Composable
private fun PreparingSendScreen(onCancel: () -> Unit) {
    BackHandler { onCancel() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onCancel, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Ink.accent, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(12.dp))
                Text("正在准备迁移包…", style = MaterialTheme.typography.bodyMedium, color = Ink.ink)
                Spacer(Modifier.height(4.dp))
                Text("正在加密账号登录态与历史", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.5.sp)
            }
        }
    }
}

@Composable
private fun SendLanScreen(
    host: MigrationTransfer.Host,
    invite: String,
    startedAt: Long,
    onCancel: () -> Unit,
    onRegenerate: () -> Unit,
    onPickFile: () -> Unit,
    onDone: () -> Unit,
) {
    var ui by remember(host) { mutableStateOf(SendUi.Waiting) }
    var remaining by remember(host, startedAt) {
        mutableStateOf(((startedAt + MigrationTransfer.DEFAULT_TIMEOUT_MS - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L).toInt())
    }
    val view = LocalView.current
    DisposableEffect(host) {
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            host.close()
        }
    }
    LaunchedEffect(host) {
        val outcome = withContext(Dispatchers.IO) { host.await() }
        when (outcome) {
            MigrationTransfer.HostResult.Delivered -> ui = SendUi.Done
            MigrationTransfer.HostResult.Expired -> ui = SendUi.Expired
            MigrationTransfer.HostResult.Cancelled -> onCancel()
            is MigrationTransfer.HostResult.Failed -> ui = SendUi.Expired
        }
    }
    LaunchedEffect(host, startedAt) {
        while (ui == SendUi.Waiting) {
            remaining = ((startedAt + MigrationTransfer.DEFAULT_TIMEOUT_MS - System.currentTimeMillis()) / 1000L)
                .coerceAtLeast(0L).toInt()
            if (remaining <= 0) break
            delay(500)
        }
    }
    val qr = remember(invite) { encodeQr(invite, 760) }
    val countdown = when (ui) {
        SendUi.Waiting -> "%02d:%02d 后失效".format(Locale.CHINA, remaining / 60, remaining % 60)
        SendUi.Done -> "传输完成，可以关闭此页面"
        SendUi.Expired -> "请重新生成迁移码"
    }
    MigrationSendContent(
        qr = qr,
        ui = ui,
        countdown = countdown,
        onBack = onCancel,
        onCancel = onCancel,
        onRegenerate = onRegenerate,
        onPickFile = onPickFile,
        onDone = onDone,
    )
}

@Composable
private fun SendLanPreview(invite: String, onBack: () -> Unit) {
    val qr = remember(invite) { encodeQr(invite, 760) }
    MigrationSendContent(
        qr = qr,
        ui = SendUi.Waiting,
        countdown = "02:47 后失效",
        onBack = onBack,
        onCancel = onBack,
        onRegenerate = {},
        onPickFile = onBack,
        onDone = onBack,
    )
}

@Composable
private fun MigrationSendContent(
    qr: Bitmap?,
    ui: SendUi,
    countdown: String,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onRegenerate: () -> Unit,
    onPickFile: () -> Unit,
    onDone: () -> Unit,
) {
    BackHandler { onBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("局域网直传", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "让新手机和这台手机连接同一个 Wi-Fi。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(14.dp))
        Card {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(280.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (qr != null) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = "迁移二维码",
                            modifier = Modifier.size(248.dp),
                        )
                    } else {
                        Text("二维码生成失败", style = MaterialTheme.typography.bodySmall, color = Color(0xFF5F666B))
                    }
                }
                Spacer(Modifier.height(16.dp))
                when (ui) {
                    SendUi.Waiting -> StatusPill("等待新手机连接…", Ink.accent)
                    SendUi.Done -> StatusPill("已发送到新手机", Ink.success)
                    SendUi.Expired -> StatusPill("迁移码已过期", Ink.error)
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "新手机打开「换机迁移 → 扫码接收」扫描这个二维码",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.muted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(countdown, style = NumberTiny, color = Ink.muted, fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (ui == SendUi.Expired) {
                        MigrationButton("重新生成", primary = true, modifier = Modifier.weight(1f), onClick = onRegenerate)
                        MigrationButton("取消", primary = false, modifier = Modifier.weight(1f), onClick = onCancel)
                    } else if (ui == SendUi.Done) {
                        MigrationButton("完成", primary = true, modifier = Modifier.weight(1f), onClick = onDone)
                    } else {
                        MigrationButton("取消", primary = false, modifier = Modifier.weight(1f), onClick = onCancel)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        WarnNote("两台手机必须在同一个局域网；路由器开启设备隔离时无法直连，请改用迁移包文件。")
        Spacer(Modifier.height(12.dp))
        MigrationButton("改用迁移包文件", primary = false, modifier = Modifier.fillMaxWidth(), onClick = onPickFile)
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Ink.raised)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(color),
        )
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 12.sp)
    }
}

@Composable
private fun ReceivingScreen(
    invite: MigrationInvite,
    onCancel: () -> Unit,
    onReceived: (MigrationPayload) -> Unit,
    onError: (String) -> Unit,
) {
    BackHandler { onCancel() }
    LaunchedEffect(invite) {
        val outcome = try {
            Result.success(
                withContext(Dispatchers.IO) {
                    val bytes = MigrationTransfer.receive(invite.host, invite.port, invite.token)
                    val plain = MigrationCrypto.openWithKey(bytes, invite.key)
                    val text = try {
                        String(plain, Charsets.UTF_8)
                    } finally {
                        plain.fill(0)
                        invite.key.fill(0)
                    }
                    when (val inspected = MigrationPackage.inspect(text)) {
                        is MigrationPackage.Inspection.Valid -> inspected.payload
                        is MigrationPackage.Inspection.Unsupported ->
                            throw IllegalStateException("迁移包来自更新版本的盒签，请先升级。")
                        MigrationPackage.Inspection.Invalid ->
                            throw IllegalStateException("迁移包内容不完整或已损坏。")
                    }
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val payload = outcome.getOrNull()
        if (payload != null) onReceived(payload)
        else onError(outcome.exceptionOrNull()?.message ?: "接收迁移包失败。")
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Ink.canvas, Ink.raised)))
            .navigationBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 32.dp)) {
            CircularProgressIndicator(color = Ink.accent, strokeWidth = 2.dp, modifier = Modifier.size(30.dp))
            Spacer(Modifier.height(14.dp))
            Text("正在接收迁移包…", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
            Spacer(Modifier.height(5.dp))
            Text(
                "保持两台手机靠近，不要锁屏。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.5.sp,
            )
            Spacer(Modifier.height(18.dp))
            MigrationButton("取消", primary = false, modifier = Modifier.width(140.dp), onClick = onCancel)
        }
    }
}

@Composable
private fun MigrationPreviewContent(
    payload: MigrationPayload,
    plan: MigrationPlan,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    BackHandler { onCancel() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onCancel, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(10.dp))
        Text("导入迁移包", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        Spacer(Modifier.height(3.dp))
        Text(
            "确认要恢复到这台手机的内容。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
        )

        Spacer(Modifier.height(14.dp))
        Card {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${payload.accounts.size}", style = NumberStyle, color = Ink.ink, fontSize = 30.sp)
                    Spacer(Modifier.height(2.dp))
                    Text("个账号", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
                }
                StatusPill("新增 ${plan.addedCount} · 更新 ${plan.updatedCount}", Ink.accent)
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            Spacer(Modifier.height(12.dp))
            Text("${plan.totalDays} 天签到记录", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text("同一天以迁移包为准", style = MaterialTheme.typography.bodySmall, color = Ink.muted, fontSize = 11.sp)
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            Spacer(Modifier.height(12.dp))
            Text("设置", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(
                settingsSummary(payload.settings),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }

        GroupLabel("账号")
        Card {
            plan.accounts.forEachIndexed { index, planned ->
                if (index > 0) {
                    HorizontalDivider(color = Ink.line, thickness = 1.dp)
                }
                val account = planned.account
                Row(
                    modifier = Modifier.padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlatformBadge(account.platform)
                    Spacer(Modifier.width(11.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(account.label, style = MaterialTheme.typography.titleMedium, color = Ink.ink)
                        Text(
                            account.platform.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = Ink.muted,
                            fontSize = 11.sp,
                        )
                    }
                    Text(
                        when (planned.action) {
                            PlannedAccount.Action.ADD -> "新增"
                            PlannedAccount.Action.UPDATE -> "更新"
                            PlannedAccount.Action.SKIP -> "跳过"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (planned.action) {
                            PlannedAccount.Action.ADD -> Ink.success
                            PlannedAccount.Action.UPDATE -> Ink.accent
                            PlannedAccount.Action.SKIP -> Ink.error
                        },
                        fontSize = 11.sp,
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        WarnNote("同账号会覆盖本机的登录态、选项和同一天记录；本机其它账号保留。平台槽位已满的账号会跳过。")
        Spacer(Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MigrationButton("导入到本机", primary = true, modifier = Modifier.weight(1f), onClick = onConfirm)
            MigrationButton("取消", primary = false, modifier = Modifier.weight(1f), onClick = onCancel)
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun MigrationResultContent(
    result: MigrationImportResult,
    payload: MigrationPayload,
    onDone: () -> Unit,
) {
    BackHandler { onDone() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onDone, contentPadding = PaddingValues(0.dp)) {
            Text("← 返回", style = MaterialTheme.typography.bodySmall, color = Ink.muted)
        }
        Spacer(Modifier.height(18.dp))
        Box(
            modifier = Modifier
                .size(74.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.success.copy(alpha = 0.15f))
                .align(Alignment.CenterHorizontally),
            contentAlignment = Alignment.Center,
        ) {
            Text("✓", color = Ink.success, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "迁移完成",
            style = MaterialTheme.typography.displayLarge,
            color = Ink.ink,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(5.dp))
        Text(
            "已恢复 ${result.added + result.updated} 个账号、${result.restoredDays} 天记录。",
            style = MaterialTheme.typography.bodySmall,
            color = Ink.muted,
            fontSize = 11.5.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        Spacer(Modifier.height(16.dp))
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "新增 ${result.added} 个 · 更新 ${result.updated} 个",
                        style = MaterialTheme.typography.titleMedium,
                        color = Ink.ink,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        "跳过 ${result.skipped.size} 个，失败 ${result.failed.size} 个",
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.muted,
                        fontSize = 11.sp,
                    )
                }
                Text("已恢复", style = MaterialTheme.typography.bodySmall, color = Ink.success, fontSize = 11.sp)
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            Spacer(Modifier.height(12.dp))
            Text("设置已应用", style = MaterialTheme.typography.titleMedium, color = Ink.ink)
            Spacer(Modifier.height(2.dp))
            Text(
                settingsSummary(payload.settings),
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                "同账号的登录态、选项与同一天记录已按迁移包更新；本机其它账号与记录保留。回到今天页就能看到这些账号。",
                style = MaterialTheme.typography.bodySmall,
                color = Ink.muted,
                fontSize = 11.sp,
            )
        }

        if (result.skipped.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            WarnNote("槽位已满，跳过：${result.skipped.joinToString("、")}。可在对应平台退出一个旧账号后重新导入。")
        }
        if (result.failed.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            WarnNote("保存失败：${result.failed.joinToString("、")}。可以重新导入，或到对应平台重新登录。")
        }

        Spacer(Modifier.height(14.dp))
        MigrationButton("完成", primary = true, modifier = Modifier.fillMaxWidth(), onClick = onDone)
        Spacer(Modifier.height(30.dp))
    }
}

/* ------------------------------------------------------------------ 弹窗与小组件 */

@Composable
private fun ExportPassphraseDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var first by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    GlassDialog(onDismissRequest = onDismiss, scrollable = true) {
        DialogTitle("设置迁移口令")
        Spacer(Modifier.height(8.dp))
        DialogBody("迁移包里有账号登录态，导入新手机时需要输入这个口令。至少 8 位，盒签不会保存它。")
        Spacer(Modifier.height(10.dp))
        PasswordField(first, { first = it; error = null }, "口令（至少 8 位）", ImeAction.Next)
        Spacer(Modifier.height(8.dp))
        PasswordField(second, { second = it; error = null }, "再输一次", ImeAction.Done)
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(4.dp))
        DialogActions(
            primary = "继续导出",
            onPrimary = {
                when {
                    first.length < MigrationCrypto.MIN_PASSPHRASE ->
                        error = "口令至少 ${MigrationCrypto.MIN_PASSPHRASE} 位"
                    first != second -> error = "两次输入的口令不一致"
                    else -> onConfirm(first)
                }
            },
            secondary = "取消",
            onSecondary = onDismiss,
        )
    }
}

@Composable
private fun ImportPassphraseDialog(
    dialog: ImportPassphrase,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var passphrase by remember(dialog.container) { mutableStateOf("") }
    var error by remember(dialog.error) { mutableStateOf(dialog.error) }
    GlassDialog(onDismissRequest = onDismiss, scrollable = true) {
        DialogTitle("输入迁移口令")
        Spacer(Modifier.height(8.dp))
        DialogBody("这个迁移包用口令加密。输入旧手机导出时设置的口令。")
        Spacer(Modifier.height(10.dp))
        PasswordField(
            value = passphrase,
            onValueChange = { passphrase = it; error = null },
            placeholder = "迁移口令",
            imeAction = ImeAction.Done,
            onDone = { if (passphrase.isNotEmpty()) onConfirm(passphrase) },
        )
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = Ink.error, fontSize = 11.5.sp)
        }
        Spacer(Modifier.height(4.dp))
        DialogActions(
            primary = "解锁",
            onPrimary = {
                if (passphrase.isEmpty()) error = "先输入口令" else onConfirm(passphrase)
            },
            secondary = "取消",
            onSecondary = onDismiss,
        )
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    imeAction: ImeAction,
    onDone: () -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        placeholder = { Text(placeholder, style = MaterialTheme.typography.bodySmall, color = Ink.muted) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Ink.raised,
            unfocusedContainerColor = Ink.raised,
            focusedBorderColor = Ink.accent,
            unfocusedBorderColor = Ink.line,
            focusedTextColor = Ink.ink,
            unfocusedTextColor = Ink.ink,
            cursorColor = Ink.accent,
        ),
        textStyle = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun MigrationButton(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .height(48.dp)
            .pressScale(source, pressedScale = 0.96f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (primary) Ink.ink else Ink.raised)
            .clickable(interactionSource = source, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (primary) Ink.onInk else Ink.ink,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun WarnNote(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.accent.copy(alpha = 0.10f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 5.dp)
                .size(7.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Ink.accent),
        )
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Ink.ink, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun PlatformBadge(platform: Platform) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Ink.raised),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            platform.label.take(1),
            style = MaterialTheme.typography.labelSmall,
            color = Ink.muted,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
        )
    }
}

/* ------------------------------------------------------------------ 预览走查 */

@Composable
private fun MigrationPreview(preview: String, onBack: () -> Unit) {
    val payload = remember { previewMigrationPayload() }
    val plan = remember(payload) { MigrationPlanner.build(previewMigrationLocal(), payload) }
    when (preview) {
        "send" -> {
            val invite = remember {
                MigrationUri.build(
                    "192.168.1.23",
                    51234,
                    MigrationUri.randomToken(),
                    MigrationCrypto.randomKey(),
                )
            }
            SendLanPreview(invite, onBack)
        }
        "scan" -> QrScannerScreen(
            preview = true,
            onBack = onBack,
            onScanned = {},
            onPickFile = onBack,
        )
        "preview" -> MigrationPreviewContent(
            payload = payload,
            plan = plan,
            onCancel = onBack,
            onConfirm = onBack,
        )
        "result" -> MigrationResultContent(
            result = MigrationImportResult(
                added = plan.addedCount,
                updated = plan.updatedCount,
                skipped = emptyList(),
                failed = emptyList(),
                restoredDays = plan.totalDays,
                pushChannels = payload.settings.push.size,
            ),
            payload = payload,
            onDone = onBack,
        )
        "passphrase" -> {
            MigrationHomeContent(
                summary = MigrationSummary(payload.accounts.size, plan.totalDays, payload.settings.push.size),
                onBack = onBack,
                onSendLan = {},
                onExportFile = {},
                onScan = {},
                onPickFile = {},
            )
            ExportPassphraseDialog(onDismiss = onBack, onConfirm = { onBack() })
        }
        else -> MigrationHomeContent(
            summary = MigrationSummary(payload.accounts.size, plan.totalDays, payload.settings.push.size),
            onBack = onBack,
            onSendLan = {},
            onExportFile = {},
            onScan = {},
            onPickFile = {},
        )
    }
}

private fun previewMigrationPayload(): MigrationPayload {
    fun dayAt(day: Int): Long = Calendar.getInstance().apply {
        clear()
        set(2026, Calendar.DECEMBER, day, 9, 10)
    }.timeInMillis

    val accounts = ArrayList<MigrationAccount>()
    var index = 0
    Platform.entries.forEach { platform ->
        val count = when (platform) {
            Platform.HEYBOX, Platform.BILIBILI -> 2
            else -> 1
        }
        repeat(count) { slot ->
            val days = if (index < 5) 10 else 9
            val id = when (platform) {
                Platform.HEYBOX -> "1000${slot + 1}"
                Platform.BILIBILI -> "2000${slot + 2}"
                else -> "${platform.id}-3000${slot + 1}"
            }
            val alias = when (platform) {
                Platform.HEYBOX -> listOf("夜航", "备用号")[slot]
                Platform.BILIBILI -> listOf("B站号", "小号")[slot]
                else -> "${platform.label}号"
            }
            val records = (1..days).map { day ->
                RunRecord.fromPlatform(
                    at = dayAt(day),
                    platform = platform,
                    success = true,
                    summary = "预览",
                    rewards = mapOf("coin" to 100L),
                )
            }
            accounts += MigrationAccount(
                platform = platform,
                slot = slot,
                accountId = id,
                displayName = if (platform == Platform.HEYBOX) null else "${platform.label}用户${slot + 1}",
                alias = alias,
                paused = false,
                expiresAt = null,
                heybox = if (platform == Platform.HEYBOX) {
                    MigrationHeyboxCredential(id, "preview-pkey", "preview-device", "preview-token")
                } else {
                    null
                },
                cookies = if (platform == Platform.HEYBOX) null else mapOf("SESSDATA" to "preview"),
                options = if (platform == Platform.HEYBOX) null else PlatformOptions.defaultFor(platform),
                shares = if (platform == Platform.HEYBOX) setOf("1") else emptySet(),
                records = records,
            )
            index++
        }
    }
    return MigrationPayload(
        version = "2.7.0",
        createdAt = 1_766_000_000_000L,
        accounts = accounts,
        settings = MigrationSettings(
            scheduled = true,
            startHour = 9,
            endHour = 21,
            windowBias = "early",
            hideFromRecents = false,
            appearance = "auto",
            successNotify = true,
            nightQuiet = true,
            pushDigest = true,
            push = listOf(
                MigrationPush(
                    PushKind.WeCom,
                    "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=preview",
                    null,
                    true,
                ),
                MigrationPush(
                    PushKind.Feishu,
                    "https://open.feishu.cn/open-apis/bot/v2/hook/preview",
                    "preview-secret",
                    true,
                ),
            ),
        ),
        order = accounts.map { "${it.platform.id}:${it.accountId}" },
        deviceIds = mapOf("mihoyo" to "preview-mihoyo", "skland" to "preview-skland"),
    )
}

private fun previewMigrationLocal(): List<LocalAccount> = listOf(
    LocalAccount(Platform.HEYBOX, 0, "10001", "夜航"),
    LocalAccount(Platform.BILIBILI, 0, "20002", "B站号"),
)

/* ------------------------------------------------------------------ 工具 */

private fun MigrationPayload.toSharedSettings(): SharedSettings = SharedSettings(
    scheduled = settings.scheduled,
    startHour = settings.startHour,
    endHour = settings.endHour,
    shares = emptySet(),
    hideFromRecents = settings.hideFromRecents,
    appearance = settings.appearance,
    successNotify = settings.successNotify,
    nightQuiet = settings.nightQuiet,
    pushDigest = settings.pushDigest,
    windowBias = settings.windowBias,
    platformOptions = emptyMap(),
)

private fun settingsSummary(settings: MigrationSettings): String {
    val schedule = if (settings.scheduled) {
        "定时 ${hourLabel(settings.startHour)}–${hourLabel(settings.endHour)}"
    } else {
        "定时关闭"
    }
    val appearance = when (settings.appearance) {
        "light" -> "白天"
        "dark" -> "夜间"
        else -> "跟随系统"
    }
    val push = if (settings.push.isEmpty()) "无推送渠道" else "推送渠道 ${settings.push.size} 个"
    return "$schedule · 外观$appearance · $push"
}

private fun defaultMigrationFileName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())
    return "盒签迁移-$stamp.hbkm"
}

private fun readBytesLimited(context: Context, uri: Uri, max: Int): ByteArray {
    val input = context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取文件")
    return input.use { stream ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > max) throw IOException("文件过大")
            out.write(buffer, 0, read)
        }
        out.toByteArray()
    }
}
