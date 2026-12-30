package com.heybox.checkin.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 成就存储的纯数据形态；编解码单独抽出来，JVM 单测不用起 Android。 */
internal data class AchievementStored(
    val unlockedAt: Map<String, Long> = emptyMap(),
    val seen: Set<String> = emptySet(),
    val annual: Map<Int, AnnualSummary> = emptyMap(),
)

internal object AchievementCodec {
    private const val VERSION = 1

    fun encode(data: AchievementStored): String = JSONObject().apply {
        put("schema", VERSION)
        put("unlocked", JSONObject().apply {
            data.unlockedAt.toSortedMap().forEach { (id, at) -> put(id, at) }
        })
        put("seen", JSONArray().apply { data.seen.sorted().forEach { put(it) } })
        put("annual", JSONObject().apply {
            data.annual.toSortedMap().forEach { (year, summary) -> put(year.toString(), annualJson(summary)) }
        })
    }.toString()

    fun decode(raw: String?): AchievementStored {
        if (raw.isNullOrBlank()) return AchievementStored()
        return runCatching {
            val root = JSONObject(raw)
            if (root.optInt("schema", VERSION) > VERSION) return AchievementStored()
            val unlocked = mutableMapOf<String, Long>()
            root.optJSONObject("unlocked")?.let { obj ->
                obj.keys().forEach { id ->
                    val at = obj.optLong(id, 0L)
                    if (id.isNotBlank() && at > 0L) unlocked[id] = at
                }
            }
            val seen = root.optJSONArray("seen")
                ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) } }
                ?.toSet()
                .orEmpty()
            val annual = mutableMapOf<Int, AnnualSummary>()
            root.optJSONObject("annual")?.let { obj ->
                obj.keys().forEach { key ->
                    val year = key.toIntOrNull() ?: return@forEach
                    obj.optJSONObject(key)?.let { annual[year] = annualFromJson(it) }
                }
            }
            AchievementStored(unlockedAt = unlocked, seen = seen, annual = annual)
        }.getOrDefault(AchievementStored())
    }

    private fun annualJson(summary: AnnualSummary): JSONObject = JSONObject().apply {
        put("year", summary.year)
        put("signed_days", summary.signedDays)
        put("longest_streak", summary.longestStreak)
        put("platforms", summary.platforms)
        put("reward_days", summary.rewardDays)
        put("tier", summary.tier.name)
        put("top_platforms", JSONArray().apply {
            summary.topPlatforms.forEach { item ->
                put(JSONObject().apply {
                    put("platform", item.platform.id)
                    put("days", item.days)
                })
            }
        })
    }

    private fun annualFromJson(json: JSONObject): AnnualSummary {
        val top = mutableListOf<PlatformDays>()
        json.optJSONArray("top_platforms")?.let { array ->
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val days = item.optInt("days", 0)
                if (days > 0) top += PlatformDays(Platform.fromId(item.optString("platform")), days)
            }
        }
        val tier = runCatching { AnnualTier.valueOf(json.optString("tier", AnnualTier.NONE.name)) }
            .getOrDefault(AnnualTier.NONE)
        return AnnualSummary(
            year = json.optInt("year", 0),
            signedDays = json.optInt("signed_days", 0),
            longestStreak = json.optInt("longest_streak", 0),
            platforms = json.optInt("platforms", 0),
            rewardDays = json.optInt("reward_days", 0),
            topPlatforms = top,
            tier = tier,
        )
    }
}

/**
 * 成就状态单独存一份 prefs，不跟账号历史混。
 *
 * 账号删了成就不一定删（奖章是用户资产），删号逻辑刻意不碰这里。
 * 读改写用同一把锁：Service 收尾与 UI 打开成就页可能同时更新。
 */
internal class AchievementStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("heybox_achievements", Context.MODE_PRIVATE)
    // 锁必须是进程级：调用方每次都会新建 AchievementStore，实例级锁等于没锁
    private val lock: Any get() = LOCK

    fun read(): AchievementStored = synchronized(lock) {
        AchievementCodec.decode(prefs.getString(KEY, null))
    }

    /**
     * 把评估结果合并进存储。
     *
     * @return 本次第一次解锁的成就（按定义顺序）。
     */
    fun update(states: List<AchievementState>, now: Long = System.currentTimeMillis()): List<AchievementDef> {
        synchronized(lock) {
            val old = AchievementCodec.decode(prefs.getString(KEY, null))
            val unlocked = old.unlockedAt.toMutableMap()
            val newly = mutableListOf<AchievementDef>()
            states.forEach { state ->
                if (state.unlocked && !unlocked.containsKey(state.def.id)) {
                    unlocked[state.def.id] = state.achievedAt ?: now
                    newly += state.def
                }
            }
            if (newly.isNotEmpty()) {
                save(old.copy(unlockedAt = unlocked))
            }
            return newly
        }
    }

    fun pendingCount(): Int = synchronized(lock) {
        val data = AchievementCodec.decode(prefs.getString(KEY, null))
        data.unlockedAt.keys.count { it !in data.seen }
    }

    fun markAllSeen() {
        synchronized(lock) {
            val data = AchievementCodec.decode(prefs.getString(KEY, null))
            if (data.unlockedAt.keys.all { it in data.seen }) return
            save(data.copy(seen = data.unlockedAt.keys))
        }
    }

    fun annual(): Map<Int, AnnualSummary> = synchronized(lock) {
        AchievementCodec.decode(prefs.getString(KEY, null)).annual
    }

    /** 归档一年摘要；同一年已存在时保留旧值，避免历史被后算的坏数据覆盖。 */
    fun archive(summary: AnnualSummary) {
        synchronized(lock) {
            val data = AchievementCodec.decode(prefs.getString(KEY, null))
            if (data.annual.containsKey(summary.year)) return
            save(data.copy(annual = data.annual + (summary.year to summary)))
        }
    }

    /**
     * 换机迁移时接收对方带过来的成就。
     *
     * 本机已有的解锁记录优先（时间更贴近真实体验），迁移包里只补本机没有的。
     */
    fun merge(incoming: AchievementStored) {
        synchronized(lock) {
            val current = AchievementCodec.decode(prefs.getString(KEY, null))
            save(
                AchievementStored(
                    unlockedAt = incoming.unlockedAt + current.unlockedAt,
                    seen = current.seen + incoming.seen,
                    annual = incoming.annual + current.annual,
                ),
            )
        }
    }

    fun stored(): AchievementStored = read()

    private fun save(data: AchievementStored) {
        prefs.edit().putString(KEY, AchievementCodec.encode(data)).apply()
    }

    private companion object {
        const val KEY = "state"
        val LOCK = Any()
    }
}
