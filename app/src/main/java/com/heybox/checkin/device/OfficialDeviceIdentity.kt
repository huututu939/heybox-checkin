package com.heybox.checkin.device

import android.content.Context
import android.net.Uri
import com.heybox.checkin.data.AppLog

/**
 * 同一台手机上官方 App 已登录时，它会把本机真实的 device_id 和数美原生
 * x_xhh_tokenid 暴露在一个 exported provider 里。
 *
 * 盒签只取这两列，**不读 pkey**——登录凭据仍用盒签自己的会话。
 * 官方 provider 忽略 projection、固定返回四列，所以按列名取值，不碰 pkey 列。
 */
class OfficialDeviceIdentity(private val context: Context) {

    data class Identity(val deviceId: String, val token: String)

    fun read(): Identity? = runCatching {
        val uri = Uri.parse(CONTENT_URI)
        context.contentResolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val deviceIndex = cursor.getColumnIndex("device_id")
            val tokenIndex = cursor.getColumnIndex("x_xhh_tokenid")
            if (deviceIndex < 0 || tokenIndex < 0) return@use null
            val deviceId = cursor.getString(deviceIndex)?.trim().orEmpty()
            val token = cursor.getString(tokenIndex)?.trim().orEmpty()
            if (!isUsable(deviceId, token)) return@use null
            AppLog.info(context, "identity", "已读取官方 App 设备身份 deviceId长度=${deviceId.length}")
            Identity(deviceId, token)
        }
    }.onFailure {
        // 没装官方 App、没登录、被 ROM 限制都会走到这里；静默回退网页令牌即可
        AppLog.warn(context, "identity", "读取官方 App 设备身份失败：${it.javaClass.simpleName}")
    }.getOrNull()

    internal companion object {
        const val CONTENT_URI = "content://com.max.xiaoheihe.statusprovider/login"

        /** 官方 provider 固定返回 heybox_id / pkey / device_id / x_xhh_tokenid，只取后两列。 */
        val PROJECTION = arrayOf("device_id", "x_xhh_tokenid")

        /** 官方 device_id 是 Android ID（16 hex）、去横线 UUID（16 hex）或 MD5 前 15 位。 */
        val DEVICE_ID = Regex("^[0-9a-fA-F]{12,40}$")

        /** 数美原生正常返回 B + deviceId；D 开头是降级诊断串，不能当令牌用。 */
        val TOKEN = Regex("^B[A-Za-z0-9+/=_-]{10,999}$")

        internal fun isUsable(deviceId: String, token: String): Boolean =
            DEVICE_ID.matches(deviceId) && TOKEN.matches(token)
    }
}