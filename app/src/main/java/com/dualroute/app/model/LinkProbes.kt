package com.dualroute.app.model

const val MS_CHECK = "http://www.msftconnecttest.com/connecttest.txt"
const val QC_CHECK = "https://www.qualcomm.cn/generate_204"
const val CF_CHECK = "https://cp.cloudflare.com/generate_204"
const val GOOGLE_CHECK = "https://www.google.com/generate_204"
val linkPresets = listOf(
    "Microsoft" to MS_CHECK, "高通中国" to QC_CHECK,
    "华为" to "https://connectivitycheck.platform.hicloud.com/generate_204",
    "小米" to "https://connect.rom.miui.com/generate_204",
    "vivo" to "https://wifi.vivo.com.cn/generate_204",
    "Cloudflare" to CF_CHECK, "Google" to GOOGLE_CHECK,
    "Google Connectivity" to "https://connectivitycheck.gstatic.com/generate_204",
)
fun linkName(url: String) = if (url.isEmpty()) "不使用" else linkPresets.find { it.second == url }?.first ?: "自定义网址"

fun validLinkUrl(url: String) = url == MS_CHECK || (url.length <= 1024 && url.startsWith("https://") &&
    validProbeUrl(url) && '?' !in url && url.none { it.isISOControl() })
data class LinkPair(val main: String, val spare: String) {
    val valid get() = validLinkUrl(main) && (spare.isEmpty() || validLinkUrl(spare) &&
        java.net.URI(main).normalize() != java.net.URI(spare).normalize())
    fun summary() = "主 " + linkName(main) + if (spare.isEmpty()) " · 无备用" else "　备 " + linkName(spare)
}
data class LinkChecks(
    val wifi: LinkPair = LinkPair(MS_CHECK, QC_CHECK),
    val mobile: LinkPair = LinkPair(CF_CHECK, GOOGLE_CHECK),
)
data class LinkSample(val url: String, val backup: Boolean, val code: Int, val ms: Long, val at: Long, val passed: Boolean)
fun matchesProbe(url: String, code: Int, body: String) =
    if (url == MS_CHECK) code == 200 && body == "Microsoft Connect Test" else code == 204
