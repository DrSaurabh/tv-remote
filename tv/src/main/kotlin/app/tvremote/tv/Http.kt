package app.tvremote.tv

import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.util.Timer
import java.util.TimerTask

data class HttpAnswer(val status: Int, val body: String)

/** One plain HTTP request to the TV on one connection, with hard limits on time and size. */
class Http(private val network: HomeNetwork, private val connectMs: Int = 1500, private val totalMs: Long = 4000) {

    fun request(
        method: String, ip: String, port: Int, path: String,
        body: String? = null, headers: Map<String, String> = emptyMap(),
    ): HttpAnswer {
        val socket = network.connect(ip, port, connectMs)
        // Closing the socket is the only way to stop an answer that trickles in for ever.
        val guard = object : TimerTask() { override fun run() { socket.closeQuietly() } }
        timer.schedule(guard, totalMs)
        try {
            socket.soTimeout = totalMs.toInt()
            val bytes = (body ?: "").toByteArray()
            val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $ip:$port\r\nConnection: close\r\n")
            for ((name, value) in headers) head.append("$name: $value\r\n")
            if (method != "GET") head.append("Content-Length: ${bytes.size}\r\n")
            socket.getOutputStream().apply { write((head.toString() + "\r\n").toByteArray() + bytes); flush() }
            return HttpReader(socket.getInputStream().buffered()).answer()
        } finally {
            guard.cancel()
            socket.closeQuietly()
        }
    }

    private companion object { val timer = Timer("http-limit", true) }
}

fun Socket.closeQuietly() { try { close() } catch (_: IOException) { } }

/** Reads an HTTP answer. Refuses anything malformed or beyond the limits with an IOException. */
class HttpReader(private val input: InputStream) {
    private var headBytes = 0

    fun answer(): HttpAnswer {
        var (status, headers) = head()
        while (status in 100..199 && status != 101) head().let { status = it.first; headers = it.second }
        if (status == 204 || status == 304) return HttpAnswer(status, "")
        val length = headers["content-length"]
        val body = when {
            headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> chunked()
            length != null -> exactly(size(length, 10))
            else -> toEnd()
        }
        return HttpAnswer(status, String(body, Charsets.UTF_8))
    }

    /** The status and the headers, names in lower case. */
    fun head(): Pair<Int, Map<String, String>> {
        val status = STATUS.find(line())?.groupValues?.get(1)?.toInt() ?: throw IOException("not an HTTP answer")
        val headers = HashMap<String, String>()
        while (true) {
            val line = line()
            if (line.isEmpty()) return status to headers
            val colon = line.indexOf(':')
            if (colon <= 0) throw IOException("bad header line")
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
    }

    private fun line(): String {
        val out = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte < 0) throw IOException("answer ended early")
            if (++headBytes > MAX_HEAD) throw IOException("headers too long")
            if (byte == '\n'.code) return out.toString().removeSuffix("\r")
            out.append(byte.toChar())
        }
    }

    private fun size(text: String, radix: Int): Int {
        val value = text.trim().takeIf { it.length in 1..8 && it[0].isLetterOrDigit() }?.toIntOrNull(radix)
        if (value == null) throw IOException("bad length")
        if (value > MAX_BODY) throw IOException("answer too long")
        return value
    }

    private fun exactly(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var at = 0
        while (at < count) {
            val read = input.read(bytes, at, count - at)
            if (read < 0) throw IOException("answer ended early")
            at += read
        }
        return bytes
    }

    private fun chunked(): ByteArray {
        var all = ByteArray(0)
        while (true) {
            val size = size(line().substringBefore(';'), 16)
            if (size == 0) return all
            if (all.size + size > MAX_BODY) throw IOException("answer too long")
            all += exactly(size)
            if (line().isNotEmpty()) throw IOException("bad chunk")
        }
    }

    private fun toEnd(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            out.write(buffer, 0, read)
            if (out.size() > MAX_BODY) throw IOException("answer too long")
        }
    }

    companion object {
        const val MAX_HEAD = 16 * 1024
        const val MAX_BODY = 64 * 1024
        private val STATUS = Regex("^HTTP/1\\.[01] ([1-5][0-9]{2})( |$)")
    }
}
