package com.heybox.checkin.core.script

import android.content.Context

/**
 * 随 APK 分发的内置脚本：放在 assets 的 scripts 目录（yaml 文件），账号记录只存 id / version。
 * 目录为空时返回空列表（顺丰协议过 gate 之前不塞示例脚本）。
 */
internal object BuiltinScripts {
    private const val DIR = "scripts"

    fun loadAll(context: Context): List<Script> {
        val assets = context.applicationContext.assets
        val names = runCatching { assets.list(DIR)?.toList().orEmpty() }.getOrDefault(emptyList())
        return names
            .filter { it.endsWith(".yaml") || it.endsWith(".yml") }
            .sorted()
            .mapNotNull { name ->
                runCatching {
                    val text = assets.open("$DIR/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
                    ScriptYaml.parse(text, builtIn = true)
                }.getOrNull()
            }
            .distinctBy { it.id }
    }

    fun find(context: Context, id: String): Script? =
        loadAll(context).firstOrNull { it.id == id }
}
