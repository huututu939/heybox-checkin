package com.heybox.checkin.core.script

import android.content.Context
import com.heybox.checkin.core.HttpTransport
import com.heybox.checkin.core.Transport
import com.heybox.checkin.core.platform.PlatformRunResult
import com.heybox.checkin.core.recipe.NetworkGuard
import com.heybox.checkin.data.AppLog
import com.heybox.checkin.data.FailureKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.InetAddress

/**
 * 脚本执行器。
 *
 * 脚本是一个接收 `host` 的 async 函数体，返回结果对象
 * `{ summary?, tasks?, rewards?, balance? }`。
 * 宿主能力：`host.http(req)` / `host.sleep(ms)`（Promise）、`host.crypto.*`、`host.kv.get/set/remove`、
 * `host.log(...)`、`host.credentials`、`host.now`；网络请求全部经 [ScriptHost] 校验并复用现有 Transport。
 */
internal object ScriptRunner {

    suspend fun runDaily(
        context: Context,
        script: Script,
        credentials: Map<String, String>,
        transport: Transport = HttpTransport,
        onStage: (String) -> Unit = {},
        nowMs: Long = System.currentTimeMillis(),
        resolve: (String) -> List<InetAddress> = NetworkGuard::defaultResolve,
    ): PlatformRunResult {
        val declared = script.requiredCredentialKeys()
        val missing = declared.filter { credentials[it].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            return PlatformRunResult.failure(
                "缺少凭据：${missing.joinToString("、")}",
                FailureKind.OTHER,
            )
        }
        val passed = declared.associateWith { credentials[it].orEmpty() }
        return run(context, script, passed, transport, onStage, nowMs, resolve)
    }

    private suspend fun run(
        context: Context,
        script: Script,
        credentials: Map<String, String>,
        transport: Transport,
        onStage: (String) -> Unit,
        nowMs: Long,
        resolve: (String) -> List<InetAddress>,
    ): PlatformRunResult = withContext(Dispatchers.IO) {
        val timeoutMs = script.timeoutMs.coerceIn(SCRIPT_MIN_TIMEOUT_MS, SCRIPT_MAX_TIMEOUT_MS)
        val source = buildSource(script, credentials, nowMs)
        suspendCancellableCoroutine { cont ->
            val session = QuickJsSession()
            val host = ScriptHost(
                context = context,
                script = script,
                credentials = credentials,
                transport = transport,
                deadlineEpochMs = System.currentTimeMillis() + timeoutMs,
                onStage = onStage,
                complete = { id, ok, payload -> session.completeHttp(id, ok, payload) },
                resolve = resolve,
            )
            cont.invokeOnCancellation { runCatching { session.cancel() } }
            val outcome = try {
                AppLog.withRuntimeSecrets(credentials.values.toList()) {
                    try {
                        val json = session.eval(
                            source = source,
                            timeoutMs = timeoutMs,
                            memoryLimitBytes = QuickJsSession.DEFAULT_MEMORY_LIMIT_BYTES,
                            stackLimitBytes = QuickJsSession.DEFAULT_STACK_LIMIT_BYTES,
                            host = host,
                        )
                        val result = parseResult(json, host)
                        val updates = host.credentialUpdates()
                        if (result.success && updates.isNotEmpty()) {
                            val cookies = updates.filterKeys { script.credential.isCookie(it) }
                            val secrets = updates.filterKeys { script.credential.isSecret(it) }
                            result.copy(
                                refreshedCookies = cookies.takeIf { it.isNotEmpty() },
                                refreshedSecrets = secrets.takeIf { it.isNotEmpty() },
                            )
                        } else {
                            result
                        }
                    } catch (e: QuickJsException) {
                        failureFor(e, host)
                    }
                }
            } finally {
                host.close()
                session.close()
            }
            if (cont.isActive) cont.resume(outcome, onCancellation = null)
        }
    }

    private fun failureFor(e: QuickJsException, host: ScriptHost): PlatformRunResult {
        val kind = host.failureKind()
        return when (e.kind) {
            QuickJsError.TIMEOUT -> PlatformRunResult.failure("脚本执行超时", FailureKind.STALLED)
            QuickJsError.CANCELLED -> PlatformRunResult.failure("脚本已取消", FailureKind.OTHER)
            QuickJsError.OUT_OF_MEMORY -> PlatformRunResult.failure("脚本内存超限", FailureKind.OTHER)
            QuickJsError.STACK_OVERFLOW -> PlatformRunResult.failure("脚本递归过深", FailureKind.OTHER)
            QuickJsError.SCRIPT -> PlatformRunResult.failure(
                "脚本错误：${AppLog.redact(e.message.orEmpty()).take(120)}",
                kind,
                sessionExpired = kind == FailureKind.SESSION,
            )
        }
    }

    private fun buildSource(
        script: Script,
        credentials: Map<String, String>,
        nowMs: Long,
    ): String {
        val hostJson = JSONObject().apply {
            put("credentials", JSONObject().apply { credentials.forEach { (k, v) -> put(k, v) } })
            put("now", nowMs)
        }.toString()
        return buildString {
            append("(function() {\n")
            append("const __hostData = JSON.parse(").append(JSONObject.quote(hostJson)).append(");\n")
            append("function __hbCall(method, args) {\n")
            append("  const out = JSON.parse(__hb_sync(method, JSON.stringify(args || [])));\n")
            append("  if (!out || !out.ok) throw new Error((out && out.error) || '宿主调用失败');\n")
            append("  return out.value;\n")
            append("}\n")
            append("const host = {\n")
            append("  credentials: __hostData.credentials,\n")
            append("  now: __hostData.now,\n")
            append("  http: function(req) { return __hb_http(JSON.stringify(req || {})).then(")
            append("function(s) { return JSON.parse(s); }, ")
            append("function(e) { throw new Error(e && e.message ? e.message : String(e)); }); },\n")
            append("  sleep: function(ms) { return __hb_sleep(Number(ms)).then(")
            append("function() {}, ")
            append("function(e) { throw new Error(e && e.message ? e.message : String(e)); }); },\n")
            append("  log: function() { const args = Array.prototype.slice.call(arguments)")
            append(".map(function(x) { return typeof x === 'string' ? x : JSON.stringify(x); }); ")
            append("__hbCall('log', args); },\n")
            append("  crypto: {\n")
            append("    md5: function(s) { return __hbCall('crypto.md5', [String(s)]); },\n")
            append("    sha1: function(s) { return __hbCall('crypto.sha1', [String(s)]); },\n")
            append("    sha256: function(s) { return __hbCall('crypto.sha256', [String(s)]); },\n")
            append("    hmacMd5: function(s, k) { return __hbCall('crypto.hmacMd5', [String(s), String(k)]); },\n")
            append("    hmacSha256: function(s, k) { return __hbCall('crypto.hmacSha256', [String(s), String(k)]); },\n")
            append("    base64Encode: function(s) { return __hbCall('crypto.base64Encode', [String(s)]); },\n")
            append("    base64Decode: function(s) { return __hbCall('crypto.base64Decode', [String(s)]); },\n")
            append("    base64UrlEncode: function(s) { return __hbCall('crypto.base64UrlEncode', [String(s)]); },\n")
            append("    urlEncode: function(s) { return __hbCall('crypto.urlEncode', [String(s)]); },\n")
            append("    aesCbcEncrypt: function(t, k, iv) { return __hbCall('crypto.aesCbcEncrypt', [String(t), String(k), String(iv)]); },\n")
            append("    aesCbcDecrypt: function(c, k, iv) { return __hbCall('crypto.aesCbcDecrypt', [String(c), String(k), String(iv)]); },\n")
            append("    aesEcbEncrypt: function(t, k) { return __hbCall('crypto.aesEcbEncrypt', [String(t), String(k)]); },\n")
            append("    aesEcbDecrypt: function(c, k) { return __hbCall('crypto.aesEcbDecrypt', [String(c), String(k)]); },\n")
            append("    randomHex: function(n) { return __hbCall('crypto.randomHex', [Number(n) | 0]); }\n")
            append("  },\n")
            append("  updateCredential: function(k, v) { __hbCall('credential.set', [String(k), String(v)]); },\n")
            append("  kv: {\n")
            append("    get: function(k) { return __hbCall('kv.get', [String(k)]); },\n")
            append("    set: function(k, v) { __hbCall('kv.set', [String(k), String(v)]); },\n")
            append("    remove: function(k) { __hbCall('kv.remove', [String(k)]); }\n")
            append("  }\n")
            append("};\n")
            append("return Promise.resolve((async function(host) {\n\"use strict\";\n")
            append(script.script)
            append("\n})(host)).then(function(r) { return JSON.stringify(r === undefined ? null : r); });\n")
            append("})()")
        }
    }

    private fun parseResult(json: String, host: ScriptHost): PlatformRunResult {
        if (json.isBlank() || json == "null" || json == "undefined") {
            return PlatformRunResult.failure("脚本没有返回结果对象", FailureKind.OTHER)
        }
        val obj = runCatching { JSONObject(json) }.getOrElse {
            return PlatformRunResult.failure("脚本返回的结果不是 JSON 对象", FailureKind.OTHER)
        }
        val explicitSuccess = obj.opt("success")
        val failed = explicitSuccess is Boolean && !explicitSuccess
        val summary = AppLog.redact(obj.optString("summary")).trim().take(200)
        if (failed) {
            val message = summary.ifEmpty { "脚本执行失败" }
            val kind = host.failureKind()
            return PlatformRunResult.failure(message, kind, sessionExpired = kind == FailureKind.SESSION)
        }
        val tasks = LinkedHashMap<String, String>()
        obj.optJSONObject("tasks")?.let { raw ->
            val keys = raw.keys()
            var count = 0
            while (keys.hasNext() && count < 50) {
                val rawKey = keys.next()
                val state = raw.optString(rawKey)
                if (state in TASK_STATES) tasks[AppLog.redact(rawKey).take(64)] = state
                count++
            }
        }
        val rewards = LinkedHashMap<String, Long>()
        obj.optJSONObject("rewards")?.let { raw ->
            val keys = raw.keys()
            var count = 0
            while (keys.hasNext() && count < 30) {
                val rawKey = keys.next()
                rewards[AppLog.redact(rawKey).take(64)] =
                    raw.optLong(rawKey).coerceIn(-1_000_000_000L, 1_000_000_000L)
                count++
            }
        }
        val balance = if (obj.has("balance")) obj.optLong("balance").coerceAtLeast(0L) else null
        return PlatformRunResult(
            success = true,
            summary = summary.ifEmpty { "脚本执行完成" },
            tasks = tasks,
            rewards = rewards,
            balance = balance,
        )
    }

    private val TASK_STATES = setOf("waiting", "executed", "finish", "failed", "skipped")
}
