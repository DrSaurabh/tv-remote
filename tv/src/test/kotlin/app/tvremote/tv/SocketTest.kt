package app.tvremote.tv

import app.tvremote.faketv.Certificate
import app.tvremote.faketv.FakeTv
import app.tvremote.faketv.FakeTv.Power
import app.tvremote.faketv.FakeTv.Verdict
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The engine and the real network code against a simulated TV, over real sockets and in real time. */
class SocketTest {
    private val tvs = ArrayList<FakeTv>()
    private val wifi = Wifi("127.0.0.1", 24)
    private var allowed = setOf("127.0.0.2", "127.0.0.3", "127.0.0.4")
    private val rule = object : AddressRule {
        override fun allows(ip: String) = ip in allowed
        override fun allowsWake(ip: String) = ip in allowed
    }
    private val redactor = Redactor()
    private val log = CopyOnWriteArrayList<String>()
    private val troubles = CopyOnWriteArrayList<Throwable>()
    private val journal = object : Journal {
        override fun note(what: String, vararg details: Pair<String, Any?>) {
            log.add(redactor.clean(what + details.joinToString("") { "  ${it.first}=${it.second}" }))
        }
        override fun trouble(what: String, error: Throwable, vararg details: Pair<String, Any?>) { troubles.add(error) }
    }
    private val store = MemoryStore(null)
    private val seen = CopyOnWriteArrayList<View>()
    private val view get() = seen.last()
    private lateinit var engine: Engine

    private fun tv(ip: String = "127.0.0.2", like: List<Int>? = null, duid: String? = null, certificate: Certificate = Certificate()): FakeTv {
        val ports = like ?: listOf(0, 0, 0, 0)
        return FakeTv(ip, duid ?: ("uuid:" + java.util.UUID.randomUUID()), certificate, ports[0], ports[1], ports[2], ports[3]).also(tvs::add)
    }

    private fun app(tv: FakeTv) {
        val loop = RealLoop(journal) { System.nanoTime() / 1_000_000 }
        val ports = Ports(tv.ports[0], tv.ports[1], tv.ports[2], tv.ports[3])
        val link = RealLink(HomeNetwork({ rule }), loop, journal, redactor, "TV Remote test", { emptyList() }, ports)
        engine = Engine(loop, link, store, journal, redactor) { seen.add(it) }
        engine.wifiIs(wifi)
        engine.toFront()
    }

    private fun waitFor(what: String, ms: Long = 8000, yes: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!yes()) {
            if (System.nanoTime() > end) fail("waited in vain for: $what\n" + log.joinToString("\n"))
            Thread.sleep(10)
        }
    }
    private fun <T> ask(ms: Long = 20_000, start: ((T) -> Unit) -> Unit): T {
        val done = CountDownLatch(1); var answer: T? = null
        start { answer = it; done.countDown() }
        assertTrue("no answer\n" + log.joinToString("\n"), done.await(ms, TimeUnit.MILLISECONDS))
        @Suppress("UNCHECKED_CAST") return answer as T
    }
    private fun find() = ask<FindResult> { engine.find(done = it) }
    private fun pair(tv: FakeTv): PairingResult {
        val found = (find() as FindResult.Tvs).found.single { it.duid == tv.duid }
        return ask { engine.pair(found, done = it) }
    }
    private fun connected() = waitFor("a connection") { seen.isNotEmpty() && view.connected }
    private fun paired(tv: FakeTv) { app(tv); assertEquals(PairingResult.DONE, pair(tv)); connected(); Thread.sleep(1100) }

    @After fun close() {
        if (::engine.isInitialized) engine.toBack()
        tvs.forEach { it.close() }
        assertEquals(emptyList<Throwable>(), troubles)
        val all = log.joinToString("\n")
        for (tv in tvs) for (secret in listOf(tv.token, tv.name, tv.mac, tv.duid, tv.duid.removePrefix("uuid:")))
            assertFalse("the log holds something private:\n$all", all.contains(secret, ignoreCase = true))
        assertFalse(all.contains("hidden-network-name"))
        assertFalse("another device's name", all.contains("UGVyc29u"))
    }

    @Test fun `finds, pairs, sends keys and opens apps`() {
        val tv = tv(); paired(tv)
        assertEquals(tv.token, store.pairing?.token); assertEquals(tv.mac, store.pairing?.mac)
        assertEquals("127.0.0.0/24", store.pairing?.range)
        assertEquals("TV Remote test", tv.deviceNames.first())
        assertEquals("first without a token, then with it", listOf(null, tv.token), tv.tokensSeen.toList())
        engine.press(Key.VOLUME_UP); engine.press(TvApp.YOUTUBE)
        waitFor("the key and the app") { tv.keys.size == 1 && tv.launched.size == 1 }
        assertEquals("KEY_VOLUP", tv.keys[0]); assertEquals("111299001912", tv.launched[0])
        assertEquals(11, tv.volume)
    }

    @Test fun `the messages of the trial arrive as they should`() {
        val tv = tv(); paired(tv); val known = store.pairing!!
        val link = RealLink(HomeNetwork({ rule }), RealLoop(journal) { System.nanoTime() / 1_000_000 }, journal, redactor, "TV Remote test", { emptyList() }, Ports(tv.ports[0], tv.ports[1], tv.ports[2], tv.ports[3]))
        engine.useForOk(OkWay.ENTER_HELD); engine.press(Key.OK); waitFor("the key") { tv.keys == listOf("KEY_ENTER held") }
        engine.press(TvApp.SONYLIV); waitFor("the app") { tv.inFront == TvApp.SONYLIV.ids[0] }
        link.logApps(tv.let { known.ip }); waitFor("the state of the apps") { log.any { "SONYLIV=running+visible" in it && "NETFLIX=no" in it } }
        engine.tryShow(Show.SCAM_1992, ShowWay.TAG_ID); waitFor("a wish") { tv.asked.size == 1 }
        assertEquals(listOf(TvApp.SONYLIV.ids[0]), tv.closed)
        val first = (Json.objectOrNull(tv.asked[0])!!["params"] as Map<*, *>); assertEquals("ed.apps.launch", first["event"])
        assertEquals(mapOf("action_type" to "DEEP_LINK", "appId" to TvApp.SONYLIV.ids[0], "metaTag" to Show.SCAM_1992.id), first["data"])
        assertEquals(true, ask<Boolean?> { link.startWith(known.ip, known, "an.app", mapOf("PAYLOAD" to "{\"values\":\"7\"}"), it) })
        val second = Json.objectOrNull(tv.asked[1])!!; assertEquals("ms.application.start", second["method"])
        assertEquals(mapOf("id" to "an.app", "data" to mapOf("PAYLOAD" to "{\"values\":\"7\"}")), second["params"])
        tv.saysYesToStart = false; assertEquals(false, ask<Boolean?> { link.startWith(known.ip, known, "an.app", emptyMap(), it) })
        tv.certificate = Certificate("somebody-else"); val before = tv.asked.size
        assertNull(ask<Boolean?> { link.startWith(known.ip, known, "an.app", emptyMap(), it) }); assertEquals(before, tv.asked.size)
        assertTrue("true or false must be readable", log.any { "known-to-tv" in it && "true" in it })
    }

    @Test fun `a held key is let go, also when the app is left at once`() {
        val tv = tv(); paired(tv); engine.useForOk(OkWay.ENTER_HELD); engine.press(Key.OK)
        waitFor("the press") { tv.holds != null }; engine.toBack()
        waitFor("the release") { tv.keys == listOf("KEY_ENTER held") }
    }

    @Test fun `tells whether the sound is off from the TV itself`() {
        val tv = tv(); paired(tv)
        waitFor("the first reading") { log.any { "muted=false" in it } }
        engine.press(Key.MUTE)
        waitFor("Sound is off") { view.message == Message.SOUND_OFF }
        assertTrue(view.muted)
        Thread.sleep(400); engine.press(Key.MUTE)
        waitFor("Sound is on") { view.message == Message.SOUND_ON }
    }

    @Test fun `a TV that says no`() {
        val tv = tv().apply { verdict = Verdict.REFUSE }; app(tv)
        assertEquals(PairingResult.REFUSED, pair(tv)); assertNull(store.pairing)
        tv.verdict = Verdict.TIME_OUT
        assertEquals(PairingResult.NOBODY_CHOSE, pair(tv)); assertNull(store.pairing)
        tv.verdict = Verdict.DROP_IN_MID_MESSAGE
        assertEquals(PairingResult.FAILED, pair(tv)); assertNull(store.pairing)
    }

    @Test fun `another certificate gets no token and no key`() {
        val tv = tv(); paired(tv)
        val before = tv.tokensSeen.size
        tv.certificate = Certificate("somebody-else")
        tv.cutConnections()
        waitFor("Setup is needed") { view.message == Message.SETUP_NEEDED }
        engine.press(Key.VOLUME_UP); engine.pressPower(); Thread.sleep(1500)
        assertEquals("the token was sent", before, tv.tokensSeen.size)
        assertTrue(tv.keys.isEmpty())
        assertTrue(find() is FindResult.Changed)
        val change = ask<FindResult> { engine.find(done = it) } as FindResult.Changed
        assertEquals(PairingResult.DONE, ask<PairingResult> { engine.pair(change.tv, done = it) })
        connected()
        assertNull("a new pairing starts without the old token", tv.tokensSeen[before])
    }

    @Test fun `a lost connection comes back with the same token`() {
        val tv = tv(); paired(tv)
        val before = tv.tokensSeen.size
        tv.cutConnections()
        waitFor("the way back") { tv.tokensSeen.size > before && view.connected }
        assertEquals(tv.token, tv.tokensSeen.last())
        Thread.sleep(1100)
        engine.press(Key.OK); waitFor("the key") { tv.keys == listOf("KEY_ENTER") }
    }

    @Test fun `the TV has moved to another address and another TV sits at the old one`() {
        val tv = tv(); paired(tv)
        val print = tv.certificate; val ports = tv.ports
        tv.close()
        val stranger = tv("127.0.0.2", like = ports)
        val moved = tv("127.0.0.4", like = ports, duid = tv.duid, certificate = print)
        waitFor("the new address", 25_000) { store.pairing?.ip == "127.0.0.4" && view.connected }
        Thread.sleep(1100)
        engine.press(Key.OK); waitFor("the key") { moved.keys == listOf("KEY_ENTER") }
        assertEquals("the other TV is left alone", 0, stranger.connections)
        assertEquals(0, stranger.keys.size); assertEquals(0, stranger.wakes)
    }

    @Test fun `off with one key, and on again with the wake packet alone`() {
        val tv = tv().apply { afterPowerKey = Power.OFF }; paired(tv)
        engine.pressPower()
        waitFor("off", 12_000) { view.message == Message.TV_IS_OFF }
        assertEquals(listOf("KEY_POWER"), tv.keys.toList()); assertEquals(Power.OFF, tv.power)
        assertEquals(0, tv.wakes)
        engine.pressPower()
        waitFor("on") { view.message == Message.TV_IS_ON }
        assertTrue(tv.wakes >= 1); assertEquals(Power.ON, tv.power)
        assertEquals("no second key", listOf("KEY_POWER"), tv.keys.toList())
    }

    @Test fun `a TV that we have just turned off gets one key at once`() {
        val tv = tv().apply { wakesTo = Power.STANDBY }; paired(tv)
        engine.pressPower(); waitFor("off") { view.message == Message.TV_IS_OFF }
        val start = System.nanoTime()
        Thread.sleep(400); engine.pressPower()
        waitFor("on", 25_000) { view.message == Message.TV_IS_ON }
        assertTrue("it took long", (System.nanoTime() - start) / 1_000_000 < 9_000)
        assertEquals(listOf("KEY_POWER", "KEY_POWER"), tv.keys.toList())
    }

    @Test fun `a slow TV still works`() {
        val tv = tv().apply { delayMs = 900 }; paired(tv)
        engine.press(Key.OK); waitFor("the key") { tv.keys == listOf("KEY_ENTER") }
    }

    @Test fun `an address outside the rule is never contacted`() {
        val tv = tv(); allowed = emptySet(); app(tv)
        assertEquals(FindResult.Tvs(emptyList()), find())
        store.pairing = null
        val reached = HomeNetwork({ rule }).broadcast(ByteArray(102), listOf("127.0.0.2", "255.255.255.255"), tv.ports[3])
        assertEquals(emptyList<String>(), reached)
        assertThrows(NotAllowed::class.java) { HomeNetwork({ rule }).connect("127.0.0.2", tv.ports[0], 500) }
        assertThrows(NotAllowed::class.java) { HomeNetwork({ null }).connect("127.0.0.2", tv.ports[0], 500) }
        Thread.sleep(200); assertEquals(0, tv.wakes); assertEquals(0, tv.connections)
    }

    @Test fun `a quiet connection stays, and a key still arrives`() {
        val tv = tv(); paired(tv); val before = tv.connections
        Thread.sleep(6000); engine.press(Key.UP); waitFor("the key") { "KEY_UP" in tv.keys }; assertEquals(before, tv.connections)
    }

    @Test fun `an app that the TV does not open is told`() {
        val tv = tv().apply { launchStatus = { 404 } }; paired(tv)
        engine.press(TvApp.NETFLIX); waitFor("the message") { view.message == Message.DID_NOT_OPEN }
    }

    @Test fun `every socket is tied to the Wi-Fi, and one unreachable target does not stop the others`() {
        val tv = tv(); var tcp = 0; var udp = 0
        val open = object : AddressRule { override fun allows(ip: String) = true; override fun allowsWake(ip: String) = true }
        val home = HomeNetwork({ open }, { tcp++ }, { udp++ })
        home.connect("127.0.0.2", tv.ports[0], 500).close(); assertEquals(1, tcp)
        assertEquals(listOf("127.0.0.2"), home.broadcast(ByteArray(102), listOf("UNREACHABLE", "127.0.0.2"), tv.ports[3])); assertEquals(1, udp)
    }

    @Test fun `an unusual identifier of the TV is kept out of the log`() {
        val name = "an-unusual-one"; app(tv(duid = name)); find()
        assertFalse(name in redactor.clean("a trouble with $name"))
    }

    @Test fun `nothing can be asked by name`() {
        val open = object : AddressRule { override fun allows(ip: String) = true; override fun allowsWake(ip: String) = true }
        for (name in listOf("localhost", "tv.example", "127.1", "0x7f000001", "127.0.0.1 ", "::1"))
            assertThrows(name, NotAllowed::class.java) { HomeNetwork({ open }).connect(name, 9, 200) }
    }
}
