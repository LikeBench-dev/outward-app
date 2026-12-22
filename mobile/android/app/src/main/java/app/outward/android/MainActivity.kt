package app.outward.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.outward.android.ui.*
import app.outward.android.vpn.OutwardVpnService
import app.outward.android.vpn.VpnRuntime
import app.outward.android.widget.PowerWidget

class MainActivity : ComponentActivity() {
    private var resumedOnce = false
    private var widgetSetupRequested by mutableStateOf(false)
    private fun acceptWidgetIntent() {
        if (intent.action == PowerWidget.SETUP) { widgetSetupRequested = true; intent.action = null }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); acceptWidgetIntent() }
    private val model by viewModels<AppModel>()
    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == RESULT_OK) startVpn() }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val scan = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = QrResultBus.take()
        if (model.state.value.draft != null && result.resultCode == RESULT_OK) {
            if (source != null) model.importText(source) else model.importError("INVALID_QR")
        }
        if (model.state.value.draft != null && result.resultCode == RESULT_FIRST_USER) model.importError("CAMERA_UNAVAILABLE")
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) scanQr() else model.importError("CAMERA_DENIED")
    }
    private val document = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && model.state.value.draft != null) model.importFile(uri)
    }
    private fun startVpn() {
        val permission = VpnService.prepare(this)
        if (permission != null) { vpnPermission.launch(permission); return }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        startForegroundService(Intent(this, OutwardVpnService::class.java).setAction(OutwardVpnService.START))
    }
    private fun scanQr() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { cameraPermission.launch(Manifest.permission.CAMERA); return }
        QrResultBus.take()
        scan.launch(Intent(this, QrCaptureActivity::class.java))
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        acceptWidgetIntent()
        enableEdgeToEdge()
        VpnRuntime.attach(this)
        PowerWidget.updateAll(this)
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            val dark = when (state.preferences.theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            SideEffect { WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
            GraphiteTheme(state.preferences.theme, state.preferences.language) {
                Surface(Modifier.fillMaxSize()) {
                    OutwardApp(model, onConnect = ::startVpn,
                        onStop = { startService(Intent(this, OutwardVpnService::class.java).setAction(OutwardVpnService.STOP)) },
                        onQr = ::scanQr, onFile = { document.launch(arrayOf("text/*", "application/octet-stream", "image/*")) },
                        onAppSettings = { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) },
                        widgetSetupRequested = widgetSetupRequested, onWidgetSetupHandled = { widgetSetupRequested = false })
                }
            }
        }
    }
    override fun onResume() { super.onResume(); if (resumedOnce) model.refresh() else resumedOnce = true }
}
