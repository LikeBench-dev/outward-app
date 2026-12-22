package app.outward.core

import kotlinx.serialization.json.*
import kotlin.test.*

class MobileUiContractsTest {
    private val source = "ss://aes-128-gcm:synthetic-import-secret@127.0.0.1:8388"
    @Test fun textImportAcceptsBomAndRejectsMalformedUtf8AndOversize() {
        assertIs<ShadowsocksProfile>(ProfileParser.parse(ProfileImport.text(("\uFEFF" + source).byteInputStream())))
        assertEquals(ProfileError.INVALID_ENCODING, assertFailsWith<ProfileException> { ProfileImport.text(byteArrayOf(0xff.toByte()).inputStream()) }.code)
        assertEquals(ProfileError.TOO_LARGE, assertFailsWith<ProfileException> { ProfileImport.text(ByteArray(ProfileParser.MAX_SOURCE_BYTES + 1).inputStream()) }.code)
    }
    @Test fun countryMetadataRoundTripsAndClearsWithoutChangingSource() {
        val collection = ProfileCollection().add(source, "Test", countryCode = "nl")
        val loaded = ProfileCollectionCodec.decode(ProfileCollectionCodec.encode(collection))
        assertEquals("NL", loaded.selected!!.countryCode)
        val cleared = loaded.update(loaded.selectedId!!, source, "Test", 1, "")
        assertNull(cleared.selected!!.countryCode)
        assertEquals(source, cleared.selected!!.source)
        val emoji = "x".repeat(79) + "😀"
        assertEquals("x".repeat(79), ProfileCollection.limitName(emoji))
    }
    @Test fun customDnsIsLiteralOnlyAndNeverAddsAControlListener() {
        assertEquals(listOf("1.1.1.1", "::1"), DnsOptions.parse("1.1.1.1, ::1"))
        assertFailsWith<IllegalStateException> { DnsOptions.parse("resolver.example") }
        assertFailsWith<IllegalStateException> { DnsOptions.parse("1.1.1.1,") }
        val json = Json.parseToJsonElement(ConfigFactory.build(ProfileParser.parse(source), DnsOptions.parse("9.9.9.9"))).jsonObject
        val dns = json.getValue("dns").jsonObject.getValue("servers").jsonArray.last().jsonObject
        assertEquals("9.9.9.9", dns.getValue("server").jsonPrimitive.content)
        assertEquals("proxy", dns.getValue("detour").jsonPrimitive.content)
        assertNull(json.getValue("experimental").jsonObject.getValue("clash_api").jsonObject["external_controller"])
    }
    @Test fun monthlyCounterDoesNotDoubleCountAndKeepsHistoryAcrossSessions() {
        val first = TrafficCounter()
        assertEquals(30, first.sample("2026-11", 10, 20))
        assertEquals(30, first.sample("2026-11", 10, 20))
        assertEquals(50, first.sample("2026-11", 20, 30))
        val next = TrafficCounter(first.totals())
        assertEquals(55, next.sample("2026-11", 2, 3))
        assertEquals(5, next.sample("2026-12", 4, 6))
        assertEquals(55, next.totals()["2026-11"])
    }
}
