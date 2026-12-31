package com.heybox.checkin.core.recipe

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * 配方 / PROBE 的网络出入口守卫。
 *
 * 规则（用户 2026-12-31 确认）：
 * - 默认只允许 https；http 只有在 App 里按域名显式放行才允许；
 * - 域名解析后的**所有**地址都必须是公网地址：私网、回环、link-local、CGNAT、
 *   云元数据（169.254.169.254 / 100.100.100.200 等）、保留段一律拒绝；
 * - 每次重定向都要重新过这道检查（调用方负责逐跳调用）。
 *
 * 解析可注入：生产用系统 DNS，单测给固定地址，避免依赖外网。
 */
internal object NetworkGuard {

    class BlockedException(message: String) : Exception(message)

    data class Url(
        val raw: String,
        val scheme: String,
        val host: String,
        val port: Int,
    ) {
        /** scheme://host:port 的小写归一化形式，用于同源判断。 */
        val origin: String get() = "$scheme://$host:$port"
    }

    fun normalizeHost(host: String): String =
        host.trim().removeSurrounding("[", "]").trimEnd('.').lowercase()

    /**
     * 解析 URL 并做格式校验（不联网）。
     * 不合法的 URL / 不允许的协议直接抛 [BlockedException]。
     */
    fun parse(raw: String): Url {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 4096) throw BlockedException("URL 为空或过长")
        if (text.any { it.code < 0x20 || it.code == 0x7f }) throw BlockedException("URL 含控制字符")
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            throw BlockedException("URL 格式不正确")
        }
        val scheme = uri.scheme?.lowercase() ?: throw BlockedException("URL 缺少协议")
        if (scheme != "https" && scheme != "http") throw BlockedException("只支持 https / http")
        if (uri.rawUserInfo != null) throw BlockedException("URL 不允许携带用户信息")
        if (uri.rawFragment != null) throw BlockedException("URL 不能带 # 片段")
        val host = uri.host ?: throw BlockedException("URL 缺少域名")
        val normalizedHost = normalizeHost(host)
        if (normalizedHost.isEmpty()) throw BlockedException("URL 缺少域名")
        val port = if (uri.port == -1) {
            if (scheme == "https") 443 else 80
        } else {
            uri.port
        }
        if (port !in 1..65535) throw BlockedException("端口不合法")
        return Url(text, scheme, normalizedHost, port)
    }

    private fun parseOrNull(raw: String): Url? = runCatching { parse(raw) }.getOrNull()

    fun originOf(raw: String): String? = parseOrNull(raw)?.origin

    fun sameOrigin(a: String, b: String): Boolean {
        val pa = parseOrNull(a) ?: return false
        val pb = parseOrNull(b) ?: return false
        return pa.scheme == pb.scheme && pa.host == pb.host && pa.port == pb.port
    }

    /**
     * 校验一个即将请求的 URL。
     *
     * @param allowHttpDomains 用户在 App 里显式放行的 http 域名（可带 scheme/路径，按 host 归一化）
     * @param resolve 域名解析；默认系统 DNS，单测注入固定值
     */
    fun checkUrl(
        rawUrl: String,
        allowHttpDomains: Set<String> = emptySet(),
        resolve: (String) -> List<InetAddress> = ::defaultResolve,
    ): Url {
        val parsed = parse(rawUrl)
        if (parsed.scheme == "http") {
            val allowed = allowHttpDomains.any { normalizeHost(it.substringAfter("://").substringBefore('/').substringBefore(':')) == parsed.host }
            if (!allowed) throw BlockedException("只允许 https；http 需先在 App 里显式放行该域名")
        }
        val addresses = try {
            resolve(parsed.host)
        } catch (e: UnknownHostException) {
            throw BlockedException("域名解析失败：${parsed.host}")
        } catch (e: Exception) {
            throw BlockedException("域名解析失败：${parsed.host}")
        }
        if (addresses.isEmpty()) throw BlockedException("域名解析失败：${parsed.host}")
        for (address in addresses) {
            if (isBlockedAddress(address)) {
                throw BlockedException("该地址不允许访问（私网/回环/保留地址）")
            }
        }
        return parsed
    }

    /**
     * 私网 / 回环 / link-local / CGNAT / 云元数据 / 保留地址判断。
     * 只看字节，不发起任何网络请求。
     */
    fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xff
            val b1 = bytes[1].toInt() and 0xff
            val b2 = bytes[2].toInt() and 0xff
            // 0.0.0.0/8, 10/8, 127/8, 169.254/16, 172.16/12, 192.168/16
            if (b0 == 0 || b0 == 10 || b0 == 127 || b0 == 169 && b1 == 254) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
            // CGNAT 100.64/10：阿里云元数据 100.100.100.200 也在这段
            if (b0 == 100 && b1 in 64..127) return true
            // 保留 / 文档 / 基准测试段
            if (b0 == 192 && b1 == 0 && b2 == 0) return true
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
            if (b0 == 198 && b1 == 51 && b2 == 100) return true
            if (b0 == 203 && b1 == 0 && b2 == 113) return true
            // 组播（224/4）与保留（240/4，含 255.255.255.255 广播）
            if (b0 >= 224) return true
            return false
        }
        if (bytes.size == 16) {
            // IPv4-mapped IPv6：::ffff:a.b.c.d
            val mapped = (0..9).all { bytes[it] == 0.toByte() } &&
                bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
            if (mapped) {
                return isBlockedAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
            }
            // ::/128 与 ::1/128
            if (bytes.all { it == 0.toByte() }) return true
            if ((0..14).all { bytes[it] == 0.toByte() } && bytes[15] == 1.toByte()) return true
            // fc00::/7 唯一本地地址
            if ((bytes[0].toInt() and 0xfe) == 0xfc) return true
            // ff00::/8 组播
            if (bytes[0] == 0xff.toByte()) return true
            return false
        }
        return true
    }

    fun defaultResolve(host: String): List<InetAddress> =
        InetAddress.getAllByName(host).toList()
}
