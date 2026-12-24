package com.heybox.checkin

import com.heybox.checkin.data.LanCandidate
import com.heybox.checkin.data.MigrationLan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationLanTest {

    @Test
    fun `只认私有网段`() {
        assertTrue(MigrationLan.isPrivateIpv4("192.168.1.23"))
        assertTrue(MigrationLan.isPrivateIpv4("10.0.2.15"))
        assertTrue(MigrationLan.isPrivateIpv4("172.16.0.1"))
        assertTrue(MigrationLan.isPrivateIpv4("172.31.255.255"))
        assertFalse(MigrationLan.isPrivateIpv4("172.32.0.1"))
        assertFalse(MigrationLan.isPrivateIpv4("8.8.8.8"))
        assertFalse(MigrationLan.isPrivateIpv4("169.254.1.1"))
        assertFalse(MigrationLan.isPrivateIpv4("999.1.1.1"))
        assertFalse(MigrationLan.isPrivateIpv4("not-an-ip"))
    }

    @Test
    fun `Wi-Fi 与热点优先于其它网卡`() {
        val chosen = MigrationLan.chooseAll(
            listOf(
                LanCandidate("rmnet0", "10.1.2.3"),
                LanCandidate("eth0", "192.168.1.50"),
                LanCandidate("wlan0", "192.168.1.23"),
                LanCandidate("ap0", "192.168.43.1"),
            ),
        )
        assertEquals(listOf("wlan0", "ap0", "eth0", "rmnet0"), chosen.map { it.interfaceName })
    }

    @Test
    fun `公网与重复地址被过滤`() {
        val chosen = MigrationLan.chooseAll(
            listOf(
                LanCandidate("wlan0", "192.168.1.23"),
                LanCandidate("wlan1", "192.168.1.23"),
                LanCandidate("wlan0", "8.8.8.8"),
            ),
        )
        assertEquals(1, chosen.size)
        assertEquals("192.168.1.23", chosen.single().address)
    }
}
