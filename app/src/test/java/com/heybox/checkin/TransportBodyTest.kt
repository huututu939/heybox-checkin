package com.heybox.checkin

import com.heybox.checkin.core.decodeResponseBody
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

/** 森空岛会回 gzip；HttpTransport 必须解成 JSON 文本再交给协议层。 */
class TransportBodyTest {

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }

    @Test
    fun `gzip 响应会先解压`() {
        val body = """{"code":0,"data":{"records":[]}}"""
        assertEquals(body, decodeResponseBody(gzip(body)))
    }

    @Test
    fun `普通文本原样返回`() {
        assertEquals("plain", decodeResponseBody("plain".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `坏掉的 gzip 退化为原文`() {
        val broken = byteArrayOf(0x1f, 0x8b.toByte(), 0x00, 0x01)
        assertEquals(broken.toString(Charsets.UTF_8), decodeResponseBody(broken))
    }
}