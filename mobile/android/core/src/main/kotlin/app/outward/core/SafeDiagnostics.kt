package app.outward.core

object SafeDiagnostics {
    fun sanitize(message: String, secrets: Iterable<String> = emptyList()): String {
        var safe = message
        secrets.filter { it.isNotEmpty() }.sortedByDescending { it.length }.forEach { safe = safe.replace(it, "***") }
        safe = Regex("(?i)(?:ss|vless)(?:\\\\)?://[^\\s\"<>]+").replace(safe, "[профиль скрыт]")
        safe = Regex("(?i)(\"(?:password|private_key|pre_shared_key|uuid)\"\\s*:\\s*\")(?:\\\\.|[^\"\\\\])*(\")").replace(safe, "$1***$2")
        safe = Regex("(?im)((?:PrivateKey|PresharedKey|Password)\\s*=\\s*)\\S+").replace(safe, "$1***")
        safe = Regex("(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b").replace(safe, "***")
        return safe.take(2048)
    }
}
