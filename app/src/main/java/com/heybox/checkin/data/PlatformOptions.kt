package com.heybox.checkin.data

/** 米游社可签的游戏。与 [com.heybox.checkin.core.platform.mihoyo.MihoyoGame] 的 id 一一对应。 */
internal val MIHOYO_GAMES = setOf("genshin", "hkrpg", "zzz", "bh3", "hyg")

/** 森空岛可签的游戏。 */
internal val SKLAND_GAMES = setOf("arknights", "endfield")

/** 库街区可签的游戏。 */
internal val KURO_GAMES = setOf("wuthering", "pgr")

/** 所有已知游戏 id；读写配置时都按这份白名单过滤。 */
internal val KNOWN_GAMES = MIHOYO_GAMES + SKLAND_GAMES + KURO_GAMES

/**
 * 选项结构版本。
 *
 * v1 只有米游社三款、森空岛两款和「库街区 = 鸣潮」；
 * v2 加了崩坏3与战双；
 * v3 加了米游社社区打卡（酒馆），默认关；
 * v4 加了网易云的登录态续期（默认开）与黑胶乐签（默认关）；
 * v5 加了米游社的星布谷地；
 * v6 加了 WorkBuddy 的成长中心领奖（默认开）。
 * 旧配置在 [migratedFor] 里按版本分段补一次，补完带当前版本，用户关掉也不会再被打开。
 */
internal const val PLATFORM_OPTIONS_VERSION = 6

/**
 * 新平台的账号级选项。默认值按「保守」来：B 站分享关，贴吧最多签 30 个吧。
 * 这些值只存在本机，不含凭据。
 */
data class PlatformOptions(
    val watch: Boolean = true,
    val share: Boolean = false,
    val manga: Boolean = true,
    val vip: Boolean = true,
    val maxForums: Int = 30,
    /** 米游社 / 森空岛 / 库街区要签哪些游戏。 */
    val games: Set<String> = KNOWN_GAMES,
    /** 米游社社区打卡（原神·酒馆）。默认关，需要额外扫码补全 stoken。 */
    val bbsSign: Boolean = false,
    /** 网易云：登录态掉了自动续期。默认开——这是补一个丢凭据的坑。 */
    val autoRenew: Boolean = true,
    /** 网易云：黑胶乐签每日打卡（会员领成长值）。默认关，由用户自己开。 */
    val vipSign: Boolean = false,
    /**
     * WorkBuddy：成长中心领奖。
     *
     * 默认开：这是 WorkBuddy 平台的主要收益来源（成长任务、礼包、补登、兑换、盲盒）。
     * 关掉后只做每日签到。
     */
    val growth: Boolean = true,
    val version: Int = PLATFORM_OPTIONS_VERSION,
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().apply {
        put("watch", watch)
        put("share", share)
        put("manga", manga)
        put("vip", vip)
        put("max_forums", maxForums)
        put("games", org.json.JSONArray(games.toList()))
        put("bbs_sign", bbsSign)
        put("auto_renew", autoRenew)
        put("vip_sign", vipSign)
        put("growth", growth)
        put("v", version)
    }

    /**
     * 给旧版本存下的配置补新增的开关。
     *
     * 必须按版本分段：v2 用户已经见过崩坏3/战双开关，可能手动关过，
     * 不能因为这次升到 v3 再替他打开一次。
     */
    fun migratedFor(platform: Platform): PlatformOptions {
        if (version >= PLATFORM_OPTIONS_VERSION) return this
        var next = this
        if (next.version < 2) {
            next = when (platform) {
                Platform.MIHOYO -> next.copy(games = next.games + "bh3")
                Platform.KURO -> next.copy(games = next.games + KURO_GAMES)
                else -> next
            }
        }
        if (next.version < 3) {
            // 社区打卡是 v3 新增，默认关；旧配置没有这个字段
            next = next.copy(bbsSign = false)
        }
        if (next.version < 4) {
            // v4 新增：续期默认开（补坑），乐签默认关（收益小、用户自己开）
            next = next.copy(autoRenew = true, vipSign = false)
        }
        if (next.version < 5) {
            // v5 新增：米游社的星布谷地，默认开；用户之后自己关掉就不再被打开
            next = when (platform) {
                Platform.MIHOYO -> next.copy(games = next.games + "hyg")
                else -> next
            }
        }
        if (next.version < 6) {
            // v6 新增：WorkBuddy 成长中心领奖，默认开
            next = next.copy(growth = true)
        }
        return next.copy(version = PLATFORM_OPTIONS_VERSION)
    }

    companion object {
        fun defaultFor(platform: Platform): PlatformOptions = when (platform) {
            Platform.BILIBILI -> PlatformOptions()
            Platform.TIEBA -> PlatformOptions(maxForums = 30)
            // 这些平台没有账号级选项
            Platform.HEYBOX, Platform.NETEASE, Platform.SONKWO, Platform.WEIBO,
            Platform.CLOUD189, Platform.SMZDM, Platform.QUARK, Platform.VIVO,
            Platform.ZAIMANHUA, Platform.QIDIAN, Platform.BAIDUPAN,
            Platform.WORKBUDDY, Platform.OPPO, Platform.CUSTOM -> PlatformOptions()
            Platform.MIHOYO -> PlatformOptions(games = MIHOYO_GAMES)
            Platform.SKLAND -> PlatformOptions(games = SKLAND_GAMES)
            Platform.KURO -> PlatformOptions(games = KURO_GAMES)
        }

        fun fromJson(raw: String?): PlatformOptions {
            if (raw.isNullOrBlank()) return PlatformOptions()
            return runCatching {
                val json = org.json.JSONObject(raw)
                val games = json.optJSONArray("games")?.let { array ->
                    buildSet {
                        for (index in 0 until array.length()) {
                            val id = array.optString(index)
                            if (id in KNOWN_GAMES) add(id)
                        }
                    }
                } ?: KNOWN_GAMES
                PlatformOptions(
                    watch = json.optBoolean("watch", true),
                    share = json.optBoolean("share", false),
                    manga = json.optBoolean("manga", true),
                    vip = json.optBoolean("vip", true),
                    maxForums = json.optInt("max_forums", 30).coerceIn(1, 100),
                    games = games,
                    bbsSign = json.optBoolean("bbs_sign", false),
                    autoRenew = json.optBoolean("auto_renew", true),
                    vipSign = json.optBoolean("vip_sign", false),
                    growth = json.optBoolean("growth", true),
                    // 旧配置没有 v 字段，按 v1 处理
                    version = json.optInt("v", 1),
                )
            }.getOrDefault(PlatformOptions())
        }
    }
}
