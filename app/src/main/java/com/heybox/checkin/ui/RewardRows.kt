package com.heybox.checkin.ui

import com.heybox.checkin.data.Platform

/**
 * 某条记录当天得了什么，按平台自己的口径。
 *
 * **必须按平台写**：同一个 key 在不同平台含义不同——
 * `signed` 在米游社/森空岛是「角色」、库街区是「游戏」、微博是「超话」、杉果是「签到」；
 * 做一张全局的 key→中文表一定会串。
 *
 * 数据从 [WeekCell] 里取：[WeekCell.rewards] 是平台自己的收益字典，
 * 小黑盒那三个顶层 delta 是另一套（见 [rows]）。
 */
internal object RewardRows {

    /** 一行。`detail` 是明细行（界面用墨色），false 是摘要补充（灰）。 */
    data class Line(val text: String, val detail: Boolean)

    /**
     * 这条记录当天得了什么，一行一项。
     *
     * 明细（结构化的 rewards）和摘要（平台自己拼的那行话）会有重复，
     * 所以按平台二选一：
     * - 摘要首行就是那几个数字（B站、网易云、杉果、微博）→ **留明细**，摘要去掉首行；
     * - 摘要首行已经带了数量（贴吧「28 个吧已签到 · 2 个失败」）→ **留摘要**，明细行反而多余；
     * - 摘要首行是明细之外的东西（米游社的游戏名单、森空岛的奖励物品、库街区的道具名）→ **两个都要**。
     */
    fun lines(platform: Platform, cell: WeekCell): List<Line> {
        val rows = rows(platform, cell)
        val summary = summaryLines(cell)
        if (summary.isEmpty()) return rows.map { Line(it, true) }
        fun detail() = rows.map { Line(it, true) }
        fun note() = summary.map { Line(it, false) }
        fun tail() = summary.drop(1).map { Line(it, false) }
        return when (platform) {
            Platform.HEYBOX -> detail()
            // 首行是当天收益，与明细重复；第 2 行起是失败原因。
            // 老记录没有明细（rewards 是后加的），那就整段摘要都留着
            Platform.BILIBILI -> if (rows.isEmpty()) note() else detail() + tail()
            // 首行已经带了数量和失败数：明细行是重复的
            Platform.TIEBA -> if (rows.isEmpty()) detail() + note() else note()
            // 摘要首行是「成长值 +N · 云贝 +N」时与明细重复；
            // 但「黑胶乐签已签 / 云贝签到失败」这些额外片段必须留下，不能只 drop(1) 整行
            Platform.NETEASE -> {
                if (rows.isEmpty()) {
                    note()
                } else {
                    val extra = summary.map { line ->
                        line.split(" · ")
                            .filterNot { part -> rows.any { it == part } }
                            .joinToString(" · ")
                    }.filter { it.isNotBlank() }
                    detail() + extra.map { Line(it, false) }
                }
            }
            // 游戏名单 + 社区打卡描述
            Platform.MIHOYO -> detail() + note()
            // 奖励物品（龙门币×3000）
            Platform.SKLAND -> detail() + note()
            // 道具名（星声 ×5）
            Platform.KURO -> detail() + note()
            // 首行是「杉果 果豆 +N」时重复；没有豆时首行是「今日已签到」
            Platform.SONKWO -> if (rows.isEmpty()) note() else detail() + tail()
            // 首行「微博 超话签到 3 个」与明细重复；
            // 但「3/5，1 个失败」那行带着失败数，要留
            Platform.WEIBO -> when {
                rows.isEmpty() -> note()
                summary.any { it.contains("失败") } -> detail() + note()
                else -> detail() + tail()
            }
            // 首行就是「签到成功 +30 MB」或「今日已签到」，与明细重复；明细为空时留着首行
            Platform.CLOUD189 -> if (rows.isEmpty()) note() else detail() + tail()
            // 首行是「签到成功 · 积分 +N · 连签 N 天」，明细重复；明细为空时留着首行
            Platform.SMZDM -> if (rows.isEmpty()) note() else detail() + tail()
            // 首行是「签到成功 +N MB · 连续签到 N 天」，明细重复；明细为空时留着首行
            Platform.QUARK -> if (rows.isEmpty()) note() else detail() + tail()
            // 首行是「签到成功 · 积分 +N · 连签 N 天」，明细重复；明细为空时留着首行
            Platform.VIVO -> if (rows.isEmpty()) note() else detail() + tail()
        }
    }

    /**
     * 明细行：结构化的奖励，一行一项。
     *
     * 老记录没有 rewards（后加的字段），这里就是空的——
     * 界面会退回只显示摘要，不会崩。
     */
    fun rows(platform: Platform, cell: WeekCell): List<String> {
        val rewards = cell.rewards
        val out = mutableListOf<String>()
        when (platform) {
            // 小黑盒：收益走顶层三个 delta，不是 rewards 字典
            Platform.HEYBOX -> {
                cell.expDelta?.let { out += "经验 ${if (it >= 0) "+$it" else "$it"}" }
                if (cell.coinDelta != 0L) {
                    out += "H币 ${if (cell.coinDelta > 0) "+" else ""}${cell.coinDelta}"
                }
                cell.batteryDelta?.let { if (it > 0) out += "电池 +$it" }
            }
            Platform.BILIBILI -> {
                rewards["exp"]?.let { out += "经验 +$it" }
                rewards["coin"]?.let { out += "投币 $it" }
            }
            Platform.TIEBA -> {
                rewards["forums"]?.let { out += "签到 $it 个吧" }
            }
            Platform.NETEASE -> {
                rewards["point"]?.let { out += "成长值 +$it" }
                rewards["yunbei"]?.let { out += "云贝 +$it" }
                rewards["vip_points"]?.let { out += "黑胶 +$it" }
            }
            Platform.MIHOYO -> {
                rewards["signed"]?.let { out += "签到 $it 个角色" }
                rewards["roles"]?.let { out += "绑定 $it 个角色" }
                rewards["bbs_points"]?.let { if (it > 0) out += "米游币 +$it" }
            }
            Platform.SKLAND -> {
                rewards["signed"]?.let { out += "签到 $it 个角色" }
                rewards["roles"]?.let { out += "绑定 $it 个角色" }
            }
            Platform.KURO -> {
                rewards["signed"]?.let { out += "签到 $it 个游戏" }
            }
            Platform.SONKWO -> {
                rewards["beans"]?.let { out += "果豆 +$it" }
            }
            Platform.WEIBO -> {
                rewards["signed"]?.let { out += "签到 $it 个超话" }
                rewards["topics"]?.let { out += "关注 $it 个超话" }
            }
            Platform.CLOUD189 -> {
                // `signed` 恒为 1，写出来只是一句「签到 1 次」；有空间奖励才值得单列一行
                rewards["bonus"]?.let { out += "空间 +$it MB" }
            }
            Platform.QUARK -> {
                rewards["bonus"]?.let { out += "空间 +$it MB" }
                rewards["days"]?.let { out += "连签 $it 天" }
            }
            Platform.SMZDM -> {
                rewards["points_add"]?.let { out += "积分 +$it" }
                rewards["days"]?.let { out += "连签 $it 天" }
                rewards["gold"]?.let { out += "金币余额 $it" }
                rewards["silver"]?.let { out += "碎银余额 $it" }
                rewards["cards"]?.let { out += "补签卡 $it" }
            }
            Platform.VIVO -> {
                rewards["points"]?.let { out += "积分 +$it" }
                rewards["days"]?.let { out += "连签 $it 天" }
            }
        }
        return out
    }

    /** 平台自己拼的那行话，按行拆开、空行去掉。 */
    private fun summaryLines(cell: WeekCell): List<String> =
        cell.summary?.lines()?.filter { it.isNotBlank() }.orEmpty()
}
