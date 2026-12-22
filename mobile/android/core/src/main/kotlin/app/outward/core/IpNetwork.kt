package app.outward.core

import java.math.BigInteger
import java.net.Inet6Address
import java.net.InetAddress

/** Literal-only IP arithmetic. Import must never resolve hostnames or open a socket. */
internal class IpNetwork private constructor(val bytes: ByteArray, val prefix: Int) {
    val version = if (bytes.size == 4) 4 else 6
    private val bits = bytes.size * 8
    private val host = BigInteger(1, bytes)
    val first: BigInteger = host.shiftRight(bits - prefix).shiftLeft(bits - prefix)
    val last: BigInteger = first + BigInteger.ONE.shiftLeft(bits - prefix) - BigInteger.ONE
    fun contains(ip: IpNetwork) = version == ip.version && ip.host >= first && ip.host <= last
    fun cidr(preserveHost: Boolean = false): String {
        val value = if (preserveHost) host else first
        val encoded = value.toByteArray().takeLast(bytes.size).toByteArray()
        val padded = ByteArray(bytes.size)
        encoded.copyInto(padded, padded.size - encoded.size)
        return InetAddress.getByAddress(padded).hostAddress!! + "/$prefix"
    }

    companion object {
        fun literal(value: String): IpNetwork {
            val bytes = if (':' in value) {
                if (!Regex("[0-9a-fA-F:.]+").matches(value)) invalid()
                val address = try { InetAddress.getByName(value) } catch (_: Exception) { invalid() }
                if (address !is Inet6Address) invalid()
                address.address
            } else {
                val parts = value.split('.')
                if (parts.size != 4 || parts.any { !Regex("0|[1-9][0-9]{0,2}").matches(it) || (it.toIntOrNull() ?: -1) !in 0..255 }) invalid()
                parts.map { it.toInt().toByte() }.toByteArray()
            }
            return IpNetwork(bytes, bytes.size * 8)
        }
        fun parse(value: String): IpNetwork {
            if (value.count { it == '/' } != 1) invalid()
            val ip = literal(value.substringBefore('/'))
            val text = value.substringAfter('/')
            val prefix = text.toIntOrNull()
            if (!Regex("[0-9]+").matches(text) || prefix == null || prefix !in 0..ip.bytes.size * 8) invalid()
            return IpNetwork(ip.bytes, prefix)
        }
        fun coversFamily(routes: List<IpNetwork>, version: Int): Boolean {
            var next = BigInteger.ZERO
            for (route in routes.filter { it.version == version }.sortedBy { it.first }) {
                if (route.first > next) return false
                next = maxOf(next, route.last + BigInteger.ONE)
            }
            return next == BigInteger.ONE.shiftLeft(if (version == 4) 32 else 128)
        }
        private fun invalid(): Nothing = throw ProfileException(ProfileError.INVALID_ADDRESS)
    }
}
