package com.heybox.checkin.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.heybox.checkin.R
import com.heybox.checkin.core.platform.Platforms
import com.heybox.checkin.core.script.ScriptRunner
import com.heybox.checkin.data.AgentApi
import com.heybox.checkin.data.AgentAuditLog
import com.heybox.checkin.data.AgentModeState
import com.heybox.checkin.data.AgentProtocol
import com.heybox.checkin.data.AgentServer
import com.heybox.checkin.data.AndroidAgentRepository
import com.heybox.checkin.data.MigrationLan
import com.heybox.checkin.ui.MainActivity
import kotlinx.coroutines.runBlocking
import java.net.InetAddress

/**
 * Agent 模式的前台服务：绑定当前 Wi-Fi 的 IPv4 与随机端口，运行局域网接口。
 *
 * 默认关闭；用户手动开启后一直运行到手动停止（Android 15+ dataSync 前台服务
 * 每天 6 小时上限，到点系统回调 onTimeout，我们自动关闭并记下原因）。
 */
class AgentService : Service() {

    private var server: AgentServer? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (server != null) {
            updateNotification()
            return START_NOT_STICKY
        }
        startForeground(Notifications.AGENT_ID, buildNotification())
        startServer()
        return START_NOT_STICKY
    }

    private fun startServer() {
        val lan = MigrationLan.preferred()
        if (lan == null) {
            AgentModeState.lastError = "没有可用的局域网地址，请先连接 Wi-Fi"
            stopSelf()
            return
        }
        try {
            val token = AgentProtocol.generateToken()
            val api = AgentApi(
                repo = AndroidAgentRepository(this),
                appVersion = com.heybox.checkin.BuildConfig.VERSION_NAME,
                runScript = { script, credentials ->
                    runBlocking {
                        ScriptRunner.runDaily(
                            context = this@AgentService,
                            script = script,
                            credentials = credentials,
                            transport = Platforms.transport(this@AgentService),
                        )
                    }
                },
            )
            AgentAuditLog.clear()
            val srv = AgentServer(
                api = api,
                token = token,
                bindAddress = InetAddress.getByName(lan.address),
                port = 0,
                onConnectionChanged = { host ->
                    AgentModeState.connectedHost = host
                    AgentModeState.connectedSince = if (host != null) System.currentTimeMillis() else 0L
                    runCatching { updateNotification() }
                },
                onError = { message ->
                    AgentModeState.lastError = message
                },
            )
            server = srv
            AgentModeState.running = true
            AgentModeState.pairingUri = srv.pairingUri
            AgentModeState.lanAddress = lan.address
            AgentModeState.connectedHost = null
            AgentModeState.connectedSince = 0L
            AgentModeState.lastError = null
            AgentModeState.api = api
            srv.start()
            updateNotification()
        } catch (e: Exception) {
            AgentModeState.lastError = "启动失败：${e.message?.take(60) ?: e.javaClass.simpleName}"
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int) {
        onTimeout(startId, 0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AgentModeState.lastError = "系统前台服务时限已到，Agent 模式自动关闭"
        stopSelf()
    }

    override fun onDestroy() {
        runCatching { server?.close() }
        server = null
        val error = AgentModeState.lastError
        AgentModeState.reset()
        AgentModeState.lastError = error
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Agent 模式", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "局域网 Agent 接口的运行状态"
                },
            )
        }
    }

    private fun buildNotification(): android.app.Notification {
        ensureChannel()
        val connected = AgentModeState.connectedHost
        val text = when {
            connected != null -> "已连接 · $connected"
            AgentModeState.lastError != null -> AgentModeState.lastError ?: ""
            else -> "等待连接 · 复制配对串给电脑 Agent"
        }
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_checkin)
            .setContentTitle("Agent 模式运行中")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .addAction(0, "停止", stop)
            .build()
    }

    private fun updateNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(Notifications.AGENT_ID, buildNotification())
        }
    }

    companion object {
        const val ACTION_START = "com.heybox.checkin.action.AGENT_START"
        const val ACTION_STOP = "com.heybox.checkin.action.AGENT_STOP"
        private const val CHANNEL_ID = "agent_mode"

        fun start(context: Context) {
            val intent = Intent(context, AgentService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AgentService::class.java))
        }
    }
}
