package com.heybox.checkin.core.script

/** QuickJS 沙箱抛出的失败分类。 */
internal enum class QuickJsError {
    TIMEOUT,
    CANCELLED,
    OUT_OF_MEMORY,
    STACK_OVERFLOW,
    SCRIPT,
}

internal class QuickJsException(
    val kind: QuickJsError,
    message: String,
) : Exception(message)

/**
 * QuickJS 沙箱入口。
 *
 * 每次 [eval] 都新建 runtime/context，设内存上限、栈上限与墙钟 deadline；
 * 纯 CPU 死循环由 QuickJS 的 interrupt handler 打断，[cancel] 可从另一线程随时取消。
 * 不加载 quickjs-libc，脚本拿不到 require / std / os / 文件系统。
 *
 * 传入 [QuickJsHost] 时，脚本里的 `host.http` / `host.sleep` / `host.crypto` / `host.kv` / `host.log`
 * 通过原生宿主桥回调；异步请求完成后由宿主线程调 [completeHttp]。
 */
internal class QuickJsSession : AutoCloseable {

    private val lock = Any()

    @Volatile
    private var handle: Long = nativeNew()

    fun eval(
        source: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        memoryLimitBytes: Long = DEFAULT_MEMORY_LIMIT_BYTES,
        stackLimitBytes: Long = DEFAULT_STACK_LIMIT_BYTES,
        host: QuickJsHost? = null,
    ): String {
        val result = withHandle { current ->
            try {
                nativeEval(current, source, timeoutMs, memoryLimitBytes, stackLimitBytes, host)
            } finally {
                if (host != null) runCatching { host.cancelAll() }
            }
        } ?: throw IllegalStateException("QuickJS 会话已关闭")
        val status = result[0]
        val value = result[1]
        if (status == "ok") return value
        val kind = when (status) {
            "timeout" -> QuickJsError.TIMEOUT
            "cancelled" -> QuickJsError.CANCELLED
            "oom" -> QuickJsError.OUT_OF_MEMORY
            "stack" -> QuickJsError.STACK_OVERFLOW
            else -> QuickJsError.SCRIPT
        }
        throw QuickJsException(kind, value)
    }

    /** 从另一线程打断正在执行的脚本（包括等待宿主 HTTP 返回时）。 */
    fun cancel() {
        withHandle { current -> nativeCancel(current) }
    }

    /** 宿主异步调用（HTTP / sleep）完成时由宿主线程回调。 */
    internal fun completeHttp(id: Long, ok: Boolean, payload: String) {
        withHandle { current -> nativeHttpDone(current, id, ok, payload) }
    }

    override fun close() {
        val current = synchronized(lock) {
            val h = handle
            handle = 0L
            h
        }
        if (current != 0L) nativeClose(current)
    }

    /**
     * 在持有原生引用期间执行调用：close() 只释放持有者那份引用，
     * 在途的 eval / cancel / completeHttp 各自持有引用，关闭后不会踩到已释放的内存。
     */
    private inline fun <T> withHandle(block: (Long) -> T): T? {
        var current = 0L
        synchronized(lock) {
            val h = handle
            if (h == 0L) return null
            nativeRetain(h)
            current = h
        }
        return try {
            block(current)
        } finally {
            nativeRelease(current)
        }
    }

    private external fun nativeNew(): Long

    private external fun nativeRetain(handle: Long)

    private external fun nativeRelease(handle: Long)

    private external fun nativeEval(
        handle: Long,
        source: String,
        timeoutMs: Long,
        memoryLimitBytes: Long,
        stackLimitBytes: Long,
        host: QuickJsHost?,
    ): Array<String>

    private external fun nativeHttpDone(handle: Long, id: Long, ok: Boolean, payload: String)

    private external fun nativeCancel(handle: Long)

    private external fun nativeClose(handle: Long)

    internal companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val DEFAULT_MEMORY_LIMIT_BYTES = 32L * 1024 * 1024
        const val DEFAULT_STACK_LIMIT_BYTES = 1024L * 1024

        init {
            System.loadLibrary("heybox_script")
        }
    }
}
