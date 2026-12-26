package com.heybox.checkin.work

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.TileService
import com.heybox.checkin.R
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.ui.MainActivity

/**
 * 快捷设置里的「盒签」磁贴。
 *
 * 磁贴在系统面板里，不属于盒签的界面：它只显示今天的进度，并提供两个动作——
 * 还有账号没签就直接在后台开跑，全部签完了就打开 App 到今天页。
 *
 * 判断口径与 App 内完全一致（见 `data/AccountTargets.kt`），不会出现
 * 「磁贴说还有 5 个、App 里说都签完了」这种分歧。
 */
class CheckInTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        val pending = AccountRegistry.pendingRefs(this)
        if (pending.isEmpty()) {
            openApp()
            return
        }
        try {
            CheckInService.startAll(this)
        } catch (e: Exception) {
            // Android 12+ 后台起前台服务可能被系统拒绝：退回到打开 App，
            // 让用户自己在里面点一下，不要什么都不做。
            openApp()
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val state = describeTile(AccountRegistry.todayProgress(this), RunState.running.value)
        tile.label = "盒签"
        // 副标题是 API 29 才有的；更早的机型只有标题那一行
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = state.subtitle
        }
        tile.state = state.state
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_checkin)
        tile.updateTile()
    }

    /**
     * 打开盒签的今天页。
     *
     * Android 14 起 Intent 那个重载会直接抛异常，只能用 PendingIntent 版本；
     * 更早的机型没有 PendingIntent 版本，只能继续用 Intent——两边都得留。
     */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        // Android 14 起这个重载会直接抛异常，只能用 PendingIntent 那一个；
        // 更早的机型没有 PendingIntent 版本，只能继续用 Intent。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                RequestCodes.TILE_OPEN,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        /** 执行结束或账号有变化时，让系统重新问一次磁贴要显示什么。 */
        fun requestRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context,
                    ComponentName(context, CheckInTileService::class.java),
                )
            }
        }
    }
}