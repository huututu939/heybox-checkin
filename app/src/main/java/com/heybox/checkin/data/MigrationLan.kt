package com.heybox.checkin.data

import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

internal data class LanCandidate(val interfaceName: String, val address: String)

/** 局域网直传时找一个新机能连上的本机 IPv4（Wi-Fi / 热点优先）。 */
internal object MigrationLan {

    fun candidates(): List<LanCandidate> = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { iface ->
                Collections.list(iface.inetAddresses)
                    .filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .map { LanCandidate(iface.name.orEmpty(), it.hostAddress.orEmpty()) }
            }
            .let(::chooseAll)
    }.getOrDefault(emptyList())

    fun preferred(): LanCandidate? = candidates().firstOrNull()

    internal fun chooseAll(list: List<LanCandidate>): List<LanCandidate> =
        list.filter { isPrivateIpv4(it.address) }
            .sortedWith(compareBy({ interfaceRank(it.interfaceName) }, { it.address }))
            .distinctBy { it.address }

    internal fun interfaceRank(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower.startsWith("wlan") || lower.startsWith("ap") -> 0
            lower.startsWith("eth") -> 1
            lower.startsWith("en") -> 2
            lower.startsWith("rndis") -> 3
            else -> 4
        }
    }

    internal fun isPrivateIpv4(address: String): Boolean {
        val parts = address.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return when (parts[0]) {
            10 -> true
            172 -> parts[1] in 16..31
            192 -> parts[1] == 168
            else -> false
        }
    }
}
