package com.heybox.checkin.ui

import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord

/**
 * 某条记录当天得了什么，按平台自己的口径。
 *
 * **必须按平台写**：同一个 key 在不同平台含义不同——
 * `signed` 在米游社/森空岛是「角色」、库街区是「游戏」、微博是「超话」、杉果是「签到」；
 * 做一张全局的 key→中文表一定会串。
 *
 * 数据从 [WeekCell] 里取：[WeekCell.rewards] 是平台自己的收益字典，
 * 小黑盒那三个顶层 delta 是另一套（见 [values]）。
 */
internal object RewardRows {

    /** 一行。`detail` 是明细行（界面用墨色），false 是摘要补充（灰）。 */
    data class Line(val text: String, val detail: Boolean)

    /**
     * 一个平台当天可能拿到的每一项。
     *
     * @param gain 是不是「今天新拿到的增量」。
     *   余额（账户里有多少）和计数（签了几个）都不是——「金币余额 1234」说的是
     *   账户里还剩多少，不是今天赚到的。今天页的「今日收益」只收增量。
     * @param visible 值不满足条件就不显示（比如米游币只有大于 0 才有）。
     */
    private class Field(
        val key: String,
        val gain: Boolean,
        /** 值不满足条件就不显示（比如米游币只有大于 0 才有）。 */
        val visible: (Long) -> Boolean = { true },
        /**
         * 把数值变成一句人话。
         *
         * 放最后是为了让尾随 lambda 直接绑到它——这个参数后面没有别的了。
         */
        val text: (Long) -> String,
    )

    /**
     * 每个平台的字段表，顺序就是显示顺序。
     *
     * key 的含义按平台走：HEYBOX 的 `coin` 是 H 币，BILIBILI 的 `coin` 是投币——
     * 所以这张表必须按平台写，不能全局共用。
     */
    private fun fields(platform: Platform): List<Field> = when (platform) {
        Platform.HEYBOX -> listOf(
            Field("exp", gain = true) { v -> "经验 " + if (v >= 0) "+$v" else "$v" },
            Field("coin", gain = true) { v -> "H币 " + if (v > 0) "+$v" else "$v" },
            Field("battery", gain = true) { v -> "电池 +$v" },
        )
        Platform.BILIBILI -> listOf(
            Field("exp", gain = true) { v -> "经验 +$v" },
            // 投币是花出去的币，不是今天赚到的
            Field("coin", gain = false) { v -> "投币 $v" },
        )
        Platform.TIEBA -> listOf(
            Field("forums", gain = false) { v -> "签到 $v 个吧" },
        )
        Platform.NETEASE -> listOf(
            Field("point", gain = true) { v -> "成长值 +$v" },
            Field("yunbei", gain = true) { v -> "云贝 +$v" },
            Field("vip_points", gain = true) { v -> "黑胶 +$v" },
        )
        Platform.MIHOYO -> listOf(
            Field("signed", gain = false) { v -> "签到 $v 个角色" },
            Field("roles", gain = false) { v -> "绑定 $v 个角色" },
            Field("bbs_points", gain = true, visible = { it > 0 }) { v -> "米游币 +$v" },
        )
        Platform.SKLAND -> listOf(
            Field("signed", gain = false) { v -> "签到 $v 个角色" },
            Field("roles", gain = false) { v -> "绑定 $v 个角色" },
        )
        Platform.KURO -> listOf(
            Field("signed", gain = false) { v -> "签到 $v 个游戏" },
        )
        Platform.SONKWO -> listOf(
            Field("beans", gain = true) { v -> "果豆 +$v" },
        )
        Platform.WEIBO -> listOf(
            Field("signed", gain = false) { v -> "签到 $v 个超话" },
            Field("topics", gain = false) { v -> "关注 $v 个超话" },
        )
        Platform.CLOUD189 -> listOf(
            // `signed` 恒为 1，写出来只是一句「签到 1 次」；有空间奖励才值得单列一行
            Field("bonus", gain = true) { v -> "空间 +$v MB" },
        )
        Platform.QUARK -> listOf(
            Field("bonus", gain = true) { v -> "空间 +$v MB" },
            Field("days", gain = false) { v -> "连签 $v 天" },
        )
        Platform.SMZDM -> listOf(
            Field("points_add", gain = true) { v -> "积分 +$v" },
            Field("days", gain = false) { v -> "连签 $v 天" },
            Field("gold", gain = false) { v -> "金币余额 $v" },
            Field("silver", gain = false) { v -> "碎银余额 $v" },
            Field("cards", gain = false) { v -> "补签卡 $v" },
        )
        Platform.VIVO -> listOf(
            Field("points", gain = true) { v -> "积分 +$v" },
            Field("days", gain = false) { v -> "连签 $v 天" },
        )
        Platform.ZAIMANHUA -> listOf(
            Field("points", gain = true) { v -> "积分 +$v" },
            Field("days", gain = false) { v -> "连签 $v 天" },
        )
        Platform.QIDIAN -> listOf(
            Field("days", gain = false) { v -> "连签 $v 天" },
            Field("week", gain = false) { v -> "本周签到 $v/7 天" },
            Field("fragments", gain = false) { v -> "章节卡碎片余额 $v" },
        )
        Platform.BAIDUPAN -> listOf(
            Field("growth", gain = true) { v -> "成长值 +$v" },
            Field("days", gain = false) { v -> "连签 $v 天" },
            Field("points", gain = false) { v -> "积分余额 $v" },
        )
        Platform.WORKBUDDY -> listOf(
            Field("credit", gain = true) { v -> "积分 +$v" },
            Field("growth", gain = true) { v -> "成长中心 +$v" },
            Field("energy", gain = true) { v -> "能量 +$v" },
            Field("days", gain = false) { v -> "连签 $v 天" },
            Field("month_days", gain = false) { v -> "本月累计 $v 天" },
            // 月度奖励已计入当天的 credit，只是说明，不重复当增量
            Field("bonus", gain = false, visible = { it > 0 }) { v -> "含月度奖励 +$v" },
        )
        Platform.OPPO -> listOf(
            Field("points", gain = true) { v -> "积分 +$v" },
            Field("days", gain = false) { v -> "累计 $v 天" },
        )
        // 自定义配方的奖励 key 由配方自己定义，不参与内置平台的明细/汇总口径
        Platform.CUSTOM -> emptyList()
    }

    /**
     * 这个平台当天拿到的各项数值，key 按平台自己的口径。
     *
     * 小黑盒的收益不在 `rewards` 字典里，而是顶层的三个 delta（跨多级升级时
     * `expDelta` 会是 null，那表示算不准而不是没有）。这里统一补成同样的 key，
     * 两张表就能共用一套取值逻辑。
     */
    private fun values(
        platform: Platform,
        rewards: Map<String, Long>,
        expDelta: Long?,
        coinDelta: Long,
        batteryDelta: Long?,
    ): Map<String, Long> = if (platform == Platform.HEYBOX) {
        buildMap {
            expDelta?.let { put("exp", it) }
            if (coinDelta != 0L) put("coin", coinDelta)
            batteryDelta?.let { if (it > 0) put("battery", it) }
        }
    } else {
        rewards
    }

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
            // 再漫画同样：首行是「签到成功 · 积分 +N · 连签 N 天」
            Platform.ZAIMANHUA -> if (rows.isEmpty()) note() else detail() + tail()
            // 起点读书：首行是「签到成功 · 连签 N 天 · 本周 X/7 天」
            Platform.QIDIAN -> if (rows.isEmpty()) note() else detail() + tail()
            // 百度网盘：首行是「签到成功 · 成长值 +N · 连签 N 天 · 积分 N」
            Platform.BAIDUPAN -> if (rows.isEmpty()) note() else detail() + tail()
            // WorkBuddy：首行是「签到成功 · +N 积分 · 连签 N 天」，明细重复
            Platform.WORKBUDDY -> if (rows.isEmpty()) note() else detail() + tail()
            // OPPO商城：首行是「签到成功 · +N 积分 · 累计 N 天」
            Platform.OPPO -> if (rows.isEmpty()) note() else detail() + tail()
            // 自定义配方只展示配方 summary 生成的一行摘要，不做 key 明细
            Platform.CUSTOM -> note()
        }
    }

    /**
     * 这条记录当天得了什么，一行一项。
     *
     * 老记录没有 rewards（后加的字段），这里就是空的——
     * 界面会退回只显示摘要，不会崩。
     */
    fun rows(platform: Platform, cell: WeekCell): List<String> {
        val values = values(platform, cell.rewards, cell.expDelta, cell.coinDelta, cell.batteryDelta)
        return render(platform, values)
    }

    /** 这个平台当天拿到的增量，一行一项。 */
    fun gains(platform: Platform, values: Map<String, Long>): List<String> =
        fields(platform).filter { it.gain }.mapNotNull { field ->
            val value = values[field.key] ?: return@mapNotNull null
            if (!field.visible(value)) return@mapNotNull null
            field.text(value)
        }

    /** 某个账号当天拿到的增量。算不准的项单独标出来，不跟别的账号相加。 */
    fun accountGains(platform: Platform, record: RunRecord): AccountGains {
        val values = values(platform, record.rewards, record.expDelta, record.coinDelta, record.batteryDelta)
        // 只收实际拿到的项：这个平台今天有的增量，没出现过的键不占位
        val gained = LinkedHashMap<String, Long>()
        fields(platform).filter { it.gain }.forEach { field ->
            val value = values[field.key] ?: return@forEach
            if (!field.visible(value)) return@forEach
            gained[field.key] = value
        }
        // 小黑盒的经验跨多级升级时算不准（expDelta 为 null）：那种情况下不算它，
        // 也不能跟另一个账号的经验相加——加起来是假的。
        val unreliable = if (platform == Platform.HEYBOX && record.expDelta == null) setOf("exp") else emptySet()
        return AccountGains(
            values = gained.filterKeys { it !in unreliable },
            unreliable = unreliable,
        )
    }

    private fun render(platform: Platform, values: Map<String, Long>): List<String> =
        fields(platform).mapNotNull { field ->
            val value = values[field.key] ?: return@mapNotNull null
            if (!field.visible(value)) return@mapNotNull null
            field.text(value)
        }

    /** 平台自己拼的那行话，按行拆开、空行去掉。 */
    private fun summaryLines(cell: WeekCell): List<String> =
        cell.summary?.lines()?.filter { it.isNotBlank() }.orEmpty()
}

/** 一个账号当天拿到的增量。 */
internal data class AccountGains(
    /** key → 数值。同一平台的多个账号会按 key 相加。 */
    val values: Map<String, Long>,
    /** 算不准的项：不显示，也不跟别的账号相加。 */
    val unreliable: Set<String>,
)
