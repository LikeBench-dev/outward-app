package app.outward.core

enum class ProfileProtocol(val label: String) {
    VLESS("VLESS · Reality"), SHADOWSOCKS("Shadowsocks"), WIREGUARD("WireGuard")
}

/** Secrets deliberately have no generated toString, including in nested values. */
sealed class ServerProfile(val protocol: ProfileProtocol, val server: String, val port: Int, val remark: String) {
    final override fun toString(): String = "ServerProfile(protocol=${protocol.name}, credentials=redacted)"
}

class VlessProfile(
    server: String, port: Int, remark: String,
    val uuid: String, val publicKey: String, val shortId: String,
    val serverName: String, val fingerprint: String, val flow: String,
    val alpn: List<String> = emptyList(),
) : ServerProfile(ProfileProtocol.VLESS, server, port, remark)

class ShadowsocksProfile(
    server: String, port: Int, remark: String,
    val method: String, val password: String,
) : ServerProfile(ProfileProtocol.SHADOWSOCKS, server, port, remark)

class WireGuardProfile(
    server: String, port: Int,
    val privateKey: String, val publicKey: String, val preSharedKey: String?,
    val addresses: List<String>, val allowedIps: List<String>, val dns: List<String>,
    val mtu: Int?, val keepalive: Int?,
    val listenPort: Int? = null,
) : ServerProfile(ProfileProtocol.WIREGUARD, server, port, "WireGuard") {
    val routableIps: List<String> get() = allowedIps.filter { route -> addresses.any { (':' in it) == (':' in route) } }
}

enum class ProfileError {
    TOO_LARGE, UNSUPPORTED_FORMAT, INVALID_ENCODING, INVALID_ENDPOINT, INVALID_UUID,
    MISSING_REALITY_KEY, INVALID_KEY, UNSUPPORTED_TRANSPORT, UNSUPPORTED_SECURITY,
    UNSUPPORTED_FLOW, UNSUPPORTED_CIPHER, UNSUPPORTED_PLUGIN, INVALID_CONFIG,
    MULTIPLE_PEERS, NOT_FULL_TUNNEL, INVALID_ADDRESS, INVALID_NUMBER, UNSUPPORTED_FIELD,
}

/** An exception never retains source text or a nested parser exception with credentials. */
class ProfileException(val code: ProfileError) : IllegalArgumentException(code.name)
