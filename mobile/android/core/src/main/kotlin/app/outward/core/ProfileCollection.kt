package app.outward.core

import java.util.UUID
import kotlinx.serialization.json.*

class SavedProfile(val id: String, val name: String, val source: String, val revision: Long = 1, val countryCode: String? = null) {
    override fun toString() = "SavedProfile(credentials=redacted)"
}

class ProfileCollection(profiles: List<SavedProfile> = emptyList(), val selectedId: String? = null,
    val failoverEnabled: Boolean = false, backupIds: List<String> = emptyList()) {
    val profiles = profiles.toList()
    val backupIds = backupIds.toList()
    init {
        check(!failoverEnabled || backupIds.isNotEmpty()) { "PROFILE_NOT_FOUND" }
        check(backupIds.distinct().size == backupIds.size && backupIds.all { key ->
            key != selectedId && profiles.any { it.id == key }
        }) { "PROFILE_NOT_FOUND" }
    }
    val backups: List<SavedProfile> get() = if (!failoverEnabled) emptyList()
        else backupIds.map { id -> profiles.first { it.id == id } }
    fun withFailover(enabled: Boolean, ids: List<String>) = ProfileCollection(profiles, selectedId, enabled, ids)
    private fun revised(items: List<SavedProfile>, selection: String?): ProfileCollection {
        val ids = backupIds.filter { id -> id != selection && items.any { it.id == id } }
        return ProfileCollection(items, selection, failoverEnabled && ids.isNotEmpty(), ids)
    }
    val selected: SavedProfile? get() = profiles.firstOrNull { it.id == selectedId }
    override fun toString() = "ProfileCollection(count=${profiles.size}, credentials=redacted)"

    fun add(source: String, name: String, select: Boolean = profiles.isEmpty(), countryCode: String? = null): ProfileCollection {
        check(profiles.size < MAX_PROFILES) { "PROFILE_LIMIT" }
        val parsed = ProfileParser.parse(source)
        val profile = SavedProfile(UUID.randomUUID().toString(), normalizedName(name, parsed), source, countryCode = country(countryCode))
        return revised(listOf(profile) + profiles, if (select) profile.id else selectedId)
    }
    fun update(id: String, source: String, name: String, expectedRevision: Long, countryCode: String? = null): ProfileCollection {
        val old = profiles.firstOrNull { it.id == id } ?: error("PROFILE_NOT_FOUND")
        check(old.revision == expectedRevision) { "PROFILE_CHANGED" }
        val parsed = ProfileParser.parse(source)
        val updated = SavedProfile(id, normalizedName(name, parsed), source, Math.addExact(old.revision, 1), if (countryCode == null) old.countryCode else country(countryCode))
        return revised(profiles.map { if (it.id == id) updated else it }, selectedId)
    }
    fun select(id: String): ProfileCollection {
        check(profiles.any { it.id == id }) { "PROFILE_NOT_FOUND" }
        return revised(profiles, id)
    }
    fun delete(id: String): ProfileCollection {
        check(profiles.any { it.id == id }) { "PROFILE_NOT_FOUND" }
        // Deletion must not silently arm the widget with a different server.
        return revised(profiles.filterNot { it.id == id }, selectedId.takeUnless { it == id })
    }

    companion object {
        const val MAX_PROFILES = 100
        fun limitName(value: String): String = value.take(80).let { if (it.lastOrNull()?.let(Character::isHighSurrogate) == true) it.dropLast(1) else it }
        internal fun country(value: String?): String? = value?.takeIf { it.isNotEmpty() }?.uppercase(java.util.Locale.ROOT)?.also {
            check(it in java.util.Locale.getISOCountries()) { "INVALID_COUNTRY" }
        }
        private fun normalizedName(name: String, parsed: ServerProfile) = limitName(name.trim().ifEmpty { parsed.remark.ifEmpty { parsed.protocol.label } })
    }
}

/** Encrypted payload only; this is not an export format. Errors never retain JSON/source. */
object ProfileCollectionCodec {
    const val SCHEMA = 2
    const val MAX_BYTES = 2 * 1024 * 1024
    fun encode(collection: ProfileCollection): ByteArray = buildJsonObject {
        put("schema", SCHEMA)
        put("selected_id", collection.selectedId?.let(::JsonPrimitive) ?: JsonNull)
        if (collection.backupIds.isNotEmpty()) {
            put("failover_enabled", collection.failoverEnabled)
            putJsonArray("backup_ids") { collection.backupIds.forEach { add(it) } }
        }
        putJsonArray("profiles") { collection.profiles.forEach { profile -> addJsonObject {
            put("id", profile.id); put("name", profile.name); put("source", profile.source); put("revision", profile.revision)
            put("country", profile.countryCode?.let(::JsonPrimitive) ?: JsonNull)
        } } }
    }.toString().toByteArray(Charsets.UTF_8).also { check(it.size <= MAX_BYTES) { "STORAGE_TOO_LARGE" } }

    fun decode(bytes: ByteArray): ProfileCollection {
        check(bytes.size <= MAX_BYTES) { "STORAGE_TOO_LARGE" }
        try {
            val json = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            val schema = json.getValue("schema").jsonPrimitive.int
            check(schema in 1..SCHEMA) { "STORAGE_VERSION" }
            fun profile(value: JsonObject, legacy: Boolean): SavedProfile {
                val id = value.getValue("id").jsonPrimitive.content
                check(UUID.fromString(id).toString() == id) { "STORAGE_INVALID" }
                val name = value.getValue("name").jsonPrimitive.content
                check(name.isNotBlank() && name.length <= 80) { "STORAGE_INVALID" }
                val source = value.getValue("source").jsonPrimitive.content
                ProfileParser.parse(source)
                val revision = if (legacy) 1 else value.getValue("revision").jsonPrimitive.long
                check(revision in 1 until Long.MAX_VALUE) { "STORAGE_INVALID" }
                return SavedProfile(id, name, source, revision, ProfileCollection.country(value["country"]?.jsonPrimitive?.contentOrNull))
            }
            if (schema == 1) return profile(json, true).let { ProfileCollection(listOf(it), it.id) }
            val profiles = json.getValue("profiles").jsonArray.also { check(it.size <= ProfileCollection.MAX_PROFILES) }.map { profile(it.jsonObject, false) }
            check(profiles.map { it.id }.distinct().size == profiles.size) { "STORAGE_INVALID" }
            val selected = json.getValue("selected_id").jsonPrimitive.contentOrNull
            check(selected == null || profiles.any { it.id == selected }) { "STORAGE_INVALID" }
            val enabled = json["failover_enabled"]?.jsonPrimitive?.also { check(!it.isString) }?.boolean ?: false
            val ids = json["backup_ids"]?.jsonArray?.also { check(it.size <= ProfileCollection.MAX_PROFILES) }
                ?.map { it.jsonPrimitive.content }.orEmpty()
            return ProfileCollection(profiles, selected, enabled, ids)
        } catch (error: Exception) {
            val code = if (error is IllegalStateException && error.message == "STORAGE_VERSION") "STORAGE_VERSION" else "STORAGE_INVALID"
            throw IllegalStateException(code) // Do not retain nested JSON/parser exceptions.
        }
    }
}
