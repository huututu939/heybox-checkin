package com.heybox.checkin.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** 成就存储格式版本：2 起增加计数、累计展示标记与历史补发数量。 */
internal const val ACHIEVEMENT_SCHEMA = 2

/** 成就存储的纯数据形态；编解码单独抽出来，JVM 单测不用起 Android。 */
internal data class AchievementStored(
    val unlockedAt: Map<String, Long> = emptyMap(),
    val seen: Set<String> = emptySet(),
    val annual: Map<Int, AnnualSummary> = emptyMap(),
    /** 需要额外累计的成就信号（slipOnce / comeback）计数。 */
    val counters: Map<String, Int> = emptyMap(),
    /** 计数去重键，避免同账号同天多次重跑重复累计。 */
    val eventKeys: Set<String> = emptySet(),
    /** 已经用胶囊/全屏庆祝展示过的成就 id；后台静默解锁的下次打开才展示。 */
    val announced: Set<String> = emptySet(),
    /** 升级到 2.0 时按旧历史静默补发的数量；在成就页收下后清零。 */
    val backfillCount: Int = 0,
    val schemaVersion: Int = ACHIEVEMENT_SCHEMA,
)

/** 一次 store.update 的结果：newly 只含需要提示的新解锁，补发单独计数。 */
internal data class AchievementUpdate(
    val newly: List<AchievementDef>,
    val backfilled: Int,
)

internal object AchievementCodec {
    private const val VERSION = ACHIEVEMENT_SCHEMA

    fun encode(data: AchievementStored): String = JSONObject().apply {
        // 旧数据存进来仍是旧 schema：只有 updateDetailed/merge 真正完成迁移后才写 2，
        // 避免中途记一次信号就把「尚未补发」的旧状态误标成已迁移
        put("schema", data.schemaVersion.coerceIn(1, VERSION))
        put("unlocked", JSONObject().apply {
            data.unlockedAt.toSortedMap().forEach { (id, at) -> put(id, at) }
        })
        put("seen", JSONArray().apply { data.seen.sorted().forEach { put(it) } })
        put("annual", JSONObject().apply {
            data.annual.toSortedMap().forEach { (year, summary) -> put(year.toString(), annualJson(summary)) }
        })
        put("counters", JSONObject().apply {
            data.counters.toSortedMap().forEach { (key, value) -> if (value > 0) put(key, value) }
        })
        put("event_keys", JSONArray().apply { data.eventKeys.sorted().forEach { put(it) } })
        put("announced", JSONArray().apply { data.announced.sorted().forEach { put(it) } })
        put("backfill_count", data.backfillCount.coerceAtLeast(0))
    }.toString()

    fun decode(raw: String?): AchievementStored {
        if (raw.isNullOrBlank()) return AchievementStored()
        return runCatching {
            val root = JSONObject(raw)
            val schema = root.optInt("schema", 1)
            if (schema > VERSION) return AchievementStored()
            val unlocked = mutableMapOf<String, Long>()
            root.optJSONObject("unlocked")?.let { obj ->
                obj.keys().forEach { id ->
                    val at = obj.optLong(id, 0L)
                    if (id.isNotBlank() && at > 0L) unlocked[id] = at
                }
            }
            val seen = stringSet(root.optJSONArray("seen"))
            val annual = mutableMapOf<Int, AnnualSummary>()
            root.optJSONObject("annual")?.let { obj ->
                obj.keys().forEach { key ->
                    val year = key.toIntOrNull() ?: return@forEach
                    obj.optJSONObject(key)?.let { annual[year] = annualFromJson(it) }
                }
            }
            val counters = mutableMapOf<String, Int>()
            root.optJSONObject("counters")?.let { obj ->
                obj.keys().forEach { key ->
                    val value = obj.optInt(key, 0)
                    if (key.isNotBlank() && value > 0) counters[key] = value
                }
            }
            AchievementStored(
                unlockedAt = unlocked,
                seen = seen,
                annual = annual,
                counters = counters,
                eventKeys = stringSet(root.optJSONArray("event_keys")),
                announced = stringSet(root.optJSONArray("announced")),
                backfillCount = root.optInt("backfill_count", 0).coerceAtLeast(0),
                schemaVersion = schema,
            )
        }.getOrDefault(AchievementStored())
    }

    private fun stringSet(array: JSONArray?): Set<String> =
        array?.let { a ->
            (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet()
        } ?: emptySet()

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
     * @return 本次第一次解锁的成就（按定义顺序）；升级补发的静默成就不会返回。
     */
    fun update(states: List<AchievementState>, now: Long = System.currentTimeMillis()): List<AchievementDef> =
        updateDetailed(states, now).newly

    /**
     * 同 [update]，同时告诉调用方本次静默补发了几枚（schema 1 → 2 的首次评估）。
     *
     * 从旧版本升级上来时，旧历史按新条件会一次点亮一批勋章：这些直接记为已解锁 +
     * 已读 + 已展示，不弹胶囊/庆祝，只在成就页显示一条「历史补发 N 枚」。
     */
    fun updateDetailed(states: List<AchievementState>, now: Long = System.currentTimeMillis()): AchievementUpdate {
        synchronized(lock) {
            val old = AchievementCodec.decode(prefs.getString(KEY, null))
            val legacy = old.schemaVersion < ACHIEVEMENT_SCHEMA
            val unlocked = old.unlockedAt.toMutableMap()
            val seen = old.seen.toMutableSet()
            val announced = old.announced.toMutableSet()
            if (legacy) announced += old.unlockedAt.keys
            var backfilled = 0
            val newly = mutableListOf<AchievementDef>()
            states.forEach { state ->
                if (state.unlocked && !unlocked.containsKey(state.def.id)) {
                    unlocked[state.def.id] = state.achievedAt ?: now
                    if (legacy) {
                        seen += state.def.id
                        announced += state.def.id
                        backfilled++
                    } else {
                        newly += state.def
                    }
                }
            }
            if (legacy || newly.isNotEmpty()) {
                save(
                    old.copy(
                        unlockedAt = unlocked,
                        seen = seen,
                        announced = announced,
                        backfillCount = old.backfillCount + backfilled,
                        schemaVersion = ACHIEVEMENT_SCHEMA,
                    ),
                )
            }
            return AchievementUpdate(newly = newly, backfilled = backfilled)
        }
    }

    /** 已解锁但还没通过胶囊/全屏展示过的成就；后台静默入账的也在里面。 */
    fun pendingAnnouncement(): List<AchievementDef> {
        val data = read()
        return ACHIEVEMENTS.filter { it.id in data.unlockedAt && it.id !in data.announced }
    }

    /**
     * 原子地取走待展示的成就并记成已展示。
     *
     * 启动/回前台两个入口可能同时跑成就检查：谁先取到谁展示，后来者拿到空列表，
     * 不会同一批勋章弹两遍胶囊或两场全屏庆祝。
     */
    fun takePendingAnnouncement(): List<AchievementDef> = synchronized(lock) {
        val data = AchievementCodec.decode(prefs.getString(KEY, null))
        val pending = ACHIEVEMENTS.filter { it.id in data.unlockedAt && it.id !in data.announced }
        if (pending.isEmpty()) return emptyList()
        save(data.copy(announced = data.announced + pending.map { it.id }))
        pending
    }

    fun markAnnounced(ids: Collection<String>) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            val data = AchievementCodec.decode(prefs.getString(KEY, null))
            val next = data.announced + ids
            if (next == data.announced) return
            save(data.copy(announced = next))
        }
    }

    /**
     * 给需要额外累计的成就记一次信号。
     *
     * @param key 计数名（slipOnce / comeback）
     * @param eventKey 去重键，例如 `comeback|bilibili:0|20261230`
     * @return 本次是否真的累计了（已记过的事件不会重复加）
     */
    fun recordSignal(key: String, eventKey: String): Boolean = synchronized(lock) {
        val data = AchievementCodec.decode(prefs.getString(KEY, null))
        if (eventKey in data.eventKeys) return false
        val counters = data.counters.toMutableMap()
        counters[key] = (counters[key] ?: 0) + 1
        val keys = (data.eventKeys + eventKey)
            .sortedBy { it.substringAfterLast('|') }
            .takeLast(MAX_EVENT_KEYS)
            .toSet()
        save(data.copy(counters = counters, eventKeys = keys))
        true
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

    /** 在成就页点「收下」后清掉历史补发提示。 */
    fun consumeBackfill() {
        synchronized(lock) {
            val data = AchievementCodec.decode(prefs.getString(KEY, null))
            if (data.backfillCount <= 0) return
            save(data.copy(backfillCount = 0))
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
            val counters = (current.counters.keys + incoming.counters.keys).associateWith { key ->
                max(current.counters[key] ?: 0, incoming.counters[key] ?: 0)
            }
            val eventKeys = (current.eventKeys + incoming.eventKeys)
                .sortedBy { it.substringAfterLast('|') }
                .takeLast(MAX_EVENT_KEYS)
                .toSet()
            var announced = current.announced + incoming.announced
            // 旧版本迁移包里的已解锁勋章当初都提示过，别在 2.0 里再弹一次
            if (incoming.schemaVersion < ACHIEVEMENT_SCHEMA) announced += incoming.unlockedAt.keys
            if (current.schemaVersion < ACHIEVEMENT_SCHEMA) announced += current.unlockedAt.keys
            save(
                AchievementStored(
                    unlockedAt = incoming.unlockedAt + current.unlockedAt,
                    seen = current.seen + incoming.seen,
                    annual = incoming.annual + current.annual,
                    counters = counters,
                    eventKeys = eventKeys,
                    announced = announced,
                    backfillCount = max(current.backfillCount, incoming.backfillCount),
                    schemaVersion = ACHIEVEMENT_SCHEMA,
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
        const val MAX_EVENT_KEYS = 300
        val LOCK = Any()
    }
}
