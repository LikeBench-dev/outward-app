package app.outward.android

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.security.NetworkSecurityPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.libbox.Libbox
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BetaPackageTest {
    @Test fun nonDebuggablePackageHasPrivateComponentsAndNoBackup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS)
        assertEquals(BuildConfig.VERSION_CODE.toLong(), info.longVersionCode)
        assertEquals(BuildConfig.VERSION_NAME, info.versionName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted)
        assertEquals("1.13.14", Libbox.version())
        val service = info.services.orEmpty().single { it.name.endsWith("OutwardVpnService") }
        assertEquals("android.permission.BIND_VPN_SERVICE", service.permission)
        assertFalse(info.receivers.orEmpty().single { it.name.endsWith("PowerWidget") }.exported)
        assertFalse(info.activities.orEmpty().single { it.name.endsWith("QrCaptureActivity") }.exported)
        assertEquals(listOf("app.outward.android.MainActivity"), info.activities.orEmpty().filter { it.exported }.map { it.name })
        assertFalse(info.requestedPermissions.orEmpty().any { it in setOf("android.permission.QUERY_ALL_PACKAGES", "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.SCHEDULE_EXACT_ALARM") })
    }
}
