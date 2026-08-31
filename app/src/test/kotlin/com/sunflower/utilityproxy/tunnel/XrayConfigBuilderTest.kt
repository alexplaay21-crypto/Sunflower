package com.sunflower.utilityproxy.tunnel

import com.sunflower.utilityproxy.data.local.ServerEntity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Пункт 16 чек-листа ("Тесты — XrayConfigBuilder — нет") — первая часть
 * закрыта. Проверяет структурные утверждения из doc-комментария
 * XrayConfigBuilder (tag/dialerProxy/xrayJson-форма для ping), а НЕ то,
 * что Xray-core реально принимает этот JSON — для этого нужен реальный
 * запущенный Xray, которого в проекте пока нет (см. ARCHITECTURE.md).
 * RobolectricTestRunner — как и в остальных тестах parsing/, чтобы
 * org.json (Android-реализация, не java.org.json) резолвился в JVM-тестах.
 */
@RunWith(RobolectricTestRunner::class)
class XrayConfigBuilderTest {

    private fun vlessServer(fragmentEnabled: Boolean = false) = ServerEntity(
        subscriptionId = null,
        name = "Test",
        protocol = "vless",
        host = "example.com",
        port = 443,
        uuid = "550e8400-e29b-41d4-a716-446655440000",
        security = "reality",
        network = "tcp",
        sni = "example.com",
        fingerprint = "chrome",
        publicKey = "PUBKEY123",
        shortId = "SID1",
        flow = "xtls-rprx-vision",
        rawUri = "vless://...",
        fragmentEnabled = fragmentEnabled,
    )

    private fun ssServer(fragmentEnabled: Boolean = false) = ServerEntity(
        subscriptionId = null,
        name = "SS",
        protocol = "ss",
        host = "1.2.3.4",
        port = 8388,
        method = "chacha20-ietf-poly1305",
        password = "secret",
        rawUri = "ss://...",
        fragmentEnabled = fragmentEnabled,
    )

    @Test
    fun `build produces tun inbound and single outbound without fragment`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(fragmentEnabled = false)))

        val inbounds = json.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        assertEquals("tun", inbounds.getJSONObject(0).getString("protocol"))

        val outbounds = json.getJSONArray("outbounds")
        assertEquals(1, outbounds.length())
        val main = outbounds.getJSONObject(0)
        assertEquals("vless", main.getString("protocol"))
        assertEquals("proxy", main.getString("tag"))
        // Без fragmentEnabled — sockopt.dialerProxy не должен появляться вовсе.
        assertFalse(main.has("streamSettings") && main.getJSONObject("streamSettings").has("sockopt"))
    }

    @Test
    fun `fragment enabled adds second freedom outbound wired via dialerProxy`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(fragmentEnabled = true)))
        val outbounds = json.getJSONArray("outbounds")

        assertEquals(2, outbounds.length())
        val main = outbounds.getJSONObject(0)
        val fragmentOut = outbounds.getJSONObject(1)

        assertEquals("freedom", fragmentOut.getString("protocol"))
        val fragmentTag = fragmentOut.getString("tag")
        assertTrue(fragmentOut.getJSONObject("settings").has("fragment"))
        val fragment = fragmentOut.getJSONObject("settings").getJSONObject("fragment")
        // length/interval — строки "min-max" (Int32Range), не числа/объекты — см. doc-комментарий класса.
        assertTrue(fragment.get("length") is String)
        assertTrue((fragment.getString("length")).contains("-"))
        assertTrue(fragment.get("interval") is String)

        val sockopt = main.getJSONObject("streamSettings").getJSONObject("sockopt")
        assertEquals(fragmentTag, sockopt.getString("dialerProxy"))
    }

    @Test
    fun `fragment enabled on shadowsocks still gets a streamSettings with dialerProxy`() {
        // Классический SS в buildShadowsocks() намеренно не строит
        // streamSettings вообще — проверяем, что buildOutbound() всё равно
        // добавляет минимальный streamSettings ради sockopt, когда фрагмент
        // включён, а не молча теряет dialerProxy для этого протокола.
        val json = JSONObject(XrayConfigBuilder.build(ssServer(fragmentEnabled = true)))
        val main = json.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("shadowsocks", main.getString("protocol"))
        val dialerProxy = main.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy")
        assertEquals(2, json.getJSONArray("outbounds").length())
        assertEquals(json.getJSONArray("outbounds").getJSONObject(1).getString("tag"), dialerProxy)
    }

    @Test
    fun `ping config has no inbounds and top-level outbounds only`() {
        val json = JSONObject(XrayConfigBuilder.buildOutboundsOnlyForPing(vlessServer()))
        assertFalse(json.has("inbounds"))
        assertFalse(json.has("log"))
        assertTrue(json.has("outbounds"))
        assertEquals(1, json.getJSONArray("outbounds").length())
    }

    @Test
    fun `ping outbound tag matches PING_OUTBOUND_TAG constant`() {
        val json = JSONObject(XrayConfigBuilder.buildOutboundsOnlyForPing(vlessServer()))
        val tag = json.getJSONArray("outbounds").getJSONObject(0).getString("tag")
        assertEquals(XrayConfigBuilder.PING_OUTBOUND_TAG, tag)
    }

    @Test
    fun `ping config also includes fragment outbound when enabled so ping tests the real path`() {
        val json = JSONObject(XrayConfigBuilder.buildOutboundsOnlyForPing(vlessServer(fragmentEnabled = true)))
        assertEquals(2, json.getJSONArray("outbounds").length())
    }

    @Test
    fun `unknown protocol throws IllegalArgumentException`() {
        val server = vlessServer().copy(protocol = "shadowsocksr")
        try {
            XrayConfigBuilder.build(server)
            org.junit.Assert.fail("Ожидалось IllegalArgumentException для неизвестного протокола")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("shadowsocksr") == true)
        }
    }

    @Test
    fun `vless without flow omits flow field entirely`() {
        val server = vlessServer().copy(flow = null)
        val json = JSONObject(XrayConfigBuilder.build(server))
        val settings = json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("settings")
        assertFalse(settings.has("flow"))
        assertNull(server.flow)
    }

    // Пункт 10 чек-листа: rawOutboundJson проносится насквозь, минуя
    // protocol-специфичные билдеры, с добавлением только tag/dialerProxy
    // поверх (см. doc-комментарий ServerEntity.rawOutboundJson).

    @Test
    fun `rawOutboundJson bypasses protocol-specific builders entirely`() {
        val customOutbound = """{"protocol":"totally-custom","settings":{"foo":"bar"}}"""
        // protocol="unknownxyz" не должен иметь значения — rawOutboundJson
        // проверяется ПЕРВЫМ, до protocol-switch (иначе бы здесь словили
        // IllegalArgumentException).
        val server = vlessServer().copy(protocol = "unknownxyz", rawOutboundJson = customOutbound)

        val json = JSONObject(XrayConfigBuilder.build(server))
        val outbound = json.getJSONArray("outbounds").getJSONObject(0)

        assertEquals("totally-custom", outbound.getString("protocol"))
        assertEquals("bar", outbound.getJSONObject("settings").getString("foo"))
    }

    @Test
    fun `rawOutboundJson still gets tag and fragment dialerProxy injected`() {
        val customOutbound = """{"protocol":"custom","settings":{}}"""
        val server = vlessServer().copy(rawOutboundJson = customOutbound, fragmentEnabled = true)

        val json = JSONObject(XrayConfigBuilder.build(server))
        val outbounds = json.getJSONArray("outbounds")
        val main = outbounds.getJSONObject(0)

        assertEquals(XrayConfigBuilder.PING_OUTBOUND_TAG, main.getString("tag"))
        assertEquals(2, outbounds.length())
        val fragmentTag = outbounds.getJSONObject(1).getString("tag")
        assertEquals(fragmentTag, main.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
    }

    @Test
    fun `malformed rawOutboundJson throws IllegalArgumentException, not JSONException`() {
        val server = vlessServer().copy(rawOutboundJson = "{not valid json")
        try {
            XrayConfigBuilder.build(server)
            org.junit.Assert.fail("Ожидалось IllegalArgumentException для повреждённого rawOutboundJson")
        } catch (e: IllegalArgumentException) {
            // ожидаемо: JSONException внутри build() переводится в
            // IllegalArgumentException, чтобы существующие catch-сайты
            // (ServersScreen, BootCompletedReceiver) не пропустили её.
        }
    }

    @Test
    fun `rawOutboundJson also used for ping config, not just connect`() {
        val customOutbound = """{"protocol":"custom","settings":{}}"""
        val server = vlessServer().copy(rawOutboundJson = customOutbound)
        val json = JSONObject(XrayConfigBuilder.buildOutboundsOnlyForPing(server))
        assertEquals("custom", json.getJSONArray("outbounds").getJSONObject(0).getString("protocol"))
    }

    // Пункт 6 чек-листа ("Inbounds"): локальный SOCKS5-прокси.

    @Test
    fun `build without localProxyPort has only the tun inbound`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer()))
        val inbounds = json.getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        assertEquals("tun", inbounds.getJSONObject(0).getString("protocol"))
    }

    @Test
    fun `build with localProxyPort adds a second socks inbound on loopback`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(), localProxyPort = 10808))
        val inbounds = json.getJSONArray("inbounds")
        assertEquals(2, inbounds.length())

        val socksInbound = inbounds.getJSONObject(1)
        assertEquals("socks", socksInbound.getString("protocol"))
        assertEquals(10808, socksInbound.getInt("port"))
        // 127.0.0.1, НЕ 0.0.0.0 — см. doc-комментарий buildSocksInbound()
        // про то, почему это осознанный выбор безопасности, а не забытая
        // настройка.
        assertEquals("127.0.0.1", socksInbound.getString("listen"))
        assertEquals("noauth", socksInbound.getJSONObject("settings").getString("auth"))
    }

    @Test
    fun `tun inbound is always first regardless of localProxyPort`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(), localProxyPort = 10808))
        assertEquals("tun", json.getJSONArray("inbounds").getJSONObject(0).getString("protocol"))
    }

    // Пункт 3 чек-листа ("Маршрутизация").

    @Test
    fun `build without routing rules has no routing section and no direct-block outbounds`() {
        val json = JSONObject(XrayConfigBuilder.build(vlessServer()))
        assertFalse(json.has("routing"))
        // outbounds: только основной (без fragment) — direct/block НЕ
        // добавляются, когда правил нет.
        assertEquals(1, json.getJSONArray("outbounds").length())
    }

    @Test
    fun `build with routing rules adds routing section and direct-block outbounds`() {
        val rules = listOf(
            RoutingRule(RoutingRule.MatchType.DOMAIN, "domain:example.com", RoutingRule.Action.DIRECT),
            RoutingRule(RoutingRule.MatchType.IP, "10.0.0.0/8", RoutingRule.Action.BLOCK),
        )
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(), routingRules = rules))

        assertTrue(json.has("routing"))
        val routing = json.getJSONObject("routing")
        assertEquals(XrayConfigBuilder.DEFAULT_DOMAIN_STRATEGY, routing.getString("domainStrategy"))

        val jsonRules = routing.getJSONArray("rules")
        assertEquals(2, jsonRules.length())
        val rule0 = jsonRules.getJSONObject(0)
        assertEquals("domain:example.com", rule0.getJSONArray("domain").getString(0))
        assertEquals("direct", rule0.getString("outboundTag"))
        val rule1 = jsonRules.getJSONObject(1)
        assertEquals("10.0.0.0/8", rule1.getJSONArray("ip").getString(0))
        assertEquals("block", rule1.getString("outboundTag"))

        // direct/block outbounds реально добавлены, раз на них есть ссылки.
        val outboundTags = (0 until json.getJSONArray("outbounds").length())
            .map { json.getJSONArray("outbounds").getJSONObject(it).getString("tag") }
        assertTrue("direct" in outboundTags)
        assertTrue("block" in outboundTags)
    }

    @Test
    fun `routing rule order is preserved (first match wins in Xray)`() {
        val rules = listOf(
            RoutingRule(RoutingRule.MatchType.DOMAIN, "keyword:ads", RoutingRule.Action.BLOCK),
            RoutingRule(RoutingRule.MatchType.DOMAIN, "domain:example.com", RoutingRule.Action.DIRECT),
        )
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(), routingRules = rules))
        val jsonRules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals("keyword:ads", jsonRules.getJSONObject(0).getJSONArray("domain").getString(0))
        assertEquals("domain:example.com", jsonRules.getJSONObject(1).getJSONArray("domain").getString(0))
    }

    @Test
    fun `custom domainStrategy is passed through`() {
        val rules = listOf(RoutingRule(RoutingRule.MatchType.DOMAIN, "domain:example.com", RoutingRule.Action.PROXY))
        val json = JSONObject(XrayConfigBuilder.build(vlessServer(), routingRules = rules, domainStrategy = "IPIfNonMatch"))
        assertEquals("IPIfNonMatch", json.getJSONObject("routing").getString("domainStrategy"))
    }

    @Test
    fun `RoutingRule round-trips through its own storage JSON format`() {
        val rules = listOf(
            RoutingRule(RoutingRule.MatchType.DOMAIN, "domain:example.com", RoutingRule.Action.DIRECT),
            RoutingRule(RoutingRule.MatchType.IP, "1.2.3.0/24", RoutingRule.Action.BLOCK),
            RoutingRule(RoutingRule.MatchType.DOMAIN, "keyword:test", RoutingRule.Action.PROXY),
        )
        val json = RoutingRule.listToJsonString(rules)
        val restored = RoutingRule.listFromJsonString(json)
        assertEquals(rules, restored)
    }

    @Test
    fun `RoutingRule listFromJsonString ignores malformed entries instead of throwing`() {
        val malformed = """[{"matchType":"DOMAIN","match":"domain:ok.com","action":"PROXY"}, {"garbage":true}, "not even an object"]"""
        val result = RoutingRule.listFromJsonString(malformed)
        assertEquals(1, result.size)
        assertEquals("domain:ok.com", result[0].match)
    }

    @Test
    fun `RoutingRule listFromJsonString on blank input returns empty list, not a crash`() {
        assertEquals(emptyList<RoutingRule>(), RoutingRule.listFromJsonString(""))
        assertEquals(emptyList<RoutingRule>(), RoutingRule.listFromJsonString("   "))
    }

    @Test
    fun `RoutingRule listFromJsonString on totally invalid JSON returns empty list, not a crash`() {
        assertEquals(emptyList<RoutingRule>(), RoutingRule.listFromJsonString("{not valid json"))
    }
}
