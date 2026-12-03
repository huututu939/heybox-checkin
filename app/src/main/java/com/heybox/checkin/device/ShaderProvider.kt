package com.heybox.checkin.device

import android.content.Context
import com.heybox.checkin.core.HeyboxClient
import com.heybox.checkin.core.LoggingTransport
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Base64

/**
 * 复用官方 App 的 shader 下发流程：
 * `GET /account/getui/fix` 返回 `{ code, version }`，官方启动时拉一次，
 * `_rnd` 的前缀用返回的 version。盒签以前把 14 写死，服务端一换 shader
 * 就会一直用旧值；这里拿到就缓存，拿不到继续用内置 14，不阻塞签到。
 */
class ShaderProvider(private val context: Context) {

    suspend fun refresh(store: SessionStore = SessionStore(context)): String? = withContext(Dispatchers.IO) {
        val config = store.load() ?: return@withContext null
        runCatching {
            val client = HeyboxClient(config, LoggingTransport(context, tag = "shader"))
            val result = client.shaderFixResult()
            val version = result.opt("version")?.toString()?.trim()
                ?.takeIf { it.isNotEmpty() && it != "null" }
                ?: return@runCatching null
            val codeText = result.optString("code").trim()
            if (codeText.isEmpty()) return@runCatching null
            val code = Base64.getMimeDecoder().decode(codeText)
            if (code.size < 64) return@runCatching null
            store.saveShader(version, code)
            AppLog.info(
                context,
                "shader",
                "服务端 shader version=$version code=${code.size}B sha=${store.shaderCodeSha()?.take(12)}",
            )
            version
        }.onFailure {
            AppLog.warn(context, "shader", "拉取 shader 失败：${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }
}
