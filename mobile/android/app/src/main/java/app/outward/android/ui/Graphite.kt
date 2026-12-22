package app.outward.android.ui

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.SVG

class Words(val en: Boolean) { fun t(ru: String, en: String) = if (this.en) en else ru }
val LocalWords = staticCompositionLocalOf { Words(false) }
val LocalConnected = staticCompositionLocalOf { Color(0xFF167749) }

@Composable fun GraphiteTheme(theme: String, language: String, content: @Composable () -> Unit) {
    val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val bg = if (dark) Color(0xFF101010) else Color(0xFFF5F5F4)
    val panel = if (dark) Color(0xFF1D1D1D) else Color.White
    val text = if (dark) Color(0xFFECECEC) else Color(0xFF202020)
    val muted = if (dark) Color(0xFFA8A8A8) else Color(0xFF62625E)
    val colors = if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = colors.copy(primary = text, onPrimary = bg, primaryContainer = panel, onPrimaryContainer = text,
        secondary = text, onSecondary = bg, secondaryContainer = panel, onSecondaryContainer = text,
        background = bg, onBackground = text, surface = panel, onSurface = text, onSurfaceVariant = muted,
        surfaceVariant = panel, surfaceContainer = panel, surfaceContainerLow = panel, surfaceContainerHigh = panel,
        outline = if (dark) Color(0xFF707070) else Color(0xFF85857F), outlineVariant = if (dark) Color(0xFF363636) else Color(0xFFDEDEDB),
        error = if (dark) Color(0xFFFF8F8F) else Color(0xFFB3261E)),
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(16.dp))) {
        CompositionLocalProvider(LocalWords provides Words(language == "en"), LocalConnected provides if (dark) Color(0xFF58D59B) else Color(0xFF167749)) { content() }
    }
}

@Composable fun CountryFlag(code: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val svg = remember(code) { code?.let { runCatching { SVG.getFromAsset(context.assets, "${it.lowercase(java.util.Locale.ROOT)}.svg") }.getOrNull() } }
    if (svg == null) Icon(Icons.Outlined.Public, null, modifier.size(30.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    else Canvas(modifier.size(32.dp, 24.dp).clip(RoundedCornerShape(3.dp))) {
        svg.renderToCanvas(drawContext.canvas.nativeCanvas, RectF(0f, 0f, size.width, size.height))
    }
}

fun errorText(code: String?, w: Words): String = when (code) {
    "INVALID_UUID", "INVALID_KEY", "MISSING_REALITY_KEY" -> w.t("Проверьте ключи и идентификатор профиля.", "Check the profile keys and ID.")
    "INVALID_ENDPOINT", "INVALID_NUMBER", "INVALID_ADDRESS" -> w.t("Проверьте адреса, порт и маршруты профиля.", "Check the addresses, port and profile routes.")
    "NOT_FULL_TUNNEL" -> w.t("Нужен профиль WireGuard с полным туннелем.", "A full-tunnel WireGuard profile is required.")
    "MULTIPLE_PEERS" -> w.t("Пока поддерживается один peer WireGuard.", "Only one WireGuard peer is supported.")
    "UNSUPPORTED_TRANSPORT", "UNSUPPORTED_SECURITY", "UNSUPPORTED_FLOW", "UNSUPPORTED_CIPHER", "UNSUPPORTED_PLUGIN", "UNSUPPORTED_FIELD" -> w.t("Этот вариант профиля пока не поддерживается.", "This profile variant is not supported yet.")
    "TOO_LARGE", "STORAGE_TOO_LARGE", "PROFILE_LIMIT" -> w.t("Превышен допустимый размер или число профилей.", "The size or profile limit has been reached.")
    "INVALID_ENCODING" -> w.t("Файл должен содержать текст UTF-8.", "The file must contain UTF-8 text.")
    "INVALID_QR" -> w.t("Не удалось прочитать QR. Выберите другую картинку или вставьте текст.", "Could not read the QR code. Choose another image or paste the text.")
    "CAMERA_DENIED" -> w.t("Разрешите камеру в настройках или используйте вставку/файл.", "Allow camera access in Settings, or use Paste / File.")
    "CAMERA_UNAVAILABLE" -> w.t("Камера недоступна. Используйте вставку или выберите файл с QR.", "Camera unavailable. Paste the profile or choose a QR image file.")
    "PROFILE_CHANGED", "PROFILE_NOT_FOUND" -> w.t("Профиль уже изменён или удалён. Откройте его заново.", "The profile was changed or deleted. Open it again.")
    "STORAGE_VERSION", "STORAGE_INVALID", "STORAGE_KEY_UNAVAILABLE" -> w.t("Не удалось открыть хранилище. Данные не изменены.", "Could not open storage. Your data has not been changed.")
    "INVALID_DNS", "DNS_OUTSIDE_TUNNEL" -> w.t("Укажите до четырёх IP-адресов DNS, доступных внутри туннеля.", "Enter up to four DNS IP addresses reachable through the tunnel.")
    "UNSUPPORTED_FORMAT", "INVALID_CONFIG" -> w.t("Нужна ссылка VLESS, Shadowsocks или конфигурация WireGuard.", "Use a VLESS or Shadowsocks link, or a WireGuard configuration.")
    else -> w.t("Не удалось выполнить действие. Попробуйте ещё раз.", "Could not complete the action. Try again.")
}
