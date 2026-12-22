package app.outward.android.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import app.outward.core.*
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayOutputStream

object ProfileImporter {
    fun read(context: Context, uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                if (out.size() + size > 4 * 1024 * 1024) throw ProfileException(ProfileError.TOO_LARGE)
                out.write(buffer, 0, size)
            }
            out.toByteArray()
        } ?: error("FILE_UNAVAILABLE")
        val image = context.contentResolver.getType(uri)?.startsWith("image/") == true ||
            (bytes.size > 8 && ((bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) || (bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte())))
        return if (image) decodeImage(bytes) else ProfileImport.text(bytes.inputStream())
    }
    fun decodeImage(bytes: ByteArray): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 32_000_000L) { "INVALID_QR" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: error("INVALID_QR")
        try {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")) }
            return try { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }
            catch (_: Exception) { throw IllegalStateException("INVALID_QR") }
            finally { reader.reset() }
        } finally { bitmap.recycle() }
    }
}

/** Same-process handoff: QR secrets never enter an Activity result Intent. */
object QrResultBus {
    private val value = java.util.concurrent.atomic.AtomicReference<String?>(null)
    fun put(source: String) { value.set(source) }
    fun take(): String? = value.getAndSet(null)
}

class QrCaptureActivity : androidx.activity.ComponentActivity() {
    private lateinit var scanner: com.journeyapps.barcodescanner.DecoratedBarcodeView
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        scanner = com.journeyapps.barcodescanner.DecoratedBarcodeView(this)
        scanner.barcodeView.decoderFactory = com.journeyapps.barcodescanner.DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        val en = app.outward.android.data.PreferencesStore(this).load().language == "en"
        scanner.setStatusText(if (en) "Scan a profile QR code · Back to cancel" else "Наведите камеру на QR профиля · Назад для отмены")
        scanner.decodeSingle(object : com.journeyapps.barcodescanner.BarcodeCallback {
            override fun barcodeResult(result: com.journeyapps.barcodescanner.BarcodeResult?) {
                if (lifecycle.currentState != androidx.lifecycle.Lifecycle.State.RESUMED || isFinishing || isDestroyed) return
                result?.text?.let { QrResultBus.put(it); setResult(RESULT_OK); finish() }
            }
            override fun possibleResultPoints(points: MutableList<ResultPoint>?) {}
        })
        scanner.barcodeView.addStateListener(object : com.journeyapps.barcodescanner.CameraPreview.StateListener {
            override fun previewSized() {}
            override fun previewStarted() {}
            override fun previewStopped() {}
            override fun cameraClosed() {}
            override fun cameraError(error: Exception?) { runOnUiThread { setResult(RESULT_FIRST_USER); finish() } }
        })
        setContentView(scanner)
    }
    override fun onResume() { super.onResume(); if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) scanner.resume() else finish() }
    override fun onPause() { scanner.pause(); super.onPause() }
}
