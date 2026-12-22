package app.outward.core

import kotlinx.serialization.json.*
import kotlin.test.*

class ProfileCollectionTest {
    @Test fun backupOrderSurvivesEditsAndStorageButNeverIncludesThePrimary() {
        val initial = ProfileCollection().add(source, "Home").add(source, "A").add(source, "B")
        val (b, a, primary) = initial.profiles
        val ids = listOf(a.id, b.id)
        val old = ProfileCollectionCodec.decode(ProfileCollectionCodec.encode(initial))
        assertFalse(old.failoverEnabled)
        val saved = initial.withFailover(true, ids).update(a.id, source, "Renamed", 1)
        val loaded = ProfileCollectionCodec.decode(ProfileCollectionCodec.encode(saved))
        assertEquals(listOf("Renamed", "B"), loaded.backups.map { it.name })
        assertEquals(ids, loaded.withFailover(false, ids).backupIds)
        assertEquals(listOf(b.id), loaded.select(a.id).backupIds)
        assertFalse(loaded.delete(b.id).delete(a.id).failoverEnabled)
        assertNull(loaded.delete(primary.id).selected)
        for (invalid in listOf(ids + a.id, listOf("missing"), listOf(primary.id), emptyList())) {
            assertFailsWith<IllegalStateException> { initial.withFailover(true, invalid) }
        }
    }
    private val source = "ss://aes-128-gcm:synthetic-collection-secret@127.0.0.1:8388"
    @Test fun addSelectUpdateDeleteKeepStableIdentityAndExplicitChoice() {
        val first = ProfileCollection().add(source, "First")
        val id = first.selectedId!!
        val second = first.add(source, "Second")
        assertEquals(id, second.selectedId)
        val changed = second.update(id, source + "#updated", "Renamed", 1)
        assertEquals(2, changed.selected!!.revision)
        assertEquals("First", first.selected!!.name)
        assertFailsWith<IllegalStateException> { changed.update(id, source, "Stale edit", 1) }
        val deleted = changed.delete(id)
        assertNull(deleted.selectedId)
        assertEquals(1, deleted.profiles.size)
        assertEquals(deleted.profiles.first().id, deleted.select(deleted.profiles.first().id).selectedId)
    }
    @Test fun legacyPayloadMigratesWithoutChangingIdOrSource() {
        val id = "00000000-0000-4000-8000-000000000001"
        val legacy = buildJsonObject { put("schema", 1); put("id", id); put("name", "Legacy"); put("source", source) }.toString().toByteArray()
        val migrated = ProfileCollectionCodec.decode(legacy)
        assertEquals(id, migrated.selectedId)
        assertEquals(source, migrated.selected!!.source)
        val loaded = ProfileCollectionCodec.decode(ProfileCollectionCodec.encode(migrated))
        assertEquals(id, loaded.selectedId)
        assertEquals(1, loaded.selected!!.revision)
    }
    @Test fun collectionRoundTripPreservesSelectionAndRevisions() {
        val first = ProfileCollection().add(source, "First").add(source + "#Second", "Second", true)
        val value = first.update(first.selectedId!!, source, "Edited", 1)
        val loaded = ProfileCollectionCodec.decode(ProfileCollectionCodec.encode(value))
        assertEquals(2, loaded.profiles.size)
        assertEquals(value.selectedId, loaded.selectedId)
        assertEquals(2, loaded.selected!!.revision)
        assertFalse(loaded.toString().contains("synthetic"))
        assertFalse(loaded.selected.toString().contains("synthetic"))
    }
    @Test fun malformedFutureAndDanglingSelectionNeverExposeJson() {
        val json = Json.parseToJsonElement(ProfileCollectionCodec.encode(ProfileCollection().add(source, "Secret name")).toString(Charsets.UTF_8)).jsonObject
        for ((field, value) in listOf("schema" to JsonPrimitive(99), "selected_id" to JsonPrimitive("missing"), "profiles" to JsonPrimitive(source))) {
            val error = assertFailsWith<IllegalStateException> {
                ProfileCollectionCodec.decode(JsonObject(json + (field to value)).toString().toByteArray())
            }
            assertNull(error.cause)
            assertFalse(error.toString().contains("synthetic"))
        }
    }
    @Test fun invalidEditAndLimitsDoNotMutatePreviousCollection() {
        val original = ProfileCollection().add(source, "Keep")
        assertFailsWith<ProfileException> { original.update(original.selectedId!!, "bad", "Bad", 1) }
        assertEquals("Keep", original.selected!!.name)
        var value = original
        repeat(ProfileCollection.MAX_PROFILES - 1) { value = value.add(source, "Another") }
        assertFailsWith<IllegalStateException> { value.add(source, "Overflow") }
        assertEquals(ProfileCollection.MAX_PROFILES, value.profiles.size)
    }
}
