package app.outward.android.data

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject

class TrafficStore(context: Context) {
    private val file = AtomicFile(java.io.File(context.noBackupFilesDir, "traffic-v1.json"))
    fun load(): Map<String, Long> {
        if (!file.baseFile.exists()) return emptyMap()
        check(file.baseFile.length() < 8192)
        val json = JSONObject(file.readFully().toString(Charsets.UTF_8))
        return json.keys().asSequence().filter { Regex("[0-9]{4}-[0-9]{2}").matches(it) }.associateWith { json.getLong(it).coerceAtLeast(0) }
    }
    fun save(months: Map<String, Long>) {
        val data = JSONObject(months).toString().toByteArray()
        val stream = file.startWrite()
        try { stream.write(data); file.finishWrite(stream) } catch (error: Exception) { file.failWrite(stream); throw error }
    }
}
