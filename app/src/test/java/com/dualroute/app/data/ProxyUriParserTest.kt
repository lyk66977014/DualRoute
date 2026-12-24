package com.dualroute.app.data

import com.dualroute.app.model.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyUriParserTest {

    @Test
    fun parseClashMetaYaml_blockAndFlow_allMainstreamProtocols() {
        val yaml = """
            mixed-port: 7890
            proxies:
              - name: "🇭🇰 香港 REALITY"
                type: vless
                server: hk.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                network: tcp
                tls: true
                udp: true
                flow: xtls-rprx-vision
                servername: www.apple.com
                client-fingerprint: chrome
                reality-opts:
                  public-key: abcdef123456
                  short-id: 01ab
              - {name: "🇯🇵 日本 Hy2", type: hysteria2, server: jp.example.com, port: 443, ports: "60000-65530", password: "secret", sni: "bing.com", skip-cert-verify: true, obfs: salamander, obfs-password: "obfsp", up: "50 Mbps", down: "200 Mbps"}
              - name: "🇸🇬 狮城 SS2022"
                type: ss
                server: sg.example.com
                port: 8388
                cipher: 2022-blake3-aes-128-gcm
                password: "sspassword"
                udp: true
              - name: "🇺🇸 美国 Trojan WS"
                type: trojan
                server: us.example.com
                port: 443
                password: "tpwd"
                sni: us.example.com
                network: ws
                ws-opts:
                  path: /ws
                  headers:
                    Host: cdn.example.com
              - name: "legacy-ssr"
                type: ssr
                server: old.example.com
                port: 1234
        """.trimIndent()

        val res = ProxyUriParser.parseBatch(yaml, subscriptionId = "sub1", subscriptionName = "TestClash")
        assertEquals(4, res.nodes.size)
        assertEquals(1, res.skippedCount)
        assertTrue(res.warnings.any { it.contains("SSR") })

        val vless = res.nodes[0]
        assertEquals(ProxyProtocol.VLESS, vless.protocol)
        assertEquals("reality", vless.security)
        assertEquals("abcdef123456", vless.publicKey)
        assertEquals("01ab", vless.shortId)
        assertEquals("xtls-rprx-vision", vless.flow)

        val hy2 = res.nodes[1]
        assertEquals(ProxyProtocol.HYSTERIA2, hy2.protocol)
        assertEquals("60000-65530", hy2.hy2Ports)
        assertEquals("salamander", hy2.hy2Obfs)
        assertEquals(50, hy2.hy2UpMbps)
        assertEquals(200, hy2.hy2DownMbps)

        val ss = res.nodes[2]
        assertEquals(ProxyProtocol.SHADOWSOCKS, ss.protocol)
        assertEquals("2022-blake3-aes-128-gcm", ss.encryption)

        val trojan = res.nodes[3]
        assertEquals(ProxyProtocol.TROJAN, trojan.protocol)
        assertEquals("ws", trojan.network)
        assertEquals("/ws", trojan.transportPath)
        assertEquals("cdn.example.com", trojan.transportHost)
    }

    @Test
    fun parseSingBoxJson_outbounds_allMainstreamProtocols() {
        val json = """
            {
              "outbounds": [
                {"type": "selector", "tag": "proxy", "outbounds": ["hk-vless"]},
                {"type": "direct", "tag": "direct"},
                {
                  "type": "vless",
                  "tag": "🇭🇰 HK sing-box",
                  "server": "hk2.example.com",
                  "server_port": 443,
                  "uuid": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                  "flow": "xtls-rprx-vision",
                  "tls": {
                    "enabled": true,
                    "server_name": "www.microsoft.com",
                    "utls": {"enabled": true, "fingerprint": "firefox"},
                    "reality": {"enabled": true, "public_key": "pub999", "short_id": "ff00"}
                  }
                },
                {
                  "type": "hysteria2",
                  "tag": "🇸🇬 SG Hy2",
                  "server": "sg2.example.com",
                  "server_port": 8443,
                  "server_ports": ["20000:30000"],
                  "password": "hy2password",
                  "up_mbps": 100,
                  "down_mbps": 500,
                  "tls": {"enabled": true, "server_name": "sg2.example.com", "insecure": true}
                },
                {
                  "type": "shadowsocks",
                  "tag": "🇯🇵 JP SS",
                  "server": "jp2.example.com",
                  "server_port": 9000,
                  "method": "aes-256-gcm",
                  "password": "sspwd"
                }
              ]
            }
        """.trimIndent()

        val res = ProxyUriParser.parseBatch(json, subscriptionId = "sub2", subscriptionName = "TestSingBox")
        assertEquals(3, res.nodes.size)
        assertEquals(0, res.skippedCount)

        val vless = res.nodes[0]
        assertEquals(ProxyProtocol.VLESS, vless.protocol)
        assertEquals("reality", vless.security)
        assertEquals("pub999", vless.publicKey)
        assertEquals("firefox", vless.fingerprint)

        val hy2 = res.nodes[1]
        assertEquals(ProxyProtocol.HYSTERIA2, hy2.protocol)
        assertEquals("20000-30000", hy2.hy2Ports)
        assertEquals(100, hy2.hy2UpMbps)
        assertEquals(500, hy2.hy2DownMbps)

        val ss = res.nodes[2]
        assertEquals(ProxyProtocol.SHADOWSOCKS, ss.protocol)
        assertEquals("aes-256-gcm", ss.encryption)
    }

    @Test
    fun parseClashMetaYaml_withHttpGenerate204InProxyGroups_stillParsesProxies() {
        val yaml = """
            mixed-port: 7890
            dns:
              nameserver:
                - https://doh.pub/dns-query
            proxies:
              - {name: "🇭🇰 香港 01", type: trojan, server: hk.example.com, port: 443, password: "pwd", sni: "hk.example.com", udp: true}
              - {name: "🇯🇵 日本 02", type: hysteria2, server: jp.example.com, port: 443, password: "hy2", sni: "jp.example.com"}
            proxy-groups:
              - name: Auto
                type: url-test
                url: http://www.gstatic.com/generate_204
                interval: 300
                proxies:
                  - 🇭🇰 香港 01
                  - 🇯🇵 日本 02
            rules:
              - MATCH,Auto
        """.trimIndent()

        val res = ProxyUriParser.parseBatch(yaml, subscriptionId = "sub3", subscriptionName = "RealClash")
        assertEquals(2, res.nodes.size)
        assertEquals(ProxyProtocol.TROJAN, res.nodes[0].protocol)
        assertEquals(ProxyProtocol.HYSTERIA2, res.nodes[1].protocol)
    }
    @Test
    fun httpProxyTlsIsRetainedInBothFormats() {
        for (text in listOf(
            "proxies:\n  - {name: sample, type: http, server: 127.0.0.1, port: 8443, tls: true, servername: proxy.example}",
            """{"outbounds":[{"type":"http","tag":"sample","server":"127.0.0.1","server_port":8443,"tls":{"enabled":true,"server_name":"proxy.example"}}]}"""
        )) {
            val node = ProxyUriParser.parseBatch(text, "", "").nodes.single()
            org.junit.Assert.assertEquals("tls", node.security)
            org.junit.Assert.assertEquals("proxy.example", node.sni)
        }
    }
    @Test
    fun rejectInvalidSecurityInsteadOfFallingBackToPlaintext() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@example.invalid:443?security="
        for (bad in listOf(uri + "tlss","https://example.invalid:443?security=none",
            "socks5://example.invalid:1080?tls=1",
            "proxies:\n  - {name: sample, type: vless, server: example.invalid, port: 443, uuid: sample, tls: typo}",
            """{"outbounds":[{"type":"vless","tag":"sample","server":"example.invalid","server_port":443,"uuid":"sample","tls":{"enabled":"wrong"}}]}""")) {
            assertEquals(0, ProxyUriParser.parseBatch(bad).nodes.size)
        }
        assertEquals("tls", ProxyUriParser.parseSingle("https://example.invalid:443")?.security)
        for (mode in listOf("none","tls","reality")) assertEquals(mode, ProxyUriParser.parseSingle(uri + mode)?.security)
    }
}
