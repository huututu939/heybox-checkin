package com.heybox.checkin

import com.heybox.checkin.core.recipe.NetworkGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class NetworkGuardTest {

    private fun ip(value: String): InetAddress = InetAddress.getByName(value)

    private val public = ip("93.184.216.34")

    private fun resolveTo(address: String): (String) -> List<InetAddress> = { listOf(ip(address)) }

    @Test
    fun `URL 解析归一化与非法形式`() {
        val url = NetworkGuard.parse("https://Example.COM:8443/path?x=1")
        assertEquals("https", url.scheme)
        assertEquals("example.com", url.host)
        assertEquals(8443, url.port)
        assertEquals("https://example.com:8443", url.origin)

        val defaultPort = NetworkGuard.parse("https://example.com/a")
        assertEquals(443, defaultPort.port)
        assertEquals(80, NetworkGuard.parse("http://example.com").port)
        assertEquals("https://example.com:443", NetworkGuard.originOf("https://EXAMPLE.com/x"))
        assertNull(NetworkGuard.originOf("not a url"))
    }

    @Test
    fun `非法 scheme 用户信息片段被拒绝`() {
        val bad = listOf(
            "ftp://example.com/",
            "file:///etc/passwd",
            "https://user:secret@example.com/",
            "https://example.com/#frag",
            "https:///",
            "",
        )
        bad.forEach { raw ->
            try {
                NetworkGuard.parse(raw)
                throw AssertionError("应该拒绝：$raw")
            } catch (e: NetworkGuard.BlockedException) {
                // ok
            }
        }
    }

    @Test
    fun `同源判断`() {
        assertTrue(NetworkGuard.sameOrigin("https://example.com/a", "https://EXAMPLE.com/b?x=1"))
        assertFalse(NetworkGuard.sameOrigin("https://example.com/a", "https://example.com:8443/b"))
        assertFalse(NetworkGuard.sameOrigin("https://example.com/a", "http://example.com/a"))
        assertFalse(NetworkGuard.sameOrigin("https://example.com/a", "https://sub.example.com/a"))
    }

    @Test
    fun `私网与保留地址一律拦截`() {
        val blocked = listOf(
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.1.1",
            "127.0.0.1",
            "0.0.0.0",
            "169.254.169.254",
            "100.64.0.1",
            "100.100.100.200",
            "192.0.0.8",
            "198.18.0.1",
            "198.51.100.10",
            "203.0.113.10",
            "224.0.0.1",
            "240.0.0.1",
            "255.255.255.255",
            "::1",
            "::",
            "fe80::1",
            "fc00::1",
            "fd12:3456::1",
            "ff02::1",
            "::ffff:10.0.0.1",
            "::ffff:127.0.0.1",
        )
        blocked.forEach { raw ->
            assertTrue("应该拦截 $raw", NetworkGuard.isBlockedAddress(ip(raw)))
        }
        val allowed = listOf("8.8.8.8", "93.184.216.34", "1.1.1.1", "172.15.0.1", "172.32.0.1", "2606:4700:4700::1111")
        allowed.forEach { raw ->
            assertFalse("不应拦截 $raw", NetworkGuard.isBlockedAddress(ip(raw)))
        }
    }

    @Test
    fun `checkUrl 放行公网地址`() {
        val url = NetworkGuard.checkUrl("https://example.com/a", resolve = resolveTo("93.184.216.34"))
        assertEquals("example.com", url.host)
    }

    @Test
    fun `checkUrl 拦截私网与混合解析结果`() {
        try {
            NetworkGuard.checkUrl("https://example.com/", resolve = resolveTo("10.0.0.5"))
            throw AssertionError("应该拦截")
        } catch (e: NetworkGuard.BlockedException) {
            assertTrue(e.message!!.contains("不允许"))
        }
        try {
            NetworkGuard.checkUrl(
                "https://example.com/",
                resolve = { listOf(public, ip("192.168.1.1")) },
            )
            throw AssertionError("混合解析结果也应拦截")
        } catch (e: NetworkGuard.BlockedException) {
            // ok
        }
    }

    @Test
    fun `默认只允许 https，http 需显式放行域名`() {
        val resolver = resolveTo("93.184.216.34")
        try {
            NetworkGuard.checkUrl("http://example.com/", resolve = resolver)
            throw AssertionError("默认应拦截 http")
        } catch (e: NetworkGuard.BlockedException) {
            assertTrue(e.message!!.contains("https"))
        }
        val allowed = NetworkGuard.checkUrl(
            "http://example.com/",
            allowHttpDomains = setOf("https://EXAMPLE.com/"),
            resolve = resolver,
        )
        assertEquals("http", allowed.scheme)
        try {
            NetworkGuard.checkUrl(
                "http://other.com/",
                allowHttpDomains = setOf("example.com"),
                resolve = resolver,
            )
            throw AssertionError("未放行的域名应拦截")
        } catch (e: NetworkGuard.BlockedException) {
            // ok
        }
    }

    @Test
    fun `解析失败按拦截处理`() {
        try {
            NetworkGuard.checkUrl("https://unknown.invalid/", resolve = { throw UnknownHostException("nope") })
            throw AssertionError("应抛 BlockedException")
        } catch (e: NetworkGuard.BlockedException) {
            assertTrue(e.message!!.contains("域名解析失败"))
        }
    }

    @Test
    fun `默认解析器对 IP 字面量也有效`() {
        assertNotNull(NetworkGuard.defaultResolve("127.0.0.1"))
        try {
            NetworkGuard.checkUrl("https://127.0.0.1/")
            throw AssertionError("回环地址应被拦截")
        } catch (e: NetworkGuard.BlockedException) {
            // ok
        }
    }
}
