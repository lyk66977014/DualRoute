package com.dualroute.app.core

import com.dualroute.app.model.PhysicalNetworkInfo
import java.io.InputStream
import java.net.Inet6Address
import java.net.InetAddress
import org.json.JSONObject

// Android may change addresses without changing the Network handle.
internal fun PhysicalNetworkInfo.sameExitPath(old: PhysicalNetworkInfo) =
    handle == old.handle && interfaceName == old.interfaceName &&
        hasV4 == old.hasV4 && hasV6 == old.hasV6 &&
        localIpv4 == old.localIpv4 && localIpv6 == old.localIpv6

internal fun PhysicalNetworkInfo.withPreviousExit(old: PhysicalNetworkInfo) =
    if (!sameExitPath(old)) this else copy(
        publicIp = old.publicIp, publicIpv6 = old.publicIpv6, publicRegion = old.publicRegion,
        probingPublicIp = old.probingPublicIp, v4Reachable = old.v4Reachable, v6Reachable = old.v6Reachable,
    )

private const val MAX_EXIT_BYTES = 8192

// Bound the decoded stream even when Content-Length is missing or compressed.
internal fun readExitBody(input: InputStream): String? = input.use {
    val bytes = ByteArray(MAX_EXIT_BYTES + 1)
    var size = 0
    while (size < bytes.size) {
        val n = it.read(bytes, size, bytes.size - size)
        if (n < 0) return@use String(bytes, 0, size, Charsets.UTF_8)
        if (n == 0) return@use null
        size += n
    }
    null
}

private val country = Regex("[A-Z]{2}")
private val octet = Regex("0|[1-9][0-9]{0,2}")
private fun ipv4(ip: String) = ip.split('.').let { parts ->
    parts.size == 4 && parts.all { octet.matches(it) && it.toInt() <= 255 }
}

private fun ipv6(ip: String) = ip.length in 2..45 && ':' in ip &&
    ip.all { it in "0123456789abcdefABCDEF:." } &&
    runCatching { InetAddress.getByName(ip) is Inet6Address }.getOrDefault(false)

internal fun parseIpApi(body: String): Pair<String, String>? {
    val obj = runCatching { JSONObject(body) }.getOrNull() ?: return null
    if (obj.opt("status") != "success") return null
    val ip = obj.opt("query") as? String ?: return null
    if (!ipv4(ip)) return null
    val code = (obj.opt("countryCode") as? String)?.takeIf(country::matches)
    val city = (obj.opt("city") as? String)?.trim()?.takeIf { name ->
        name.length in 1..48 && name.all { it.isLetterOrDigit() || it in " .-'·()" }
    }
    return ip to listOfNotNull(code, city).joinToString(" · ")
}

internal fun parseExitTrace(body: String, v6: Boolean): Pair<String, String>? {
    val ip = body.lineSequence().singleOrNull { it.startsWith("ip=") }?.drop(3) ?: return null
    if (!(if (v6) ipv6(ip) else ipv4(ip))) return null
    val loc = body.lineSequence().singleOrNull { it.startsWith("loc=") }?.drop(4)
    return ip to loc?.takeIf(country::matches).orEmpty()
}
