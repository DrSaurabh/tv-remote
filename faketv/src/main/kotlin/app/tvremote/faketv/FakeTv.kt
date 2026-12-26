package app.tvremote.faketv

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A simulated Samsung TV for tests. It behaves as we believe the real one does, which proves
 * that the app does what we expect the TV to want, not that the TV wants it.
 * Several can run at once on different loopback addresses (127.0.0.2, 127.0.0.3 ...).
 */
class FakeTv(
    val ip: String = "127.0.0.2",
    val duid: String = "uuid:" + UUID.randomUUID(),
    var certificate: Certificate = Certificate(),
    private val detailsPort: Int = 0,
    private val remotePort: Int = 0,
    private val soundPort: Int = 0,
    private val wakePort: Int = 0,
) : AutoCloseable {
    enum class Power { ON, STANDBY, OFF }
    enum class Verdict { ALLOW, REFUSE, TIME_OUT, SAY_NOTHING, DROP_IN_MID_MESSAGE }

    // How it behaves. Tests change these at will.
    @Volatile var power = Power.ON
    @Volatile var verdict = Verdict.ALLOW
    @Volatile var allowsNewDevices = true
    @Volatile var delayMs = 0L
    @Volatile var volume = 10
    @Volatile var muted = false
    @Volatile var answersSound = true
    @Volatile var wakesTo: Power? = Power.ON
    @Volatile var afterPowerKey: Power = Power.STANDBY
    @Volatile var launchStatus: (String) -> Int = { 200 }
    @Volatile var name = "Name Of A Person's TV"
    val mac: String = "02:" + (1..5).joinToString(":") { "%02x".format((0..255).random()) }
    val token: String = (10_000_000..99_999_999).random().toString()

    // What it saw.
    val keys: MutableList<String> = CopyOnWriteArrayList()
    val launched: MutableList<String> = CopyOnWriteArrayList()
    /** The app in front, and every one that was closed or was started with something to open. */
    @Volatile var inFront: String? = null
    val closed: MutableList<String> = CopyOnWriteArrayList()
    val asked: MutableList<String> = CopyOnWriteArrayList()
    /** The key that was pressed and not let go. */
    @Volatile var holds: String? = null
    @Volatile var saysYesToStart = true
    val tokensSeen: MutableList<String?> = Collections.synchronizedList(ArrayList())
    val deviceNames: MutableList<String> = CopyOnWriteArrayList()
    @Volatile var wakes = 0
    @Volatile var connections = 0

    private val open = CopyOnWriteArrayList<Socket>()
    @Volatile private var ended = false
    private val detailsServer = listen(detailsPort)
    private val remoteServer = listen(remotePort)
    private val soundServer = listen(soundPort)
    private val wakeSocket = DatagramSocket(InetSocketAddress(InetAddress.getByName(ip), wakePort))

    val ports: List<Int> get() = listOf(detailsServer.localPort, remoteServer.localPort, soundServer.localPort, wakeSocket.localPort)

    init {
        serve(detailsServer) { details(it) }
        serve(remoteServer) { remote(it) }
        serve(soundServer) { sound(it) }
        thread(isDaemon = true, name = "fake-wake") {
            val packet = DatagramPacket(ByteArray(200), 200)
            while (!ended) try {
                packet.length = 200
                wakeSocket.receive(packet)
                if (isForMe(packet.data.copyOf(packet.length))) { wakes++; if (power != Power.ON) wakesTo?.let { power = it } }
            } catch (_: IOException) { }
        }
    }

    private fun isForMe(packet: ByteArray): Boolean {
        val address = mac.split(":").map { it.toInt(16).toByte() }.toByteArray()
        return packet.size == 102 && packet.withIndex().all { (i, b) -> b == if (i < 6) (-1).toByte() else address[i % 6] }
    }

    private fun listen(port: Int) = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(ip), port))
    }

    private fun serve(server: ServerSocket, handle: (Socket) -> Unit) = thread(isDaemon = true, name = "fake-tv") {
        while (!ended) {
            val socket = try { server.accept() } catch (_: IOException) { return@thread }
            if (power == Power.OFF) { socket.close(); continue }        // a TV that is off does not answer
            open.add(socket)
            thread(isDaemon = true, name = "fake-tv-talk") {
                try { handle(socket) } catch (_: Exception) { } finally { socket.close(); open.remove(socket) }
            }
        }
    }

    /** Cuts every open connection, as a TV does when it loses the network. */
    fun cutConnections() = open.forEach { it.close() }

    private fun details(socket: Socket) {
        val request = Request.read(socket.getInputStream())
        Thread.sleep(delayMs)
        val prefix = "/api/v2/applications/"
        if (request.method == "POST" && request.path.startsWith(prefix)) {
            val id = request.path.removePrefix(prefix)
            launched.add(id); inFront = id
            return answer(socket.getOutputStream(), launchStatus(id), "{\"ok\":true}")
        }
        if (request.path.startsWith(prefix)) {
            val id = request.path.removePrefix(prefix); val front = id == inFront
            if (request.method == "DELETE") { closed.add(id); if (front) inFront = null }
            return answer(socket.getOutputStream(), 200, "{\"id\":\"$id\",\"running\":$front,\"visible\":$front}")
        }
        val state = if (power == Power.ON) "on" else "standby"
        answer(socket.getOutputStream(), 200, "{\"device\":{\"duid\":\"$duid\",\"modelName\":\"SIM55\",\"name\":\"$name\"," +
            "\"PowerState\":\"$state\",\"wifiMac\":\"$mac\",\"ssid\":\"hidden-network-name\"},\"type\":\"Samsung SmartTV\"}")
    }

    private fun sound(socket: Socket) {
        val request = Request.read(socket.getInputStream())
        if (!answersSound || "GetMute" !in request.body) return answer(socket.getOutputStream(), 500, "")
        answer(socket.getOutputStream(), 200, "<s:Envelope><CurrentMute>${if (muted) 1 else 0}</CurrentMute></s:Envelope>")
    }

    private fun answer(out: OutputStream, status: Int, body: String) {
        val bytes = body.toByteArray()
        out.write("HTTP/1.1 $status X\r\nContent-Length: ${bytes.size}\r\n\r\n".toByteArray() + bytes)
        out.flush()
    }

    private fun remote(plain: Socket) {
        connections++
        val socket = certificate.serverContext().socketFactory.createSocket(plain, ip, plain.port, true) as javax.net.ssl.SSLSocket
        socket.useClientMode = false
        val input = socket.inputStream.buffered()
        val out = socket.outputStream
        val request = Request.read(input)
        val query = request.path.substringAfter('?').split("&").associate {
            it.substringBefore("=") to java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8")
        }
        val control = request.path.startsWith("/api/v2?")
        if (!control) deviceNames.add(String(Base64.getDecoder().decode(query["name"])))
        if (!control) tokensSeen.add(query["token"])
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
            .digest((request.headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray())
        frame(out, 0x89, "hi".toByteArray())                                // a ping first
        Thread.sleep(delayMs)
        if (control) {
            say(out, "ms.channel.connect")
            asked.add(String(readFrame(input).second))
            return frame(out, 0x81, (if (saysYesToStart) "{\"id\":\"x\",\"result\":true}" else "{\"error\":{\"code\":404,\"message\":\"unknown\"}}").toByteArray())
        }
        val known = query["token"] == token
        when (if (verdict == Verdict.ALLOW && !known && !allowsNewDevices) Verdict.REFUSE else verdict) {
            Verdict.ALLOW -> {
                val text = ("{\"event\":\"ms.channel.connect\",\"data\":{\"clients\":[{\"attributes\":{\"name\":\"UGVyc29uJ3MgcGhvbmU=\"}}]," +
                    "\"token\":\"$token\",\"padding\":\"${"x".repeat(200)}\"}}").toByteArray()
                frame(out, 0x01, text.copyOfRange(0, 12))                   // in two pieces
                frame(out, 0x80, text.copyOfRange(12, text.size))
            }
            Verdict.REFUSE -> { say(out, "ms.channel.unauthorized"); return }
            Verdict.TIME_OUT -> { say(out, "ms.channel.timeOut"); return }
            Verdict.SAY_NOTHING -> { }
            Verdict.DROP_IN_MID_MESSAGE -> { out.write(byteArrayOf(0x81.toByte(), 100, 1, 2, 3)); out.flush(); return }
        }
        while (true) {
            val (code, data) = readFrame(input)
            if (code != 1) continue
            val text = String(data)
            if ("ed.apps.launch" in text) asked.add(text)
            val key = Regex("\"DataOfCmd\":\"(\\w+)\"").find(text)?.groupValues?.get(1) ?: continue
            if ("\"Press\"" in text) { holds = key; continue }          // it counts when it is let go
            keys.add(if ("\"Release\"" in text) "$key held".also { check(holds == key); holds = null } else key)
            when (key) {
                "KEY_VOLUP" -> volume++
                "KEY_VOLDOWN" -> volume--
                "KEY_MUTE" -> muted = !muted
                "KEY_POWER" -> if (power == Power.ON) {
                    power = afterPowerKey
                    if (power == Power.OFF) return cutConnections()
                } else power = Power.ON
            }
        }
    }

    private fun say(out: OutputStream, event: String) = frame(out, 0x81, "{\"event\":\"$event\"}".toByteArray())

    private fun frame(out: OutputStream, first: Int, data: ByteArray) {
        val head = if (data.size < 126) byteArrayOf(first.toByte(), data.size.toByte())
        else byteArrayOf(first.toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
        out.write(head + data)
        out.flush()
    }

    private fun readFrame(input: InputStream): Pair<Int, ByteArray> {
        fun byte() = input.read().also { if (it < 0) throw IOException("ended") }
        val code = byte() and 0x0F
        val second = byte()
        check(second and 0x80 != 0) { "a client's frames must be masked" }
        val size = if (second and 0x7F == 126) byte() * 256 + byte() else second and 0x7F
        val mask = ByteArray(4) { byte().toByte() }
        return code to ByteArray(size) { (byte() xor mask[it % 4].toInt()).toByte() }
    }

    override fun close() {
        ended = true
        listOf(detailsServer, remoteServer, soundServer).forEach { it.close() }
        wakeSocket.close()
        cutConnections()
    }
}

/** An HTTP request as the simulated TV reads it. */
private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
    companion object {
        fun read(input: InputStream): Request {
            fun line(): String {
                val out = StringBuilder()
                while (true) {
                    val c = input.read()
                    if (c < 0) throw IOException("ended")
                    if (c == '\n'.code) return out.toString().trimEnd('\r')
                    out.append(c.toChar())
                }
            }
            val first = line().split(" ")
            val headers = generateSequence { line().ifEmpty { null } }
                .associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0) { input.read().toByte() }
            return Request(first[0], first[1], headers, String(body))
        }
    }
}
