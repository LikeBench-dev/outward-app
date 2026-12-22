package app.outward.core

object DnsOptions {
    fun parse(source: String): List<String> {
        if (source.isBlank()) return emptyList()
        check(source.length <= 512) { "INVALID_DNS" }
        return source.split(',').map { it.trim() }.also { values ->
            check(values.size <= 4) { "INVALID_DNS" }
            values.forEach { value -> try { IpNetwork.literal(value) } catch (_: Exception) { error("INVALID_DNS") } }
        }.distinct()
    }
    fun validate(profile: ServerProfile, servers: List<String>) {
        if (profile is WireGuardProfile && profile.dns.isEmpty()) {
            val routes = profile.routableIps.map { IpNetwork.parse(it) }
            check(servers.all { value -> routes.any { it.contains(IpNetwork.literal(value)) } }) { "DNS_OUTSIDE_TUNNEL" }
        }
    }
}
