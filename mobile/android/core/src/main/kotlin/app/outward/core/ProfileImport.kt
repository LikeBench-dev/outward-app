package app.outward.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

object ProfileImport {
    fun text(input: InputStream): String {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, ProfileParser.MAX_SOURCE_BYTES + 1 - output.size()))
            if (count < 0) break
            if (count == 0) continue
            output.write(buffer, 0, count)
            if (output.size() > ProfileParser.MAX_SOURCE_BYTES) throw ProfileException(ProfileError.TOO_LARGE)
        }
        val bytes = output.toByteArray()
        if (bytes.size > ProfileParser.MAX_SOURCE_BYTES) throw ProfileException(ProfileError.TOO_LARGE)
        return try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: Exception) { throw ProfileException(ProfileError.INVALID_ENCODING) }
    }
}
