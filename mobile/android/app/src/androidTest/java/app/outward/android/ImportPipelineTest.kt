package app.outward.android

import android.graphics.Bitmap
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.outward.android.ui.ProfileImporter
import app.outward.core.*
import com.google.zxing.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class ImportPipelineTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun actualQrImagesDecodeAllSupportedProtocolsWithoutNetwork() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val sources = listOf("ss://aes-128-gcm:synthetic-qr-secret@127.0.0.1:8388", "vless://00000000-0000-4000-8000-000000000001@127.0.0.1:443?pbk=${Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { 2 })}",
            "[Interface]\nPrivateKey=$key\nAddress=10.0.0.2/32\n[Peer]\nPublicKey=$key\nEndpoint=127.0.0.1:51820\nAllowedIPs=0.0.0.0/0")
        for ((index, source) in sources.withIndex()) {
            val matrix = MultiFormatWriter().encode(source, BarcodeFormat.QR_CODE, 640, 640, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
            val bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
            for (y in 0 until 640) for (x in 0 until 640) bitmap.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            val file = File(context.cacheDir, "qr-test-$index.png")
            try {
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                val decoded = ProfileImporter.read(context, Uri.fromFile(file))
                assertEquals(source, decoded)
                assertEquals(ProfileParser.parse(source).protocol, ProfileParser.parse(decoded).protocol)
            } finally { bitmap.recycle(); file.delete() }
        }
    }
    @Test fun textFileBomAndInvalidImageAreHandledWithoutEchoingSecrets() {
        val file = File(context.cacheDir, "import-test.conf")
        try {
            val source = "ss://aes-128-gcm:synthetic-file-secret@127.0.0.1:8388"
            file.writeText("\uFEFF$source")
            assertIsProfile(ProfileImporter.read(context, Uri.fromFile(file)))
            try { ProfileImporter.decodeImage("bad image synthetic-file-secret".toByteArray()); fail("Bad image accepted") }
            catch (error: IllegalStateException) { assertFalse(error.toString().contains("synthetic-file-secret")) }
        } finally { file.delete() }
    }
    private fun assertIsProfile(source: String) { assertEquals(ProfileProtocol.SHADOWSOCKS, ProfileParser.parse(source).protocol) }
}
