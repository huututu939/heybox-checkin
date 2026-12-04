package com.heybox.checkin.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 官方 provider 读回来的 device_id / token 只接受真实格式，别把降级串当令牌用。 */
class OfficialDeviceIdentityTest {

    @Test
    fun acceptsOfficialFormats() {
        assertTrue(OfficialDeviceIdentity.isUsable("0123456789abcdef", "B" + "a".repeat(88)))
        assertTrue(OfficialDeviceIdentity.isUsable("9774d56d682e549c", "B" + "x".repeat(20)))
    }

    @Test
    fun rejectsDegradedOrMalformed() {
        assertFalse(OfficialDeviceIdentity.isUsable("", "B" + "a".repeat(88)))
        assertFalse(OfficialDeviceIdentity.isUsable("random-uuid-with-dashes", "B" + "a".repeat(88)))
        assertFalse(OfficialDeviceIdentity.isUsable("0123456789abcdef", "D" + "a".repeat(20)))
        assertFalse(OfficialDeviceIdentity.isUsable("0123456789abcdef", ""))
    }
}