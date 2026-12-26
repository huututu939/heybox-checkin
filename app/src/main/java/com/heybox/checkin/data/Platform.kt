package com.heybox.checkin.data

/** 每个平台最多两个账号，槽位 0 / 1。 */
internal const val MAX_ACCOUNTS_PER_PLATFORM = 2

/** 总上限跟着平台数走：每平台满槽时也不能被总上限挡在门外。 */
internal val MAX_ACCOUNTS_TOTAL = MAX_ACCOUNTS_PER_PLATFORM * Platform.entries.size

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
    ;

    companion object {
        fun fromId(id: String?): Platform =
            entries.firstOrNull { it.id == id } ?: HEYBOX
    }
}
