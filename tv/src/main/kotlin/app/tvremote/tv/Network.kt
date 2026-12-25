package app.tvremote.tv

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** The device's own address on the Wi-Fi, and the length of the network part. */
data class Wifi(val address: String, val prefix: Int) {
    /** The network in the form 192.0.2.0/24, or null for an address that is not IPv4. */
    val range: String? = Ip.parse(address)?.let { Ip.text(it and Ip.mask(prefix)) + "/" + prefix }
}

/** IPv4 addresses as numbers. */
object Ip {
    private val FORM = Regex("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")

    fun parse(text: String): Long? {
        if (!FORM.matches(text)) return null
        val parts = text.split(".").map { it.toLong() }
        return if (parts.any { it > 255 }) null else parts.fold(0L) { sum, part -> sum * 256 + part }
    }

    fun text(value: Long): String = listOf(24, 16, 8, 0).joinToString(".") { ((value shr it) and 255).toString() }

    fun mask(prefix: Int): Long {
        val bits = prefix.coerceIn(0, 32)
        return if (bits == 0) 0 else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
    }

    fun isPrivate(value: Long): Boolean =
        value shr 24 == 10L || value shr 20 == (172L * 256 + 16) shr 4 || value shr 16 == 192L * 256 + 168
}

/** Decides which addresses the app may talk to. The only part that tests replace. */
interface AddressRule {
    fun allows(ip: String): Boolean
    fun allowsWake(ip: String): Boolean
}

/** The real rule: private addresses inside the device's own Wi-Fi network, and no others. */
class HomeRule(private val wifi: Wifi) : AddressRule {
    private val own = Ip.parse(wifi.address)
    private val mask = Ip.mask(wifi.prefix)
    private val broadcast = own?.let { (it and mask) or (mask xor 0xFFFFFFFFL) }

    override fun allows(ip: String): Boolean {
        val value = Ip.parse(ip) ?: return false
        if (own == null || wifi.prefix !in 8..30) return false
        return Ip.isPrivate(value) && value and mask == own and mask &&
            value != own and mask && value != broadcast && value != own
    }

    override fun allowsWake(ip: String): Boolean =
        ip == EVERYONE || (broadcast != null && own != null && Ip.isPrivate(own) && Ip.parse(ip) == broadcast) || allows(ip)

    companion object { const val EVERYONE = "255.255.255.255" }
}

class NotAllowed(ip: String) : IOException("address not allowed: $ip")

/** The ports a Samsung TV listens on. */
data class Ports(val details: Int = 8001, val remote: Int = 8002, val sound: Int = 9197, val wake: Int = 9)

/**
 * The one gate through which every connection leaves. [bindTcp] and [bindUdp] tie a socket to the
 * Wi-Fi, so that nothing goes out over mobile data.
 */
class HomeNetwork(
    private val rule: () -> AddressRule?,
    private val bindTcp: (Socket) -> Unit = {},
    private val bindUdp: (DatagramSocket) -> Unit = {},
) {
    fun allows(ip: String): Boolean = rule()?.allows(ip) == true

    fun connect(ip: String, port: Int, timeoutMs: Int): Socket {
        if (!allows(ip)) throw NotAllowed(ip)
        val socket = Socket()
        try {
            bindTcp(socket)
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(numeric(ip), port), timeoutMs)
            return socket
        } catch (error: Throwable) {
            socket.close()
            throw error
        }
    }

    /** Sends [packet] to each allowed target. Returns the targets that were reached without an error. */
    fun broadcast(packet: ByteArray, targets: List<String>, port: Int): List<String> =
        DatagramSocket().use { socket ->
            bindUdp(socket)
            socket.broadcast = true
            targets.distinct().filter { target ->
                rule()?.allowsWake(target) == true && try {
                    socket.send(DatagramPacket(packet, packet.size, numeric(target), port))
                    true
                } catch (_: IOException) {
                    false
                }
            }
        }

    /** An address from its numbers alone, so that no name is ever looked up. */
    private fun numeric(ip: String): InetAddress {
        val value = Ip.parse(ip) ?: throw NotAllowed(ip)
        return InetAddress.getByAddress(ByteArray(4) { (value shr (24 - 8 * it)).toByte() })
    }
}
