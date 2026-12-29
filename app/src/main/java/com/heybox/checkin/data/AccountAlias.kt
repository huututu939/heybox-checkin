package com.heybox.checkin.data

/**
 * 账号改名。
 *
 * 名字只在本机显示，用来区分同一个平台的多个账号（主号 / 小号）。
 *
 * 三条规矩：
 * - **最多 20 个字**：超了截断，不静默丢掉用户的输入；
 * - **留空 = 不要备注**：显示时回落到平台给的昵称，昵称为空再回落到「平台名 + 序号」；
 * - **首尾空白不算内容**：用户敲出来的空格不该进名字。
 */
internal const val ALIAS_MAX_LENGTH = 20

/** 用户输入的名字整理成要存的样子：去首尾空白、截断到 20 字。 */
internal fun normalizeAlias(raw: String): String = raw.trim().take(ALIAS_MAX_LENGTH)

/**
 * 这个账号最后显示的名字。
 *
 * @param alias 用户设的备注，空表示没设。
 * @param displayName 平台给的昵称（小黑盒没有这一项）。
 * @param fallback 没有备注也没有昵称时的兜底（小黑盒是「账号 N」）。
 */
internal fun accountLabel(
    alias: String,
    displayName: String?,
    fallback: String,
): String = alias.ifBlank {
    displayName?.takeIf { it.isNotBlank() } ?: fallback
}
