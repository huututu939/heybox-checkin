package com.heybox.checkin.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

internal enum class AnnualTier(val label: String, val minDays: Int) {
    NONE("—", 0),
    BRONZE("铜", 100),
    SILVER("银", 250),
    GOLD("金", 365);

    companion object {
        fun fromDays(days: Int): AnnualTier = when {
            days >= GOLD.minDays -> GOLD
            days >= SILVER.minDays -> SILVER
            days >= BRONZE.minDays -> BRONZE
            else -> NONE
        }
    }
}

internal data class PlatformDays(
    val platform: Platform,
    val days: Int,
)

/** 年度归档的轻量摘要。历史只保留 365 天，跨年后这份摘要负责记住上一年。 */
internal data class AnnualSummary(
    val year: Int,
    val signedDays: Int,
    val longestStreak: Int,
    val platforms: Int,
    val rewardDays: Int,
    val topPlatforms: List<PlatformDays>,
    val tier: AnnualTier,
)

/**
 * 生成某一年的年度摘要。
 *
 * 与 MonthlyReport 的差别：这里按「有没有签到成功的天」算，
 * 不要求当天有记录，也不会因为某个月没有账号记录就漏掉整月。
 */
internal fun buildAnnualReport(
    accounts: List<AccountEntry>,
    histories: Map<AccountRef, List<RunRecord>>,
    year: Int,
    now: Long = System.currentTimeMillis(),
): AnnualSummary {
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val signedDays = linkedSetOf<LocalDate>()
    val rewardDays = linkedSetOf<LocalDate>()
    val platforms = linkedSetOf<Platform>()
    val platformDays = mutableMapOf<Platform, MutableSet<LocalDate>>()

    histories.values.flatten().forEach { record ->
        val date = Instant.ofEpochMilli(record.at).atZone(zone).toLocalDate()
        if (date.year != year || date > today) return@forEach
        if (record.isAchievementSuccess()) {
            signedDays += date
            val platform = Platform.fromId(record.platform)
            if (platform != Platform.CUSTOM) {
                platforms += platform
                platformDays.getOrPut(platform) { mutableSetOf() } += date
            }
        }
        if (record.hasAchievementReward()) rewardDays += date
    }

    val sorted = signedDays.sorted()
    var longest = 0
    var run = 0
    var previous: LocalDate? = null
    sorted.forEach { date ->
        val prev = previous
        run = if (prev != null && date == prev.plusDays(1)) run + 1 else 1
        longest = max(longest, run)
        previous = date
    }

    val top = platformDays.map { (platform, days) -> PlatformDays(platform, days.size) }
        .sortedWith(compareByDescending<PlatformDays> { it.days }.thenBy { it.platform.ordinal })
        .take(3)

    return AnnualSummary(
        year = year,
        signedDays = signedDays.size,
        longestStreak = longest,
        platforms = platforms.size,
        rewardDays = rewardDays.size,
        topPlatforms = top,
        tier = AnnualTier.fromDays(signedDays.size),
    )
}

/** 当前年份正在进行的摘要（不归档，页面实时算）。 */
internal fun buildCurrentAnnualReport(
    accounts: List<AccountEntry>,
    histories: Map<AccountRef, List<RunRecord>>,
    now: Long = System.currentTimeMillis(),
): AnnualSummary {
    val year = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).year
    return buildAnnualReport(accounts, histories, year, now)
}
