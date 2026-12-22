package app.outward.core

import kotlin.test.*

class SafeDiagnosticsTest {
    @Test fun urlsJsonIniAndUuidCannotLeakCredentials() {
        val message = "ss://encoded-private-profile@server:123 \"password\":\"secret\\\"value\"\nPrivateKey = private-key\n00000000-0000-4000-8000-000000000001"
        val safe = SafeDiagnostics.sanitize(message)
        listOf("encoded-private-profile", "secret", "private-key", "00000000").forEach { assertFalse(safe.contains(it), safe) }
    }

    @Test fun knownSecretsAreRemovedBeforeBoundedOutput() {
        val safe = SafeDiagnostics.sanitize("native said token=secret-value " + "x".repeat(5000), listOf("secret-value"))
        assertFalse(safe.contains("secret-value"))
        assertTrue(safe.length <= 2048)
        assertTrue(safe.startsWith("native said token=***"))
    }
}
