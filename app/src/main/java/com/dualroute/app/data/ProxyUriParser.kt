package com.dualroute.app.data

import com.dualroute.app.model.acceptsSecurity
import android.util.Base64
import com.dualroute.app.model.ProxyNodeConfig
import com.dualroute.app.model.ProxyProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID

data class BatchImportResult(
    val nodes: List<ProxyNodeConfig>,
    val skippedCount: Int,
    val warnings: List<String>,
)

data class SubscriptionFetchResult(
    val body: String,
    val uploadBytes: Long = -1L,
    val downloadBytes: Long = -1L,
    val totalBytes: Long = -1L,
    val expireEpochSec: Long = -1L,
)

/**
 * Clean-room share-link & subscription parser supporting:
 * vless://, hysteria2://, hy2://, ss://, trojan://, vmess://, socks5://, socks://, http://.
 * Explicitly skips legacy ssr:// links per V0.6 specification.
 */
object ProxyUriParser {

    private const val MAX_SUBSCRIPTION_BYTES = 4 * 1024 * 1024
    const val DEFAULT_SUBSCRIPTION_UA = "v2rayNG/1.9.30"

    fun parseBatch(
        rawText: String,
        subscriptionId: String = "",
        subscriptionName: String = "",
    ): BatchImportResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return BatchImportResult(emptyList(), 0, listOf("内容为空"))
        }

        // 1. sing-box JSON subscription format ({"outbounds": [...]})
        if (trimmed.startsWith("{") && trimmed.contains("\"outbounds\"")) {
            val sbResult = runCatching {
                parseSingBoxJson(trimmed, subscriptionId, subscriptionName)
            }.getOrNull()
            if (sbResult != null && (sbResult.nodes.isNotEmpty() || sbResult.warnings.isNotEmpty())) {
                return sbResult
            }
        }

        // 2. Clash / Clash Meta (Mihomo) YAML format (proxies: [...])
        // NOTE: Do NOT gate with !containsKnownScheme(), because real Clash configs almost
        // always contain `http://www.gstatic.com/generate_204` in proxy-groups / dns.
        if (!startsWithKnownScheme(trimmed) && looksLikeClashYaml(trimmed)) {
            val clashResult = runCatching {
                parseClashYaml(trimmed, subscriptionId, subscriptionName)
            }.getOrNull()
            if (clashResult != null && (clashResult.nodes.isNotEmpty() || clashResult.warnings.isNotEmpty())) {
                return clashResult
            }
        }

        // 3. Standard Base64 or plain URI list (vless://, hy2://, ss://, trojan://, vmess://, socks5://, http://)
        val effectiveText = if (!startsWithKnownScheme(trimmed) && !containsShareUriScheme(trimmed)) {
            decodeBase64Flexible(trimmed)?.takeIf {
                containsShareUriScheme(it) || looksLikeClashYaml(it) || it.trimStart().startsWith("{")
            } ?: trimmed
        } else {
            trimmed
        }

        if (effectiveText !== trimmed) {
            val et = effectiveText.trim()
            if (et.startsWith("{") && et.contains("\"outbounds\"")) {
                val sbResult = runCatching { parseSingBoxJson(et, subscriptionId, subscriptionName) }.getOrNull()
                if (sbResult != null && sbResult.nodes.isNotEmpty()) return sbResult
            }
            if (!startsWithKnownScheme(et) && looksLikeClashYaml(et)) {
                val clashResult = runCatching { parseClashYaml(et, subscriptionId, subscriptionName) }.getOrNull()
                if (clashResult != null && clashResult.nodes.isNotEmpty()) return clashResult
            }
        }

        val lines = effectiveText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

        val nodes = ArrayList<ProxyNodeConfig>()
        val warnings = ArrayList<String>()
        var skipped = 0
        var ssrSkipped = 0

        for (line in lines) {
            val lower = line.lowercase()
            if (lower.startsWith("ssr://")) {
                ssrSkipped++
                skipped++
                continue
            }
            val parsed = runCatching {
                parseSingle(line, subscriptionId, subscriptionName)
            }.getOrNull()
            if (parsed != null) {
                nodes.add(parsed)
            } else {
                skipped++
            }
        }
        if (skipped > ssrSkipped) warnings.add("已跳过 " + (skipped - ssrSkipped) + " 个格式或安全设置不受支持的节点")
        if (ssrSkipped > 0) {
            warnings.add("已跳过 $ssrSkipped 条暂不支持的 SSR 链接")
        }
        return BatchImportResult(nodes, skipped, warnings)
    }

    fun parseSingle(
        rawUri: String,
        subscriptionId: String = "",
        subscriptionName: String = "",
    ): ProxyNodeConfig? {
        val line = rawUri.trim()
        val lower = line.lowercase()
        return when {
            lower.startsWith("vless://") -> parseVless(line, subscriptionId, subscriptionName)
            lower.startsWith("hysteria2://") || lower.startsWith("hy2://") -> parseHysteria2(line, subscriptionId, subscriptionName)
            lower.startsWith("ss://") -> parseShadowsocks(line, subscriptionId, subscriptionName)
            lower.startsWith("trojan://") -> parseTrojan(line, subscriptionId, subscriptionName)
            lower.startsWith("vmess://") -> parseVmess(line, subscriptionId, subscriptionName)
            lower.startsWith("socks5://") || lower.startsWith("socks://") -> parseSocks5(line, subscriptionId, subscriptionName)
            lower.startsWith("http://") || lower.startsWith("https://") -> parseHttp(line, subscriptionId, subscriptionName)
            else -> null
        }?.takeIf { it.protocol.acceptsSecurity(it.security) }
    }

    suspend fun fetchSubscription(
        urlStr: String,
        customUserAgent: String = "",
    ): Result<SubscriptionFetchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = urlStr.trim()
            require(validSubscriptionUrl(trimmed)) {
                "请填写有效的 HTTPS 或 HTTP 订阅地址"
            }
            val ua = customUserAgent.trim().ifBlank { DEFAULT_SUBSCRIPTION_UA }
            val conn = (URL(subscriptionRequestUrl(trimmed)).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", ua)
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    error("HTTP 状态码 $code")
                }
                val userinfoHeader = conn.getHeaderField("Subscription-Userinfo")
                    ?: conn.getHeaderField("subscription-userinfo")
                val (up, down, total, expire) = parseSubscriptionUserinfo(userinfoHeader)
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var readTotal = 0
                conn.inputStream.use { input ->
                    while (true) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        readTotal += n
                        if (readTotal > MAX_SUBSCRIPTION_BYTES) {
                            error("订阅内容超过 4MB 上限")
                        }
                        buf.write(chunk, 0, n)
                    }
                }
                SubscriptionFetchResult(
                    body = buf.toString(StandardCharsets.UTF_8.name()),
                    uploadBytes = up,
                    downloadBytes = down,
                    totalBytes = total,
                    expireEpochSec = expire,
                )
            } finally {
                conn.disconnect()
            }
        }
    }

    internal fun parseSubscriptionUserinfo(header: String?): LongArray {
        var upload = -1L
        var download = -1L
        var total = -1L
        var expire = -1L
        if (!header.isNullOrBlank()) {
            for (part in header.split(';')) {
                val kv = part.trim()
                val eq = kv.indexOf('=')
                if (eq <= 0) continue
                val k = kv.substring(0, eq).trim().lowercase()
                val v = kv.substring(eq + 1).trim().toLongOrNull() ?: continue
                when (k) {
                    "upload" -> upload = v
                    "download" -> download = v
                    "total" -> total = v
                    "expire" -> expire = v
                }
            }
        }
        return longArrayOf(upload, download, total, expire)
    }

    private data class ParsedUriParts(
        val userInfo: String?,
        val host: String,
        val port: Int,
        val query: Map<String, String>,
        val fragment: String,
    )

    /**
     * Tolerant URI splitter that strips `#fragment` and `?query` before parsing authority,
     * so real-world subscription links containing spaces, emojis, `|`, or unencoded UTF-8 in
     * node names never throw java.net.URISyntaxException.
     */
    private fun parseTolerantUri(raw: String, defaultPort: Int): ParsedUriParts? {
        val schemeSep = raw.indexOf("://")
        if (schemeSep <= 0) return null
        val afterScheme = raw.substring(schemeSep + 3)

        val hashIdx = afterScheme.indexOf('#')
        val fragment = if (hashIdx >= 0) decodeFragment(afterScheme.substring(hashIdx + 1)) else ""
        val beforeFrag = if (hashIdx >= 0) afterScheme.substring(0, hashIdx) else afterScheme

        val queryIdx = beforeFrag.indexOf('?')
        val rawQuery = if (queryIdx >= 0) beforeFrag.substring(queryIdx + 1) else null
        val beforeQuery = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag

        val slashIdx = beforeQuery.indexOf('/')
        val authority = (if (slashIdx >= 0) beforeQuery.substring(0, slashIdx) else beforeQuery).trim()
        if (authority.isEmpty()) return null

        val atIdx = authority.lastIndexOf('@')
        val userInfo = if (atIdx >= 0) authority.substring(0, atIdx) else null
        val hostPortStr = if (atIdx >= 0) authority.substring(atIdx + 1) else authority

        val host: String
        val port: Int
        val hp = splitHostPortOptional(hostPortStr, defaultPort) ?: return null
        host = hp.first
        port = hp.second
        return ParsedUriParts(
            userInfo = userInfo,
            host = host,
            port = port,
            query = parseQuery(rawQuery),
            fragment = fragment,
        )
    }

    private fun parseVless(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val p = parseTolerantUri(raw, 443) ?: return null
        val uuid = urlDecode(p.userInfo ?: return null).trim()
        if (uuid.isEmpty()) return null
        val q = p.query
        val name = p.fragment.ifBlank { "VLESS ${p.host}" }

        val network = q["type"]?.lowercase()?.ifBlank { "tcp" } ?: "tcp"
        val security = q["security"]?.lowercase()?.ifBlank { "none" } ?: "none"
        val sni = q["sni"]?.ifBlank { null } ?: q["peer"]?.ifBlank { null } ?: q["servername"] ?: ""
        val fp = q["fp"]?.ifBlank { null } ?: if (security == "reality") "chrome" else ""
        val pbk = q["pbk"] ?: ""
        val sid = q["sid"] ?: ""
        val spx = q["spx"] ?: ""
        val flow = q["flow"] ?: ""
        val encryption = q["encryption"]?.ifBlank { "none" } ?: "none"
        val alpn = q["alpn"] ?: ""
        val pinSha256 = q["pcs"]?.ifBlank { null } ?: q["pinsha256"] ?: ""
        val insecure = q["allowinsecure"] == "1" || q["insecure"] == "1" ||
            q["allowinsecure"].equals("true", ignoreCase = true) ||
            q["insecure"].equals("true", ignoreCase = true)
        val transportHost = q["host"]?.ifBlank { null } ?: q["authority"] ?: ""
        val transportPath = q["path"]?.ifBlank { null } ?: q["servicename"] ?: ""
        val transportMode = q["mode"] ?: ""

        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.VLESS,
            host = p.host,
            port = p.port,
            udpEnabled = true,
            uuid = uuid,
            flow = flow,
            encryption = encryption,
            network = network,
            security = security,
            sni = sni,
            fingerprint = fp,
            publicKey = pbk,
            shortId = sid,
            spiderX = spx,
            alpn = alpn,
            allowInsecure = insecure,
            pinSha256 = pinSha256,
            transportHost = transportHost,
            transportPath = transportPath,
            transportMode = transportMode,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseHysteria2(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val p = parseTolerantUri(raw, 443) ?: return null
        val auth = urlDecode(p.userInfo ?: "")
        val q = p.query
        val name = p.fragment.ifBlank { "Hy2 ${p.host}" }

        val sni = q["sni"] ?: q["peer"] ?: ""
        val insecure = q["insecure"] == "1" || q["allowinsecure"] == "1" ||
            q["insecure"].equals("true", ignoreCase = true) ||
            q["allowinsecure"].equals("true", ignoreCase = true)
        val pinSha256 = q["pinsha256"] ?: q["pcs"] ?: ""
        val obfs = q["obfs"] ?: ""
        val obfsPass = q["obfs-password"] ?: q["obfspassword"] ?: ""
        val mport = q["mport"] ?: q["ports"] ?: ""
        val alpn = q["alpn"] ?: ""
        val upMbps = parseMbps(q["upmbps"] ?: q["up"])
        val downMbps = parseMbps(q["downmbps"] ?: q["down"])

        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.HYSTERIA2,
            host = p.host,
            port = p.port,
            password = auth,
            udpEnabled = true,
            network = "hysteria",
            security = "tls",
            sni = sni,
            alpn = alpn,
            allowInsecure = insecure,
            pinSha256 = pinSha256,
            hy2Obfs = obfs,
            hy2ObfsPassword = obfsPass,
            hy2Ports = mport,
            hy2UpMbps = upMbps,
            hy2DownMbps = downMbps,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseShadowsocks(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val body = raw.substring(5)
        val hashIdx = body.indexOf('#')
        val namePart = if (hashIdx >= 0) decodeFragment(body.substring(hashIdx + 1)) else ""
        val withoutFrag = if (hashIdx >= 0) body.substring(0, hashIdx) else body
        val queryIdx = withoutFrag.indexOf('?')
        val mainPart = if (queryIdx >= 0) withoutFrag.substring(0, queryIdx) else withoutFrag

        val atIdx = mainPart.lastIndexOf('@')
        val method: String
        val password: String
        val host: String
        val port: Int

        if (atIdx >= 0) {
            // SIP002: ss://base64(method:pass)@host:port OR ss://method:pass@host:port
            val userPart = mainPart.substring(0, atIdx)
            val hostPort = mainPart.substring(atIdx + 1)
            val decodedUser = if (userPart.contains(':')) {
                urlDecode(userPart)
            } else {
                decodeBase64Flexible(urlDecode(userPart)) ?: return null
            }
            val colonIdx = decodedUser.indexOf(':')
            if (colonIdx <= 0) return null
            method = decodedUser.substring(0, colonIdx)
            password = decodedUser.substring(colonIdx + 1)
            val hp = splitHostPort(hostPort) ?: return null
            host = hp.first
            port = hp.second
        } else {
            // Legacy: ss://base64(method:pass@host:port)
            val decoded = decodeBase64Flexible(mainPart) ?: return null
            val lastAt = decoded.lastIndexOf('@')
            if (lastAt <= 0) return null
            val creds = decoded.substring(0, lastAt)
            val hostPort = decoded.substring(lastAt + 1)
            val colonIdx = creds.indexOf(':')
            if (colonIdx <= 0) return null
            method = creds.substring(0, colonIdx)
            password = creds.substring(colonIdx + 1)
            val hp = splitHostPort(hostPort) ?: return null
            host = hp.first
            port = hp.second
        }

        return ProxyNodeConfig(
            id = newNodeId(),
            name = namePart.ifBlank { "SS $host" },
            protocol = ProxyProtocol.SHADOWSOCKS,
            host = host,
            port = port,
            password = password,
            encryption = method,
            udpEnabled = true,
            network = "tcp",
            security = "none",
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseTrojan(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val p = parseTolerantUri(raw, 443) ?: return null
        val password = urlDecode(p.userInfo ?: return null)
        if (password.isEmpty()) return null
        val q = p.query
        val name = p.fragment.ifBlank { "Trojan ${p.host}" }

        val network = q["type"]?.lowercase()?.ifBlank { "tcp" } ?: "tcp"
        val security = q["security"]?.lowercase()?.ifBlank { "tls" } ?: "tls"
        val sni = q["sni"]?.ifBlank { null } ?: q["peer"]?.ifBlank { null } ?: q["servername"] ?: ""
        val fp = q["fp"] ?: ""
        val alpn = q["alpn"] ?: ""
        val pinSha256 = q["pcs"]?.ifBlank { null } ?: q["pinsha256"] ?: ""
        val insecure = q["allowinsecure"] == "1" || q["insecure"] == "1" ||
            q["allowinsecure"].equals("true", ignoreCase = true) ||
            q["insecure"].equals("true", ignoreCase = true)
        val transportHost = q["host"]?.ifBlank { null } ?: q["authority"] ?: ""
        val transportPath = q["path"]?.ifBlank { null } ?: q["servicename"] ?: ""
        val transportMode = q["mode"] ?: ""

        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.TROJAN,
            host = p.host,
            port = p.port,
            password = password,
            udpEnabled = true,
            network = network,
            security = security,
            sni = sni,
            fingerprint = fp,
            alpn = alpn,
            allowInsecure = insecure,
            pinSha256 = pinSha256,
            transportHost = transportHost,
            transportPath = transportPath,
            transportMode = transportMode,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseVmess(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val payload = raw.substring(8).substringBefore('#').trim()
        val decoded = decodeBase64Flexible(payload) ?: return null
        val obj = JSONObject(decoded)
        val host = obj.optString("add").trim()
        val port = obj.optString("port").toIntOrNull() ?: obj.optInt("port", 0)
        val uuid = obj.optString("id").trim()
        if (host.isEmpty() || port !in 1..65535 || uuid.isEmpty()) return null

        val name = obj.optString("ps").trim().ifBlank { "VMess $host" }
        val network = obj.optString("net").lowercase().ifBlank { "tcp" }
        val security = obj.optString("tls").lowercase().ifBlank { "none" }
        val sni = obj.optString("sni").ifBlank { obj.optString("host") }
        val encryption = obj.optString("scy").ifBlank { "auto" }
        val fp = obj.optString("fp")
        val alpn = obj.optString("alpn")
        val transportHost = obj.optString("host")
        val transportPath = obj.optString("path")
        val transportMode = obj.optString("mode").ifBlank {
            if (network == "xhttp" || network == "splithttp") obj.optString("type") else ""
        }
        val insecure = obj.optBoolean("allowInsecure", false) ||
            obj.optString("allowInsecure").let { it == "1" || it.equals("true", ignoreCase = true) } ||
            obj.optBoolean("insecure", false) ||
            obj.optString("insecure").let { it == "1" || it.equals("true", ignoreCase = true) } ||
            obj.optBoolean("skip-cert-verify", false)

        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.VMESS,
            host = host,
            port = port,
            udpEnabled = true,
            uuid = uuid,
            encryption = encryption,
            network = network,
            security = security,
            sni = sni,
            fingerprint = fp,
            alpn = alpn,
            allowInsecure = insecure,
            transportHost = transportHost,
            transportPath = transportPath,
            transportMode = transportMode,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseSocks5(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val p = parseTolerantUri(raw, 1080) ?: return null
        if (p.query["tls"]?.lowercase() !in listOf(null, "false", "0") ||
            p.query["security"]?.lowercase() !in listOf(null, "none")) return null
        var user = ""
        var pass = ""
        val rawInfo = p.userInfo
        if (!rawInfo.isNullOrEmpty()) {
            val decoded = if (rawInfo.contains(':')) urlDecode(rawInfo) else (decodeBase64Flexible(urlDecode(rawInfo)) ?: urlDecode(rawInfo))
            val idx = decoded.indexOf(':')
            if (idx >= 0) {
                user = decoded.substring(0, idx)
                pass = decoded.substring(idx + 1)
            } else {
                user = decoded
            }
        }
        val name = p.fragment.ifBlank { "SOCKS5 ${p.host}" }
        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.SOCKS5,
            host = p.host,
            port = p.port,
            username = user,
            password = pass,
            udpEnabled = true,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun parseHttp(raw: String, subId: String, subName: String): ProxyNodeConfig? {
        val https = raw.startsWith("https://", ignoreCase = true)
        val p = parseTolerantUri(raw, if (https) 443 else 8080) ?: return null
        val flag = p.query["tls"]?.lowercase()
        val mode = p.query["security"]?.lowercase()
        if (flag !in listOf(null,"1","0","true","false") || mode !in listOf(null,"tls","none")) return null
        val secure = https || mode == "tls" || flag == "1" || flag == "true"
        if (secure && (mode == "none" || flag == "0" || flag == "false")) return null
        var user = ""
        var pass = ""
        val rawInfo = p.userInfo
        if (!rawInfo.isNullOrEmpty()) {
            val decoded = urlDecode(rawInfo)
            val idx = decoded.indexOf(':')
            if (idx >= 0) {
                user = decoded.substring(0, idx)
                pass = decoded.substring(idx + 1)
            } else {
                user = decoded
            }
        }
        val name = p.fragment.ifBlank { "HTTP ${p.host}" }
        return ProxyNodeConfig(
            id = newNodeId(),
            name = name,
            protocol = ProxyProtocol.HTTP,
            security = if (secure) "tls" else "none", sni = p.query["sni"].orEmpty(),
            host = p.host,
            port = p.port,
            username = user,
            password = pass,
            udpEnabled = false,
            subscriptionId = subId,
            subscriptionName = subName,
        )
    }

    private fun looksLikeClashYaml(text: String): Boolean {
        return Regex("(?m)^\\s*proxies\\s*:").containsMatchIn(text) ||
            (text.contains("server:") && text.contains("type:") && text.contains("port:"))
    }

    /**
     * Extracts just the top-level `proxies:` section from a full Clash YAML file so massive
     * `rules:` / `rule-providers:` sections (hundreds of KB) do not slow down or break YAML parsing.
     */
    private fun extractClashProxiesSection(rawYaml: String): String? {
        val lines = rawYaml.lines()
        val startIdx = lines.indexOfFirst { it.trimStart() == it && it.trimEnd().startsWith("proxies:") }
        if (startIdx < 0) return null
        val sb = StringBuilder()
        sb.appendLine(lines[startIdx])
        for (i in (startIdx + 1) until lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                sb.appendLine(line)
                continue
            }
            // Any new non-indented top-level key (that is not a list item `- ...`) terminates `proxies:`
            if (!line[0].isWhitespace() && !line.startsWith("-")) {
                break
            }
            sb.appendLine(line)
        }
        return sb.toString()
    }

    private fun parseClashYaml(
        rawYaml: String,
        subscriptionId: String,
        subscriptionName: String,
    ): BatchImportResult {
        val opts = LoaderOptions().apply {
            maxAliasesForCollections = 500
            codePointLimit = 8 * 1024 * 1024
            isAllowDuplicateKeys = true
        }
        val section = extractClashProxiesSection(rawYaml)
        val loaded: Any? = if (section != null && !section.contains(" *")) {
            runCatching { Yaml(SafeConstructor(opts)).load<Any?>(section) }.getOrNull()
                ?: Yaml(SafeConstructor(opts)).load<Any?>(rawYaml)
        } else {
            Yaml(SafeConstructor(opts)).load<Any?>(rawYaml)
        } ?: return BatchImportResult(emptyList(), 0, listOf("YAML 内容为空"))
        val proxyEntries: List<*> = when (loaded) {
            is Map<*, *> -> (loaded["proxies"] as? List<*>) ?: emptyList<Any>()
            is List<*> -> loaded
            else -> emptyList<Any>()
        }
        if (proxyEntries.isEmpty()) {
            return BatchImportResult(emptyList(), 0, listOf("YAML 中未找到 proxies 列表"))
        }

        val nodes = ArrayList<ProxyNodeConfig>(proxyEntries.size)
        val warnings = ArrayList<String>()
        var skipped = 0
        var ssrSkipped = 0

        for (entry in proxyEntries) {
            val m = entry as? Map<*, *> ?: continue
            val type = yamlStr(m, "type").lowercase()
            if (type == "ssr") {
                ssrSkipped++
                skipped++
                continue
            }
            val parsed = runCatching { parseClashProxyMap(m, type, subscriptionId, subscriptionName) }.getOrNull()
            if (parsed != null) {
                nodes.add(parsed)
            } else {
                skipped++
            }
        }
        if (skipped > ssrSkipped) warnings.add("已跳过 " + (skipped - ssrSkipped) + " 个格式或安全设置不受支持的节点")
        if (ssrSkipped > 0) {
            warnings.add("已跳过 $ssrSkipped 条暂不支持的 SSR 节点")
        }
        return BatchImportResult(nodes, skipped, warnings)
    }

    private fun parseClashProxyMap(
        m: Map<*, *>,
        type: String,
        subscriptionId: String,
        subscriptionName: String,
    ): ProxyNodeConfig? {
        val host = yamlStr(m, "server")
        val port = yamlInt(m, "port") ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        val name = yamlStr(m, "name").ifBlank { "$type $host:$port" }
        if (m.containsKey("tls") && yamlStr(m, "tls").lowercase() !in setOf("true", "false", "0", "1")) return null
        val udp = yamlBool(m, "udp", default = true)
        val skipCert = yamlBool(m, "skip-cert-verify", default = false)
        val alpn = yamlAlpn(m["alpn"])
        val fp = yamlStr(m, "client-fingerprint")

        fun extractTransport(net: String): Triple<String, String, String> {
            val ws = m["ws-opts"] as? Map<*, *>
            val grpc = m["grpc-opts"] as? Map<*, *>
            val h2 = m["h2-opts"] as? Map<*, *>
            val httpOpts = m["http-opts"] as? Map<*, *>
            val xhttp = (m["xhttp-opts"] ?: m["splithttp-opts"]) as? Map<*, *>
            return when (net) {
                "ws", "httpupgrade" -> {
                    val hdrs = ws?.get("headers") as? Map<*, *>
                    val th = yamlStr(hdrs, "Host").ifBlank { yamlStr(hdrs, "host") }
                    val tp = yamlStr(ws, "path")
                    Triple(th, tp, "")
                }
                "grpc" -> {
                    Triple("", yamlStr(grpc, "grpc-service-name"), "")
                }
                "h2" -> {
                    val hList = h2?.get("host") as? List<*>
                    val th = hList?.firstOrNull()?.toString().orEmpty()
                    Triple(th, yamlStr(h2, "path"), "")
                }
                "http" -> {
                    val hdrs = httpOpts?.get("headers") as? Map<*, *>
                    val hAny = hdrs?.get("Host") ?: hdrs?.get("host")
                    val th = when (hAny) {
                        is List<*> -> hAny.firstOrNull()?.toString().orEmpty()
                        else -> hAny?.toString().orEmpty()
                    }
                    val pAny = httpOpts?.get("path")
                    val tp = when (pAny) {
                        is List<*> -> pAny.firstOrNull()?.toString().orEmpty()
                        else -> pAny?.toString().orEmpty()
                    }
                    Triple(th, tp, "")
                }
                "xhttp", "splithttp" -> {
                    Triple(yamlStr(xhttp, "host"), yamlStr(xhttp, "path"), yamlStr(xhttp, "mode"))
                }
                else -> Triple("", "", "")
            }
        }

        return when (type) {
            "vless" -> {
                val uuid = yamlStr(m, "uuid")
                if (uuid.isBlank()) return null
                val net = yamlStr(m, "network").lowercase().ifBlank { "tcp" }
                val reality = m["reality-opts"] as? Map<*, *>
                val pubKey = yamlStr(reality, "public-key")
                val shortId = yamlStr(reality, "short-id")
                if (m.containsKey("reality-opts") && pubKey.isBlank()) return null
                val tlsOn = yamlBool(m, "tls", default = pubKey.isNotBlank())
                val security = when {
                    pubKey.isNotBlank() -> "reality"
                    tlsOn -> "tls"
                    else -> "none"
                }
                val sni = yamlStr(m, "servername").ifBlank { yamlStr(m, "sni") }
                val (tHost, tPath, tMode) = extractTransport(net)
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.VLESS,
                    host = host,
                    port = port,
                    udpEnabled = udp,
                    uuid = uuid,
                    flow = yamlStr(m, "flow"),
                    encryption = yamlStr(m, "encryption").ifBlank { "none" },
                    network = net,
                    security = security,
                    sni = sni,
                    fingerprint = fp.ifBlank { if (security == "reality") "chrome" else "" },
                    publicKey = pubKey,
                    shortId = shortId,
                    alpn = alpn,
                    allowInsecure = skipCert,
                    transportHost = tHost,
                    transportPath = tPath,
                    transportMode = tMode,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "hysteria2", "hy2" -> {
                val pwd = yamlStr(m, "password").ifBlank { yamlStr(m, "auth") }
                if (pwd.isBlank()) return null
                val rawFp = yamlStr(m, "fingerprint")
                val pinSha = if (rawFp.length >= 32) rawFp else ""
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.HYSTERIA2,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = true,
                    network = "udp",
                    security = "tls",
                    sni = yamlStr(m, "sni").ifBlank { yamlStr(m, "servername") },
                    alpn = alpn,
                    allowInsecure = skipCert,
                    pinSha256 = pinSha,
                    hy2Obfs = yamlStr(m, "obfs"),
                    hy2ObfsPassword = yamlStr(m, "obfs-password"),
                    hy2Ports = yamlStr(m, "ports").ifBlank { yamlStr(m, "mport") },
                    hy2UpMbps = parseMbps(yamlStr(m, "up")),
                    hy2DownMbps = parseMbps(yamlStr(m, "down")),
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "ss", "shadowsocks" -> {
                val cipher = yamlStr(m, "cipher")
                val pwd = yamlStr(m, "password")
                if (cipher.isBlank() || pwd.isBlank()) return null
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.SHADOWSOCKS,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = udp,
                    encryption = cipher,
                    network = "tcp",
                    security = "none",
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "trojan" -> {
                val pwd = yamlStr(m, "password")
                if (pwd.isBlank()) return null
                val net = yamlStr(m, "network").lowercase().ifBlank { "tcp" }
                val (tHost, tPath, tMode) = extractTransport(net)
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.TROJAN,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = udp,
                    network = net,
                    security = "tls",
                    sni = yamlStr(m, "sni").ifBlank { yamlStr(m, "servername") },
                    fingerprint = fp,
                    alpn = alpn,
                    allowInsecure = skipCert,
                    transportHost = tHost,
                    transportPath = tPath,
                    transportMode = tMode,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "vmess" -> {
                val uuid = yamlStr(m, "uuid")
                if (uuid.isBlank()) return null
                val net = yamlStr(m, "network").lowercase().ifBlank { "tcp" }
                val tlsOn = yamlBool(m, "tls", default = false)
                val (tHost, tPath, tMode) = extractTransport(net)
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.VMESS,
                    host = host,
                    port = port,
                    udpEnabled = udp,
                    uuid = uuid,
                    encryption = yamlStr(m, "cipher").ifBlank { "auto" },
                    network = net,
                    security = if (tlsOn) "tls" else "none",
                    sni = yamlStr(m, "servername").ifBlank { yamlStr(m, "sni") },
                    fingerprint = fp,
                    alpn = alpn,
                    allowInsecure = skipCert,
                    transportHost = tHost,
                    transportPath = tPath,
                    transportMode = tMode,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "socks5" -> if (m.containsKey("tls") && yamlStr(m,"tls").lowercase() !in listOf("false","0")) null else ProxyNodeConfig(
                id = newNodeId(),
                name = name,
                protocol = ProxyProtocol.SOCKS5,
                host = host,
                port = port,
                username = yamlStr(m, "username"),
                password = yamlStr(m, "password"),
                udpEnabled = udp,
                subscriptionId = subscriptionId,
                subscriptionName = subscriptionName,
            )
            "http" -> if (m.containsKey("tls") && yamlStr(m,"tls").lowercase() !in listOf("true","false","1","0")) null else ProxyNodeConfig(
                id = newNodeId(),
                name = name,
                security = if (yamlStr(m,"tls").lowercase() in listOf("true","1")) "tls" else "none",
                sni = yamlStr(m, "servername").ifBlank { yamlStr(m, "sni") },
                protocol = ProxyProtocol.HTTP,
                host = host,
                port = port,
                username = yamlStr(m, "username"),
                password = yamlStr(m, "password"),
                udpEnabled = false,
                subscriptionId = subscriptionId,
                subscriptionName = subscriptionName,
            )
            else -> null
        }
    }

    private fun parseSingBoxJson(
        rawJson: String,
        subscriptionId: String,
        subscriptionName: String,
    ): BatchImportResult {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("outbounds") ?: return BatchImportResult(emptyList(), 0, emptyList())
        val nodes = ArrayList<ProxyNodeConfig>()
        var skipped = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = o.optString("type").lowercase()
            if (type in setOf("direct", "block", "dns", "selector", "urltest", "fallback")) continue
            val parsed = runCatching { parseSingBoxOutbound(o, type, subscriptionId, subscriptionName) }.getOrNull()
            if (parsed != null) nodes.add(parsed) else skipped++
        }
        return BatchImportResult(nodes, skipped, if (skipped > 0) listOf("已跳过 $skipped 个格式或安全设置不受支持的节点") else emptyList())
    }

    private fun parseSingBoxOutbound(
        o: JSONObject,
        type: String,
        subscriptionId: String,
        subscriptionName: String,
    ): ProxyNodeConfig? {
        val host = o.optString("server").trim()
        var port = o.optInt("server_port", 0)
        if (port !in 1..65535 && type == "hysteria2") {
            // sing-box 1.11+ hysteria2 port-hopping may omit server_port and use server_ports
            val firstHop = o.optJSONArray("server_ports")?.optString(0).orEmpty()
            port = firstHop.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        if (host.isBlank() || port !in 1..65535) return null
        val name = o.optString("tag").trim().ifBlank { "$type $host:$port" }
        val tls = o.optJSONObject("tls")
        if (o.has("tls") && (tls == null || tls.opt("enabled") !is Boolean)) return null
        val tlsEnabled = tls?.optBoolean("enabled", false) == true
        val reality = tls?.optJSONObject("reality")
        val realityEnabled = reality?.optBoolean("enabled", false) == true
        val pubKey = reality?.optString("public_key").orEmpty().trim()
        if (tls?.has("reality") == true && (reality == null || reality.opt("enabled") !is Boolean)) return null
        if (realityEnabled && (!tlsEnabled || pubKey.isBlank())) return null
        val shortId = reality?.optString("short_id").orEmpty().trim()
        val sni = tls?.optString("server_name").orEmpty().trim()
        val insecure = tls?.optBoolean("insecure", false) == true
        val fp = tls?.optJSONObject("utls")?.optString("fingerprint").orEmpty().trim()
        val alpn = tls?.optJSONArray("alpn")?.let { a ->
            (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.joinToString(",")
        }.orEmpty()
        val security = when {
            realityEnabled && pubKey.isNotBlank() -> "reality"
            tlsEnabled -> "tls"
            else -> "none"
        }

        val tr = o.optJSONObject("transport")
        val net = tr?.optString("type").orEmpty().lowercase().ifBlank { "tcp" }
        val tPath = when (net) {
            "grpc" -> tr?.optString("service_name").orEmpty()
            else -> tr?.optString("path").orEmpty()
        }
        val tHost = run {
            val hObj = tr?.optJSONObject("headers")
            val fromHdr = hObj?.let { h ->
                val raw = h.opt("Host") ?: h.opt("host")
                when (raw) {
                    is JSONArray -> raw.optString(0)
                    else -> raw?.toString()
                }
            }.orEmpty()
            if (fromHdr.isNotBlank()) {
                fromHdr
            } else {
                val rawHost = tr?.opt("host")
                when (rawHost) {
                    is JSONArray -> rawHost.optString(0)
                    else -> rawHost?.toString().orEmpty()
                }
            }
        }

        return when (type) {
            "vless" -> {
                val uuid = o.optString("uuid").trim()
                if (uuid.isBlank()) return null
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.VLESS,
                    host = host,
                    port = port,
                    udpEnabled = true,
                    uuid = uuid,
                    flow = o.optString("flow").trim(),
                    encryption = "none",
                    network = net,
                    security = security,
                    sni = sni,
                    fingerprint = fp.ifBlank { if (security == "reality") "chrome" else "" },
                    publicKey = pubKey,
                    shortId = shortId,
                    alpn = alpn,
                    allowInsecure = insecure,
                    transportHost = tHost,
                    transportPath = tPath,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "hysteria2" -> {
                val pwd = o.optString("password").trim()
                if (pwd.isBlank()) return null
                val obfs = o.optJSONObject("obfs")
                val portsArr = o.optJSONArray("server_ports")
                val hy2Ports = portsArr?.let { pa ->
                    (0 until pa.length()).mapNotNull { pa.optString(it).takeIf(String::isNotBlank) }
                        .joinToString(",") { it.replace(':', '-') }
                }.orEmpty()
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.HYSTERIA2,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = true,
                    network = "udp",
                    security = "tls",
                    sni = sni,
                    alpn = alpn,
                    allowInsecure = insecure,
                    hy2Obfs = obfs?.optString("type").orEmpty().trim(),
                    hy2ObfsPassword = obfs?.optString("password").orEmpty().trim(),
                    hy2Ports = hy2Ports,
                    hy2UpMbps = o.optInt("up_mbps", 0),
                    hy2DownMbps = o.optInt("down_mbps", 0),
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "shadowsocks" -> {
                val method = o.optString("method").trim()
                val pwd = o.optString("password").trim()
                if (method.isBlank() || pwd.isBlank()) return null
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.SHADOWSOCKS,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = true,
                    encryption = method,
                    network = "tcp",
                    security = "none",
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "trojan" -> {
                val pwd = o.optString("password").trim()
                if (pwd.isBlank()) return null
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.TROJAN,
                    host = host,
                    port = port,
                    password = pwd,
                    udpEnabled = true,
                    network = net,
                    security = if (security == "none") "tls" else security,
                    sni = sni,
                    fingerprint = fp,
                    alpn = alpn,
                    allowInsecure = insecure,
                    transportHost = tHost,
                    transportPath = tPath,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "vmess" -> {
                val uuid = o.optString("uuid").trim()
                if (uuid.isBlank()) return null
                ProxyNodeConfig(
                    id = newNodeId(),
                    name = name,
                    protocol = ProxyProtocol.VMESS,
                    host = host,
                    port = port,
                    udpEnabled = true,
                    uuid = uuid,
                    encryption = o.optString("security").trim().ifBlank { "auto" },
                    network = net,
                    security = security,
                    sni = sni,
                    fingerprint = fp,
                    alpn = alpn,
                    allowInsecure = insecure,
                    transportHost = tHost,
                    transportPath = tPath,
                    subscriptionId = subscriptionId,
                    subscriptionName = subscriptionName,
                )
            }
            "socks" -> if (o.has("tls") && (tls == null || tls.opt("enabled") != false)) null else ProxyNodeConfig(
                id = newNodeId(),
                name = name,
                protocol = ProxyProtocol.SOCKS5,
                host = host,
                port = port,
                username = o.optString("username").trim(),
                password = o.optString("password").trim(),
                udpEnabled = true,
                subscriptionId = subscriptionId,
                subscriptionName = subscriptionName,
            )
            "http" -> if (o.has("tls") && (tls == null || tls.opt("enabled") !is Boolean || tls.has("certificate_public_key_sha256"))) null else ProxyNodeConfig(
                id = newNodeId(),
                name = name,
                security = if (tlsEnabled) "tls" else "none",
                sni = sni,
                protocol = ProxyProtocol.HTTP,
                host = host,
                port = port,
                username = o.optString("username").trim(),
                password = o.optString("password").trim(),
                udpEnabled = false,
                subscriptionId = subscriptionId,
                subscriptionName = subscriptionName,
            )
            else -> null
        }
    }

    private fun yamlStr(m: Map<*, *>?, key: String): String {
        val v = m?.get(key) ?: return ""
        return v.toString().trim()
    }

    private fun yamlInt(m: Map<*, *>?, key: String): Int? {
        val v = m?.get(key) ?: return null
        return when (v) {
            is Number -> v.toInt()
            else -> v.toString().trim().toIntOrNull()
        }
    }

    private fun yamlBool(m: Map<*, *>?, key: String, default: Boolean): Boolean {
        val v = m?.get(key) ?: return default
        return when (v) {
            is Boolean -> v
            else -> v.toString().trim().lowercase() in setOf("true", "1")
        }
    }

    private fun yamlAlpn(raw: Any?): String = when (raw) {
        is List<*> -> raw.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }.joinToString(",")
        is String -> raw.trim()
        else -> ""
    }

    private fun startsWithKnownScheme(text: String): Boolean {
        val firstLine = text.lineSequence().map { it.trim().lowercase() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?: return false
        return listOf("vless://", "hysteria2://", "hy2://", "ss://", "trojan://", "vmess://", "socks5://", "socks://", "http://", "ssr://")
            .any { firstLine.startsWith(it) }
    }

    private fun containsShareUriScheme(text: String): Boolean {
        val lower = text.lowercase()
        return listOf("vless://", "hysteria2://", "hy2://", "ss://", "trojan://", "vmess://", "socks5://", "socks://", "ssr://")
            .any { lower.contains(it) }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = urlDecode(pair.substring(0, idx)).lowercase()
                val v = urlDecode(pair.substring(idx + 1))
                map[k] = v
            }
        }
        return map
    }

    private fun splitHostPortOptional(hostPort: String, defaultPort: Int): Pair<String, Int>? {
        val trimmed = hostPort.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val host = trimmed.substring(1, endBracket)
            val rest = trimmed.substring(endBracket + 1)
            val port = if (rest.startsWith(":")) {
                rest.substring(1).toIntOrNull() ?: return null
            } else {
                defaultPort
            }
            return if (host.isNotBlank() && port in 1..65535) host to port else null
        }
        val idx = trimmed.lastIndexOf(':')
        if (idx < 0) {
            return trimmed to defaultPort
        }
        val host = trimmed.substring(0, idx)
        val port = trimmed.substring(idx + 1).toIntOrNull() ?: return null
        return if (host.isNotBlank() && port in 1..65535) host to port else null
    }

    private fun splitHostPort(hostPort: String): Pair<String, Int>? {
        val trimmed = hostPort.trim().trimEnd('/')
        if (trimmed.startsWith("[")) {
            val endBracket = trimmed.indexOf(']')
            if (endBracket <= 1) return null
            val host = trimmed.substring(1, endBracket)
            val portStr = trimmed.substring(endBracket + 1).removePrefix(":")
            val port = portStr.toIntOrNull() ?: return null
            return if (port in 1..65535) host to port else null
        }
        val idx = trimmed.lastIndexOf(':')
        if (idx <= 0) return null
        val host = trimmed.substring(0, idx)
        val port = trimmed.substring(idx + 1).toIntOrNull() ?: return null
        return if (host.isNotBlank() && port in 1..65535) host to port else null
    }

    private fun parseMbps(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val digits = raw.takeWhile { it.isDigit() }
        return digits.toIntOrNull() ?: 0
    }

    private fun decodeFragment(frag: String?): String =
        if (frag.isNullOrBlank()) "" else urlDecode(frag).trim()

    private fun urlDecode(s: String): String =
        runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun decodeBase64Flexible(raw: String): String? {
        val clean = raw.trim().replace("\r", "").replace("\n", "").replace(" ", "")
        if (clean.isEmpty()) return null
        val normalized = clean.replace('-', '+').replace('_', '/')
        val pad = (4 - (normalized.length % 4)) % 4
        val padded = normalized + "=".repeat(pad)
        return runCatching {
            String(Base64.decode(padded, Base64.DEFAULT), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun newNodeId(): String = UUID.randomUUID().toString()
}

// Encode literal spaces in the request query only. Preserve signed parameters byte-for-byte otherwise.
internal fun subscriptionRequestUrl(raw: String): String {
    val end = raw.indexOf('#').takeIf { it >= 0 } ?: raw.length
    val start = raw.indexOf('?')
    if (start !in 0 until end || ' ' !in raw) return raw
    return raw.substring(0, start) + raw.substring(start, end).replace(" ", "%20") + raw.substring(end)
}
