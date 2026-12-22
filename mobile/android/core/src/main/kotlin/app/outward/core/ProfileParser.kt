package app.outward.core

import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64

object ProfileParser {
    const val MAX_SOURCE_BYTES = 64 * 1024
    const val MAX_WIREGUARD_BYTES = 24 * 1024
    private val uuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val supportedCiphers = setOf("aes-128-gcm", "aes-256-gcm", "chacha20-ietf-poly1305")

    fun parse(source: String): ServerProfile {
        if (source.length > MAX_SOURCE_BYTES || source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) fail(ProfileError.TOO_LARGE)
        val raw = source.trimStart('\uFEFF').trim()
        return try {
            when {
                raw.startsWith("vless://", true) || raw.startsWith("vless\\://", true) -> vless(raw)
                raw.startsWith("ss://", true) -> shadowsocks(raw)
                raw.startsWith("[Interface]", true) || raw.lineSequence().any { it.substringBefore('#').substringBefore(';').trim().equals("[Interface]", true) } -> {
                    if (source.toByteArray(Charsets.UTF_8).size > MAX_WIREGUARD_BYTES) fail(ProfileError.TOO_LARGE)
                    wireguard(raw)
                }
                else -> fail(ProfileError.UNSUPPORTED_FORMAT)
            }
        } catch (error: ProfileException) {
            throw error
        } catch (_: Exception) {
            // URI, Base64 and numeric exceptions can contain the original source.
            fail(ProfileError.INVALID_CONFIG)
        }
    }

    private fun vless(source: String): VlessProfile {
        var raw = source.replaceFirst(Regex("(?i)^vless\\\\://"), "vless://")
        val authorityStart = raw.indexOf("://") + 3
        val tail = raw.substring(authorityStart)
        // Legacy desktop links can omit @ immediately after a complete UUID.
        if (!tail.substringBefore('?').substringBefore('#').contains('@') && tail.length > 36 && uuidPattern.matches(tail.take(36))) {
            raw = raw.take(authorityStart + 36) + "@" + raw.substring(authorityStart + 36)
        }
        val uri = URI(raw)
        // URI.userInfo becomes null for an invalid port; parse the authority explicitly
        // so a port error is not mislabeled as an invalid UUID.
        val authority = uri.rawAuthority ?: fail(ProfileError.INVALID_ENDPOINT)
        val uuid = decode(authority.substringBeforeLast('@', ""))
        if (!uuidPattern.matches(uuid)) fail(ProfileError.INVALID_UUID)
        val (host, port) = endpoint(authority.substringAfterLast('@'))
        val query = query(uri.rawQuery.orEmpty())
        val supported = setOf("type", "network", "security", "encryption", "pbk", "public_key", "sid", "short_id", "sni", "server_name", "fp", "fingerprint", "flow", "alpn", "spx", "headertype")
        if (query.keys.any { it !in supported }) fail(ProfileError.UNSUPPORTED_FIELD)
        if (query["headertype"].orEmpty() !in setOf("", "none")) fail(ProfileError.UNSUPPORTED_TRANSPORT)
        for (aliases in listOf(listOf("type", "network"), listOf("pbk", "public_key"), listOf("sid", "short_id"), listOf("sni", "server_name"), listOf("fp", "fingerprint"))) {
            if (aliases.mapNotNull { query[it] }.distinct().size > 1) fail(ProfileError.INVALID_CONFIG)
        }
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") fail(ProfileError.UNSUPPORTED_TRANSPORT)
        val transport = query["type"] ?: query["network"] ?: "tcp"
        if (transport != "tcp") fail(ProfileError.UNSUPPORTED_TRANSPORT)
        if ((query["security"] ?: "reality") != "reality" || (query["encryption"] ?: "none") != "none") fail(ProfileError.UNSUPPORTED_SECURITY)
        val publicKey = validateKey(query["pbk"] ?: query["public_key"] ?: fail(ProfileError.MISSING_REALITY_KEY), urlSafe = true)
        val shortId = query["sid"] ?: query["short_id"] ?: ""
        if (!Regex("(?:[0-9a-fA-F]{2}){0,8}").matches(shortId)) fail(ProfileError.INVALID_KEY)
        val flow = query["flow"].orEmpty()
        if (flow !in setOf("", "xtls-rprx-vision")) fail(ProfileError.UNSUPPORTED_FLOW)
        val sni = query["sni"] ?: query["server_name"] ?: host
        validateHost(sni)
        val fingerprint = query["fp"] ?: query["fingerprint"] ?: "chrome"
        if (fingerprint !in setOf("chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized")) fail(ProfileError.INVALID_CONFIG)
        val alpn = query["alpn"]?.split(',').orEmpty()
        if (alpn.any { it.isEmpty() || it.length > 255 || it.any { c -> c.code !in 33..126 } }) fail(ProfileError.INVALID_CONFIG)
        return VlessProfile(host, port, decode(uri.rawFragment.orEmpty()), uuid, publicKey, shortId, sni, fingerprint, flow, alpn)
    }

    private fun shadowsocks(raw: String): ShadowsocksProfile {
        val body = raw.substring(5)
        val fragment = body.substringAfter('#', "")
        val payload = body.substringBefore('#').substringBefore('?').removeSuffix("/")
        val params = query(body.substringBefore('#').substringAfter('?', ""))
        if (params["plugin"].orEmpty().isNotEmpty() || params["plugin_opts"].orEmpty().isNotEmpty()) fail(ProfileError.UNSUPPORTED_PLUGIN)
        if (params["network"].orEmpty().isNotEmpty()) fail(ProfileError.UNSUPPORTED_TRANSPORT)
        if (params.keys.any { it !in setOf("plugin", "plugin_opts", "network") }) fail(ProfileError.UNSUPPORTED_FIELD)
        val plain = if (payload.contains('@')) payload else decodeBase64Text(payload)
        val authority = plain.substringAfterLast('@', "")
        val userInfo = plain.substringBeforeLast('@', "")
        if (authority.isEmpty() || userInfo.isEmpty()) fail(ProfileError.INVALID_ENDPOINT)
        val credentials = if (userInfo.contains(':')) decode(userInfo) else decodeBase64Text(decode(userInfo))
        val method = credentials.substringBefore(':')
        val password = credentials.substringAfter(':', "")
        if (method !in supportedCiphers) fail(ProfileError.UNSUPPORTED_CIPHER)
        if (password.isEmpty()) fail(ProfileError.INVALID_CONFIG)
        val (host, port) = endpoint(authority)
        return ShadowsocksProfile(host, port, decode(fragment), method, password)
    }

    private fun wireguard(raw: String): WireGuardProfile {
        val sections = linkedMapOf<String, MutableMap<String, String>>()
        var current: MutableMap<String, String>? = null
        for (sourceLine in raw.lineSequence()) {
            val line = sourceLine.substringBefore('#').substringBefore(';').trim()
            if (line.isEmpty()) continue
            if (line.startsWith('[')) {
                val name = line.lowercase()
                if (name !in setOf("[interface]", "[peer]")) fail(ProfileError.INVALID_CONFIG)
                if ((name == "[peer]" && "[interface]" !in sections) || (name == "[interface]" && sections.isNotEmpty())) fail(ProfileError.INVALID_CONFIG)
                if (sections.containsKey(name)) fail(if (name == "[peer]") ProfileError.MULTIPLE_PEERS else ProfileError.INVALID_CONFIG)
                current = linkedMapOf()
                sections[name] = current
            } else {
                if (!line.contains('=')) fail(ProfileError.INVALID_CONFIG)
                val key = line.substringBefore('=').trim().lowercase()
                val value = line.substringAfter('=').trim()
                val target = current ?: fail(ProfileError.INVALID_CONFIG)
                val permitted = if (target === sections["[interface]"]) setOf("privatekey", "address", "dns", "mtu", "listenport")
                    else setOf("publickey", "presharedkey", "endpoint", "allowedips", "persistentkeepalive")
                if (key !in permitted) fail(ProfileError.UNSUPPORTED_FIELD)
                if (value.isEmpty()) fail(ProfileError.INVALID_CONFIG)
                if (key in target) {
                    if (key !in setOf("address", "dns", "allowedips")) fail(ProfileError.INVALID_CONFIG)
                    target[key] = target.getValue(key) + "," + value
                } else target[key] = value
            }
        }
        val local = sections["[interface]"] ?: fail(ProfileError.INVALID_CONFIG)
        val peer = sections["[peer]"] ?: fail(ProfileError.INVALID_CONFIG)
        val privateKey = local["privatekey"] ?: fail(ProfileError.INVALID_KEY)
        val publicKey = peer["publickey"] ?: fail(ProfileError.INVALID_KEY)
        validateKey(privateKey)
        validateKey(publicKey)
        val psk = peer["presharedkey"]?.also { validateKey(it) }
        val addresses = csv(local["address"].orEmpty()).map { IpNetwork.parse(it) }
        val routes = csv(peer["allowedips"].orEmpty()).map { IpNetwork.parse(it) }
        val families = addresses.map { it.version }.toSet()
        val routable = routes.filter { it.version in families }
        if (routable.isEmpty()) fail(ProfileError.INVALID_ADDRESS)
        val dns = local["dns"]?.let { csv(it) }.orEmpty()
        dns.forEach { value -> if (routable.none { it.contains(IpNetwork.literal(value)) }) fail(ProfileError.INVALID_ADDRESS) }
        // Full families only: never silently widen a private IPv6/IPv4 route.
        if (routable.map { it.version }.distinct().any { !IpNetwork.coversFamily(routable, it) }) fail(ProfileError.NOT_FULL_TUNNEL)
        val mtu = local["mtu"]?.let { number(it, 1280..9000) }
        val keepalive = peer["persistentkeepalive"]?.let { number(it, 0..65535) }
        val listenPort = local["listenport"]?.let { number(it, 0..65535) }
        val (host, port) = try { endpoint(peer["endpoint"].orEmpty()) } catch (_: ProfileException) { fail(ProfileError.INVALID_ENDPOINT) }
        return WireGuardProfile(host, port, privateKey, publicKey, psk, addresses.map { it.cidr(true) }, routes.map { it.cidr() }.distinct(), dns, mtu, keepalive, listenPort)
    }

    internal fun endpoint(authority: String): Pair<String, Int> {
        val host: String
        val portText: String
        if (authority.startsWith('[')) {
            val end = authority.indexOf(']')
            if (end < 1 || authority.getOrNull(end + 1) != ':') fail(ProfileError.INVALID_ENDPOINT)
            host = authority.substring(1, end)
            if (':' !in host) fail(ProfileError.INVALID_ENDPOINT)
            validateLiteral(host)
            portText = authority.substring(end + 2)
        } else {
            if (authority.count { it == ':' } != 1) fail(ProfileError.INVALID_ENDPOINT)
            host = authority.substringBefore(':')
            portText = authority.substringAfter(':')
        }
        validateHost(host)
        return host to number(portText, 1..65535)
    }

    private fun validateHost(host: String) {
        if (host.isBlank() || host.length > 253 || host.any { it.isWhitespace() || it in "/@?#\\%" }) fail(ProfileError.INVALID_ENDPOINT)
        if (':' in host) validateLiteral(host)
        else {
            if (host.trimEnd('.').split('.').any { !Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?").matches(it) }) fail(ProfileError.INVALID_ENDPOINT)
            if (Regex("[0-9.]+").matches(host)) try { IpNetwork.literal(host) } catch (_: ProfileException) { fail(ProfileError.INVALID_ENDPOINT) }
        }
    }

    private fun validateLiteral(value: String) {
        IpNetwork.literal(value)
    }

    private fun validateKey(value: String, urlSafe: Boolean = false): String {
        val bytes = try { (if (urlSafe) Base64.getUrlDecoder() else Base64.getDecoder()).decode(value) } catch (_: Exception) { fail(ProfileError.INVALID_KEY) }
        if (bytes.size != 32 || bytes.all { it == 0.toByte() }) fail(ProfileError.INVALID_KEY)
        if (!urlSafe && Base64.getEncoder().encodeToString(bytes) != value) fail(ProfileError.INVALID_KEY)
        return if (urlSafe) Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) else value
    }

    private fun query(raw: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        if (raw.isEmpty()) return result
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            val key = decode(part.substringBefore('=')).lowercase()
            val value = decode(part.substringAfter('=', ""))
            if (result.put(key, value) != null) fail(ProfileError.INVALID_CONFIG)
        }
        return result
    }

    private fun decode(raw: String): String = try {
        // URLDecoder silently replaces malformed UTF-8. Validate percent-byte runs first.
        Regex("(?:%[0-9a-fA-F]{2})+").findAll(raw).forEach { match ->
            utf8(match.value.chunked(3).map { it.drop(1).toInt(16).toByte() }.toByteArray())
        }
        URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) { fail(ProfileError.INVALID_ENCODING) }
    private fun utf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    private fun decodeBase64Text(value: String): String = try { utf8(Base64.getUrlDecoder().decode(value)) } catch (_: Exception) {
        try { utf8(Base64.getDecoder().decode(value)) } catch (_: Exception) { fail(ProfileError.INVALID_ENCODING) }
    }
    private fun csv(raw: String): List<String> = raw.split(',').map { it.trim() }.also { if (it.any(String::isEmpty)) fail(ProfileError.INVALID_ADDRESS) }
    private fun number(raw: String, range: IntRange): Int = raw.toIntOrNull()?.takeIf { Regex("[0-9]+").matches(raw) && it in range } ?: fail(ProfileError.INVALID_NUMBER)
    private fun fail(code: ProfileError): Nothing = throw ProfileException(code)
}
