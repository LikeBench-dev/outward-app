package app.outward.core

import kotlinx.serialization.json.*

/** The sole generator of engine configurations; source strings are never merged as JSON. */
object ConfigFactory {
    fun build(profile: ServerProfile, customDns: List<String> = emptyList()): String {
        DnsOptions.validate(profile, customDns)
        return buildJsonObject {
        putJsonObject("log") { put("level", "warn"); put("timestamp", true) }
        putJsonObject("experimental") { putJsonObject("clash_api") {} } // Internal counters; no external_controller/listener.
        putJsonArray("inbounds") {
            addJsonObject {
                put("type", "tun"); put("tag", "device-tun")
                putJsonArray("address") { add("172.19.0.1/30"); add("fdfe:dcba:9876::1/126") }
                // Pinned sing-tun 0.8.11 wraps Attach(nil) in its gVisor filter,
                // leaving the FD dispatcher attached during teardown. Use the
                // supported system stack until a separately verified engine fix.
                put("mtu", 1400); put("auto_route", true); put("strict_route", true); put("stack", "system")
            }
        }
        putJsonObject("dns") {
            put("independent_cache", true)
            putJsonArray("servers") {
                addJsonObject { put("type", "local"); put("tag", "bootstrap") }
                val dns = (profile as? WireGuardProfile)?.dns.orEmpty().ifEmpty { customDns }.ifEmpty {
                    listOf(if (profile is WireGuardProfile && profile.routableIps.none { ':' !in it }) "2606:4700:4700::1111" else "1.1.1.1")
                }
                dns.forEachIndexed { index, address -> addJsonObject {
                    put("type", if (profile is WireGuardProfile || customDns.isNotEmpty()) "udp" else "https")
                    put("tag", if (index == 0) "vpn-dns" else "vpn-dns-$index")
                    put("server", address); put("detour", "proxy")
                } }
            }
            put("final", "vpn-dns")
            if (profile is WireGuardProfile) {
                val families = profile.routableIps.map { if (':' in it) 6 else 4 }.toSet()
                if (families.size == 1) put("strategy", if (4 in families) "ipv4_only" else "ipv6_only")
            }
        }
        putJsonObject("route") {
            put("auto_detect_interface", true)
            put("default_domain_resolver", "vpn-dns")
            put("final", "proxy")
            putJsonArray("rules") {
                addJsonObject { put("action", "sniff") }
                addJsonObject { put("protocol", "dns"); put("action", "hijack-dns") }
                if (profile is WireGuardProfile) {
                    addJsonObject { put("action", "resolve"); put("server", "vpn-dns") }
                    addJsonObject {
                        putJsonArray("ip_cidr") { profile.routableIps.forEach { add(it) } }
                        put("action", "route"); put("outbound", "proxy")
                    }
                    addJsonObject { put("action", "reject") }
                }
            }
        }
        putJsonArray("outbounds") {
            if (profile !is WireGuardProfile) add(outbound(profile))
            addJsonObject { put("type", "direct"); put("tag", "direct") }
        }
        if (profile is WireGuardProfile) putJsonArray("endpoints") { add(wireguard(profile)) }
    }.toString()
    }

    private fun outbound(profile: ServerProfile): JsonObject = buildJsonObject {
        put("tag", "proxy"); put("server", profile.server); put("server_port", profile.port)
        put("domain_resolver", bootstrapResolver())
        when (profile) {
            is VlessProfile -> {
                put("type", "vless"); put("uuid", profile.uuid)
                if (profile.flow.isNotEmpty()) put("flow", profile.flow)
                putJsonObject("tls") {
                    put("enabled", true); put("server_name", profile.serverName)
                    if (profile.alpn.isNotEmpty()) putJsonArray("alpn") { profile.alpn.forEach { add(it) } }
                    putJsonObject("utls") { put("enabled", true); put("fingerprint", profile.fingerprint) }
                    putJsonObject("reality") { put("enabled", true); put("public_key", profile.publicKey); put("short_id", profile.shortId) }
                }
            }
            is ShadowsocksProfile -> { put("type", "shadowsocks"); put("method", profile.method); put("password", profile.password) }
            is WireGuardProfile -> error("WireGuard uses endpoints")
        }
    }

    private fun wireguard(profile: WireGuardProfile): JsonObject = buildJsonObject {
        put("type", "wireguard"); put("tag", "proxy"); put("system", false)
        put("domain_resolver", bootstrapResolver())
        put("private_key", profile.privateKey)
        putJsonArray("address") { profile.addresses.forEach { add(it) } }
        profile.mtu?.let { put("mtu", it) }
        profile.listenPort?.let { put("listen_port", it) }
        putJsonArray("peers") {
            addJsonObject {
                put("address", profile.server); put("port", profile.port); put("public_key", profile.publicKey)
                putJsonArray("allowed_ips") { profile.allowedIps.forEach { add(it) } }
                profile.preSharedKey?.let { put("pre_shared_key", it) }
                profile.keepalive?.let { put("persistent_keepalive_interval", it) }
            }
        }
    }
    private fun bootstrapResolver() = buildJsonObject {
        put("server", "bootstrap"); put("strategy", "prefer_ipv6"); put("disable_cache", true)
    }
}
