package com.heybox.checkin

import com.heybox.checkin.data.FailureKind
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.csvField
import com.heybox.checkin.data.historyCsv
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.heybox.checkin.data.historyJson
import com.heybox.checkin.data.recordsFromJson
import com.heybox.checkin.data.toJsonObject
import org.junit.Assert.assertNull

class HistoryExportTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int = 9): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, 10)
        }.timeInMillis

    private fun done(millis: Long) = RunRecord(
        at = millis,
        executed = true,
        expDelta = 90,
        coinDelta = 300,
        batteryDelta = 1,
        exp = 170,
        coin = 1000,
        battery = 5,
        level = 3,
        maxExp = 200,
        signed = true,
        taskStates = mapOf("sign" to "finish", "1" to "finish"),
    )

    @Test
    fun `CSV 带 BOM 和表头`() {
        val csv = historyCsv(emptyList())
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("日期时间,平台,状态,经验增量"))
    }

    @Test
    fun `B站记录带平台与摘要往返`() {
        val record = RunRecord.fromPlatform(
            at = at(2026, 12, 9),
            platform = Platform.BILIBILI,
            success = true,
            summary = "经验 +15",
            tasks = mapOf("watch" to "finish"),
            rewards = mapOf("exp" to 15L),
        )
        val restored = recordsFromJson(historyJson(listOf(record)))!!
        assertEquals("bilibili", restored[0].platform)
        assertEquals("经验 +15", restored[0].summary)
        assertEquals(15L, restored[0].rewards["exp"])
        val line = historyCsv(listOf(record)).trim().lines()[1]
        assertTrue(line.contains(",B站,"))
        assertTrue(line.contains("经验 +15"))
    }

    @Test
    fun `按时间正序一天一行`() {
        val csv = historyCsv(
            listOf(
                done(at(2026, 11, 25)),
                done(at(2026, 11, 24)),
            ),
        )
        val lines = csv.trim().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[1].startsWith("2026-11-24"))
        assertTrue(lines[2].startsWith("2026-11-25"))
    }

    @Test
    fun `三种状态写成人话`() {
        val skipped = done(at(2026, 11, 24)).copy(executed = false, signed = false)
        val failed = RunRecord.failure(at(2026, 11, 25), "连接超时", FailureKind.NETWORK)
        val csv = historyCsv(listOf(done(at(2026, 11, 23)), skipped, failed))
        val lines = csv.trim().lines()
        assertTrue(lines[1].contains(",完成,"))
        assertTrue(lines[2].contains(",其它入口,"))
        assertTrue(lines[3].contains(",失败,"))
        assertTrue(lines[3].contains("连接超时"))
    }

    @Test
    fun `逗号和引号按 RFC 4180 转义`() {
        assertEquals("\"a,b\"", csvField("a,b"))
        assertEquals("\"他说\"\"好\"\"\"", csvField("他说\"好\""))
        assertEquals("普通", csvField("普通"))
        // 失败原因里带逗号时整格加引号，列数不会错位
        val failed = RunRecord.failure(at(2026, 11, 25), "服务异常,稍后重试", FailureKind.SERVER)
        val line = historyCsv(listOf(failed)).trim().lines()[1]
        assertTrue(line.contains("\"服务异常,稍后重试\""))
        // 公式前缀 + 逗号：单引号要在引号字段内部，不能把双引号顶到第二位
        assertEquals("\"'=1,2\"", csvField("=1,2"))
        assertEquals("'=SUM(A1)", csvField("=SUM(A1)"))
    }

    @Test
    fun `没有增量的日子留空而不是写 0`() {
        val skipped = done(at(2026, 11, 24))
            .copy(executed = false, expDelta = null, coinDelta = 0, batteryDelta = null)
        val line = historyCsv(listOf(skipped)).trim().lines()[1]
        // 日期时间,状态,经验增量,H币增量,签到未入账,电池增量 → 增量为空的列相邻两个逗号
        assertTrue(line.contains(",其它入口,,0,,,"))
    }

    @Test
    fun `签到未入账跟着备份与 CSV 走`() {
        val unpaid = done(at(2026, 11, 25)).copy(signUnpaid = true)
        val restored = recordsFromJson(historyJson(listOf(unpaid)))!!
        assertTrue(restored[0].signUnpaid)
        val line = historyCsv(listOf(unpaid)).trim().lines()[1]
        assertTrue(line.contains(",300,是,1,"))
        // 正常入账的日子这一列留空，不写「否」
        val normal = historyCsv(listOf(done(at(2026, 11, 24)))).trim().lines()[1]
        assertFalse(normal.contains(",是,"))
    }

    @Test
    fun `JSON 备份往返保留全部字段`() {
        val record = done(at(2026, 11, 25))
        val restored = recordsFromJson(historyJson(listOf(record)))!!
        assertEquals(1, restored.size)
        assertEquals(record, restored[0])
    }

    @Test
    fun `失败记录的分类进 JSON`() {
        val failed = RunRecord.failure(at(2026, 11, 25), "连接超时", FailureKind.NETWORK)
        val restored = recordsFromJson(historyJson(listOf(failed)))!!
        assertEquals("连接超时", restored[0].error)
        assertEquals("network", restored[0].errorKind)
        assertEquals(false, restored[0].signed)
    }

    @Test
    fun `不是盒签备份或坏 JSON 返回 null`() {
        assertNull(recordsFromJson("不是JSON"))
        assertNull(recordsFromJson("""{"app":"other","records":[]}"""))
        assertNull(recordsFromJson("""{"app":"heybox-checkin"}"""))
    }

    @Test
    fun `备份导入摘要给出范围与覆盖天数`() {
        val backup = listOf(done(at(2026, 11, 24)), done(at(2026, 11, 25)))
        val summary = com.heybox.checkin.data.backupImportSummary(backup, emptySet())
        assertTrue(summary.contains("2 天签到记录"))
        assertTrue(summary.contains("2026/11/24"))
        assertTrue(summary.contains("2026/11/25"))
        assertTrue(!summary.contains("涉及"))

        val clash = com.heybox.checkin.data.backupImportSummary(
            backup,
            setOf(com.heybox.checkin.data.dayKey(at(2026, 11, 25))),
        )
        assertTrue(clash.contains("涉及 1 天"))
    }

    @Test
    fun `坏记录被丢弃且同天只留一条`() {
        val good = done(at(2026, 11, 24))
        val json = """{"app":"heybox-checkin","schema":1,"records":[
            {},
            {"at":0},
            {"at":${System.currentTimeMillis() + 48L * 3600_000L}, "executed": true},
            ${good.toJsonObject()},
            ${good.toJsonObject()}
        ]}"""
        val records = recordsFromJson(json)!!
        assertEquals(1, records.size)
        assertEquals(good.at, records[0].at)
    }

    @Test
    fun `条数离谱的备份整份拒绝`() {
        val many = (0 until 500).joinToString(",") { """{"at":${1760000000000L + it * 60000L}}""" }
        val json = """{"app":"heybox-checkin","schema":1,"records":[$many]}"""
        assertNull(recordsFromJson(json))
    }

    @Test
    fun `本地读回宽容保留未来时间戳，导入才拒绝`() {
        val future = System.currentTimeMillis() + 48L * 3600_000L
        val json = """{"at":$future, "executed": true, "signed": true}"""
        // 本地落库读回必须保留：设备时钟被回调时不能丢记录（appendHistory 会重写 prefs）
        val kept = com.heybox.checkin.data.runRecordFromJson(org.json.JSONObject(json))
        assertEquals(future, kept?.at)
        // 备份导入严格：未来的记录视为伪造，过滤后一条不剩就是空列表
        val imported = recordsFromJson("""{"app":"heybox-checkin","schema":1,"records":[$json]}""")
        assertTrue(imported != null && imported.isEmpty())
    }

    @Test
    fun `离谱数值被夹回边界`() {
        val json = """{"at":${System.currentTimeMillis()}, "coin": -99999999, "level": 999999, "signed": true}"""
        val record = com.heybox.checkin.data.runRecordFromJson(org.json.JSONObject(json), rejectFuture = true)!!
        assertEquals(0L, record.coin)
        assertEquals(1000L, record.level)
    }

    @Test
    fun `备份合并保留本机没有的旧日，同天以本机为准`() {
        val backup = listOf(done(at(2026, 10, 1)), done(at(2026, 10, 2)), done(at(2026, 11, 20)))
        val local = listOf(done(at(2026, 11, 20)), done(at(2026, 11, 21)))
        val merged = com.heybox.checkin.data.HistoryBackup.mergeByDay(backup, local)
        // 备份 3 天全保留（本机没有 10 月的两条）+ 本机新增 11/21，11/20 同天去重
        assertEquals(4, merged.size)
        assertTrue(merged.any { it.at == at(2026, 10, 1) })
        assertTrue(merged.any { it.at == at(2026, 10, 2) })
        assertEquals(at(2026, 11, 21), merged.first().at)
        assertEquals(1, merged.count { it.at == at(2026, 11, 20) })
    }

    @Test
    fun `全账号 CSV 多一列账号且按账号分组`() {
        val heybox = com.heybox.checkin.data.AccountHistory(
            key = "heybox:1",
            platform = Platform.HEYBOX,
            accountId = "1",
            label = "夜航",
            records = listOf(done(at(2026, 11, 24))),
        )
        val bili = com.heybox.checkin.data.AccountHistory(
            key = "bilibili:2",
            platform = Platform.BILIBILI,
            accountId = "2",
            label = "星野",
            records = listOf(
                RunRecord.fromPlatform(
                    at = at(2026, 11, 25),
                    platform = Platform.BILIBILI,
                    success = true,
                    summary = "经验 +15",
                    tasks = emptyMap(),
                    rewards = mapOf("exp" to 15L),
                ),
            ),
        )
        val csv = com.heybox.checkin.data.historyCsvByAccount(listOf(heybox, bili))
        assertTrue(csv.contains("日期时间,平台,账号,状态"))
        assertTrue(csv.contains("小黑盒,夜航"))
        assertTrue(csv.contains("B站,星野"))
    }

    @Test
    fun `全账号 JSON 按平台前缀分组，可被备份解析`() {
        val account = com.heybox.checkin.data.AccountHistory(
            key = "bilibili:2",
            platform = Platform.BILIBILI,
            accountId = "2",
            label = "星野",
            records = listOf(done(at(2026, 11, 25))),
        )
        val text = com.heybox.checkin.data.historyJsonByAccount(listOf(account))
        val groups = com.heybox.checkin.data.HistoryBackup.parseGroups(text)
        assertEquals(setOf("bilibili:2"), groups.keys)
        assertEquals(1, groups.getValue("bilibili:2").size)
    }

    @Test
    fun `JSON 导出带自定义配方结构`() {
        val yaml = "schema: heybox-recipe/1\nid: example.daily\nname: 示例\nbaseUrl: https://example.com\nsteps: []\nsuccess: { all: [\"true\"] }"
        val account = com.heybox.checkin.data.AccountHistory(
            key = "custom:example.daily",
            platform = Platform.CUSTOM,
            accountId = "example.daily",
            label = "示例",
            records = listOf(done(at(2026, 11, 25))),
            recipeYaml = yaml,
        )
        val text = com.heybox.checkin.data.historyJsonByAccount(listOf(account))
        val content = com.heybox.checkin.data.HistoryBackup.parseBackupContent(text)!!
        assertEquals(setOf("custom:example.daily"), content.groups.keys)
        assertEquals(yaml, content.recipes["custom:example.daily"])
        assertTrue(!text.contains("secret"))
    }

    @Test
    fun `账号 key 带平台前缀`() {
        assertEquals("tieba:abc", com.heybox.checkin.data.accountKey(Platform.TIEBA, "abc"))
    }
}
