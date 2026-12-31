package com.heybox.checkin.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.heybox.checkin.data.AccountHistory
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.BackupRestore
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.SettingsExport
import com.heybox.checkin.data.accountKey
import com.heybox.checkin.ui.theme.Ink
import com.heybox.checkin.ui.theme.NumberTiny
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 备份文件体积上限：一年 36 个账号的记录也就一两 MB，超过这个数肯定不是备份。 */
private const val MAX_IMPORT_BYTES = 8 * 1024 * 1024

/**
 * 「数据与备份」二级页：导出记录、导出/导入备份、导出/导入配置。
 *
 * 这几件事都不常用，放在设置首页会压住真正每天要看的开关，收进二级页更清爽。
 */
@Composable
internal fun DataScreen(
    store: SessionStore,
    onBack: () -> Unit,
    onImport: (com.heybox.checkin.data.SharedSettings) -> Unit,
    onHistoryChanged: () -> Unit,
    onOpenTransfer: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportText by remember { mutableStateOf<String?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<BackupRestore.Plan?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    // 导入是整段写存储：跑完之前别让返回键把页面连同协程一起撤掉，
    // 否则数据写了一半、界面也没有「已恢复」的确认
    var importing by remember { mutableStateOf(false) }
    BackHandler(enabled = !importing) { onBack() }

    val accountTail = remember { store.load()?.session?.heyboxId?.takeLast(4) }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 读文件 + 解析放 IO 线程：一年备份上百 KB，主线程读会让界面顿一下
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    // 选择器放开的是任意文件：先卡体积，别把一个几百 MB 的文件整个读进内存
                    val stream = context.contentResolver.openInputStream(uri) ?: return@runCatching null
                    val text = stream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_IMPORT_BYTES) throw java.io.IOException("文件过大")
                            out.write(buffer, 0, read)
                        }
                        out.toString("UTF-8")
                    }
                    BackupRestore.planFromText(context, text)
                }
            }
            val plan = outcome.getOrNull()
            if (plan == null) {
                importMessage = if (outcome.exceptionOrNull()?.message == "文件过大") {
                    "这个文件太大，不像是盒签备份。"
                } else {
                    "没有读到盒签备份。选「导出备份」生成的 JSON 文件。"
                }
            } else if (plan.isEmpty) {
                importMessage = if (plan.skippedAccounts > 0) {
                    "备份里有 ${plan.skippedAccounts} 个账号的历史，但本机还没登录这些账号。先在 App 里登录对应平台，再回来导入。"
                } else {
                    "备份里没有可恢复的记录：账号可能还没登录，或本机已经是最新。"
                }
            } else {
                pendingImport = plan
            }
        }
    }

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
        Text("数据与备份", style = MaterialTheme.typography.displayLarge, color = Ink.ink)
        GroupLabel("换机", first = true)
        Card {
            ChevronRow(
                text = "换机迁移",
                glyph = RowGlyph.Migration,
                note = "含登录态，口令加密",
                onClick = onOpenTransfer,
            )
        }

        GroupLabel("签到记录")
        Card {
            // 图标只说动作：导出统一向上、导入统一向下；
            // 格式用右上角的小标签说，不用再写一句「导出的是什么」。
            ChevronRow("导出签到记录", RowGlyph.Export, tag = "CSV", onClick = {
                shareHistoryCsvByAccount(context, exportAccounts(context), accountTail)
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导出备份", RowGlyph.Export, tag = "JSON", onClick = {
                shareHistoryJsonByAccount(context, exportAccounts(context), accountTail)
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导入备份", RowGlyph.Import, tag = "JSON", onClick = {
                // 文件选择器在系统侧：「最近任务隐藏」开启时离开瞬间任务可能被结束，
                // 选完回来回调就丢了——和其他外部跳转一样先置位
                MainActivity.skipHideOnLeave = true
                pickBackup.launch(arrayOf("*/*"))
            })
        }

        GroupLabel("偏好设置")
        Card {
            ChevronRow("导出配置", RowGlyph.Export, onClick = {
                exportText = SettingsExport.encode(SettingsExport.read(context, store))
            })
            HorizontalDivider(color = Ink.line, thickness = 1.dp)
            ChevronRow("导入配置", RowGlyph.Import, onClick = { importOpen = true })
        }

        Spacer(Modifier.height(30.dp))
    }

    exportText?.let { text ->
        GlassDialog(onDismissRequest = { exportText = null }, scrollable = true) {
            DialogTitle("导出配置")
            Spacer(Modifier.height(8.dp))
            DialogBody("含定时、外观、通知这些偏好和各平台的账号选项，不含账号、密钥与推送地址。")
            Spacer(Modifier.height(10.dp))
            SelectionContainer {
                Text(text, style = NumberTiny, color = Ink.ink, fontSize = 11.sp, lineHeight = 17.sp)
            }
            DialogActions(
                primary = "复制",
                onPrimary = {
                    copyText(context, "盒签配置", text)
                    exportText = null
                },
                secondary = "关闭",
                onSecondary = { exportText = null },
            )
        }
    }

    if (importOpen) {
        val decoded = remember { SettingsExport.decode(readClipText(context).orEmpty()) }
        GlassDialog(onDismissRequest = { importOpen = false }) {
            DialogTitle("导入配置")
            Spacer(Modifier.height(8.dp))
            if (decoded == null) {
                DialogBody("剪贴板里没有盒签配置。先在旧机器的「导出配置」里复制一段，再回来。")
                DialogActions(
                    primary = "知道了",
                    onPrimary = { importOpen = false },
                    secondary = null,
                )
            } else {
                DialogBody(
                    "将导入：\n" +
                        "每天自动签到 ${if (decoded.scheduled) "开启" else "关闭"}\n" +
                        "执行时段 ${hourLabel(decoded.startHour)} – ${hourLabel(decoded.endHour)}\n" +
                        "抽签样式 ${if (decoded.windowBias == SessionStore.WINDOW_BIAS_EARLY) "尽量早上" else "全天散布"}\n" +
                        "分享任务 ${decoded.shares.size} 项\n" +
                        "最近任务隐藏 ${if (decoded.hideFromRecents) "开启" else "关闭"}\n" +
                        "成功通知 ${if (decoded.successNotify) "开启" else "关闭"} · 夜间静音 ${if (decoded.nightQuiet) "开启" else "关闭"}\n" +
                        "外观 ${when (decoded.appearance) { "light" -> "白天"; "dark" -> "夜间"; else -> "跟随系统" }}" +
                        // 只有本机真有对应平台账号时，这些选项才写得进去
                        if (decoded.platformOptions.isEmpty()) "" else
                            "\n平台选项 ${decoded.platformOptions.size} 个账号",
                )
                DialogActions(
                    primary = "导入",
                    onPrimary = {
                        importOpen = false
                        onImport(decoded)
                    },
                    secondary = "取消",
                    onSecondary = { importOpen = false },
                )
            }
        }
    }

    pendingImport?.let { plan ->
        GlassDialog(onDismissRequest = { pendingImport = null }) {
            DialogTitle("导入备份")
            Spacer(Modifier.height(8.dp))
            DialogBody(
                buildString {
                    append("备份里有 ${plan.accountCount} 个账号、${plan.recordDays} 天记录")
                    if (plan.totalDays > 0) {
                        append("，其中 ${plan.totalDays} 天本机还没有")
                    } else {
                        append("（本机都有）")
                    }
                    append("：\n")
                    plan.matches.forEach { match ->
                        append("· ${match.label} ${match.records.size} 天")
                        if (match.newDays > 0) append("（新增 ${match.newDays} 天）")
                        append("\n")
                    }
                    if (plan.skippedDays > 0) {
                        append("\n另有 ${plan.skippedDays} 天属于未登录的账号，登录后再导入。")
                    }
                    append("\n\n同一天已有记录会被备份里的版本覆盖。")
                },
            )
            DialogActions(
                primary = "导入",
                onPrimary = {
                    pendingImport = null
                    importing = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                BackupRestore.apply(context, plan, overwrite = true)
                            }
                            onHistoryChanged()
                            importMessage = buildString {
                                append("已恢复 ${plan.accountCount} 个账号、${plan.recordDays} 天记录。")
                                if (plan.skippedDays > 0) {
                                    append("\n另有 ${plan.skippedDays} 天属于未登录的账号，先登录再导入。")
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            importMessage = "导入失败：${describe(e)}，原有记录未受影响。"
                        } finally {
                            importing = false
                        }
                    }
                },
                secondary = "取消",
                onSecondary = { pendingImport = null },
            )
        }
    }

    if (importing) {
        GlassDialog(onDismissRequest = {}) {
            DialogTitle("导入备份")
            Spacer(Modifier.height(8.dp))
            DialogBody("正在恢复记录，请稍候…")
        }
    }

    importMessage?.let { message ->
        GlassDialog(onDismissRequest = { importMessage = null }) {
            DialogTitle("导入备份")
            Spacer(Modifier.height(8.dp))
            DialogBody(message)
            DialogActions(
                primary = "知道了",
                onPrimary = { importMessage = null },
                secondary = null,
            )
        }
    }
}


/** 导出用：把所有账号的历史按账号分组，空历史的账号跳过。 */
private fun exportAccounts(context: android.content.Context): List<AccountHistory> =
    AccountRegistry.all(context).mapNotNull { entry ->
        val records = AccountRegistry.history(context, entry.ref)
        if (records.isEmpty()) return@mapNotNull null
        val accountId = AccountRegistry.identity(context, entry.ref) ?: "slot${entry.slot}"
        val recipeYaml = if (entry.platform == com.heybox.checkin.data.Platform.CUSTOM) {
            com.heybox.checkin.data.CustomStore(context).accounts()
                .firstOrNull { it.recipeId == accountId }?.yaml
        } else {
            null
        }
        AccountHistory(
            key = accountKey(entry.platform, accountId),
            platform = entry.platform,
            accountId = accountId,
            label = entry.label,
            records = records,
            recipeYaml = recipeYaml,
        )
    }
