package app.outward.android

import android.content.pm.ApplicationInfo
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.*
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKey

/** Runs on the real A6 APK before install -r and on beta afterwards. No production hook. */
@RunWith(AndroidJUnit4::class)
class UpgradeFixtureTest {
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    @Test fun seedOrVerifyAcrossPackageUpdate() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("mode", "verify")!!
        val scenario = args.getString("scenario", "valid")!!
        val file = File(context.noBackupFilesDir, "profile.enc")
        val expected = File(context.noBackupFilesDir, "a7-upgrade-expected.json")
        val store = ProfileStore(context)
        fun records() = JSONArray().apply { store.collection().profiles.forEach { profile -> put(JSONObject()
            .put("id", profile.id).put("name", profile.name).put("revision", profile.revision)
            .put("country", profile.countryCode ?: "").put("digest", hash(profile.source.toByteArray()))) } }
        if (mode == "seed") {
            assertEquals(args.getString("expectedSeedVersion", "1")!!.toLong(), context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
            val first = store.add("ss://aes-128-gcm:synthetic-upgrade-secret@127.0.0.1:8388", "Сохранённый SS", countryCode = "NL")
            val key = java.util.Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
            store.add("[Interface]\nPrivateKey=$key\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=127.0.0.1:51820\nAllowedIPs=0.0.0.0/0", "Сохранённый WG")
            store.select(first.id)
            store.update(first.id, first.source, "После изменения", first.revision, "NL")
            PreferencesStore(context).save(AppPreferences("dark", "en", "9.9.9.9"))
            TrafficStore(context).save(mapOf("2026-10" to 1234567L, "2026-11" to 7654321L))
            if (scenario == "legacy") {
                val profile = store.load()!!
                val payload = JSONObject().put("schema", 1).put("id", profile.id).put("name", profile.name).put("source", profile.source).toString().toByteArray()
                val secret = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("outward.profile.v1", null) as SecretKey
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret) }
                file.writeBytes(byteArrayOf(1) + cipher.iv + cipher.doFinal(payload))
            }
            val manifest = JSONObject().put("uid", Process.myUid()).put("profiles", records()).put("selected", store.collection().selectedId)
            if (scenario == "legacy") {
                // records() invokes migration; re-create a schema-1 input for the candidate.
                val p = store.load()!!
                val secret = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("outward.profile.v1", null) as SecretKey
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret) }
                val data = JSONObject().put("schema", 1).put("id", p.id).put("name", p.name).put("source", p.source).toString().toByteArray()
                file.writeBytes(byteArrayOf(1) + cipher.iv + cipher.doFinal(data))
            }
            if (scenario == "tampered") file.writeBytes(file.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            if (scenario == "future") file.writeBytes(file.readBytes().also { it[0] = 99 })
            if (scenario == "missing-key") KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry("outward.profile.v1") }
            manifest.put("ciphertext", hash(file.readBytes()))
            expected.writeText(manifest.toString())
            println("A7 seed prepared: $scenario (no source exported)")
            return
        }
        val before = JSONObject(expected.readText())
        assertEquals(before.getInt("uid"), Process.myUid())
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        assertEquals(args.getString("expectedVersion", BuildConfig.VERSION_CODE.toString())!!.toLong(), version)
        if (version == BuildConfig.VERSION_CODE.toLong()) assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        assertEquals(AppPreferences("dark", "en", "9.9.9.9"), PreferencesStore(context).load())
        assertEquals(mapOf("2026-10" to 1234567L, "2026-11" to 7654321L), TrafficStore(context).load())
        if (scenario in setOf("tampered", "future", "missing-key")) {
            val code = mapOf("tampered" to "STORAGE_INVALID", "future" to "STORAGE_VERSION", "missing-key" to "STORAGE_KEY_UNAVAILABLE").getValue(scenario)
            assertEquals(code, runCatching { store.collection() }.exceptionOrNull()?.message)
        } else {
            assertEquals(before.getJSONArray("profiles").toString(), records().toString())
            assertEquals(before.getString("selected"), store.collection().selectedId)
            val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(bytes.contains("synthetic-upgrade-secret"))
        }
        if (scenario != "legacy") assertEquals(before.getString("ciphertext"), hash(file.readBytes()))
        else assertEquals(2.toByte(), file.readBytes()[0])
        val cm = context.getSystemService(ConnectivityManager::class.java)
        assertFalse("Update must not create a VPN", cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true })
        println("A7 upgrade verified: $scenario, version=$version, UID/Keystore/preferences/traffic intact")
    }
}
