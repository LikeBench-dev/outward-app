package app.outward.core

import java.io.File
import kotlinx.serialization.json.*
import kotlin.test.*

class WireGuardContractTest {
    private val fixture = Json.parseToJsonElement(javaClass.getResource("/wireguard/contract-v1.json")!!.readText()).jsonObject
    private val cases = fixture.getValue("cases").jsonArray.map { it.jsonObject }
    private val valid = cases.first().getValue("source").jsonPrimitive.content

    @Test fun sharedWindowsFixturesAndExplicitMobileSubset() {
        assertEquals(1, fixture.getValue("contract_version").jsonPrimitive.int)
        for (case in cases) {
            val source = case.getValue("source").jsonPrimitive.content
            val id = case.getValue("id").jsonPrimitive.content
            val expected = case["error"]?.jsonPrimitive?.content
                ?: if (case["mobile_v1"]!!.jsonPrimitive.boolean) null
                else if (case["peers"]!!.jsonPrimitive.int > 1) "MULTIPLE_PEERS" else "NOT_FULL_TUNNEL"
            if (expected != null) {
                val error = assertFailsWith<ProfileException>(id) { ProfileParser.parse(source) }
                assertEquals(expected, error.code.name, id)
                assertNull(error.cause)
            } else {
                val p = assertIs<WireGuardProfile>(ProfileParser.parse(source), id)
                assertEquals(listOf("1.1.1.1"), p.dns)
                assertEquals(1408, p.mtu)
                assertEquals(25, p.keepalive)
                assertNotNull(p.preSharedKey)
                if (id == "ipv4-interface-dual-allowed") {
                    assertEquals(2, p.allowedIps.size)
                    assertEquals(listOf("0.0.0.0/0"), p.routableIps)
                    val config = Json.parseToJsonElement(ConfigFactory.build(p)).jsonObject
                    assertEquals("ipv4_only", config.getValue("dns").jsonObject.getValue("strategy").jsonPrimitive.content)
                    val routed = config.getValue("route").jsonObject.getValue("rules").jsonArray.mapNotNull { it.jsonObject["ip_cidr"] }
                    assertTrue(routed.flatMap { it.jsonArray }.all { ':' !in it.jsonPrimitive.content })
                }
                File("build/synthetic-configs").mkdirs()
                File("build/synthetic-configs/contract-$id.json").writeText(ConfigFactory.build(p))
            }
        }
    }

    @Test fun bomCommentsRepeatedListsAndListenPort() {
        val source = "\uFEFF; header\n" + valid.replace("Address = 10.24.0.2/32, fd24::2/128", "Address = 10.24.0.2/32\nAddress = fd24::2/128")
            .replace("[Peer]", "ListenPort = 0\n[Peer]").replace("AllowedIPs = 0.0.0.0/0, ::/0", "AllowedIPs = 0.0.0.0/0\nAllowedIPs = ::/0")
        val p = assertIs<WireGuardProfile>(ProfileParser.parse(source))
        assertEquals(2, p.addresses.size)
        assertEquals(0, p.listenPort)
        val config = Json.parseToJsonElement(ConfigFactory.build(p)).jsonObject
        assertEquals(0, config.getValue("endpoints").jsonArray.single().jsonObject.getValue("listen_port").jsonPrimitive.int)
        File("build/synthetic-configs/listen-port.json").apply { parentFile.mkdirs(); writeText(config.toString()) }
    }

    @Test fun routesNormalizeAndTwoHalvesCoverAFullFamily() {
        val source = valid.replace("0.0.0.0/0, ::/0", "0.0.0.1/1, 128.0.0.1/1, ::/0")
        val p = assertIs<WireGuardProfile>(ProfileParser.parse(source))
        assertEquals(listOf("0.0.0.0/1", "128.0.0.0/1"), p.allowedIps.take(2))
    }

    @Test fun strictNegativeCasesHaveOnlyStableSafeCodes() {
        val sourceAndCode = listOf(
            valid.replace("PrivateKey = AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=", "PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=") to ProfileError.INVALID_KEY,
            valid.replace("DNS = 1.1.1.1", "DNS = 1.1.1.1,") to ProfileError.INVALID_ADDRESS,
            valid.replace("DNS = 1.1.1.1", "DNS = resolver.example") to ProfileError.INVALID_ADDRESS,
            valid.replace("10.24.0.2/32, fd24::2/128", "fd24::2/128") to ProfileError.INVALID_ADDRESS,
            valid.replace("MTU = 1408", "MTU = 1408\nMTU = 1400") to ProfileError.INVALID_CONFIG,
            valid.replace("Endpoint = wg.example.net:51820", "Endpoint = -bad.example:51820") to ProfileError.INVALID_ENDPOINT,
            valid.replace("Address = 10.24.0.2/32", "Address = 010.24.0.2/32") to ProfileError.INVALID_ADDRESS,
            valid + "\n#" + "x".repeat(ProfileParser.MAX_WIREGUARD_BYTES) to ProfileError.TOO_LARGE,
        )
        for ((source, code) in sourceAndCode) {
            val error = assertFailsWith<ProfileException> { ProfileParser.parse(source) }
            assertEquals(code, error.code)
            assertEquals(code.name, error.message)
            assertNull(error.cause)
        }
    }

    @Test fun profileDnsIsKeptAndUncoveredFamilyHasNoDirectFallback() {
        val p = ProfileParser.parse(valid.replace("DNS = 1.1.1.1", "DNS = 10.24.0.1"))
        val config = Json.parseToJsonElement(ConfigFactory.build(p)).jsonObject
        val dns = config.getValue("dns").jsonObject.getValue("servers").jsonArray.last().jsonObject
        assertEquals("10.24.0.1", dns.getValue("server").jsonPrimitive.content)
        assertEquals("udp", dns.getValue("type").jsonPrimitive.content)
        assertEquals("proxy", dns.getValue("detour").jsonPrimitive.content)
        val rules = config.getValue("route").jsonObject.getValue("rules").jsonArray
        assertEquals("reject", rules.last().jsonObject.getValue("action").jsonPrimitive.content)
        assertTrue(rules.none { it.jsonObject["outbound"]?.jsonPrimitive?.content == "direct" })
    }

    @Test fun ipv6OnlyProfileSelectsCoveredDnsAndRejectsIpv4() {
        val source = valid.replace("Address = 10.24.0.2/32, fd24::2/128", "Address = fd24::2/128")
            .replace("DNS = 1.1.1.1\n", "").replace("AllowedIPs = 0.0.0.0/0, ::/0", "AllowedIPs = ::/0")
        val config = Json.parseToJsonElement(ConfigFactory.build(ProfileParser.parse(source))).jsonObject
        val dns = config.getValue("dns").jsonObject
        assertEquals("ipv6_only", dns.getValue("strategy").jsonPrimitive.content)
        assertEquals("2606:4700:4700::1111", dns.getValue("servers").jsonArray.last().jsonObject.getValue("server").jsonPrimitive.content)
        assertEquals("reject", config.getValue("route").jsonObject.getValue("rules").jsonArray.last().jsonObject.getValue("action").jsonPrimitive.content)
        File("build/synthetic-configs/ipv6-only.json").apply { parentFile.mkdirs(); writeText(config.toString()) }
    }
}
