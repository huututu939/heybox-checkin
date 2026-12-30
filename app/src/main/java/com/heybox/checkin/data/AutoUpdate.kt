package com.heybox.checkin.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Wi-Fi 下自动预下载新版本：检查到更新后先把包下好，用户回来只需点一次「安装」。
 *
 * 两点与弹窗里的手动下载不同：
 * - 只在**非计费网络**下自动开始（流量党不白耗），移动网络仍由用户主动点；
 * - 下载任务挂在单例的进程级作用域上，不跟着弹窗或页面的生命周期走——切到记录/设置、
 *   关掉弹窗都不会把下到一半的包丢掉。进程被杀时文件由 [ApkInstaller] 的缓存规则兜底。
 */
internal object AutoUpdate {

    enum class Phase { IDLE, DOWNLOADING, DONE, FAILED }

    data class State(
        val tag: String = "",
        val phase: Phase = Phase.IDLE,
        val progress: Float? = null,
        /** 当前线路的域名，探测完才有值。 */
        val source: String? = null,
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /** 当前（或最近一次）下载任务对应的版本 tag；状态 tag 在跳过/等待网络时会先切到新版本。 */
    private var jobTag: String? = null

    /**
     * 检查到新版本、或用户主动点「应用内更新」时调用。
     *
     * [force] 忽略网络类型（用户自己点的）；自动调用时移动网络直接跳过。
     * 同一个版本已在下载时不会重复起任务；换了更新的版本会把旧任务作废。
     *
     * 除了页面里的 resume，网络回调（连上 Wi-Fi）也会从别的线程调进来，
     * 所以这里加锁，避免两次 start 各起一个下载任务。
     */
    @Synchronized
    fun start(context: Context, info: UpdateInfo, force: Boolean = false) {
        val app = context.applicationContext
        val url = info.apkUrl ?: return
        val current = _state.value
        if (job?.isActive == true && jobTag == info.tag) return
        // 又出了更新的版本，旧包没用了。旧任务可能正阻塞在网络读里，取消不会立刻停下；
        // 新任务要先等它真正结束（它的 catch 还会删共享的临时文件），否则两个任务会互删/互写。
        val previous = job?.takeIf { it.isActive }
        if (previous != null) previous.cancel()
        // 缓存里已有校验过的包就直接算下好；缓存被清掉时会重新下
        if (ApkInstaller.cachedApk(app, info.tag) != null) {
            _state.value = State(info.tag, Phase.DONE, progress = 1f)
            return
        }
        if (!force && !unmetered(app)) {
            // 不能把旧 tag 的「下载中」留在状态里：弹窗会一直显示下载中
            _state.value = State(info.tag, Phase.IDLE)
            return
        }

        _state.value = State(info.tag, Phase.DOWNLOADING, progress = 0f)
        jobTag = info.tag
        job = scope.launch {
            // 等被取消的旧任务彻底退出（最坏到它的网络超时），再动同一个 APK 文件
            runCatching { previous?.join() }
            val result = runCatching {
                ApkInstaller.download(
                    context = app,
                    tag = info.tag,
                    apkUrl = url,
                    shaUrl = info.shaUrl,
                    onSource = { line -> updateIfCurrent(info.tag) { copy(source = UpdateSources.label(line)) } },
                    onProgress = { p -> updateIfCurrent(info.tag) { copy(progress = p) } },
                )
            }
            result.onSuccess {
                updateIfCurrent(info.tag) { State(info.tag, Phase.DONE, progress = 1f) }
            }.onFailure { error ->
                if (error is CancellationException) return@onFailure
                updateIfCurrent(info.tag) {
                    State(info.tag, Phase.FAILED, error = error.message ?: "下载失败")
                }
            }
        }
    }

    /** 用户点了「跳过这个版本」：正在下的包也没必要留着，停掉就好。 */
    @Synchronized
    fun cancel(tag: String) {
        if (_state.value.tag != tag) return
        job?.cancel()
        job = null
        jobTag = null
        _state.value = State()
    }

    /**
     * 只有当前任务对应的版本才能改状态：换版本、跳过之后，旧任务的回调要静默丢弃。
     */
    private inline fun updateIfCurrent(
        tag: String,
        transform: State.() -> State,
    ) {
        if (_state.value.tag == tag) _state.value = _state.value.transform()
    }

    /**
     * 计费网络不自动下：8 MB 对流量党不算小。
     * 看 `NOT_METERED` 而不是只认 Wi-Fi，这样热点、以太网、不限量流量卡也算。
     */
    internal fun unmetered(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}