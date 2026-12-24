package com.heybox.checkin.data

import android.content.Context
import com.heybox.checkin.core.HeyboxClient
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.core.HeyboxApiException
import com.heybox.checkin.core.LoginApi
import com.heybox.checkin.core.TaskParser
import com.heybox.checkin.device.DeviceTokenProvider
import com.heybox.checkin.device.OfficialDeviceIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 发码被拒时给用户看的说法。
 *
 * 抽成纯函数是为了能单测：登录页的提示文案是这个功能唯一的「成功标准」，
 * 写错了用户只会看到一句莫名其妙的话。
 */
internal fun sendCodeHint(error: HeyboxApiException): String = when {
    error.captchaRequired -> "小黑盒要求先做人机验证，这次短信没发出来。" +
        "先用官方小黑盒 App 登录一次这个手机号，再回来点获取验证码；或过几分钟再试。"

    error.rateLimited -> "发码太频繁，请过一分钟再试"
    else -> error.message ?: "接口未成功"
}

/**
 * 短信验证码登录。备用机不插卡，所以流程是：这台机发码 → 主手机收码 → 回来填。
 * 全程只需要验证码，不处理人机验证；上游要人机验证时，换成用户能照做的提示再抛给界面。
 */
class LoginFlow(private val context: Context, private val store: SessionStore) {

    suspend fun requestCode(rawPhone: String): String = withContext(Dispatchers.IO) {
        val phone = LoginApi.normalizePhone(rawPhone)
        // 官方 App 在同一台手机上登录时，直接复用它的真实 device_id 和原生令牌；
        // 这样登录请求和后续签到看起来就是同一台官方设备。
        val official = OfficialDeviceIdentity(context).read()
        if (official != null) {
            store.saveOfficialIdentity(official.deviceId, official.token)
            AppLog.info(context, "login", "使用官方 App 设备身份 deviceId长度=${official.deviceId.length}")
        }
        // 没有官方身份时再走原来的路径：缓存 → 已登录账号 → 网页 SDK
        val cached = store.deviceToken()?.takeIf { TOKEN_PATTERN.matches(it) }
        val token = official?.token
            ?: cached
            ?: store.load()?.session?.tokenId?.takeIf { TOKEN_PATTERN.matches(it) }
            ?: DeviceTokenProvider(context).fetch()
        // 拿到就存：跑一次官方指纹要十几秒，验证失败重来时不必再跑
        if (official == null && cached == null) {
            runCatching { store.setDeviceToken(token) }
        }
        AppLog.info(
            context,
            "login",
            "准备发码 令牌来源=${when {
                official != null -> "官方App"
                cached != null -> "缓存"
                else -> "新采集"
            }}",
        )
        val config = LoginApi.pendingConfig(
            deviceModel = android.os.Build.MODEL ?: "unknown",
            osVersion = android.os.Build.VERSION.RELEASE ?: "unknown",
            token = token,
            deviceId = official?.deviceId ?: java.util.UUID.randomUUID().toString(),
            widthDp = SessionStore.screenWidthDp(context),
        )
        try {
            LoginApi.sendCode(HeyboxClient(config, LoggingTransport(context)), phone)
        } catch (e: HeyboxApiException) {
            // 上游说「要人机验证」时短信其实没发出去；给一句用户能照做的提示，
            // 别只把「接口未成功」丢过去让人猜。
            AppLog.warn(context, "login", "发码被拒 status=${e.status} 上游=${e.upstreamMessage}")
            throw IllegalStateException(sendCodeHint(e))
        }
        pending = config
        pendingPhone = phone
        AppLog.info(context, "login", "验证码已发送 尾号=${phone.takeLast(4)}")
        "验证码已发送至尾号 ${phone.takeLast(4)}"
    }

    suspend fun verify(code: String): HeyboxConfig = withContext(Dispatchers.IO) {
        val config = pending ?: throw IllegalStateException("请先获取验证码")
        val phone = pendingPhone ?: throw IllegalStateException("请先获取验证码")
        val client = HeyboxClient(config, LoggingTransport(context))
        val result = client.unwrap("/account/login_code/", LoginApi.verifyCode(client, phone, code))

        val account = result.optJSONObject("profile")?.opt("heybox_id")?.toString().orEmpty()
        val userid = result.optJSONObject("account_detail")?.opt("userid")?.toString().orEmpty()
        val pkey = result.optString("pkey")
        if (!account.all { it.isDigit() } || account.isEmpty() || account != userid || pkey.isEmpty()) {
            AppLog.error(
                context,
                "login",
                "登录响应校验失败 账号=${account.takeLast(4)} userid一致=${account == userid} pkey非空=${pkey.isNotEmpty()}",
            )
            throw IllegalStateException("登录响应中的账号或凭据无效，原配置已保留")
        }

        val authenticated = config.copy(session = config.session.copy(heyboxId = account, pkey = pkey))
        // 登录时只校验账号与基础结构，不要求分享任务存在：分享默认关闭，不能挡住纯签到。
        TaskParser.snapshot(HeyboxClient(authenticated).tasksResult(), account, emptySet())
        store.save(authenticated)
        pending = null
        pendingPhone = null
        AppLog.info(context, "login", "登录成功 账号尾号=${account.takeLast(4)}")
        authenticated
    }

    fun cancel() {
        pending = null
        pendingPhone = null
    }

    /** 发过码还没验证：进程被杀后为 false，界面据此解锁重发，而不是让用户永远填不了码。 */
    fun hasPending(): Boolean = pending != null

    private companion object {
        // 发码到验证之间要跨 Activity 重建（旋屏、跳去短信 App 取码再回来）：
        // 状态挂类级，跟进程走；verify 成功或 cancel 时清掉
        var pending: HeyboxConfig? = null
        var pendingPhone: String? = null

        val TOKEN_PATTERN = Regex("^B[A-Za-z0-9+/=_-]{88}$")
    }
}
