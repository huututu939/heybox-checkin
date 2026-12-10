package com.heybox.checkin.data

/**
 * 新平台的账号级选项。默认值按「保守」来：B 站分享关、投币 0，贴吧最多签 30 个吧。
 * 这些值只存在本机，不含凭据。
 */
data class PlatformOptions(
    val watch: Boolean = true,
    val share: Boolean = false,
    val coin: Int = 0,
    val manga: Boolean = true,
    val vip: Boolean = true,
    val maxForums: Int = 30,
    /** 米游社 / 森空岛要签哪些游戏。 */
    val games: Set<String> = setOf("genshin", "hkrpg", "zzz", "arknights", "endfield"),
) {
    fun toJson(): org.json.JSONObject = org.json.JSONObject().apply {
        put("watch", watch)
        put("share", share)
        put("coin", coin)
        put("manga", manga)
        put("vip", vip)
        put("max_forums", maxForums)
        put("games", org.json.JSONArray(games.toList()))
    }

    companion object {
        fun defaultFor(platform: Platform): PlatformOptions = when (platform) {
            Platform.BILIBILI -> PlatformOptions()
            Platform.TIEBA -> PlatformOptions(maxForums = 30)
            Platform.HEYBOX, Platform.NETEASE -> PlatformOptions()
            Platform.MIHOYO -> PlatformOptions(games = setOf("genshin", "hkrpg", "zzz"))
            Platform.SKLAND -> PlatformOptions(games = setOf("arknights", "endfield"))
            Platform.KURO -> PlatformOptions()
        }

        fun fromJson(raw: String?): PlatformOptions {
            if (raw.isNullOrBlank()) return PlatformOptions()
            return runCatching {
                val json = org.json.JSONObject(raw)
                val games = json.optJSONArray("games")?.let { array ->
                    buildSet {
                        for (index in 0 until array.length()) {
                            val id = array.optString(index)
                            if (id in setOf("genshin", "hkrpg", "zzz", "arknights", "endfield")) add(id)
                        }
                    }
                } ?: setOf("genshin", "hkrpg", "zzz", "arknights", "endfield")
                PlatformOptions(
                    watch = json.optBoolean("watch", true),
                    share = json.optBoolean("share", false),
                    coin = json.optInt("coin", 0).coerceIn(0, 5),
                    manga = json.optBoolean("manga", true),
                    vip = json.optBoolean("vip", true),
                    maxForums = json.optInt("max_forums", 30).coerceIn(1, 100),
                    games = games,
                )
            }.getOrDefault(PlatformOptions())
        }
    }
}
