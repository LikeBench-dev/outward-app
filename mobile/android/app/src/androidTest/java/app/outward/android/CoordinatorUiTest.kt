package app.outward.android

import android.content.Intent
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.vpn.VpnRuntime
import app.outward.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Synthetic backend fault only; no actual TUN/connected-network claim in this test. */
@RunWith(AndroidJUnit4::class)
class CoordinatorUiTest {
    @Test fun cleanupFailureRemainsStoppableFromTheActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val c = VpnRuntime.coordinator
        val profile = ProfileCollection().add("ss://aes-128-gcm:synthetic-ui-secret@127.0.0.1:8388", "Проверка очистки").selected!!
        val engine = object : SessionEngine {
            var fails = true
            override fun start(cancellation: SessionCancellation) {}
            override fun verify(cancellation: SessionCancellation) = true
            override fun close() { if (fails) { fails = false; error("synthetic cleanup fault") } }
        }
        fun await(predicate: () -> Boolean) {
            val deadline = android.os.SystemClock.elapsedRealtime() + 5000
            while (!predicate() && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            assertTrue("State/action did not arrive", predicate())
        }
        try {
            assertTrue(c.connect(profile, Any(), engine))
            await { c.snapshot().stage == SessionStage.CONNECTED }
            c.disconnect()
            await { c.snapshot().errorCode == "CLEANUP_FAILED" }
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.contentDescription?.toString() in listOf("Повторить отключение", "Retry disconnect")) return node
                for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
                return null
            }
            fun button() = find(instrumentation.uiAutomation.rootInActiveWindow)
            await { button() != null }
            instrumentation.waitForIdleSync()
            Thread.sleep(100)
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(context.cacheDir, "a3-cleanup.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            var node = button()!!
            while (!node.isClickable && node.parent != null) node = node.parent
            assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await { c.snapshot().stage == SessionStage.OFFLINE && !c.isBusy() }
            // A delayed click from an old recovery screen must not leave an
            // idle service holding a physical network request after stop.
            context.startService(Intent(context, app.outward.android.vpn.OutwardVpnService::class.java)
                .setAction(app.outward.android.vpn.OutwardVpnService.RECHECK))
            Thread.sleep(100)
            val manager = context.getSystemService(android.app.ActivityManager::class.java)
            await { manager.getRunningServices(100).none { it.service.className == app.outward.android.vpn.OutwardVpnService::class.java.name } }
            assertEquals(SessionStage.OFFLINE, c.snapshot().stage)
            assertFalse(c.isBusy())
        } finally { c.disconnect() }
    }
}
