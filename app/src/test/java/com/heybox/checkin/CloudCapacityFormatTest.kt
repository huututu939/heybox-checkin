package com.heybox.checkin

import com.heybox.checkin.ui.formatCloudCapacity
import org.junit.Assert.assertEquals
import org.junit.Test

/** 天翼云盘的容量小字：接口给字节数，记录里存 MB，显示时往上换算。 */
class CloudCapacityFormatTest {

    @Test
    fun `不足 1 GB 用 MB`() {
        assertEquals("0 MB", formatCloudCapacity(0L))
        assertEquals("500 MB", formatCloudCapacity(500L))
        assertEquals("1023 MB", formatCloudCapacity(1023L))
    }

    @Test
    fun `GB 带一位小数`() {
        assertEquals("1.0 GB", formatCloudCapacity(1_024L))
        assertEquals("1.5 GB", formatCloudCapacity(1_536L))
        assertEquals("1.9 GB", formatCloudCapacity(2_047L))
    }

    @Test
    fun `十个单位以上不带小数`() {
        assertEquals("10 GB", formatCloudCapacity(10_240L))
        assertEquals("50 GB", formatCloudCapacity(51_200L))
    }

    @Test
    fun `会员的大容量换到 TB`() {
        assertEquals("1.0 TB", formatCloudCapacity(1_048_576L))
        assertEquals("2.0 TB", formatCloudCapacity(2_097_152L))
        assertEquals("4.0 TB", formatCloudCapacity(4_194_304L))
        assertEquals("8.0 TB", formatCloudCapacity(8_388_608L))
    }
}
