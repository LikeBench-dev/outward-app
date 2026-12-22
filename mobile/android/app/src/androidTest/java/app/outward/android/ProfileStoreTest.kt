package app.outward.android

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.ProfileStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKey

@RunWith(AndroidJUnit4::class)
class ProfileStoreTest {
    private val source = "ss://aes-128-gcm:synthetic-storage-secret@127.0.0.1:8388"
    private fun isolated(block: (android.content.Context, File) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.cacheDir, "storage-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) { override fun getNoBackupFilesDir() = directory }
        try { block(context, File(directory, "profile.enc")) }
        finally { directory.listFiles().orEmpty().forEach { it.delete() }; directory.delete() }
    }

    @Test fun legacyCiphertextMigratesAtomicallyWithSameKeyAndIdentity() = isolated { context, file ->
        val store = ProfileStore(context)
        store.add(source, "Generate key")
        val id = UUID.randomUUID().toString()
        val bytes = JSONObject().put("schema", 1).put("id", id).put("name", "Legacy encrypted name").put("source", source).toString().toByteArray()
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("outward.profile.v1", null) as SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        file.writeBytes(byteArrayOf(1) + cipher.iv + cipher.doFinal(bytes))
        val migrated = store.collection()
        assertEquals(id, migrated.selectedId)
        assertEquals(source, migrated.selected!!.source)
        assertEquals(2.toByte(), file.readBytes()[0])
        assertEquals(id, ProfileStore(context).load()!!.id)
        val ciphertext = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(ciphertext.contains("synthetic-storage-secret")); assertFalse(ciphertext.contains("Legacy encrypted name"))
    }

    @Test fun collectionCrudKeepsSelectionAndProtectsStaleEdits() = isolated { context, _ ->
        val a = ProfileStore(context).add(source, "First")
        val b = ProfileStore(context).add(source, "Second")
        val store = ProfileStore(context)
        assertEquals(a.id, store.load()!!.id)
        store.select(b.id)
        store.update(b.id, source, "Renamed", 1)
        try { store.update(b.id, source, "Stale", 1); fail("Stale edit accepted") } catch (_: IllegalStateException) { }
        assertEquals("Renamed", ProfileStore(context).load()!!.name)
        store.delete(b.id)
        assertNull(store.load())
        assertEquals(a.id, store.collection().profiles.single().id)
    }

    @Test fun tamperingAndFutureVersionDoNotOverwriteEncryptedBytes() = isolated { context, file ->
        val store = ProfileStore(context)
        store.add(source, "Keep")
        val valid = file.readBytes()
        for (invalid in listOf(valid.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }, valid.copyOf().apply { this[0] = 99 })) {
            file.writeBytes(invalid)
            try { store.save(source, "Overwrite"); fail("Corrupt file accepted") }
            catch (error: IllegalStateException) { assertFalse(error.toString().contains("synthetic-storage-secret")); assertNull(error.cause) }
            assertArrayEquals(invalid, file.readBytes())
        }
        file.writeBytes(valid)
        assertEquals("Keep", store.load()!!.name)
    }

    @Test fun independentInstancesDoNotLoseConcurrentAdds() = isolated { context, _ ->
        val pool = Executors.newFixedThreadPool(3)
        try {
            val tasks = (1..12).map { index -> pool.submit { ProfileStore(context).add(source, "Profile $index") } }
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }
            val result = ProfileStore(context).collection()
            assertEquals(12, result.profiles.size)
            assertEquals(12, result.profiles.map { it.id }.toSet().size)
            assertNotNull(result.selected)
        } finally { pool.shutdownNow() }
    }
}
