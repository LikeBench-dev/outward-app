package app.outward.android.widget

import android.content.Context
import android.util.AtomicFile
import app.outward.core.SessionSnapshot
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Nonsecret, one-use authorization for a launcher tap after ordinary process death.
 * Never restores VPN state or starts anything by itself. Kept outside backups. */
internal class WidgetCommandStore(context: Context, directory: File = context.noBackupFilesDir) {
    private val file = AtomicFile(File(directory, "widget-command.json"))
    companion object { private val lock = Any() }
    private fun read(): JSONObject? = runCatching {
        if (!file.baseFile.exists() || file.baseFile.length() > 4096) null else JSONObject(file.readFully().toString(Charsets.UTF_8))
    }.getOrNull()
    fun issue(state: SessionSnapshot): String = synchronized(lock) {
        val previous = read()
        if (previous?.optString("epoch") == state.epoch && previous.optLong("generation", -1) == state.generation) {
            previous.optString("ticket").takeIf { it.isNotBlank() }?.let { return@synchronized it }
        }
        val token = UUID.randomUUID().toString()
        val bytes = JSONObject().put("epoch", state.epoch).put("generation", state.generation).put("ticket", token).toString().toByteArray()
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) } catch (error: Exception) { file.failWrite(stream); throw error }
        token
    }
    fun consume(token: String?, epoch: String, generation: Long): Boolean = synchronized(lock) {
        val previous = read()
        if (token.isNullOrBlank() || previous?.optString("ticket") != token ||
            previous.optString("epoch") != epoch || previous.optLong("generation", -1) != generation) return@synchronized false
        file.delete()
        true
    }
    fun invalidate() = synchronized(lock) { file.delete() }
}
