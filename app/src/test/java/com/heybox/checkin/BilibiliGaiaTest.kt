package com.heybox.checkin

import com.heybox.checkin.core.platform.bilibili.BilibiliDeviceInfo
import com.heybox.checkin.core.platform.bilibili.BilibiliGaia
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** B 站设备档案 payload 的形状固定成契约，免得字段名被误改后静默失效。 */
class BilibiliGaiaTest {

    private val device = BilibiliDeviceInfo(
        screenWidth = 1080,
        screenHeight = 2400,
        language = "zh-CN",
        timeZone = "Asia/Shanghai",
    )

    @Test
    fun `payload 带齐顶层字段与设备信息`() {
        val payload = JSONObject(
            BilibiliGaia.payload(
                userAgent = "UA-测试",
                deviceUuid = "UUID-1",
                device = device,
                now = 1_700_000_000_000L,
            ),
        )

        assertEquals("1700000000000", payload.getString("5062"))
        assertEquals("UUID-1", payload.getString("df35"))
        assertEquals("333.1007.fp.risk", payload.getString("39c8"))
        assertEquals("1080x2400", payload.getString("6e7c"))
        assertTrue(payload.has("54ef"))

        val inner = payload.getJSONObject("3c43")
        assertEquals("UA-测试", inner.getString("b8ce"))
        assertEquals("zh-CN", inner.getString("07a4"))
        assertEquals("Asia/Shanghai", inner.getString("6aa9"))
        assertEquals(1080, inner.getJSONArray("748e").getInt(0))
        assertEquals(2400, inner.getJSONArray("748e").getInt(1))
        assertEquals(2352, inner.getJSONArray("d61f").getInt(1))

        // 54ef 是字符串化的 AB 配置，不是对象
        assertNotNull(JSONObject(payload.getString("54ef")).optString("uniq_page_id"))
    }

    @Test
    fun `payload 每次的随机指纹不一样`() {
        val one = JSONObject(BilibiliGaia.payload("UA", "U", device, now = 1L))
        val two = JSONObject(BilibiliGaia.payload("UA", "U", device, now = 1L))

        assertEquals(one.getString("5062"), two.getString("5062"))
        assertTrue(
            one.getJSONObject("3c43").getString("13ab") !=
                two.getJSONObject("3c43").getString("13ab"),
        )
    }
}
