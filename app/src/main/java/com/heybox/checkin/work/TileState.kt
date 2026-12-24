package com.heybox.checkin.work

import android.service.quicksettings.Tile
import com.heybox.checkin.data.TodayProgress

/**
 * 磁贴上显示什么。
 *
 * 磁贴画在系统面板里，没有盒签的界面；文案与桌面小组件共用同一份
 * 「今天该签谁」的口径（见 `data/AccountTargets.kt`）。
 */
internal data class TileState(
    /** 磁贴副标题：一句话说清今天签到的情况。 */
    val subtitle: String,
    /** 系统磁贴状态：[Tile.STATE_INACTIVE] / [Tile.STATE_ACTIVE] / [Tile.STATE_UNAVAILABLE]。 */
    val state: Int,
)

/** 把当天进度折成磁贴的样子。 */
internal fun describeTile(progress: TodayProgress, running: Boolean): TileState = when {
    running -> TileState("签到中…", Tile.STATE_ACTIVE)
    progress.empty -> TileState("还没有账号", Tile.STATE_UNAVAILABLE)
    progress.allDone -> TileState("今天全部完成", Tile.STATE_INACTIVE)
    else -> TileState("已完成 ${progress.done}/${progress.total}", Tile.STATE_INACTIVE)
}