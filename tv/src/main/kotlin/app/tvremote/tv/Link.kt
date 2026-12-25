package app.tvremote.tv

import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** The one thread on which the engine lives, and its clock. */
interface Loop {
    /** Milliseconds that go on while the device sleeps. */
    fun now(): Long
    fun post(task: () -> Unit)
    fun after(ms: Long, task: () -> Unit): Cancel
}

fun interface Cancel { fun cancel() }

/** What a TV says about itself. [name] may be a person's: it is shown in Setup and never logged. */
data class TvDetails(val ip: String, val duid: String, val model: String, val name: String, val mac: String, val on: Boolean)

/** What can happen on the remote-control connection. */
sealed interface LinkEvent {
    data class Allowed(val token: String?, val fingerprint: String) : LinkEvent
    data object Refused : LinkEvent
    data object NobodyChose : LinkEvent
    data object OtherCertificate : LinkEvent
    data class Lost(val reason: String) : LinkEvent
}

interface Connection {
    fun send(key: String)
    fun close()
}

/** Everything the engine asks of the network. Each answer arrives on the engine's thread, exactly once. */
interface TvLink {
    /** The TV's details, or null for silence. */
    fun details(ip: String, done: (TvDetails?) -> Unit)
    /** Opens the remote control: with a known [pairing], or as a new device. */
    fun open(ip: String, pairing: Pairing?, event: (LinkEvent) -> Unit): Connection
    /** The HTTP status of the TV's answer, or null for silence. */
    fun launch(ip: String, appId: String, done: (Int?) -> Unit)
    /** True when the sound is off, or null when the TV does not say. */
    fun muted(ip: String, done: (Boolean?) -> Unit)
    fun wake(mac: String, lastIp: String)
    /** Every Samsung TV on the /24 networks around [around]. */
    fun search(around: List<String>, done: (List<TvDetails>) -> Unit)
}

/** The real network. */
class RealLink(
    private val network: HomeNetwork,
    private val loop: Loop,
    private val journal: Journal,
    private val redactor: Redactor,
    private val deviceName: String,
    private val wakeTargets: () -> List<String>,
    private val ports: Ports = Ports(),
) : TvLink {
    private val http = Http(network)
    private val quick = Http(network, connectMs = 1500, totalMs = 2500)
    private val workers = Executors.newCachedThreadPool { Thread(it, "tv-link").apply { isDaemon = true } }

    override fun details(ip: String, done: (TvDetails?) -> Unit) = work(done, null) { readDetails(ip, http, true) }

    private fun readDetails(ip: String, http: Http, log: Boolean): TvDetails? {
        val start = System.nanoTime()
        val answer = try {
            http.request("GET", ip, ports.details, "/api/v2/")
        } catch (error: java.io.IOException) {
            if (log) journal.note("details", "ip" to ip, "silent" to describe(error), "ms" to since(start))
            return null
        }
        val details = parseDetails(ip, answer)
        redactor.addIdentifier(details?.duid)
        if (log || details != null) journal.note("details", "ip" to ip, "status" to answer.status, "duid" to details?.duid,
            "model" to details?.model, "power" to powerOf(answer), "ms" to since(start))
        return details
    }

    override fun launch(ip: String, appId: String, done: (Int?) -> Unit) = work(done, null) {
        val start = System.nanoTime()
        val status = try {
            http.request("POST", ip, ports.details, "/api/v2/applications/$appId").status
        } catch (error: java.io.IOException) {
            journal.note("open-app", "id" to appId, "silent" to describe(error), "ms" to since(start))
            return@work null
        }
        journal.note("open-app", "id" to appId, "status" to status, "ms" to since(start))
        status
    }

    override fun muted(ip: String, done: (Boolean?) -> Unit) = work(done, null) {
        val start = System.nanoTime()
        val answer = try {
            quick.request("POST", ip, ports.sound, "/upnp/control/RenderingControl1", MUTE_QUESTION,
                mapOf("SOAPAction" to "\"$SOUND_SERVICE#GetMute\"", "Content-Type" to "text/xml; charset=\"utf-8\""))
        } catch (error: java.io.IOException) {
            journal.note("sound", "silent" to describe(error), "ms" to since(start))
            return@work null
        }
        val muted = parseMute(answer)
        journal.note("sound", "status" to answer.status, "muted" to muted, "ms" to since(start))
        muted
    }

    override fun wake(mac: String, lastIp: String) = work<Unit>({ }, Unit) {
        val packet = wakePacket(mac)
        if (packet == null) journal.note("wake", "problem" to "no MAC address") else {
            val reached = network.broadcast(packet, wakeTargets() + lastIp, ports.wake)
            journal.note("wake", "mac" to mac, "sent-to" to reached)
        }
    }

    override fun search(around: List<String>, done: (List<TvDetails>) -> Unit) = work(done, emptyList()) {
        val start = System.nanoTime()
        val places = around.mapNotNull(Ip::parse).map { it and Ip.mask(24) }.distinct()
            .flatMap { net -> (1L..254L).map { Ip.text(net + it) } }.filter(network::allows)
        val pool = Executors.newFixedThreadPool(48) { Thread(it, "tv-search").apply { isDaemon = true } }
        try {
            val finder = Http(network, connectMs = 1500, totalMs = 4000)
            val results = ExecutorCompletionService<TvDetails?>(pool)
            places.forEach { place -> results.submit { readDetails(place, finder, false) } }
            val found = places.indices.mapNotNull { results.take().get() }.sortedBy { Ip.parse(it.ip) }
            journal.note("search", "looked-at" to places.size, "found" to found.size, "ms" to since(start))
            found
        } finally { pool.shutdownNow() }
    }

    override fun open(ip: String, pairing: Pairing?, event: (LinkEvent) -> Unit): Connection = RealConnection(ip, pairing, event)

    /** One reading thread and one writing thread, so that a slow TV never holds up the engine. */
    private inner class RealConnection(ip: String, pairing: Pairing?, private val event: (LinkEvent) -> Unit) : Connection {
        private val closed = AtomicBoolean()
        private val outbox = LinkedBlockingQueue<String>()
        @Volatile private var socket: java.net.Socket? = null
        private var allowed = false                 // the reading thread's own

        init { workers.execute { run(ip, pairing) } }

        override fun send(key: String) { outbox.put(key) }

        override fun close() {
            if (!closed.getAndSet(true)) journal.note("connection", "state" to "closed by the app")
            outbox.put(STOP)
            socket?.let { workers.execute { it.closeQuietly() } }
        }

        private fun tell(what: LinkEvent) { if (!closed.get()) loop.post { if (!closed.get()) event(what) } }

        private fun run(ip: String, pairing: Pairing?) {
            val start = System.nanoTime()
            try {
                val plain = network.connect(ip, ports.remote, 3000)
                socket = plain
                plain.soTimeout = 5000
                val (tls, fingerprint) = TvTls.wrap(plain, ip, ports.remote, pairing?.fingerprint)
                socket = tls
                if (closed.get()) return tls.closeQuietly()
                val web = WebSocket(tls.inputStream.buffered(), tls.outputStream)
                val name = URLEncoder.encode(Base64.getEncoder().encodeToString(deviceName.toByteArray()), "UTF-8")
                val token = pairing?.token?.let { "&token=" + URLEncoder.encode(it, "UTF-8") } ?: ""
                web.open("$ip:${ports.remote}", "/api/v2/channels/samsung.remote.control?name=$name$token")
                plain.soTimeout = 0
                tls.soTimeout = 0
                journal.note("connection", "state" to "open, waiting for the TV", "with-token" to (token != ""), "ms" to since(start))
                while (!closed.get()) hear(web, web.next(), fingerprint, start)
            } catch (error: WrongCertificate) {
                journal.note("connection", "state" to "another certificate, nothing sent", "ms" to since(start))
                tell(LinkEvent.OtherCertificate)
            } catch (error: Exception) {
                if (!closed.get()) journal.note("connection", "state" to "lost", "why" to describe(error), "ms" to since(start))
                tell(LinkEvent.Lost(describe(error)))
            } finally {
                outbox.put(STOP)
                socket?.closeQuietly()
            }
        }

        private fun hear(web: WebSocket, text: String, fingerprint: String, start: Long) {
            val message = Json.objectOrNull(text)
            val event = message?.get("event") as? String
            val token = tokenIn(message)
            redactor.addSecret(token)
            journal.note("tv-says", "event" to (event?.take(60) ?: "unreadable"), "size" to text.length,
                "token-came" to (token != null), "ms" to since(start))
            when (event) {
                "ms.channel.connect" -> {
                    if (allowed) return
                    allowed = true
                    workers.execute { write(web) }
                    tell(LinkEvent.Allowed(token, fingerprint))
                }
                "ms.channel.unauthorized" -> tell(LinkEvent.Refused)
                "ms.channel.timeOut" -> tell(LinkEvent.NobodyChose)
            }
        }
        private fun write(web: WebSocket) {
            while (true) {
                val key = outbox.take()
                if (key === STOP || closed.get()) return
                val start = System.nanoTime()
                try {
                    web.send(keyMessage(key))
                    journal.note("key", "sent" to key, "ms" to since(start))
                } catch (error: java.io.IOException) {
                    journal.note("key", "failed" to key, "why" to describe(error))
                    socket?.closeQuietly()          // the reading thread reports the loss
                    return
                }
            }
        }
    }

    /** Runs [task] on a worker. Whatever happens, [done] is called once on the engine's thread. */
    private fun <T> work(done: (T) -> Unit, otherwise: T, task: () -> T) = workers.execute {
        val result = try { task() } catch (error: Exception) {
            journal.trouble("network task failed", error)
            otherwise
        }
        loop.post { done(result) }
    }

    companion object {
        private val STOP = String(charArrayOf('s', 't', 'o', 'p'))
        private const val SOUND_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"
        private const val MUTE_QUESTION = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:GetMute xmlns:u=\"$SOUND_SERVICE\">" +
            "<InstanceID>0</InstanceID><Channel>Master</Channel></u:GetMute></s:Body></s:Envelope>"
        private val MUTE = Regex("<CurrentMute>\\s*(\\w+)\\s*</CurrentMute>")

        private fun since(start: Long) = (System.nanoTime() - start) / 1_000_000
        private fun describe(error: Exception) = error.javaClass.simpleName + ": " + (error.message ?: "").take(120)

        @Suppress("UNCHECKED_CAST")
        private fun device(answer: HttpAnswer): Map<String, Any?>? =
            if (answer.status != 200) null else Json.objectOrNull(answer.body)?.get("device") as? Map<String, Any?>

        private fun powerOf(answer: HttpAnswer) = (device(answer)?.get("PowerState") as? String)?.take(20)

        fun parseDetails(ip: String, answer: HttpAnswer): TvDetails? {
            val device = device(answer) ?: return null
            fun field(name: String) = (device[name] as? String)?.take(200) ?: ""
            val duid = field("duid").ifEmpty { return null }
            val state = field("PowerState")
            return TvDetails(ip, duid, field("modelName"), field("name").ifEmpty { field("modelName") },
                field("wifiMac"), on = state.isEmpty() || state.equals("on", ignoreCase = true))
        }

        fun parseMute(answer: HttpAnswer): Boolean? = if (answer.status != 200) null else
            when (MUTE.find(answer.body)?.groupValues?.get(1)?.lowercase()) {
                "1", "true", "yes" -> true
                "0", "false", "no" -> false
                else -> null
            }

        /** The token in a connect message. Some TVs give it as a number. */
        fun tokenIn(message: Map<String, Any?>?): String? =
            when (val token = (message?.get("data") as? Map<*, *>)?.get("token")) {
                is String -> token.ifEmpty { null }
                is Double -> token.toLong().toString()
                else -> null
            }

        fun keyMessage(key: String) = "{\"method\":\"ms.remote.control\",\"params\":{\"Cmd\":\"Click\"," +
            "\"DataOfCmd\":${Json.quote(key)},\"Option\":\"false\",\"TypeOfRemote\":\"SendRemoteKey\"}}"

        fun wakePacket(mac: String): ByteArray? {
            val digits = mac.filterNot { it == ':' || it == '-' }
            if (digits.length != 12 || !digits.all { it in "0123456789abcdefABCDEF" }) return null
            val address = ByteArray(6) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            return ByteArray(102) { if (it < 6) -1 else address[it % 6] }
        }
    }
}
