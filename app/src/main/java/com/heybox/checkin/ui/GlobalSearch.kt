package com.heybox.checkin.ui

import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.Platform
import java.util.Locale

/**
 * 全局搜索的纯逻辑。
 *
 * 搜索只在这份内存列表上做，不重新读 AccountRegistry；36 个账号的量级不需要索引。
 * 结果筛选和今天页的状态分组共用 [BoardGroup] 的口径，避免同一个「待签到」两处含义不同。
 */
internal enum class LoginFilter(val label: String) {
    ALL("全部"),
    NORMAL("正常"),
    EXPIRED("登录过期"),
    UNAUTH("未登录"),
}

internal data class AccountSearchFilter(
    val platforms: Set<Platform> = emptySet(),
    val group: BoardGroup? = null,
    val login: LoginFilter = LoginFilter.ALL,
    val onlyGain: Boolean = false,
) {
    val active: Boolean
        get() = platforms.isNotEmpty() || group != null || login != LoginFilter.ALL || onlyGain

    /** 筛选按钮上的角标：平台按选了几个算，其它维度各算一个。 */
    val badgeCount: Int
        get() = platforms.size +
            (if (group != null) 1 else 0) +
            (if (login != LoginFilter.ALL) 1 else 0) +
            (if (onlyGain) 1 else 0)

    fun withPlatform(platform: Platform): AccountSearchFilter =
        copy(platforms = if (platform in platforms) platforms - platform else platforms + platform)
}

/** 搜索框里的关键词：英文不区分大小写，空格拆开后每个词都要命中。 */
internal fun searchTokens(query: String): List<String> =
    query.trim().lowercase(Locale.ROOT)
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }

internal fun matchesSearchText(text: String, tokens: List<String>): Boolean {
    if (tokens.isEmpty()) return true
    val haystack = text.lowercase(Locale.ROOT)
    return tokens.all { haystack.contains(it) }
}

/** 账号可被搜到的全部字段。账号 id 只参与匹配，不展示。 */
internal fun AccountEntry.searchBlob(): String = buildString {
    append(label).append(' ')
    append(alias).append(' ')
    displayName?.let { append(it).append(' ') }
    accountId?.let { append(it).append(' ') }
    append(platform.label).append(' ')
    append(platform.id).append(' ')
    append(ref.id).append(' ')
    append(platform.label).append(slot + 1)
}

internal fun AccountEntry.matchesSearch(tokens: List<String>): Boolean =
    matchesSearchText(searchBlob(), tokens)

/** 登录状态只回答「凭据能不能用」，暂停属于今日状态。 */
internal fun AccountEntry.matchesLoginFilter(filter: LoginFilter): Boolean = when (filter) {
    LoginFilter.ALL -> true
    LoginFilter.NORMAL -> hasCredentials && !expired
    LoginFilter.EXPIRED -> expired
    LoginFilter.UNAUTH -> !hasCredentials
}

internal fun AccountEntry.loginFilter(): LoginFilter = when {
    expired -> LoginFilter.EXPIRED
    !hasCredentials -> LoginFilter.UNAUTH
    else -> LoginFilter.NORMAL
}

internal fun AccountState.searchLabel(): String = when (this) {
    AccountState.DONE -> "已完成"
    AccountState.RUNNING -> "执行中"
    AccountState.PENDING -> "待签到"
    AccountState.EXPIRED -> "登录过期"
    AccountState.PAUSED -> "已暂停"
    AccountState.FAILED -> "失败"
    AccountState.NONE -> "未登录"
}

/**
 * 账号搜索结果：查询、平台、今日状态、登录状态、今日收益的交集。
 */
internal fun filterSearchAccounts(
    accounts: List<AccountEntry>,
    states: Map<AccountRef, AccountCardState>,
    query: String,
    filter: AccountSearchFilter,
    gainRefs: Set<AccountRef>,
): List<AccountEntry> {
    val tokens = searchTokens(query)
    return accounts.filter { entry ->
        if (filter.platforms.isNotEmpty() && entry.platform !in filter.platforms) return@filter false
        if (filter.group != null && BoardGroup.of(states[entry.ref]?.kind) != filter.group) return@filter false
        if (!entry.matchesLoginFilter(filter.login)) return@filter false
        if (filter.onlyGain && entry.ref !in gainRefs) return@filter false
        entry.matchesSearch(tokens)
    }
}

/** 搜「B站」「bilibili」都能定位到平台。 */
internal fun searchPlatforms(query: String): List<Platform> {
    val tokens = searchTokens(query)
    if (tokens.isEmpty()) return emptyList()
    return Platform.entries.filter { matchesSearchText("${it.label} ${it.id}", tokens) }
}

/**
 * 搜索能跳转的功能入口。
 *
 * 只收页面级入口；设置里的单个开关不在这儿再列一遍，避免同一个开关有两个入口。
 */
internal enum class GlobalSearchAction(
    val title: String,
    val hint: String,
    val keywords: String,
    val glyph: RowGlyph,
) {
    RECORDS("记录", "签到月历与走势", "记录 历史 月历 打卡 日历", RowGlyph.Document),
    ACHIEVEMENTS("成就", "33 张收藏卡与年度报告", "成就 勋章 荣誉 奖章 收藏", RowGlyph.Award),
    ANNUAL("年度报告", "这一年签到留下的痕迹", "年度 年报 一年 报告", RowGlyph.Award),
    MONTHLY("月度报告", "本月完成率与热力日历", "月报 月度 报告 本月", RowGlyph.Document),
    AUDIT("奖励对账", "核对各平台奖励到账", "对账 奖励 收益 核对", RowGlyph.Scale),
    GAINS("今日收益", "今天各平台领到了什么", "收益 今天 奖励 赚到", RowGlyph.Chart),
    ACCOUNTS("账号与登录", "管理所有平台账号", "账号 登录 平台 管理 改备注 改名", RowGlyph.Account),
    PICKER("添加平台", "登录一个新平台", "添加 新平台 登录 新账号", RowGlyph.Plus),
    DATA("数据与备份", "导出、导入与自动备份", "数据 备份 导出 导入 恢复", RowGlyph.Box),
    TRANSFER("换机迁移", "旧机数据传到新机", "迁移 换机 传给 新手机", RowGlyph.Migration),
    KEEPALIVE("保活向导", "后台权限与省电设置", "保活 后台 权限 省电 电池", RowGlyph.Shield),
    STATUS("运行状态", "查看执行记录与失败原因", "运行 状态 执行 记录 失败", RowGlyph.Pulse),
    FAQ("常见问题", "遇到问题先看这里", "常见问题 帮助 问题 faq", RowGlyph.Question),
    ABOUT("关于盒签", "版本、开源与参考项目", "关于 版本 更新 开源", RowGlyph.Info),
    INBOX("收件箱", "公告与版本消息", "收件箱 消息 公告 通知", RowGlyph.Inbox),
    SETTINGS("设置", "自动、通知与显示", "设置 自动 通知 外观 开关", RowGlyph.Settings),
    ;

    companion object {
        /** 搜索框空着时显示的快捷入口。 */
        val quick: List<GlobalSearchAction> = listOf(RECORDS, ACHIEVEMENTS, DATA, ACCOUNTS)
    }
}

internal fun searchActions(query: String): List<GlobalSearchAction> {
    val tokens = searchTokens(query)
    if (tokens.isEmpty()) return emptyList()
    return GlobalSearchAction.entries.filter {
        matchesSearchText("${it.title} ${it.hint} ${it.keywords}", tokens)
    }
}
