package com.heybox.checkin

import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.MAX_IMPORT_RECORDS
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.dayKey
import com.heybox.checkin.data.historyJson
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupGroupsTest {

    private fun at(day: Int, hour: Int = 9): Long =
        Calendar.getInstance().apply {
            clear()
            set(2026, 10, day, hour, 10)
        }.timeInMillis

    private fun done(day: Int, coin: Long = 100) = RunRecord(
        at = at(day),
        executed = true,
        expDelta = 90,
        coinDelta = coin,
        batteryDelta = 1,
        exp = 170,
        coin = 1000,
        battery = 5,
        level = 3,
        maxExp = 200,
        signed = true,
        taskStates = mapOf("sign" to "finish"),
    )

    @Test
    fun `schema 2 按账号分组往返`() {
        val groups = mapOf(
            "111" to listOf(done(1)),
            "222" to listOf(done(2)),
        )
        val parsed = HistoryBackup.parseGroups(HistoryBackup.groupsJson(groups))

        assertEquals(setOf("111", "222"), parsed.keys)
        assertEquals(1, parsed.getValue("111").size)
        assertEquals(1, parsed.getValue("222").size)
        assertEquals(2, parsed.getValue("222").single().let { dayKey(it.at) % 100 })
    }

    @Test
    fun `备份分组可携带自定义配方结构且不含凭据`() {
        val yaml = "schema: heybox-recipe/1\nid: example.daily\nname: 示例\nbaseUrl: https://example.com\nsteps: []\nsuccess: { all: [\"true\"] }"
        val text = HistoryBackup.groupsJson(
            mapOf("custom:example.daily" to listOf(done(1))),
            mapOf("custom:example.daily" to yaml),
        )
        val content = HistoryBackup.parseBackupContent(text)!!
        assertEquals(setOf("custom:example.daily"), content.groups.keys)
        assertEquals(yaml, content.recipes["custom:example.daily"])
        assertEquals(1, content.groups.getValue("custom:example.daily").size)
        assertTrue(!text.contains("secret"))
    }

    @Test
    fun `schema 1 旧备份归到待认领的空账号`() {
        val parsed = HistoryBackup.parseGroups(historyJson(listOf(done(1))))

        assertEquals(setOf(""), parsed.keys)
        assertEquals(1, parsed.getValue("").size)
    }

    @Test
    fun `超过保留上限的备份整份拒绝`() {
        val tooMany = (1..(MAX_IMPORT_RECORDS + 1)).map { done(1) }
        assertTrue(HistoryBackup.parseGroups(historyJson(tooMany)).isEmpty())
    }

    @Test
    fun `坏 JSON 与外应用文件解析为空`() {
        assertTrue(HistoryBackup.parseGroups("不是 JSON").isEmpty())
        assertTrue(HistoryBackup.parseGroups("""{"app":"other","records":[]}""").isEmpty())
    }

    @Test
    fun `同一天以本机为准，备份里多出来的日子保留`() {
        val existing = listOf(done(1, coin = 100), done(2, coin = 100))
        val mine = listOf(done(2, coin = 300), done(3, coin = 300))

        val merged = HistoryBackup.mergeByDay(existing, mine)

        assertEquals(3, merged.size)
        assertEquals(300L, merged.first { dayKey(it.at) == dayKey(at(2)) }.coinDelta)
        assertTrue(merged.any { dayKey(it.at) == dayKey(at(1)) })
    }

    @Test
    fun `还没被认领的旧备份不会因为别的账号先写就丢失`() {
        // 模拟：设备上是 schema 1 旧备份，某个新平台账号先跑完写了一次
        val legacy = HistoryBackup.parseGroups(historyJson(listOf(done(1))))
        val written = HistoryBackup.parseGroups(
            HistoryBackup.groupsJson(legacy + ("bilibili:123" to listOf(done(2)))),
        )

        // 旧记录要原样留着，等小黑盒槽位 0 第一次写入时再认领
        assertEquals(setOf("", "bilibili:123"), written.keys)
        assertEquals(1, written.getValue("").size)
    }
}