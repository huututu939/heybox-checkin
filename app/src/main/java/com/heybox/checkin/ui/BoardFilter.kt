package com.heybox.checkin.ui

import com.heybox.checkin.data.AccountEntry

/**
 * 今天页的账号筛选。
 *
 * 账号多起来（11 个平台 × 2 个位置 = 22 张卡）以后，一屏拉到底很费劲：
 * 真正要盯的通常只有「还没跑的」和「出问题的」两类。
 */
internal enum class BoardFilter(val label: String) {
    /** 全部账号。 */
    ALL("全部"),

    /** 今天还没跑完的（含正在跑的）。 */
    UNFINISHED("未完成"),

    /** 出问题的：失败、登录过期、还没登录。 */
    PROBLEM("异常"),
    ;

    companion object {
        /**
         * 这个账号在当前筛选下要不要露出来。
         *
         * 判定用卡片状态而不是原始记录：暂停的账号不参与任何一类，
         * 它今天本来就不会跑，塞进「未完成」只会让人以为漏了。
         */
        fun matches(filter: BoardFilter, entry: AccountEntry, kind: AccountState?): Boolean =
            when (filter) {
                ALL -> true
                UNFINISHED -> kind == AccountState.PENDING ||
                    kind == AccountState.FAILED ||
                    kind == AccountState.RUNNING
                PROBLEM -> kind == AccountState.FAILED ||
                    kind == AccountState.EXPIRED ||
                    kind == AccountState.NONE
            }
    }
}
