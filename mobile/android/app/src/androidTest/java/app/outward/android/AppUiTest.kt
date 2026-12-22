package app.outward.android

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.AtomicFile
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.*
import app.outward.android.ui.*
import app.outward.android.vpn.*
import app.outward.core.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class AppUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var model: AppModel
    private lateinit var prefs: AppPreferences
    private var backup: ByteArray? = null
    private lateinit var profileFile: AtomicFile
    private var savedMetrics = SessionMetrics()
    private val source = "ss://aes-128-gcm:synthetic-ui-profile-secret@127.0.0.1:8388"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun waitModel() { compose.waitForIdle(); compose.waitUntil(10000) { !model.state.value.loading && !model.state.value.busy } }
    private fun hideKeyboard() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        compose.waitUntil(10000) {
            androidx.core.view.ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) != true
        }
        compose.waitForIdle()
    }
    @Before fun prepare() {
        if (InstrumentationRegistry.getArguments().getString("variant") == "-landscape") {
            InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            compose.waitUntil(10000) { compose.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
        }
        model = ViewModelProvider(compose.activity)[AppModel::class.java]
        waitModel()
        profileFile = AtomicFile(File(context.noBackupFilesDir, "profile.enc"))
        backup = if (profileFile.baseFile.exists()) profileFile.readFully() else null
        prefs = PreferencesStore(context).load()
        savedMetrics = VpnRuntime.metrics.value
        val store = ProfileStore(context)
        store.collection().profiles.forEach { store.delete(it.id) }
        PreferencesStore(context).save(AppPreferences(theme = "light", language = "ru"))
        model.refresh(); waitModel()
    }
    @After fun restore() {
        VpnRuntime.coordinator.disconnect()
        compose.waitUntil(10000) { !VpnRuntime.coordinator.isBusy() }
        model.closeEditor(); waitModel()
        backup?.let { bytes -> val stream = profileFile.startWrite(); stream.write(bytes); profileFile.finishWrite(stream) } ?: profileFile.delete()
        PreferencesStore(context).save(prefs)
        VpnRuntime.updateMetrics { savedMetrics }
    }
    private fun seed() {
        val store = ProfileStore(context)
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val pbk = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })
        store.add("[Interface]\nPrivateKey=$key\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=127.0.0.1:51820\nAllowedIPs=0.0.0.0/0", "Финляндия · 03", countryCode = "FI")
        store.add(source, "Германия · 02", countryCode = "DE")
        store.add("vless://00000000-0000-4000-8000-000000000001@127.0.0.1:443?pbk=$pbk", "Нидерланды · 01", select = true, countryCode = "NL")
        model.refresh(); waitModel()
    }
    private fun capture(name: String) {
        compose.waitForIdle(); Thread.sleep(200)
        val variant = InstrumentationRegistry.getArguments().getString("variant").orEmpty()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()!!
        if (variant == "-landscape") assertTrue("Landscape capture must be wider than tall", bitmap.width > bitmap.height)
        val directory = (if (BuildConfig.DEBUG) File(context.cacheDir, "a4-captures")
            else File(context.getExternalFilesDir(null), "ui-captures")).apply { mkdirs() }
        File(directory, "$name$variant.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    @Test fun backupProfilesDragScrollAndPersist() {
        seed()
        val store = ProfileStore(context)
        val places = listOf("Осло" to "NO", "Лондон" to "GB", "Рига" to "LV", "Париж" to "FR",
            "Варшава" to "PL", "Прага" to "CZ", "Стокгольм" to "SE", "Вена" to "AT")
        places.forEach { (name, country) -> store.add(source, name, countryCode = country) }
        model.refresh(); waitModel()
        val collection = store.collection()
        val ids = collection.profiles.filterNot { it.id == collection.selectedId }.map { it.id }
        compose.onNodeWithTag("tab-2").performClick()
        compose.onNodeWithTag("settings-failover").performScrollTo().performClick()
        compose.onNodeWithTag("backup-toggle").performClick()
        compose.onNodeWithTag("backup-save").assertIsNotEnabled()
        compose.onNodeWithTag("backup-list").performScrollToIndex(1)
        ids.take(2).forEach { compose.onNodeWithTag("backup-$it").performClick() }
        compose.onNodeWithTag("grip-${ids.first()}").performTouchInput {
            swipe(center, center + androidx.compose.ui.geometry.Offset(0f, height * 1.4f), durationMillis = 500)
        }
        compose.onNodeWithTag("backup-list").performScrollToIndex(0)
        capture("failover-order")
        compose.onNodeWithTag("backup-list").performScrollToIndex(ids.size)
        compose.onNodeWithTag("backup-${ids.last()}").performClick()
        compose.onNodeWithTag("backup-save").performClick()
        waitModel()
        val stored = store.collection()
        assertEquals(collection.selectedId, stored.selectedId)
        assertTrue(stored.failoverEnabled)
        assertEquals(listOf(ids[1], ids.first(), ids.last()), stored.backupIds)
        compose.runOnIdle { model.preferences(model.state.value.preferences.copy(theme = "dark", language = "en")) }
        waitModel()
        compose.onNodeWithTag("settings-failover").performScrollTo().performClick()
        capture("failover-dark")
        compose.onNodeWithTag("backup-list").performScrollToIndex(1)
        compose.onNodeWithTag("backup-${ids[1]}").assertIsOn()
        compose.onNodeWithTag("backup-list").performScrollToIndex(0)
        compose.onNodeWithTag("backup-toggle").performClick()
        compose.onNodeWithTag("backup-save").performClick()
        waitModel()
        assertFalse(store.collection().failoverEnabled)
        assertEquals(stored.backupIds, store.collection().backupIds)
    }

    @Test fun recoveryStatesStayReadableAndCanBeStopped() {
        val profile = ProfileStore(context).save(source, "Профиль для проверки восстановления")
        model.refresh(); waitModel()
        val owner = Any()
        var valid = true
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation) = valid
            override fun close() {}
        }
        assertTrue(VpnRuntime.coordinator.connect(profile, owner, engine, false))
        compose.onNodeWithTag("vpn-status").assertTextEquals("Ожидание сети")
        capture("network-waiting-before-tun-fixture")
        compose.onNodeWithTag("vpn-toggle").assertContentDescriptionEquals("Отменить").performClick()
        compose.waitUntil(5000) { VpnRuntime.state.value.stage == SessionStage.OFFLINE && !VpnRuntime.coordinator.isBusy() }
        assertTrue(VpnRuntime.coordinator.connect(profile, owner, engine, false))
        VpnRuntime.coordinator.networkChanged(owner, true)
        compose.waitUntil(5000) { VpnRuntime.state.value.stage == SessionStage.CONNECTED }
        VpnRuntime.coordinator.networkChanged(owner, false)
        compose.onNodeWithTag("vpn-status").assertTextEquals("Ожидание сети")
        capture("network-waiting-active-fixture")
        valid = false; VpnRuntime.coordinator.networkChanged(owner, true)
        compose.waitUntil(25000) { VpnRuntime.state.value.stage == SessionStage.RECOVERY_FAILED }
        compose.onNodeWithTag("vpn-recheck").performScrollTo().assertIsEnabled()
        capture("network-recovery-failed-light-fixture")
        model.preferences(model.state.value.preferences.copy(theme = "dark", language = "en")); waitModel()
        compose.onNodeWithTag("vpn-recheck").performScrollTo().assertTextEquals("Check again")
        capture("network-recovery-failed-dark-en-fixture")
        compose.onNodeWithTag("vpn-toggle").performScrollTo().performClick()
        compose.waitUntil(5000) { VpnRuntime.state.value.stage == SessionStage.OFFLINE }
    }
    @Test fun importValidateSaveSearchRenameDeleteAndDiscard() {
        compose.onNodeWithTag("vpn-toggle").performClick()
        compose.onNodeWithTag("editor-name").performTextInput("Мой профиль")
        compose.onNodeWithTag("editor-source").performTextInput("not a profile")
        compose.waitUntil(5000) { model.state.value.draft?.error != null }
        compose.onNodeWithTag("editor-save").assertIsNotEnabled()
        compose.onNodeWithTag("editor-source").performTextReplacement(source)
        compose.waitUntil(5000) { model.state.value.draft?.valid == true }
        compose.onNodeWithTag("editor-save").performClick()
        compose.waitUntil(10000) { model.state.value.draft == null && model.state.value.collection.profiles.size == 1 }
        assertEquals(SessionStage.OFFLINE, VpnRuntime.state.value.stage)
        compose.onNodeWithTag("profile-search").performTextInput("absent")
        compose.onNodeWithText("Ничего не найдено").assertExists()
        compose.onNodeWithTag("tab-2").performClick()
        compose.onNodeWithTag("tab-1").performClick()
        compose.onNodeWithTag("profile-search").assertTextContains("absent")
        compose.onNodeWithTag("profile-search").performTextClearance()
        val profile = model.state.value.collection.profiles.single()
        compose.onNodeWithTag("menu-${profile.id}").performClick()
        compose.onNodeWithText("Переименовать").performClick()
        compose.onNodeWithTag("rename-name").performTextReplacement("Новое имя")
        compose.onNodeWithText("Сохранить").performClick()
        compose.waitUntil(10000) { model.state.value.collection.profiles.single().name == "Новое имя" && !model.state.value.busy }
        compose.onNodeWithTag("profile-add").performClick()
        compose.onNodeWithTag("editor-name").performTextInput("Черновик")
        compose.onNodeWithTag("editor-back").performClick()
        compose.onNodeWithText("Отбросить").performClick()
        assertEquals(1, model.state.value.collection.profiles.size)
        compose.onNodeWithTag("menu-${profile.id}").performClick()
        compose.onAllNodesWithText("Удалить").onFirst().performClick()
        compose.onAllNodesWithText("Удалить").onLast().performClick()
        compose.waitUntil(10000) { model.state.value.collection.profiles.isEmpty() }
        assertNull(ProfileStore(context).load())
    }
    @Test fun invalidQrPreservesDraftAndSourceDoesNotSurviveInActivityBundle() {
        compose.onNodeWithTag("vpn-toggle").performClick()
        model.draftName("Keep name")
        model.importText(source)
        compose.waitUntil(5000) { model.state.value.draft?.valid == true }
        model.importText("https://untrusted.example/subscription")
        compose.waitUntil(5000) { model.state.value.draft?.error != null }
        assertEquals("Keep name", model.state.value.draft!!.name)
        assertEquals(source, model.state.value.draft!!.source)
        compose.activityRule.scenario.recreate()
        compose.waitUntil(5000) { model.state.value.draft != null }
        compose.onNodeWithTag("profile-editor").assertExists()
        assertEquals(source, model.state.value.draft!!.source)
        val bundle = android.os.Bundle()
        compose.activityRule.scenario.onActivity { activity ->
            val method = androidx.activity.ComponentActivity::class.java.getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java).apply { isAccessible = true }
            method.invoke(activity, bundle)
        }
        val parcel = android.os.Parcel.obtain()
        val bytes = try { parcel.writeBundle(bundle); parcel.marshall() } finally { parcel.recycle() }
        val secret = "synthetic-ui-profile-secret".toByteArray(Charsets.UTF_16LE)
        assertFalse((0..(bytes.size - secret.size)).any { start -> secret.indices.all { bytes[start + it] == secret[it] } })
    }
    @Test fun cameraCanBeCancelledWithoutSavingOrConnecting() {
        compose.onNodeWithTag("vpn-toggle").performClick()
        compose.onNodeWithTag("editor-name").performTextInput("Camera draft")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val monitor = instrumentation.addMonitor(QrCaptureActivity::class.java.name, null, false)
        try {
            compose.onNodeWithTag("import-qr").performClick()
            val camera = monitor.waitForActivityWithTimeout(10000)
            assertNotNull("Camera Activity did not open", camera)
            instrumentation.runOnMainSync { camera.finish() }
            compose.waitUntil(10000) { model.state.value.draft?.name == "Camera draft" && !model.state.value.busy }
            compose.onNodeWithTag("profile-editor").assertExists()
            assertTrue(model.state.value.collection.profiles.isEmpty())
            assertEquals(SessionStage.OFFLINE, VpnRuntime.state.value.stage)
        } finally { instrumentation.removeMonitor(monitor) }
    }
    @Test fun screensAndLivePreferencesKeepTheActiveSession() {
        seed()
        capture("phone-light-off")
        compose.onNodeWithTag("tab-1").performClick(); capture("phone-light-profiles")
        compose.onNodeWithTag("tab-2").performClick(); capture("phone-light-settings")
        compose.onNodeWithTag("settings-theme").performClick()
        compose.onNodeWithTag("option-dark").performClick(); waitModel()
        compose.onNodeWithTag("detail-back").performClick(); capture("phone-dark-settings")
        compose.onNodeWithTag("tab-1").performClick(); capture("phone-dark-profiles")
        compose.onNodeWithTag("tab-0").performClick(); capture("phone-dark-off")
        compose.onNodeWithTag("vpn-toggle").assertContentDescriptionEquals("Подключить").assertHasClickAction()
        compose.onAllNodesWithText("Подключить").assertCountEquals(0)
        val profile = ProfileStore(context).load()!!
        val engine = object : SessionEngine {
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation) = true
            override fun close() {}
        }
        assertTrue(VpnRuntime.coordinator.connect(profile, Any(), engine))
        compose.waitUntil(5000) { VpnRuntime.state.value.stage == SessionStage.CONNECTED }
        VpnRuntime.updateMetrics { SessionMetrics(SystemClock.elapsedRealtime() - 1_122_000L, 84, true, monthBytes = 2_576_980_377L) }
        capture("phone-dark-connected-fixture")
        compose.onNodeWithTag("vpn-toggle").assertContentDescriptionEquals("Отключить").assertHasClickAction()
        compose.onAllNodesWithText("Отключить").assertCountEquals(0)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        Thread.sleep(1500)
        assertEquals(SessionStage.CONNECTED, VpnRuntime.state.value.stage)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitModel()
        compose.onNodeWithTag("vpn-status").assertTextEquals("Подключено")
        compose.onNodeWithTag("tab-2").performClick(); compose.onNodeWithTag("settings-theme").performClick()
        compose.onNodeWithTag("option-light").performClick(); waitModel()
        compose.onNodeWithTag("detail-back").performClick(); compose.onNodeWithTag("tab-0").performClick()
        capture("phone-light-connected-fixture")
        compose.onNodeWithTag("tab-2").performClick(); compose.onNodeWithTag("settings-language").performClick()
        compose.onNodeWithTag("option-en").performClick(); waitModel()
        compose.onNodeWithText("Changes apply immediately without interrupting VPN.").assertExists()
        assertEquals(profile.id, VpnRuntime.state.value.profileId)
        assertEquals(SessionStage.CONNECTED, VpnRuntime.state.value.stage)
        compose.onNodeWithTag("detail-back").performClick(); capture("phone-settings-en")
        compose.onNodeWithTag("settings-dns").performClick()
        compose.onNodeWithTag("dns-input").performTextReplacement("bad DNS")
        hideKeyboard()
        compose.onNodeWithTag("dns-save").performScrollTo().performClick()
        compose.onNodeWithText("Enter up to four DNS IP addresses reachable through the tunnel.").assertExists()
        compose.onNodeWithTag("dns-input").performTextReplacement("9.9.9.9")
        hideKeyboard()
        compose.onNodeWithTag("dns-save").performScrollTo().performClick()
        compose.waitUntil(10000) { model.state.value.preferences.dns == "9.9.9.9" && !model.state.value.busy }
        assertEquals("9.9.9.9", PreferencesStore(context).load().dns)
        assertEquals(SessionStage.CONNECTED, VpnRuntime.state.value.stage)
        compose.onNodeWithTag("detail-back").performClick()
        VpnRuntime.coordinator.disconnect(); compose.waitUntil(5000) { !VpnRuntime.coordinator.isBusy() }
        compose.onNodeWithTag("tab-1").performClick(); compose.onNodeWithTag("profile-add").performClick()
        compose.onNodeWithTag("editor-name").performTextInput("A very long profile name to test wrapping and editing on a compact phone")
        compose.onNodeWithTag("editor-source").performTextInput("invalid")
        compose.waitUntil(5000) { model.state.value.draft?.error != null }
        hideKeyboard()
        compose.onNodeWithTag("editor-error").performScrollTo()
        capture("phone-import-error-en")
    }
}
