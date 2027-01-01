package com.heybox.checkin.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.data.LoginFlow
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.UpdateCheck
import com.heybox.checkin.ui.theme.AppRadius
import com.heybox.checkin.ui.theme.AppType
import com.heybox.checkin.ui.theme.Ink
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 小黑盒官网：官方 App 下载从这儿进（设备指纹 SDK 也走同一个首页）。 */
private const val HEYBOX_OFFICIAL_URL = "https://www.xiaoheihe.cn/"

/**
 * 登录页（Native）：小黑盒短信登录。
 *
 * 表单是两行玻璃面板（手机号 + 验证码），发码动作挂在手机号行右侧；
 * 主按钮是 glow 胶囊；状态、进度与旧版本/人机验证提示都在下方。
 */
@Composable
fun LoginScreen(
    context: Context,
    store: SessionStore,
    onLoggedIn: (HeyboxConfig) -> Unit,
    adding: Boolean = false,
    onCancel: (() -> Unit)? = null,
    previewCode: Boolean = false,
) {
    // 添加账号时可以返回取消；首次登录没有上一步，交给系统退出
    BackHandler(enabled = onCancel != null) { onCancel?.invoke() }

    val scope = rememberCoroutineScope()
    // store 决定凭据写到哪个账号槽位：添加第二个账号时必须跟着目标槽位重建
    val flow = remember(store) { LoginFlow(context, store) }
    // 离开登录页（取消添加 / 登录成功）时清掉发码状态，别把上一个手机号的 pending 留给下一次
    DisposableEffect(flow) {
        onDispose { flow.cancel() }
    }
    // 输入与发码状态用 Saveable：发码后旋屏 / 跳短信 App 回来，流程不能断
    var phone by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var codeSent by rememberSaveable { mutableStateOf(previewCode) }
    // 重发冷却：发过一次码就 60 秒内不许再点，失败也给 15 秒——
    // 连着点只会把上游风控越点越紧，用户反而更拿不到验证码。
    var cooldown by remember { mutableIntStateOf(0) }
    LaunchedEffect(cooldown > 0) {
        while (cooldown > 0) {
            delay(1_000L)
            cooldown -= 1
        }
    }
    val scroll = rememberScrollState()
    val codeRequester = remember { BringIntoViewRequester() }
    var codeFocused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val submitLogin: () -> Unit = submit@{
        if (busy || code.isEmpty() || !codeSent) return@submit
        keyboard?.hide()
        busy = true
        message = "登录中…"
        scope.launch {
            runCatching { flow.verify(code) }
                .onSuccess {
                    message = ""
                    onLoggedIn(it)
                }
                .onFailure {
                    if (!flow.hasPending()) {
                        // 进程被杀会把发码状态清掉（rememberSaveable 只救了界面标志）：
                        // 解锁验证码框引导重新发码，别让用户永远卡在「请先获取验证码」
                        codeSent = false
                        message = "验证码状态已失效，请重新获取"
                    } else {
                        message = "登录失败：${describe(it)}"
                    }
                }
            busy = false
        }
    }

    // 键盘弹起来时把验证码框顶进可视区：只加 imePadding 不够，
    // TextField 自己不会滚动外层 Column，这里显式滚一次。
    LaunchedEffect(codeFocused) {
        if (codeFocused) {
            delay(120)
            codeRequester.bringIntoView()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(scroll)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        if (onCancel != null) {
            BackCircleButton(onBack = onCancel)
            Spacer(Modifier.height(10.dp))
        } else {
            Spacer(Modifier.height(10.dp))
        }
        Text(
            if (adding) "添加账号" else "登录小黑盒",
            style = AppType.pageTitle,
            color = Ink.ink,
        )

        Spacer(Modifier.height(24.dp))
        ListPanel {
            NativeFieldRow(
                value = phone,
                onValueChange = { phone = it.filter { ch -> ch.isDigit() || ch == '+' } },
                label = "接收短信的手机号",
                enabled = !busy,
                keyboardType = KeyboardType.Phone,
                trailing = {
                    val canRequest = !busy && phone.length >= 6 && cooldown == 0
                    TextAction(
                        text = if (cooldown > 0) "重新获取（${cooldown}s）" else "获取验证码",
                        onClick = {
                            busy = true
                            message = "正在发送短信验证码…"
                            scope.launch {
                                runCatching { flow.requestCode(phone) }
                                    .onSuccess {
                                        message = it
                                        codeSent = true
                                        cooldown = 60
                                    }
                                    .onFailure {
                                        message = "发送失败：${describe(it)}"
                                        // 失败也缓一下：连着点只会把上游风控点得更紧
                                        cooldown = 15
                                    }
                                busy = false
                            }
                        },
                        enabled = canRequest,
                        color = Ink.accentText,
                    )
                },
            )
            RowDivider(inset = 18.dp)
            Box(Modifier.bringIntoViewRequester(codeRequester)) {
                NativeFieldRow(
                    value = code,
                    onValueChange = { code = it.filter { ch -> ch.isDigit() } },
                    label = "验证码",
                    enabled = !busy && codeSent,
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                    onImeDone = submitLogin,
                    onFocusChanged = { codeFocused = it },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        GlowButton(
            text = if (adding) "登录并添加" else "登录这台设备",
            onClick = submitLogin,
            enabled = !busy && code.isNotEmpty() && codeSent,
        )

        if (busy) {
            Spacer(Modifier.height(18.dp))
            LinearProgressIndicator(
                color = Ink.accentText,
                trackColor = Ink.well,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
        }
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            StatusLine(message)
        }
        // 设备令牌 / 版本类失败在 App 内无法自救，给一条能直接走到下载页的路。
        if (UpdateCheck.looksOutdated(message)) {
            Spacer(Modifier.height(4.dp))
            TextAction(
                text = "大概率是包太旧了，去下载页看看 →",
                onClick = { openUrl(context, UpdateCheck.RELEASES_URL) },
                color = Ink.accentText,
            )
        }
        // 小黑盒要人机验证时，盒签自己过不了这一关；给一条能走到官方 App 的路。
        if (message.contains("人机验证")) {
            Spacer(Modifier.height(4.dp))
            TextAction(
                text = "装官方小黑盒 App 登录一次，再回来取码 →",
                onClick = { openUrl(context, HEYBOX_OFFICIAL_URL) },
                color = Ink.accentText,
            )
        }

        Spacer(Modifier.height(32.dp))
        Text(
            "登录会把手机端小黑盒挤下线一次，重新登录手机端即可。",
            style = AppType.caption,
            color = Ink.ink2,
        )
    }
}

@Composable
private fun StatusLine(text: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .background(Ink.tint, RoundedCornerShape(100.dp)),
        )
        Text(text, style = AppType.note, color = Ink.ink)
    }
}
