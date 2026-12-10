package com.heybox.checkin.data

/**
 * 「下次执行」是哪种排班。
 *
 * 以前只存一个时间戳，用户看不出这次是窗口里的随机点、失败重试还是补签，
 * 也看不出闹钟已经被 ROM 静默取消——界面上还显示着一个未来时间，其实是死的。
 * 存下种类，界面才能说人话。
 */
object NextKind {

    /** 窗口内随机抽的主闹钟。 */
    const val MAIN = "main"

    /** 失败后的重试（10–25 分钟后）。 */
    const val RETRY = "retry"

    /** 截止闹钟或当晚补签。 */
    const val CATCHUP = "catchup"

    /** 撞到别的账号正在跑，排进等待队列。 */
    const val DEFERRED = "deferred"

    /** 没排过。 */
    const val NONE = ""

    /** 把任意字符串收敛成已知取值，脏数据不认。 */
    fun normalize(value: String?): String = when (value) {
        MAIN, RETRY, CATCHUP, DEFERRED -> value
        else -> NONE
    }
}
