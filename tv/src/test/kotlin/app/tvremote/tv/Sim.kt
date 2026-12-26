package app.tvremote.tv

import java.util.PriorityQueue

/** The engine's thread with a clock that the test moves. */
class VirtualLoop : Loop {
    private class Item(val at: Long, val order: Long, val task: () -> Unit) { var off = false }
    private val items = PriorityQueue<Item>(compareBy({ it.at }, { it.order }))
    private var time = 1_000_000L
    private var order = 0L
    private var slept = 0L

    override fun now() = time
    override fun post(task: () -> Unit) { after(0, task) }
    override fun after(ms: Long, task: () -> Unit): Cancel {
        val item = Item(time - slept + maxOf(ms, 0), order++, task)
        items.add(item)
        return Cancel { item.off = true }
    }
    fun run(ms: Long) {
        val end = time + ms
        while (true) {
            val next = items.peek() ?: break
            if (next.at + slept > end) break
            items.poll()
            time = maxOf(time, next.at + slept)
            if (!next.off) next.task()
        }
        time = end
    }
    /** The device sleeps: the clock goes on, the timers stand still. */
    fun sleep(ms: Long) { slept += ms; time += ms }
}

class MemoryStore(override var pairing: Pairing?, override var boot: Int = 1) : Store {
    override var change: SavedChange? = null
    override var okWay = OkWay.ENTER
}

/** A TV that lives on the virtual clock. */
class SimTv(private val loop: VirtualLoop, var ip: String = "192.0.2.10", val duid: String = "uuid:the-right-tv") {
    enum class State { ON, STANDBY, SILENT }
    var state = State.ON
        set(new) { if (new == State.STANDBY && field != State.STANDBY) standbyShownSince = loop.now(); if (new == State.ON && field != State.ON) onSince = loop.now(); field = new }
    private var onSince = -FOREVER
    private var standbyShownSince = loop.now()
    var heedsWake = true
    var wakeDelay = 6_000L                      // from the first packet to the first sign of life
    var standbyWhileWaking = 0L                 // then this long in standby before it is on
    var remoteInStandby = true                  // is the remote-control port open in standby?
    var standbyAfterOff = 3_000L                // answers standby this long after going off, then falls silent
    var verdict: LinkEvent? = LinkEvent.Allowed("sim", PRINT)
    var verdictDelay = 100L
    var takesNothingAfterOn = 0L                // it says "on", but takes no connection for so long
    val takesConnections get() = loop.now() - onSince >= takesNothingAfterOn
    var heedsKeyAfterOff = 0L                   // how soon after going off it takes the power key again
    var launchStatus: (String) -> Int? = { 200 }
    var muted = false
    val keys = ArrayList<String>()
    val launched = ArrayList<String>()
    val asked = ArrayList<String>()             // for the trial: programmes, and apps that were closed
    var wakes = 0
    var waking = false
    var powerKeysWhileOn = 0
    /** Keys that hit a waking TV sooner than the 10 seconds of standby that the design allows. */
    var powerKeysWhileWaking = 0
    val lines = ArrayList<SimLink.Line>()
    var soonestKey = FOREVER                    // the shortest time between a connection and a key on it
    private var generation = 0

    fun turnOffByHand() { goOff() }
    fun turnOnByHand() { generation++; waking = false; state = State.ON }

    private fun goOff() {
        val mine = ++generation
        waking = false
        state = State.STANDBY
        if (standbyAfterOff < FOREVER) loop.after(standbyAfterOff) { if (mine == generation) { state = State.SILENT; lines.toList().forEach { it.lose() } } }
    }
    fun wake() {
        wakes++
        if (!heedsWake || waking || state == State.ON) return
        val mine = ++generation
        waking = true
        loop.after(wakeDelay) {
            if (mine != generation) return@after
            state = State.STANDBY
            loop.after(standbyWhileWaking) { if (mine == generation) { state = State.ON; waking = false } }
        }
    }
    fun key(code: String) {
        keys.add(code)
        if (code == "KEY_POWER" && state == State.STANDBY && !waking && loop.now() - standbyShownSince < heedsKeyAfterOff) return
        when (code) {
            "KEY_MUTE" -> muted = !muted
            "KEY_POWER" -> if (state == State.ON) { powerKeysWhileOn++; goOff() }
                else if (waking) { if (loop.now() - standbyShownSince < 10_000) powerKeysWhileWaking++; goOff() } else { generation++; state = State.ON }
        }
    }
    companion object { const val PRINT = "aa"; const val FOREVER = Long.MAX_VALUE / 4 }
}

/** A network with model TVs on it. */
class SimLink(private val loop: VirtualLoop, val tvs: MutableList<SimTv>) : TvLink {
    var losesAnswers: () -> Boolean = { false }
    var detailsTake = 50L
    var silenceTakes = 1500L
    var opened = 0
    var wifiUp = true
    var searches = 0
    var sent = 0                                // everything that left the device

    private fun at(ip: String) = if (wifiUp) tvs.firstOrNull { it.ip == ip } else null
    private fun <T> answer(ms: Long, value: () -> T, done: (T) -> Unit) { sent++; loop.after(ms) { val v = value(); done(v) } }

    override fun details(ip: String, done: (TvDetails?) -> Unit) {
        val tv = at(ip)
        if (tv == null || tv.state == SimTv.State.SILENT || losesAnswers()) return answer(silenceTakes, { null }, done)
        answer(detailsTake, { TvDetails(ip, tv.duid, "SIM", "Sim", "02:00:00:00:00:01", tv.state == SimTv.State.ON) }, done)
    }

    inner class Line(private val tv: SimTv?, private val event: (LinkEvent) -> Unit) : Connection {
        var open = true
        private var allowedAt = 0L
        override fun send(key: String) { sent++; if (tv != null) tv.soonestKey = minOf(tv.soonestKey, loop.now() - allowedAt); if (open && wifiUp && tv != null && tv.state != SimTv.State.SILENT) tv.key(key) }
        override fun hold(key: String) = send("$key held")
        override fun openAt(appId: String, tag: String) { sent++; if (open) tv?.asked?.add("$appId at $tag") }
        override fun close() { open = false; tv?.lines?.remove(this) }
        fun lose() { if (open) { close(); event(LinkEvent.Lost("sim")) } }
        fun tell(what: LinkEvent) { if (open) { if (what is LinkEvent.Allowed) allowedAt = loop.now(); event(what) } }
    }

    override fun open(ip: String, pairing: Pairing?, event: (LinkEvent) -> Unit): Connection {
        sent++; opened++
        val tv = at(ip)?.takeIf { (it.state == SimTv.State.ON && it.takesConnections) || (it.state == SimTv.State.STANDBY && it.remoteInStandby) }
        val line = Line(tv, event)
        if (tv == null) loop.after(200) { line.tell(LinkEvent.Lost("no answer")) } else {
            tv.lines.add(line)
            tv.verdict?.let { loop.after(tv.verdictDelay) { line.tell(it) } }
        }
        return line
    }
    override fun launch(ip: String, appId: String, done: (Int?) -> Unit) {
        val tv = at(ip); tv?.launched?.add(appId)
        answer(80, { tv?.launchStatus?.invoke(appId) }, done)
    }
    override fun closeApp(ip: String, appId: String, done: () -> Unit) { at(ip)?.asked?.add("close $appId"); answer(80, { }, { done() }) }
    override fun startWith(ip: String, pairing: Pairing, appId: String, data: Map<String, String>, done: (Boolean?) -> Unit) {
        at(ip)?.asked?.add("start $appId $data"); answer(80, { true }, done)
    }
    var appsLogged = 0
    override fun logApps(ip: String) { sent++; appsLogged++ }
    override fun muted(ip: String, done: (Boolean?) -> Unit) = answer(40, { at(ip)?.muted }, done)
    override fun wake(mac: String, lastIp: String) { sent++; if (wifiUp) tvs.first().wake() }
    override fun search(around: List<String>, done: (List<TvDetails>) -> Unit) {
        searches++
        answer(6000, { if (!wifiUp) emptyList() else tvs.filter { it.state != SimTv.State.SILENT }
            .map { TvDetails(it.ip, it.duid, "SIM", "Sim", "02:00:00:00:00:01", it.state == SimTv.State.ON) } }, done)
    }
}

/** An app with its engine on a simulated home network. */
class Home(
    val loop: VirtualLoop = VirtualLoop(),
    val tv: SimTv = SimTv(loop),
    val link: SimLink = SimLink(loop, mutableListOf(tv)),
    val store: MemoryStore = MemoryStore(PAIRED),
) {
    var view = View()
    val lines = ArrayList<Message?>()
    var restingSince: Long? = null              // the power button
    val wifi = Wifi("192.0.2.50", 24)
    val notes = ArrayList<String>()
    var toldOnAt = -SimTv.FOREVER               // when the app first said that the TV is on now
    private val journal = object : Journal {
        override fun note(what: String, vararg details: Pair<String, Any?>) {
            if (details.any { it.second == "is ready" }) toldOnAt = loop.now()
            notes.add("${loop.now() - 1_000_000}  $what ${details.toList()}")
        }
        override fun trouble(what: String, error: Throwable, vararg details: Pair<String, Any?>) = throw error
    }
    val redactor = Redactor()
    var watchApps = false
    var engine = start()

    private fun start() = Engine(loop, link, store, journal, redactor, watchApps) { 
        if (it.message != view.message) lines.add(it.message)
        restingSince = if (it.powerResting) restingSince ?: loop.now() else null
        view = it
    }

    /** The app is killed and started again. The old engine is cut off from the network. */
    fun restart() { engine = start(); view = View(); engine.wifiIs(wifi); engine.toFront() }
    fun open(settle: Long = 2000): Home { engine.wifiIs(wifi); engine.toFront(); loop.run(settle); return this }
    fun run(ms: Long): Home { loop.run(ms); return this }
    fun power(): Home { engine.pressPower(); loop.run(1); return this }
    val line get() = view.message
    val powerKeys get() = tv.keys.count { it == "KEY_POWER" }

    companion object {
        val PAIRED = Pairing("192.0.2.10", "uuid:the-right-tv", "02:00:00:00:00:01", "SIM", "sim", SimTv.PRINT, "192.0.2.0/24")
    }
}
