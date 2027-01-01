package com.heybox.checkin.ui

import androidx.compose.ui.unit.dp

/** 首页的三个页签。 */
internal enum class HomeTab(val label: String, val icon: TabIcon) {
    Today("今天", TabIcon.Today),
    Record("记录", TabIcon.Record),
    Settings("设置", TabIcon.Settings),
}

/**
 * 底栏上方要留出的滚动空间。
 *
 * 底栏是悬浮的玻璃胶囊（62dp 高 + 20dp 离底），内容滚到底时不能被它压住。
 */
internal val TAB_BOTTOM = 112.dp
