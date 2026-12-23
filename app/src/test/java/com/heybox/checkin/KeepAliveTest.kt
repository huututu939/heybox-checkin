package com.heybox.checkin

import com.heybox.checkin.data.KeepAliveItem
import com.heybox.checkin.data.KeepAliveSnapshot
import com.heybox.checkin.data.KeepAliveStatus
import com.heybox.checkin.data.RomFamily
import com.heybox.checkin.data.keepAliveSummary
import com.heybox.checkin.data.romFamily
import com.heybox.checkin.data.romGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 保活向导的纯逻辑：ROM 识别、机型路径、待处理计数。 */
class KeepAliveTest {

    @Test
    fun `常见厂商能识别到对应 ROM`() {
        assertEquals(RomFamily.XIAOMI, romFamily("Xiaomi", "Redmi"))
        assertEquals(RomFamily.XIAOMI, romFamily("Xiaomi", "POCO"))
        assertEquals(RomFamily.HUAWEI, romFamily("HUAWEI", "HONOR"))
        assertEquals(RomFamily.OPPO, romFamily("OPPO", "OnePlus"))
        assertEquals(RomFamily.OPPO, romFamily("realme", "realme"))
        assertEquals(RomFamily.VIVO, romFamily("vivo", "iQOO"))
        assertEquals(RomFamily.SAMSUNG, romFamily("samsung", "samsung"))
        assertEquals(RomFamily.MEIZU, romFamily("Meizu", "Meizu"))
        assertEquals(RomFamily.OTHER, romFamily("Google", "Pixel"))
    }

    @Test
    fun `每种机型的设置路径都不为空`() {
        val samples = listOf(
            "Xiaomi" to "Redmi",
            "HUAWEI" to "HONOR",
            "OPPO" to "OnePlus",
            "vivo" to "iQOO",
            "samsung" to "samsung",
            "Meizu" to "Meizu",
            "Google" to "Pixel",
        )
        samples.forEach { (manufacturer, brand) ->
            val guide = romGuide(manufacturer, brand)
            assertTrue("${guide.label} 没有配置路径", guide.steps.size >= 2)
            assertTrue("${guide.label} 有空白步骤", guide.steps.all { it.isNotBlank() })
        }
    }

    @Test
    fun `待处理数量只算未就绪和待确认`() {
        val snapshot = KeepAliveSnapshot(
            guide = romGuide("Xiaomi", "Redmi"),
            items = listOf(
                KeepAliveItem("notify", "通知权限", "", KeepAliveStatus.READY),
                KeepAliveItem("battery", "忽略电池优化", "", KeepAliveStatus.TODO),
                KeepAliveItem("autostart", "自启动", "", KeepAliveStatus.CONFIRM, manual = true),
            ),
        )
        assertEquals(2, snapshot.pendingCount)
        assertEquals(1, snapshot.readyCount)
        assertEquals(3, snapshot.total)
    }

    @Test
    fun `摘要能说清已就绪和待处理`() {
        val snapshot = KeepAliveSnapshot(
            guide = romGuide("vivo", "iQOO"),
            items = listOf(
                KeepAliveItem("notify", "通知权限", "", KeepAliveStatus.READY),
                KeepAliveItem("battery", "忽略电池优化", "", KeepAliveStatus.TODO),
            ),
        )
        assertEquals("1/2 项已就绪，待处理 1 项", keepAliveSummary(snapshot))
    }
}
