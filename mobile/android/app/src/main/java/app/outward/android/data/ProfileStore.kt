package app.outward.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import app.outward.core.ProfileCollection
import app.outward.core.ProfileCollectionCodec
import app.outward.core.SavedProfile
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

typealias StoredProfile = SavedProfile

/** One atomic, authenticated encrypted collection; schema 1 migrates in place. */
class ProfileStore(context: Context) {
    companion object {
        private val lock = Any()
        private val aad = "Outward encrypted profile collection v2".toByteArray(Charsets.UTF_8)
        private const val ALIAS = "outward.profile.v1"
    }
    private val file = AtomicFile(java.io.File(context.noBackupFilesDir, "profile.enc"))
    private fun exists() = file.baseFile.exists() || java.io.File(file.baseFile.path + ".bak").exists()
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(!exists()) { "STORAGE_KEY_UNAVAILABLE" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    fun collection(): ProfileCollection = synchronized(lock) {
        if (!exists()) return ProfileCollection()
        try {
            check(maxOf(file.baseFile.length(), java.io.File(file.baseFile.path + ".bak").length()) in 29..(ProfileCollectionCodec.MAX_BYTES + 29L)) { "STORAGE_INVALID" }
            val data = file.readFully()
            val version = data[0].toInt()
            check(version in 1..2) { "STORAGE_VERSION" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(1, 13)))
            if (version == 2) cipher.updateAAD(aad)
            val collection = ProfileCollectionCodec.decode(cipher.doFinal(data.copyOfRange(13, data.size)))
            if (version == 1) write(collection)
            return collection
        } catch (error: Exception) {
            val safe = error.message?.takeIf { it in setOf("STORAGE_KEY_UNAVAILABLE", "STORAGE_VERSION", "STORAGE_TOO_LARGE") } ?: "STORAGE_INVALID"
            throw IllegalStateException(safe)
        }
    }

    fun load(): StoredProfile? = collection().selected
    fun add(source: String, name: String, select: Boolean? = null, countryCode: String? = null): StoredProfile = synchronized(lock) {
        val old = collection()
        val updated = old.add(source, name, select ?: old.profiles.isEmpty(), countryCode)
        write(updated)
        updated.profiles.first()
    }
    fun update(id: String, source: String, name: String, expectedRevision: Long, countryCode: String? = null): StoredProfile = synchronized(lock) {
        val updated = collection().update(id, source, name, expectedRevision, countryCode)
        write(updated)
        updated.profiles.first { it.id == id }
    }
    fun select(id: String) = synchronized(lock) { write(collection().select(id)) }
    fun failover(enabled: Boolean, ids: List<String>) = synchronized(lock) { write(collection().withFailover(enabled, ids)) }
    fun delete(id: String) = synchronized(lock) { write(collection().delete(id)) }

    /** Compatibility for the temporary A1 form; A4 uses explicit add/update. */
    fun save(source: String, name: String): StoredProfile = synchronized(lock) {
        val current = collection().selected
        if (current == null) add(source, name, true) else update(current.id, source, name, current.revision)
    }

    private fun write(collection: ProfileCollection) {
        val bytes = ProfileCollectionCodec.encode(collection)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        val encrypted = byteArrayOf(2) + cipher.iv + cipher.doFinal(bytes)
        val stream = file.startWrite()
        try { stream.write(encrypted); file.finishWrite(stream) }
        catch (_: Exception) { file.failWrite(stream); throw IllegalStateException("STORAGE_WRITE_FAILED") }
    }
}
