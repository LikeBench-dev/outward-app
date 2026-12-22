package app.outward.core

import java.io.File
import java.util.Base64
import kotlinx.serialization.json.*
import kotlin.test.*

class ConfigFactoryTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })

    @Test fun fullTunnelHasNoUserProxyPortsAndDnsUsesProxy() {
        val profile = ProfileParser.parse("ss://aes-128-gcm:synthetic-test-password@127.0.0.1:8388")
        val config = Json.parseToJsonElement(ConfigFactory.build(profile)).jsonObject
        val inbound = config["inbounds"]!!.jsonArray.single().jsonObject
        assertEquals("tun", inbound["type"]!!.jsonPrimitive.content)
        assertEquals("system", inbound["stack"]!!.jsonPrimitive.content)
        assertNull(inbound["listen_port"])
        assertEquals(2, inbound["address"]!!.jsonArray.size)
        assertEquals("proxy", config["route"]!!.jsonObject["final"]!!.jsonPrimitive.content)
        val dns = config["dns"]!!.jsonObject["servers"]!!.jsonArray.last().jsonObject
        assertEquals("proxy", dns["detour"]!!.jsonPrimitive.content)
        assertNull(config["experimental"]!!.jsonObject["clash_api"]!!.jsonObject["external_controller"])
        assertEquals(true, config["dns"]!!.jsonObject["independent_cache"]!!.jsonPrimitive.boolean)
        assertEquals("local", config["dns"]!!.jsonObject["servers"]!!.jsonArray.first().jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("vpn-dns", config["route"]!!.jsonObject["default_domain_resolver"]!!.jsonPrimitive.content)
        val bootstrap = config["outbounds"]!!.jsonArray.first().jsonObject["domain_resolver"]!!.jsonObject
        assertEquals("bootstrap", bootstrap["server"]!!.jsonPrimitive.content)
        assertEquals(true, bootstrap["disable_cache"]!!.jsonPrimitive.boolean)
    }

    @Test fun wireguardUsesModernEndpointAndPreservesRoutes() {
        val profile = ProfileParser.parse("[Interface]\nPrivateKey=$key\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=127.0.0.1:51820\nAllowedIPs=0.0.0.0/0\nPersistentKeepalive=25")
        val config = Json.parseToJsonElement(ConfigFactory.build(profile)).jsonObject
        assertEquals("wireguard", config["endpoints"]!!.jsonArray.single().jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(1, config["outbounds"]!!.jsonArray.size)
        assertEquals("direct", config["outbounds"]!!.jsonArray.single().jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test fun generateSyntheticConfigsForPinnedEngineValidation() {
        val profiles = listOf(
            "ss://aes-128-gcm:synthetic-test-password@127.0.0.1:8388",
            "vless://00000000-0000-4000-8000-000000000001@127.0.0.1:443?pbk=${Base64.getUrlEncoder().encodeToString(ByteArray(32) { 2 })}&sni=example.com&alpn=h2,http%2F1.1",
            "[Interface]\nPrivateKey=$key\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=127.0.0.1:51820\nAllowedIPs=0.0.0.0/0",
        )
        val output = File("build/synthetic-configs").apply { mkdirs() }
        profiles.forEachIndexed { i, source -> File(output, "profile-$i.json").writeText(ConfigFactory.build(ProfileParser.parse(source))) }
        assertEquals(3, output.listFiles()!!.count { it.name.startsWith("profile-") })
        File(output, "custom-dns.json").writeText(ConfigFactory.build(ProfileParser.parse(profiles.first()), listOf("9.9.9.9")))
    }

    @Test fun generateClassicCipherVariantsForPinnedEngineValidation() {
        val output = File("build/synthetic-configs").apply { mkdirs() }
        for (method in listOf("aes-256-gcm", "chacha20-ietf-poly1305")) {
            val profile = ProfileParser.parse("ss://$method:synthetic-test-password@127.0.0.1:8388")
            File(output, "ss-$method.json").writeText(ConfigFactory.build(profile))
        }
    }
}
