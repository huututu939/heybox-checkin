package com.heybox.checkin

import com.heybox.checkin.data.DiagnosisBundle
import com.heybox.checkin.data.RunRecord
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosisBundleTest {

    private val sentinelId = "TEST-ACCOUNT-ID"

    private fun record() = RunRecord(
        at = 1_793_000_000_000L,
        executed = true,
        expDelta = 90,
        coinDelta = 0,
        batteryDelta = null,
        exp = 170,
        coin = 1000,
        battery = 5,
        level = 3,
        maxExp = 200,
        signed = true,
        taskStates = mapOf("sign" to "finish"),
        signUnpaid = true,
    )

    private fun account(
        platform: String = "heybox",
        slot: Int = 0,
        label: String = "账号 1",
        paused: Boolean = false,
        expired: Boolean = false,
        records: List<RunRecord> = listOf(record()),
    ) = DiagnosisBundle.BundleAccount(
        platform = platform,
        slot = slot,
        label = label,
        paused = paused,
        expired = expired,
        records = records,
    )

    @Test
    fun `诊断包的记录不含账号 ID`() {
        val json = DiagnosisBundle.bundleRecordsJson(listOf(account(label = "账号 1")))
        val day = JSONObject(json)
            .getJSONArray("accounts")
            .getJSONObject(0)
            .getJSONArray("days")
            .getJSONObject(0)

        assertTrue(day.getBoolean("sign_unpaid"))
        assertFalse(day.has("heybox_id"))
        assertFalse(json.contains("heybox_id"))
        assertFalse(json.contains(sentinelId))
        assertTrue(json.contains("账号 1"))
        assertEquals(1_793_000_000_000L, day.getLong("at"))
    }

    @Test
    fun `没有记录的账号也保留分组`() {
        val json = DiagnosisBundle.bundleRecordsJson(
            listOf(account(slot = 1, label = "小号", paused = true, expired = true, records = emptyList())),
        )
        val item = JSONObject(json).getJSONArray("accounts").getJSONObject(0)

        assertTrue(item.getBoolean("paused"))
        assertTrue(item.getBoolean("expired"))
        assertEquals(0, item.getJSONArray("days").length())
        assertFalse(json.contains(sentinelId))
    }

    @Test
    fun `多平台账号各自一组并带平台 id`() {
        val json = DiagnosisBundle.bundleRecordsJson(
            listOf(
                account(platform = "heybox", slot = 0, label = "账号 1"),
                account(platform = "bilibili", slot = 1, label = "B站 2"),
                account(platform = "mihoyo", slot = 0, label = "米游社 1", records = emptyList()),
            ),
        )
        val array = JSONObject(json).getJSONArray("accounts")
        assertEquals(3, array.length())
        assertEquals("heybox", array.getJSONObject(0).getString("platform"))
        assertEquals("bilibili", array.getJSONObject(1).getString("platform"))
        assertEquals("mihoyo", array.getJSONObject(2).getString("platform"))
        assertEquals("B站 2", array.getJSONObject(1).getString("alias"))
    }

    @Test
    fun `诊断包用 ASCII 文件名且内容可读`() {
        val file = java.io.File.createTempFile("heybox-diag", ".zip")
        try {
            DiagnosisBundle.writeZip(
                file,
                listOf(
                    "README.txt" to "内容说明",
                    "recent.json" to """{"accounts":[]}""",
                ),
            )
            java.util.zip.ZipFile(file).use { zip ->
                assertTrue(zip.getEntry("README.txt") != null)
                assertTrue(zip.getEntry("recent.json") != null)
                val text = zip.getInputStream(zip.getEntry("README.txt"))
                    .readBytes()
                    .toString(Charsets.UTF_8)
                assertEquals("内容说明", text)
            }
        } finally {
            file.delete()
        }
    }
}