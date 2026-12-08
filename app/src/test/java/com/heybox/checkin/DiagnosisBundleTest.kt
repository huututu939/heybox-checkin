package com.heybox.checkin

import com.heybox.checkin.data.AccountSummary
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

    @Test
    fun `诊断包的记录不含账号 ID`() {
        val account = AccountSummary(
            slot = 0,
            heyboxId = sentinelId,
            alias = "账号 1",
            expired = false,
            current = true,
        )
        val json = DiagnosisBundle.bundleRecordsJson(listOf(account to listOf(record())))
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
        val account = AccountSummary(
            slot = 1,
            heyboxId = sentinelId,
            alias = "小号",
            expired = true,
            current = false,
            paused = true,
        )
        val json = DiagnosisBundle.bundleRecordsJson(listOf(account to emptyList()))
        val item = JSONObject(json).getJSONArray("accounts").getJSONObject(0)

        assertTrue(item.getBoolean("paused"))
        assertEquals(0, item.getJSONArray("days").length())
        assertFalse(json.contains(sentinelId))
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