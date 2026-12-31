package com.heybox.checkin.data

/** 每个内置平台最多两个账号，槽位 0 / 1。 */
internal const val MAX_ACCOUNTS_PER_PLATFORM = 2

/** 自定义配方最多 20 个槽位，一个配方占一个槽位（用户 2026-12-31 确认）。 */
internal const val MAX_CUSTOM_SLOTS = 20

/**
 * CUSTOM 的锁码段位。
 *
 * 沿用 ordinal*10 连续排会和 11/13/15 与 43/45 这些基址撞号（差 2），
 * 所以 CUSTOM 走专属段 6810 + slot*10；与现有 18 平台及固定编号 0 冲突。
 */
internal const val CUSTOM_LOCK_BASE = 6810

internal fun maxSlots(platform: Platform): Int =
    if (platform == Platform.CUSTOM) MAX_CUSTOM_SLOTS else MAX_ACCOUNTS_PER_PLATFORM

/** 总上限 = 各平台槽位数之和：内置 18 平台 × 2 + 自定义 20 = 56。 */
internal val MAX_ACCOUNTS_TOTAL: Int = Platform.entries.sumOf { maxSlots(it) }

/**
 * 支持的平台。`id` 会写进 JSON / 备份，不要随意改；新平台只往后加，
 * 槽位编码用的是 ordinal，插在中间会让已存的账号串位。
 */
enum class Platform(val id: String, val label: String) {
    HEYBOX("heybox", "小黑盒"),
    BILIBILI("bilibili", "B站"),
    TIEBA("tieba", "贴吧"),
    NETEASE("netease", "网易云音乐"),
    MIHOYO("mihoyo", "米游社"),
    SKLAND("skland", "森空岛"),
    KURO("kuro", "库街区"),
    SONKWO("sonkwo", "杉果"),
    WEIBO("weibo", "微博"),
    CLOUD189("cloud189", "天翼云盘"),
    SMZDM("smzdm", "什么值得买"),
    QUARK("quark", "夸克网盘"),
    VIVO("vivo", "vivo社区"),
    ZAIMANHUA("zaimanhua", "再漫画"),
    QIDIAN("qidian", "起点读书"),
    BAIDUPAN("baidupan", "百度网盘"),
    WORKBUDDY("workbuddy", "WorkBuddy"),
    OPPO("oppo", "OPPO商城"),
    CUSTOM("custom", "自定义"),
    ;

    companion object {
        fun fromId(id: String?): Platform =
            entries.firstOrNull { it.id == id } ?: HEYBOX
    }
}
