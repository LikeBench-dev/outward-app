package app.outward.core

import java.util.Base64
import kotlin.test.*

class ProfileParserTest {
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
    private val publicKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
    private val vless = "vless://$uuid@server.example:443?security=reality&type=tcp&pbk=$publicKey&sid=1234&sni=example.com#Demo%20Profile"

    private fun wg(extra: String = "", allowed: String = "0.0.0.0/0"): String = """
        [Interface]
        PrivateKey = $key
        Address = 10.0.0.2/32
        DNS = 1.1.1.1
        [Peer]
        PublicKey = $key
        Endpoint = server.example:51820
        AllowedIPs = $allowed
        $extra
    """.trimIndent()

    private fun fails(code: ProfileError, source: String) {
        val error = assertFailsWith<ProfileException> { ProfileParser.parse(source) }
        assertEquals(code, error.code)
        assertNull(error.cause)
        assertFalse(error.toString().contains(uuid))
        assertFalse(error.toString().contains("secret-password"))
    }

    @Test fun realityFieldsAndAliases() {
        val profile = ProfileParser.parse(vless.replace("pbk=", "public_key=").replace("sni=", "server_name=")) as VlessProfile
        assertEquals("server.example", profile.server)
        assertEquals(443, profile.port)
        assertEquals("Demo Profile", profile.remark)
        assertEquals("example.com", profile.serverName)
        assertEquals(publicKey, profile.publicKey)
        assertEquals("1234", profile.shortId)
        assertEquals(publicKey, (ProfileParser.parse(vless.replace(publicKey, "$publicKey=")) as VlessProfile).publicKey)
    }

    @Test fun legacyMissingAtAndEscapedScheme() {
        assertEquals(uuid, (ProfileParser.parse(vless.replace("$uuid@", uuid).replace("vless://", "vless\\://")) as VlessProfile).uuid)
    }

    @Test fun realityRejectsConflictingAliasesAndKeepsAlpn() {
        fails(ProfileError.INVALID_CONFIG, vless.substringBefore('#') + "&public_key=conflicting-key")
        fails(ProfileError.UNSUPPORTED_FIELD, vless.substringBefore('#') + "&allowInsecure=1")
        fails(ProfileError.UNSUPPORTED_TRANSPORT, vless.substringBefore('#') + "&headerType=http")
        val p = ProfileParser.parse(vless.substringBefore('#') + "&alpn=h2,http%2F1.1") as VlessProfile
        assertEquals(listOf("h2", "http/1.1"), p.alpn)
        assertTrue(ConfigFactory.build(p).contains("\"alpn\":[\"h2\",\"http/1.1\"]"))
    }

    @Test fun plusIsPreservedInPasswordAndRemark() {
        val p = ProfileParser.parse("ss://aes-128-gcm:secret-password%2Bvalue@server.example:8388#A+B") as ShadowsocksProfile
        assertEquals("secret-password+value", p.password)
        assertEquals("A+B", p.remark)
        fails(ProfileError.INVALID_ENCODING, "ss://aes-128-gcm:secret-password%FF@server.example:8388")
        assertEquals("Профиль", (ProfileParser.parse(vless.substringBefore('#') + "#%D0%9F%D1%80%D0%BE%D1%84%D0%B8%D0%BB%D1%8C") as VlessProfile).remark)
    }

    @Test fun shadowsocksSip002AndLegacyBase64() {
        val credentials = Base64.getUrlEncoder().withoutPadding().encodeToString("aes-256-gcm:secret-password".toByteArray())
        val sip = ProfileParser.parse("ss://$credentials@[2001:db8::1]:8388#Demo") as ShadowsocksProfile
        assertEquals("2001:db8::1", sip.server)
        assertEquals("secret-password", sip.password)
        val whole = Base64.getEncoder().encodeToString("aes-128-gcm:secret-password@server.example:8388".toByteArray())
        assertEquals("aes-128-gcm", (ProfileParser.parse("ss://$whole") as ShadowsocksProfile).method)
    }

    @Test fun unsupportedProfilesAreRejectedBeforeSaving() {
        fails(ProfileError.UNSUPPORTED_TRANSPORT, vless.replace("type=tcp", "type=ws"))
        fails(ProfileError.UNSUPPORTED_SECURITY, vless.replace("security=reality", "security=tls"))
        fails(ProfileError.UNSUPPORTED_PLUGIN, "ss://aes-128-gcm:secret-password@server.example:8388?plugin=obfs-local")
        fails(ProfileError.UNSUPPORTED_CIPHER, "ss://none:secret-password@server.example:8388")
        fails(ProfileError.UNSUPPORTED_FORMAT, "https://subscriptions.example/secret-password")
    }

    @Test fun endpointAndKeyValidation() {
        fails(ProfileError.INVALID_UUID, vless.replace(uuid, "bad"))
        fails(ProfileError.INVALID_KEY, vless.replace(publicKey, "bad-key"))
        fails(ProfileError.INVALID_NUMBER, vless.replace(":443", ":65536"))
        fails(ProfileError.INVALID_NUMBER, vless.replace(":443", ":-1"))
        fails(ProfileError.INVALID_KEY, vless.replace("sid=1234", "sid=123"))
        fails(ProfileError.INVALID_CONFIG, vless.replace("type=tcp", "type=tcp&type=ws"))
    }

    @Test fun wireguardKeepsOptionalFieldsAndRejectsNarrowRoutes() {
        val p = ProfileParser.parse(wg("PresharedKey = $key\nPersistentKeepalive = 25")) as WireGuardProfile
        assertEquals(25, p.keepalive)
        assertEquals(key, p.preSharedKey)
        assertEquals(listOf("1.1.1.1"), p.dns)
        fails(ProfileError.NOT_FULL_TUNNEL, wg(allowed = "10.0.0.0/8").replace("DNS = 1.1.1.1", "DNS = 10.0.0.1"))
        fails(ProfileError.MULTIPLE_PEERS, wg() + "\n[Peer]\nPublicKey=$key")
        fails(ProfileError.UNSUPPORTED_FIELD, wg("PostUp = secret-password"))
        fails(ProfileError.INVALID_ADDRESS, wg().replace("10.0.0.2/32", "999.0.0.1/32"))
    }

    @Test fun dualStackWireguardRequiresBothDefaults() {
        // An extra local IPv6 address is harmless; uncovered IPv6 is explicitly rejected by the generator.
        assertIs<WireGuardProfile>(ProfileParser.parse(wg().replace("10.0.0.2/32", "10.0.0.2/32, fd00::2/128")))
        val p = ProfileParser.parse(wg(allowed = "0.0.0.0/0, ::/0").replace("10.0.0.2/32", "10.0.0.2/32, fd00::2/128")) as WireGuardProfile
        assertEquals(2, p.addresses.size)
    }

    @Test fun boundedInputAndSafeDiagnostics() {
        fails(ProfileError.TOO_LARGE, "x".repeat(ProfileParser.MAX_SOURCE_BYTES + 1))
        fails(ProfileError.TOO_LARGE, "я".repeat(ProfileParser.MAX_SOURCE_BYTES))
        val p = ProfileParser.parse(vless)
        assertFalse(p.toString().contains(uuid))
        assertFalse(p.toString().contains(publicKey))
        fails(ProfileError.INVALID_CONFIG, "vless://secret-password%ZZ@host:443")
    }
}
