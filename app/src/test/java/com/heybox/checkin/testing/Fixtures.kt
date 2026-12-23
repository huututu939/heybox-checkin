package com.heybox.checkin.testing

/**
 * 平台契约测试的响应夹具。
 *
 * 文件只保留官方接口的**响应形状**，账号 id、昵称、令牌全部是假值；
 * 真实抓包里的凭据不落仓库。
 */
object Fixtures {
    fun load(path: String): String {
        val stream = javaClass.classLoader?.getResourceAsStream("fixtures/$path")
            ?: error("找不到契约夹具：fixtures/$path")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
