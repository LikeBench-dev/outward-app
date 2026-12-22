package app.outward.android

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.data.*
import app.outward.android.widget.PowerWidget
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.util.Base64

/** Host-side acceptance seeds synthetic data, exits instrumentation, then taps
 * the actual launcher widget. No debug receiver/provider is shipped in the app. */
@RunWith(AndroidJUnit4::class)
class WidgetLauncherFixtureTest {
    @Test fun prepareLauncher() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val store = ProfileStore(context)
        store.collection().profiles.forEach { store.delete(it.id) }
        PreferencesStore(context).save(AppPreferences(theme = arguments.getString("theme") ?: "system", language = "ru"))
        if (arguments.getString("mode") != "empty") {
            val source = Base64.getDecoder().decode(arguments.getString("sourceBase64")!!).toString(Charsets.UTF_8)
            store.add(source, "Нидерланды · 01", select = true, countryCode = "NL")
        }
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, PowerWidget::class.java))
        val views = PowerWidget.createViews(context)
        ids.forEach { manager.updateAppWidget(it, views) }
        assertFalse("Fixture must not start VPN", app.outward.android.vpn.VpnRuntime.coordinator.isBusy())
    }
}
