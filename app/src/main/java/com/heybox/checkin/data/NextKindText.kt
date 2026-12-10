package com.heybox.checkin.data

/**
 * 「下次执行」这句话怎么写。
 *
 * 以前只存一个时间戳，界面上写「下次 17:33 · 每天重新随机」——
 * 看不出这是窗口里的随机点、失败重试还是补签，也看不出闹钟已经被 ROM 静默取消
 * （时间戳还在未来，其实已经没有闹钟了）。
 *
 * 这里把种类翻译成人话，设置页与小组件共用一份，避免两处文案漂移。
 */
object NextKindText {

    /** 时间已经过去了：闹钟多半被系统清掉了，打开 App 会重排。 */
    const val EXPIRED = "expired"

    /**
     * 排班种类对应的说明。
     *
     * @param kind 见 [NextKind]
     */
    fun describe(kind: String): String = when (NextKind.normalize(kind)) {
        NextKind.MAIN -> "每天重新随机"
        NextKind.RETRY -> "失败重试"
        NextKind.CATCHUP -> "补签"
        NextKind.DEFERRED -> "排队中"
        else -> "尚未排定"
    }

    /**
     * 判断这个时间还有效吗。
     *
     * 过期不是说「一定会漏」——看门狗与截止闹钟还会兜底。
     * 只是告诉用户「你看到的那个时间已经过去了」，别让他以为还有一次在等着。
     */
    fun isExpired(nextAt: Long, now: Long): Boolean = nextAt in 1 until now
}
