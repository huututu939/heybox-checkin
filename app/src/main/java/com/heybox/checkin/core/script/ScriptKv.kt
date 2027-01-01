package com.heybox.checkin.core.script

import android.content.Context

/**
 * 脚本 KV：按脚本隔离，只存本机（不随历史备份/换机迁移），单脚本总量上限 64KB。
 * key 最长 128 字符，单个 value 最长 8KB。
 */
internal class ScriptKv(context: Context, private val scriptId: String) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val prefix = "v1:$scriptId:"

    fun get(key: String): String? {
        validateKey(key)
        return prefs.getString(prefix + key, null)
    }

    fun set(key: String, value: String) {
        validateKey(key)
        val valueBytes = value.toByteArray(Charsets.UTF_8).size
        if (valueBytes > MAX_VALUE_BYTES) {
            throw IllegalArgumentException("KV 单个 value 不能超过 ${MAX_VALUE_BYTES / 1024} KB")
        }
        val keyBytes = key.toByteArray(Charsets.UTF_8).size
        val old = prefs.getString(prefix + key, null)
        val oldBytes = old?.toByteArray(Charsets.UTF_8)?.size ?: 0
        val total = usedBytes() - oldBytes + valueBytes + keyBytes
        if (total > MAX_TOTAL_BYTES) {
            throw IllegalArgumentException("脚本 KV 总量超过 ${MAX_TOTAL_BYTES / 1024} KB 上限")
        }
        prefs.edit().putString(prefix + key, value).apply()
    }

    fun remove(key: String) {
        validateKey(key)
        prefs.edit().remove(prefix + key).apply()
    }

    fun clear() {
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        if (keys.isEmpty()) return
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun usedBytes(): Int {
        var total = 0
        for ((k, v) in prefs.all) {
            if (!k.startsWith(prefix)) continue
            total += k.removePrefix(prefix).toByteArray(Charsets.UTF_8).size
            total += (v as? String)?.toByteArray(Charsets.UTF_8)?.size ?: 0
        }
        return total
    }

    private fun validateKey(key: String) {
        require(key.isNotEmpty() && key.length <= MAX_KEY_CHARS) { "KV key 必须为 1~$MAX_KEY_CHARS 字符" }
    }

    private companion object {
        const val PREFS_NAME = "script_kv"
        const val MAX_KEY_CHARS = 128
        const val MAX_VALUE_BYTES = 8 * 1024
        const val MAX_TOTAL_BYTES = 64 * 1024
    }
}
