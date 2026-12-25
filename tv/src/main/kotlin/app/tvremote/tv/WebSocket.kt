package app.tvremote.tv

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

class WrongCertificate(val found: String) : IOException("the TV's certificate is not the remembered one")

/** The client's side of a WebSocket over streams that are already open. */
class WebSocket(private val input: InputStream, private val output: OutputStream, private val random: SecureRandom = SecureRandom()) {

    /** Asks for the WebSocket at [path]. The path may hold the token, so it is never put into an error. */
    fun open(host: String, path: String) {
        val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
        write(("GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
        val (status, headers) = HttpReader(input).head()
        if (status != 101) throw IOException("no WebSocket, status $status")
        if (headers["sec-websocket-accept"] != accept(key)) throw IOException("bad WebSocket answer")
    }

    fun send(text: String) = frame(TEXT, text.toByteArray())

    /** The next text message. Answers pings on the way. Throws when the connection ends. */
    fun next(): String {
        val whole = ByteArrayOutputStream()
        var inside = false
        while (true) {
            val first = byte()
            val second = byte()
            if (first and 0x70 != 0) throw IOException("bad frame")
            if (second and 0x80 != 0) throw IOException("masked frame from the TV")
            val code = first and 0x0F
            val last = first and 0x80 != 0
            val size = length(second and 0x7F)
            if (code >= 8 && (size > 125 || !last)) throw IOException("bad control frame")
            if (size > MAX_MESSAGE - whole.size()) throw IOException("message too long")
            val data = bytes(size.toInt())
            when (code) {
                CLOSE -> throw IOException("the TV closed the connection")
                PING -> frame(PONG, data)
                PONG -> { }
                TEXT, BINARY, MORE -> {
                    if ((code == MORE) != inside) throw IOException("frames out of order")
                    whole.write(data)
                    inside = !last
                    if (last) return whole.toString("UTF-8")
                }
                else -> throw IOException("unknown frame")
            }
        }
    }

    private fun length(short: Int): Long = when (short) {
        126 -> (byte().toLong() shl 8) or byte().toLong()
        127 -> (0 until 8).fold(0L) { sum, _ -> (sum shl 8) or byte().toLong() }
            .also { if (it < 0) throw IOException("bad length") }
        else -> short.toLong()
    }

    private fun frame(code: Int, data: ByteArray) {
        val out = ByteArrayOutputStream()
        out.write(0x80 or code)
        when {
            data.size < 126 -> out.write(0x80 or data.size)
            data.size < 65536 -> { out.write(0x80 or 126); out.write(data.size shr 8); out.write(data.size and 255) }
            else -> throw IOException("message too long to send")
        }
        val mask = ByteArray(4).also(random::nextBytes)
        out.write(mask)
        out.write(ByteArray(data.size) { (data[it].toInt() xor mask[it % 4].toInt()).toByte() })
        write(out.toByteArray())
    }

    private fun write(bytes: ByteArray) = synchronized(output) { output.write(bytes); output.flush() }

    private fun byte(): Int = input.read().also { if (it < 0) throw IOException("the connection ended") }

    private fun bytes(count: Int): ByteArray {
        val data = ByteArray(count)
        var at = 0
        while (at < count) {
            val read = input.read(data, at, count - at)
            if (read < 0) throw IOException("the connection ended")
            at += read
        }
        return data
    }

    companion object {
        const val MAX_MESSAGE = 256 * 1024
        private const val MORE = 0
        private const val TEXT = 1
        private const val BINARY = 2
        private const val CLOSE = 8
        private const val PING = 9
        private const val PONG = 10

        fun accept(key: String): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
    }
}

/** TLS to a TV that signs its own certificate: known by its fingerprint, not by an authority. */
object TvTls {
    /**
     * Starts TLS over [plain]. When [expected] is given and the certificate is another one, throws
     * [WrongCertificate] before anything but the handshake has been sent.
     */
    fun wrap(plain: Socket, ip: String, port: Int, expected: String?): Pair<SSLSocket, String> {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(AnyCertificate), SecureRandom())
        val socket = context.socketFactory.createSocket(plain, ip, port, true) as SSLSocket
        try {
            socket.startHandshake()
            val found = fingerprint(socket.session.peerCertificates[0].encoded)
            if (expected != null && found != expected) throw WrongCertificate(found)
            return socket to found
        } catch (error: Throwable) {
            socket.closeQuietly()
            throw error
        }
    }

    fun fingerprint(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificate).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    /** Accepts every certificate here, because [wrap] compares the fingerprint itself. */
    private object AnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<X509Certificate>?, type: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
