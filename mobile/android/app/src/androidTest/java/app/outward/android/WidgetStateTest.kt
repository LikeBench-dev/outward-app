package app.outward.android

import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.*
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.*
import app.outward.android.widget.*
import app.outward.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WidgetStateTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    @Test fun coldTicketIsBoundOneUseAndContainsNoProfile() {
        val directory = File(context.cacheDir, "widget-ticket-test").apply { mkdirs() }
        val file = File(directory, "widget-command.json")
        try {
            val store = WidgetCommandStore(context, directory)
            val before = SessionSnapshot(7, epoch = "old-process")
            val ticket = store.issue(before)
            assertEquals(ticket, WidgetCommandStore(context, directory).issue(before))
            assertFalse(store.consume("wrong", before.epoch, before.generation))
            assertTrue(WidgetCommandStore(context, directory).consume(ticket, before.epoch, before.generation))
            assertFalse(store.consume(ticket, before.epoch, before.generation))
            val next = store.issue(before.copy(generation = 8))
            assertFalse(store.consume(ticket, before.epoch, before.generation))
            assertEquals(setOf("epoch", "generation", "ticket"), org.json.JSONObject(file.readText()).keys().asSequence().toSet())
            store.invalidate()
            assertFalse(store.consume(next, before.epoch, 8))
        } finally { file.delete(); directory.delete() }
    }
    @Test fun statesAndReapplyStayAccessibleInBothThemes() {
        val preferences = PreferencesStore(context)
        val original = preferences.load()
        val source = "ss://aes-128-gcm:synthetic-widget-secret@127.0.0.1:8388"
        val file = android.util.AtomicFile(File(context.noBackupFilesDir, "profile.enc"))
        val backup = file.baseFile.takeIf { it.exists() }?.let { file.readFully() }
        val store = ProfileStore(context)
        try {
            store.collection().profiles.forEach { store.delete(it.id) }
            store.add(source, "Профиль с длинным именем", select = true)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                for (theme in listOf("light", "dark")) {
                    preferences.save(original.copy(theme = theme, language = "ru"))
                    scenario.onActivity { activity ->
                        val dark = theme == "dark"
                        val root = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(40, 100, 40, 50)
                            setBackgroundColor(android.graphics.Color.parseColor(if (dark) "#101010" else "#F5F5F4"))
                        }
                        val states = listOf("Off" to SessionSnapshot(epoch = "fixture"),
                            "Connecting" to SessionSnapshot(1, SessionStage.CONNECTING, epoch = "fixture"),
                            "Checking" to SessionSnapshot(1, SessionStage.VERIFYING, epoch = "fixture"),
                            "Connected (synthetic)" to SessionSnapshot(1, SessionStage.CONNECTED, epoch = "fixture"),
                            "Unverified" to SessionSnapshot(1, SessionStage.CONNECTED, epoch = "fixture", healthUnverified = true),
                            "Recovery failed" to SessionSnapshot(1, SessionStage.RECOVERY_FAILED, epoch = "fixture", healthUnverified = true),
                            "Stopping" to SessionSnapshot(2, SessionStage.STOPPING, epoch = "fixture"),
                            "Error" to SessionSnapshot(2, SessionStage.ERROR, errorCode = "CONNECTION_FAILED", epoch = "fixture"),
                            "Cleanup error" to SessionSnapshot(2, SessionStage.ERROR, errorCode = "CLEANUP_FAILED", epoch = "fixture"))
                        for ((label, state) in states) {
                            val row = LinearLayout(activity).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
                            val view = PowerWidget.createViews(context, state.copy(profileName = "Профиль с длинным именем")).apply(activity, row)
                            val size = (64 * activity.resources.displayMetrics.density).toInt()
                            row.addView(view, LinearLayout.LayoutParams(size, size).apply { bottomMargin = 12 })
                            row.addView(TextView(activity).apply { text = label; textSize = 16f; setPadding(24, 0, 0, 0); setTextColor(if (dark) -1 else 0xff202020.toInt()) })
                            root.addView(row)
                            val button = view.findViewById<ImageButton>(R.id.widget_root)
                            if (state.stage !in setOf(SessionStage.OFFLINE, SessionStage.ERROR) || state.errorCode == "CLEANUP_FAILED")
                                assertFalse("Active presentation retained a cold-start ticket", File(context.noBackupFilesDir, "widget-command.json").exists())
                            assertTrue(button.contentDescription.startsWith("Outward,"))
                            if (state.healthUnverified) {
                                assertFalse(button.contentDescription.contains("Подключено"))
                                assertTrue(button.contentDescription.contains("Отключить"))
                                assertNotNull(button.colorFilter)
                            }
                            if (state.stage == SessionStage.STOPPING) { assertFalse(button.isEnabled); assertFalse(button.hasOnClickListeners()) }
                            if (state.stage == SessionStage.CONNECTED) {
                                PowerWidget.createViews(context, state.copy(stage = SessionStage.STOPPING)).reapply(activity, view)
                                assertFalse("Old click listener survived RemoteViews.reapply", button.hasOnClickListeners())
                                PowerWidget.createViews(context, state).reapply(activity, view)
                            }
                        }
                        activity.setContentView(root)
                    }
                    instrumentation.waitForIdleSync(); SystemClock.sleep(200)
                    val directory = File(context.cacheDir, "a5-captures").apply { mkdirs() }
                    instrumentation.uiAutomation.takeScreenshot()!!.let { bitmap ->
                        File(directory, "widget-states-$theme-fixture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
                    }
                }
            }
        } finally {
            if (backup != null) { val output = file.startWrite(); output.write(backup); file.finishWrite(output) } else file.delete()
            preferences.save(original)
            PowerWidget.updateAll(context)
        }
    }
}
