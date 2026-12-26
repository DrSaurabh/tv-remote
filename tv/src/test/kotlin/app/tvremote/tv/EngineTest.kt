package app.tvremote.tv

import app.tvremote.tv.SimTv.State
import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    private fun home(set: SimTv.() -> Unit = {}) = Home().also { it.tv.set() }

    // ---------------------------------------------------------------- keys

    @Test fun `a key goes out once the connection has settled`() {
        val h = home().open(300)
        h.engine.press(Key.VOLUME_UP); h.run(200)
        assertEquals(Message.VOLUME_UP, h.line)
        assertTrue("too early after connecting", h.tv.keys.isEmpty())
        h.run(1500)
        assertEquals(listOf("KEY_VOLUP"), h.tv.keys)
        h.run(5000)
        assertNull(h.line)
    }

    @Test fun `every key has its Samsung name`() {
        val h = home().open()
        for (key in Key.entries) { h.engine.press(key); h.run(400) }
        assertEquals(listOf("KEY_VOLUP", "KEY_VOLDOWN", "KEY_MUTE", "KEY_UP", "KEY_DOWN", "KEY_LEFT", "KEY_RIGHT",
            "KEY_ENTER", "KEY_RETURN", "KEY_PAUSE", "KEY_PLAY", "KEY_HOME",
            "KEY_0", "KEY_1", "KEY_2", "KEY_3", "KEY_4", "KEY_5", "KEY_6", "KEY_7", "KEY_8", "KEY_9", "KEY_CHUP", "KEY_CHDOWN"), h.tv.keys)
    }

    @Test fun `OK sends what this TV was found to take, also after a restart`() {
        val h = home().open(); val sent = listOf("KEY_ENTER", "KEY_OK", "KEY_ENTER held", "KEY_SELECT")
        for (way in OkWay.entries) { h.engine.useForOk(way); h.engine.press(Key.OK); h.run(400) }
        assertEquals(sent, h.tv.keys)
        h.engine.useForOk(OkWay.OK); h.run(1); h.restart(); h.run(2000); h.engine.press(Key.OK); h.run(10); assertEquals("KEY_OK", h.tv.keys.last())
    }

    @Test fun `the same number twice in quick succession is two numbers`() {
        val h = home().open(); for (key in listOf(Key.N1, Key.N1, Key.N0)) { h.engine.press(key); h.run(120) }
        assertEquals(listOf("KEY_1", "KEY_1", "KEY_0"), h.tv.keys)
    }

    @Test fun `a programme is asked for in three ways, each time after closing its app`() {
        val h = home().open()
        for (way in ShowWay.entries) { h.engine.tryShow(Show.SCAM_1992, way); h.run(5000) }
        val app = "EUKHUxrGQA.SonyLIV"; val id = Show.SCAM_1992.id
        assertEquals(listOf("close $app", "$app at $id", "close $app", "$app at ${Show.SCAM_1992.address}", "close $app"), h.tv.asked.take(5))
        assertTrue(h.tv.asked[5], h.tv.asked[5].startsWith("start $app {id=$id")); assertEquals(6, h.tv.asked.size)
        h.engine.tryShow(Show.SUNFLOWER, ShowWay.TAG_ID); h.run(500).power().run(9000)
        assertEquals("not to a TV that has gone off", 7, h.tv.asked.size)
    }

    @Test fun `only the test version asks which apps are running, and not between quick presses`() {
        val quiet = home().open(); quiet.engine.press(Key.BACK); quiet.run(60_000); assertEquals(0, quiet.link.appsLogged)
        val h = home(); h.watchApps = true; h.restart(); h.run(2000)
        repeat(5) { h.engine.press(TvApp.NETFLIX); h.run(1000) }; assertEquals(0, h.link.appsLogged); h.run(4000); assertEquals(1, h.link.appsLogged)
        h.run(62_000); assertTrue("${h.link.appsLogged}", h.link.appsLogged in 3..4)
        h.power().run(5000); val before = h.link.appsLogged; h.run(60_000); assertEquals("never while it is off", before, h.link.appsLogged)
    }

    @Test fun `each way of OK can be tried without choosing it`() {
        val h = home().open(); for (way in OkWay.entries) { h.engine.pressOk(way); h.run(400) }
        assertEquals(listOf("KEY_ENTER", "KEY_OK", "KEY_ENTER held", "KEY_SELECT"), h.tv.keys); assertEquals(OkWay.ENTER, h.engine.okWay)
    }

    @Test fun `the fast way on gives up after one try and goes on with packets`() {
        fun off(set: SimTv.() -> Unit) = home { standbyAfterOff = SimTv.FOREVER; set() }.open().power().run(2500).also { assertEquals(Message.TV_IS_OFF, it.line) }.power().run(20_000)
        val shut = off { remoteInStandby = false }; assertEquals(State.ON, shut.tv.state)
        val early = off { heedsKeyAfterOff = 10_000 }; assertEquals(State.ON, early.tv.state); assertEquals("one off, one on that came too soon", 2, early.powerKeys)
        val late = off { heedsWake = false; remoteInStandby = false }; late.tv.remoteInStandby = true; late.run(20_000); assertEquals(State.ON, late.tv.state)
    }

    @Test fun `the fast way on is for a TV that we have turned off less than twenty seconds ago`() {
        fun keysAfter(wait: Long): Int { val h = home { standbyAfterOff = SimTv.FOREVER; heedsWake = false }.open().power().run(1500); h.run(wait); h.power().run(4000); return h.powerKeys }
        assertEquals(2, keysAfter(18_000)); assertEquals(1, keysAfter(21_000))
        val again = home { standbyAfterOff = SimTv.FOREVER; heedsWake = false }.open().power().run(2000); again.tv.turnOnByHand(); again.run(6000); again.tv.turnOffByHand(); again.run(6000)
        again.power().run(8000); assertEquals("it was somebody else who turned it off last", 1, again.powerKeys)
    }

    @Test fun `on by the power key is not ready before a new connection stands`() {
        val h = home { state = State.STANDBY; heedsWake = false; takesNothingAfterOn = 14_000 }.open().power()
        while (h.tv.state != State.ON) h.run(100)
        h.run(12_000); assertEquals(Message.TURNING_ON, h.line); assertFalse(Message.TV_IS_ON in h.lines)
        h.run(4000); assertEquals("noticed soon", Message.TV_IS_ON, h.line); assertTrue(h.view.connected)
    }

    @Test fun `leaving a TV that is starting and coming back does not turn it off`() {
        for (away in listOf(500L, 3000L)) for (after in listOf(1000L, 9000L)) {
            val h = home { state = State.SILENT; takesNothingAfterOn = 14_000 }.open(12_000).power().run(after); h.engine.toBack(); h.run(away); h.engine.toFront(); h.run(8000)
            assertEquals("$away $after", State.ON, h.tv.state); h.power().run(5000); assertEquals(0, h.powerKeys)
        }
        val h = home { state = State.SILENT; takesNothingAfterOn = 14_000 }.open(12_000).power().run(18_000); h.restart(); h.run(500)
        assertEquals(Message.TURNING_ON, h.line); h.power().run(3000); assertEquals(0, h.powerKeys)
        val used = home { state = State.SILENT }.open(12_000).power().run(12_000); used.engine.toBack(); used.run(500); used.lines.clear(); used.engine.toFront(); used.run(3000)
        assertFalse("it takes buttons since long", Message.TURNING_ON in used.lines)
    }

    @Test fun `whoever left before on and comes back after it does not turn it off either`() {
        val h = home { state = State.SILENT; takesNothingAfterOn = 20_000 }.open(12_000).power().run(3000); h.engine.toBack(); h.run(15_000); assertEquals(State.ON, h.tv.state)
        h.engine.toFront(); h.run(500); assertEquals(Message.TURNING_ON, h.line); h.power().run(5000); assertEquals(0, h.powerKeys)
        val wifi = home { state = State.SILENT; takesNothingAfterOn = 20_000 }.open(12_000).power().run(20_000); wifi.engine.wifiIs(null); wifi.run(300); wifi.power(); wifi.run(500); wifi.engine.wifiIs(wifi.wifi); wifi.run(8000)
        assertEquals(0, wifi.powerKeys)
        val off = home { state = State.SILENT; standbyAfterOff = 0 }.open(12_000).power().run(10_000); off.tv.turnOffByHand(); off.run(9000); off.engine.toBack(); off.run(100); off.engine.toFront(); off.run(100)
        assertNotEquals(Message.TURNING_ON, off.line); assertFalse(off.view.powerResting)
    }

    @Test fun `a wish for a programme that cannot be sent is told`() {
        val h = home().open(); h.engine.tryShow(Show.SUNFLOWER, ShowWay.TAG_ID); h.run(500); h.tv.verdict = null; h.tv.lines.toList().forEach { it.lose() }; h.run(2500)
        assertEquals(Message.NO_ANSWER, h.line); assertTrue(h.tv.asked.none { " at " in it })
    }

    @Test fun `a TV that takes long after on is not turned off by an impatient finger`() {
        val h = home { state = State.SILENT; takesNothingAfterOn = 26_000 }.open(12_000).power(); repeat(20) { h.run(2000).power() }
        assertEquals(0, h.powerKeys); assertEquals(State.ON, h.tv.state)
    }

    @Test fun `only what the line says rests the power button`() {
        val h = home { state = State.SILENT; takesNothingAfterOn = 14_000 }.open(12_000).power().run(9000); assertTrue(h.view.powerResting)
        h.engine.wifiIs(null); h.run(6000); assertEquals(Message.NO_WIFI, h.line); assertFalse(h.view.powerResting)
    }

    /** As the real TV did on 26-Dec-2026: "on" after 8 s, but no connection for 14 s more. */
    @Test fun `a TV that says on but takes no buttons yet is still being turned on`() {
        val h = home { state = State.SILENT; verdict = null }.open(12_000).power().run(9000)
        assertEquals(State.ON, h.tv.state); assertEquals(Message.TURNING_ON, h.line); assertTrue(h.view.powerResting); assertFalse(Message.TV_IS_ON in h.lines)
        h.engine.press(Key.UP); h.run(200); assertEquals("a press is not lost in silence", Message.TURNING_ON, h.line)
        h.power().run(1000); assertEquals(0, h.powerKeys)
        h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.run(9500)
        assertTrue(h.view.connected); assertEquals(Message.TV_IS_ON, h.line); assertFalse(h.view.powerResting); assertEquals(emptyList<String>(), h.tv.keys)
        h.power().run(3000); assertEquals("just on: never off", 0, h.powerKeys)
        h.engine.press(Key.UP); h.run(100); assertEquals("KEY_UP", h.tv.keys.last())
    }

    @Test fun `waiting for a TV to take buttons ends`() {
        val h = home { state = State.SILENT; verdict = null }.open(12_000).power().run(40_000)
        assertFalse(h.view.powerResting); assertNotEquals(Message.TURNING_ON, h.line)
        val off = home { state = State.SILENT; verdict = null }.open(12_000).power().run(9000); off.tv.turnOffByHand(); off.run(9000)
        off.run(20_000); assertEquals(Message.TV_IS_OFF, off.line); assertFalse(off.view.powerResting)
        val left = home { state = State.SILENT; verdict = null }.open(12_000).power().run(9000); left.engine.toBack(); left.run(100); assertFalse(left.view.powerResting)
    }

    @Test fun `just after our own turning off, on is a matter of seconds`() {
        val h = home { standbyAfterOff = 20_000; heedsWake = false }.open().power().run(2500); assertEquals(Message.TV_IS_OFF, h.line)
        val start = h.loop.now(); h.power(); while (h.tv.state != State.ON) { h.run(100); assertTrue(h.loop.now() - start < 4000) }
        assertEquals(2, h.powerKeys); assertEquals("no packets to a TV that does not heed them", 0, h.tv.wakes)
        // Turned off by somebody else, or some time ago: it may be waking, and ten seconds are waited as before.
        val other = home { standbyAfterOff = SimTv.FOREVER; heedsWake = false }.open(); other.tv.turnOffByHand(); other.run(6000).power().run(9000); assertEquals(0, other.powerKeys)
        val later = home { standbyAfterOff = SimTv.FOREVER; heedsWake = false }.open().power().run(25_000).power().run(9000); assertEquals(1, later.powerKeys)
        // It falls silent meanwhile: packets, as always.
        val silent = home { standbyAfterOff = 2500; remoteInStandby = false }.open().power().run(1500).power().run(15_000); assertEquals(State.ON, silent.tv.state); assertTrue(silent.tv.wakes > 0)
    }

    @Test fun `waiting presses go out in order`() {
        val h = home().open(10)
        h.engine.press(Key.DOWN); h.run(100); h.engine.press(Key.DOWN); h.run(100); h.engine.press(Key.OK)
        h.run(2500)
        assertEquals(listOf("KEY_DOWN", "KEY_DOWN", "KEY_ENTER"), h.tv.keys)
    }

    @Test fun `when one waiting press runs out, none is sent`() {
        val h = home { verdictDelay = 3500 }.open(10)
        h.engine.press(Key.DOWN); h.run(2000); h.engine.press(Key.OK); h.run(1100)
        assertEquals(Message.NO_ANSWER, h.line)
        h.run(10_000)
        assertTrue(h.tv.keys.isEmpty())
    }

    @Test fun `a second press within 300 ms counts only on the quick buttons`() {
        val h = home().open()
        repeat(3) { h.engine.press(Key.OK); h.run(100) }
        repeat(3) { h.engine.press(Key.VOLUME_UP); h.run(100) }
        assertEquals(listOf("KEY_ENTER", "KEY_VOLUP", "KEY_VOLUP", "KEY_VOLUP"), h.tv.keys)
        h.run(300); h.engine.press(Key.OK); h.run(10)
        assertEquals(5, h.tv.keys.size)
    }

    @Test fun `pause and play follow the last press, and an app sets it back`() {
        val h = home().open()
        h.engine.pressPausePlay(); h.run(10)
        assertTrue(h.view.showPlay); assertEquals(Message.PAUSING, h.line)
        h.run(400); h.engine.pressPausePlay(); h.run(10)
        assertFalse(h.view.showPlay); assertEquals(Message.PLAYING, h.line)
        h.run(400); h.engine.pressPausePlay(); h.run(400); h.engine.press(TvApp.YOUTUBE); h.run(10)
        assertFalse(h.view.showPlay)
        assertEquals(listOf("KEY_PAUSE", "KEY_PLAY", "KEY_PAUSE"), h.tv.keys)
    }

    @Test fun `mute says what the TV reports`() {
        val h = home().open()
        h.engine.press(Key.MUTE); h.run(600)
        assertEquals(Message.SOUND_OFF, h.line); assertTrue(h.view.muted)
        h.run(6000); h.engine.press(Key.MUTE); h.run(600)
        assertEquals(Message.SOUND_ON, h.line); assertFalse(h.view.muted)
        h.tv.muted = true; h.run(5100)
        assertTrue("muted by its own remote", h.view.muted); assertNull(h.line)
    }

    @Test fun `apps open, fall back to a second id, and say so when they do not`() {
        val h = home().open()
        h.engine.press(TvApp.NETFLIX); h.run(500)
        assertEquals(Message.OPENING_NETFLIX, h.line)
        h.tv.launchStatus = { if (it == "3201709014748") 200 else 404 }
        h.engine.press(TvApp.SONYLIV); h.run(500)
        assertEquals(Message.OPENING_SONYLIV, h.line)
        h.engine.press(TvApp.ZEE5); h.run(500)
        assertEquals(Message.DID_NOT_OPEN, h.line)
        assertEquals(listOf("3201907018807", "EUKHUxrGQA.SonyLIV", "3201709014748", "3201810017104"), h.tv.launched)
    }

    @Test fun `a TV that falls silent after a key is reported and found again`() {
        val h = home().open()
        h.run(3000)
        h.tv.state = State.SILENT
        h.engine.press(Key.VOLUME_UP); h.run(3200)
        assertEquals(Message.NO_ANSWER, h.line)
        h.tv.state = State.ON
        h.run(12_000)
        assertTrue(h.view.connected)
    }

    // ---------------------------------------------------------------- power

    @Test fun `turning off sends one key and rests the button`() {
        val h = home().open().power().run(100)
        assertEquals(Message.TURNING_OFF, h.line); assertTrue(h.view.powerResting)
        h.power().run(100).power().run(2000)
        assertEquals(1, h.powerKeys)
        assertFalse(h.view.powerResting)
        assertEquals(Message.TV_IS_OFF, h.line)
    }

    @Test fun `turning on from silence uses wake packets and no key`() {
        val h = home { state = State.SILENT }.open(12_000)
        assertEquals(Message.TV_IS_OFF, h.line)
        h.power().run(3000)
        assertEquals(Message.TURNING_ON, h.line)
        h.run(5000)
        assertEquals(State.ON, h.tv.state); assertEquals(Message.TV_IS_ON, h.line); assertFalse(h.view.powerResting)
        assertEquals(0, h.powerKeys); assertTrue(h.tv.wakes in 5..9)
        h.run(11_000); assertNull(h.line); assertTrue(h.view.connected)
    }

    @Test fun `a TV that wakes through standby gets no key`() {
        for (seconds in listOf(2L, 5L, 9L)) {
            val h = home { state = State.SILENT; standbyWhileWaking = seconds * 1000 }.open(12_000).power().run(30_000)
            assertEquals(State.ON, h.tv.state); assertEquals(0, h.powerKeys)
        }
    }

    @Test fun `standby seen late still gets its ten seconds`() {
        val h = home { state = State.SILENT; wakeDelay = 36_000; standbyWhileWaking = 9000 }.open(12_000).power().run(50_000)
        assertEquals(State.ON, h.tv.state); assertEquals(0, h.powerKeys)
        assertFalse(Message.DID_NOT_TURN_ON in h.lines)
    }

    @Test fun `a TV resting in standby gets one key after ten seconds`() {
        val h = home { state = State.STANDBY; heedsWake = false }.open()
        assertEquals(Message.TV_IS_OFF, h.line)
        h.power().run(9500); assertEquals(0, h.powerKeys)
        h.run(6000)
        assertEquals(1, h.powerKeys); assertEquals(State.ON, h.tv.state); assertFalse(h.view.powerResting)
        assertTrue(h.tv.soonestKey >= 1000)
    }

    @Test fun `a TV that ignores everything is reported after 40 or 60 seconds`() {
        val silent = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(39_000)
        assertEquals(Message.TURNING_ON, silent.line)
        silent.run(3000); assertEquals(Message.DID_NOT_TURN_ON, silent.line); assertFalse(silent.view.powerResting)
        val standby = home { state = State.STANDBY; heedsWake = false; remoteInStandby = false }.open().power().run(58_000)
        assertEquals(Message.TURNING_ON, standby.line)
        standby.run(4000); assertEquals(Message.DID_NOT_TURN_ON, standby.line)
        standby.run(20_000); assertEquals("it stays", Message.DID_NOT_TURN_ON, standby.line)
    }

    @Test fun `pressing again after a slow start never turns it off`() {
        val h = home { state = State.SILENT; wakeDelay = 45_000 }.open(12_000).power().run(41_500)
        assertEquals(Message.DID_NOT_TURN_ON, h.line)
        h.run(4000); assertEquals(State.ON, h.tv.state)
        h.power().run(3000)
        assertEquals(0, h.powerKeys); assertEquals(Message.TV_IS_ON, h.line)
    }

    @Test fun `off, then on again within seconds`() {
        val h = home { standbyAfterOff = 4000 }.open().power().run(1500)
        assertFalse(h.view.powerResting)
        h.power().run(20_000)
        assertEquals(State.ON, h.tv.state); assertEquals("one off, one on", 2, h.powerKeys)
    }

    @Test fun `the line said off, the TV came on, and the finger was already on its way`() {
        val h = home { state = State.SILENT }.open(12_000)
        assertEquals(Message.TV_IS_OFF, h.line)
        h.tv.turnOnByHand(); h.run(10_500)
        assertEquals(Message.TV_IS_ON, h.line)
        h.power().run(1000); assertEquals(0, h.powerKeys)
    }

    @Test fun `a press that may only turn it on never turns it off, and leaves no wrong memory`() {
        val h = home().open(); h.engine.pressPower(Engine.Want.ON); h.run(3000)
        assertEquals(0, h.powerKeys); assertEquals(Message.TV_IS_ON, h.line); assertEquals(State.ON, h.tv.state)
        h.run(12_000).power().run(3000); assertEquals("the ordinary press still works", 1, h.powerKeys)
        val off = home { state = State.STANDBY }.open(); off.engine.pressPower(Engine.Want.ON); off.run(30_000)
        assertEquals(State.ON, off.tv.state)
        var deaf = true
        val lost = home().open(); lost.link.losesAnswers = { deaf }; lost.engine.pressPower(Engine.Want.ON); lost.run(8000); assertEquals(Message.TURNING_ON, lost.line)
        lost.engine.wifiIs(null); lost.run(6000); assertFalse(lost.view.powerResting)
        deaf = false; lost.engine.wifiIs(lost.wifi); lost.run(2000)
        lost.power().run(3000); assertEquals("nobody ever saw it off", 1, lost.powerKeys)
    }

    @Test fun `a press that may only turn it off never turns it on`() {
        for (was in listOf(State.STANDBY, State.SILENT)) for (wait in listOf(300L, 12_000L)) {
            val h = home { state = was }.open(wait); h.engine.pressPower(Engine.Want.OFF); h.run(70_000)
            assertEquals(was, h.tv.state); assertEquals(0, h.powerKeys); assertFalse(h.view.powerResting); assertEquals(Message.TV_IS_OFF, h.line)
        }
        val on = home { state = State.SILENT }.open(12_000).power().run(9000); assertEquals(State.ON, on.tv.state)
        on.engine.pressPower(Engine.Want.OFF); on.run(5000); assertEquals("also just after it came on", 1, on.powerKeys)
        on.engine.pressPower(Engine.Want.OFF); on.run(30_000); assertEquals(1, on.powerKeys); assertFalse(on.tv.state == State.ON)
    }

    @Test fun `a page of Setup that closes late does not end what a newer one began`() {
        val h = home { verdictDelay = 5000 }.open(); var said: PairingResult? = null
        val old = Any(); val new = Any(); var tv: TvDetails? = null
        h.link.details(h.store.pairing!!.ip) { tv = it }; h.run(500)
        h.engine.pair(tv!!, old) { }; h.run(1000); h.engine.pair(tv!!, new) { said = it }; h.run(100)
        h.engine.leaveSetup(old); h.run(10_000); assertEquals(PairingResult.DONE, said)
        said = null; h.engine.pair(tv!!, new) { said = it }; h.run(1000); h.engine.leaveSetup(new); h.run(3000)
        assertNull(said)
    }

    @Test fun `turning off is refused for ten seconds at most`() {
        val h = home { state = State.SILENT }.open(12_000).power().run(6500)
        assertEquals(State.ON, h.tv.state)
        var waited = 0
        while (h.tv.state == State.ON && waited < 30_000) { h.power().run(1500); waited += 1500 }
        assertTrue("took $waited", waited <= 13_000); assertEquals(1, h.powerKeys)
    }

    @Test fun `another evening, an old line does not hold up turning off`() {
        val h = home { state = State.SILENT }.open(12_000)
        h.engine.toBack(); h.run(1000); h.tv.turnOnByHand(); h.run(3_600_000)
        h.open(); assertNull(h.line)
        h.power().run(2000); assertEquals(State.STANDBY, h.tv.state)
    }

    @Test fun `two lost answers do not turn an off press into on`() {
        val h = home().open().run(3000)
        var lose = 2
        h.link.losesAnswers = { lose-- > 0 }
        h.power().run(8000)
        assertEquals(1, h.powerKeys); assertEquals(0, h.tv.wakes); assertNotEquals(State.ON, h.tv.state)
    }

    @Test fun `a TV that does not go off is reported, with one key only`() {
        val h = home().open()
        h.tv.lines.first().close()                                          // the key goes nowhere
        h.power().run(16_000)
        assertEquals(Message.NO_ANSWER, h.line); assertFalse(h.view.powerResting); assertEquals(0, h.powerKeys)
        h.run(3000).power().run(3000)
        assertEquals("the next press has a new connection", 1, h.powerKeys)
    }

    @Test fun `other buttons say why they rest while the TV is turning on`() {
        val h = home { state = State.SILENT; wakeDelay = 20_000 }.open(12_000).power().run(5000)
        h.engine.press(TvApp.NETFLIX); h.run(4000)
        assertEquals(Message.TURNING_ON, h.line); assertTrue(h.tv.launched.isEmpty())
        h.run(25_000); assertTrue("not kept for later", h.tv.launched.isEmpty())
    }

    // ---------------------------------------------------------------- leaving and restarting

    @Test fun `closing waits until the TV is off`() {
        val h = home().open(); var closed = false
        h.power(); h.engine.askToClose { closed = true }; h.run(30)
        assertFalse(closed); h.run(2000)
        assertTrue(closed); assertEquals(1, h.powerKeys)
    }

    @Test fun `closing while a silent TV is turned on takes ten seconds at most`() {
        val h = home { state = State.SILENT; heedsWake = false }.open(12_000); var closed = false
        h.power().run(2000); h.engine.askToClose { closed = true }; h.run(9000); assertFalse(closed)
        h.run(1500); assertTrue(closed)
    }

    @Test fun `closing without a power change is immediate`() {
        val h = home().open(); var closed = false
        h.engine.askToClose { closed = true }; h.run(1); assertTrue(closed); assertEquals(State.ON, h.tv.state)
    }

    @Test fun `a restart in the middle goes on, and a press cannot undo it`() {
        val h = home { state = State.SILENT; wakeDelay = 15_000 }.open(12_000).power().run(5000)
        h.engine.toBack()
        h.restart(); h.run(500); assertTrue(h.view.powerResting)
        h.power().run(20_000)
        assertEquals(State.ON, h.tv.state); assertEquals(0, h.powerKeys)
    }

    @Test fun `after a restart a slow TV is still only turned on`() {
        val h = home { state = State.SILENT; wakeDelay = 50_000 }.open(12_000).power().run(42_000)
        h.restart(); h.run(10_000); assertEquals(State.ON, h.tv.state)
        h.power().run(2000); assertEquals(0, h.powerKeys)
    }

    @Test fun `a change saved before the device was started again is forgotten`() {
        val h = home { state = State.SILENT }.open(12_000).power().run(3000)
        h.tv.turnOnByHand(); h.store.boot = 2; h.restart(); h.run(2000)
        assertFalse(h.view.powerResting); h.power().run(2000); assertEquals(1, h.powerKeys)
    }

    // ---------------------------------------------------------------- which silence

    @Test fun `no Wi-Fi is said after five seconds, not while it is rejoining`() {
        val h = home(); h.engine.wifiIs(null); h.engine.toFront(); h.run(4000); assertNull(h.line)
        h.engine.wifiIs(h.wifi); h.run(3000); assertNull(h.line); assertTrue(h.view.connected)
        h.engine.wifiIs(null); h.run(3500); assertEquals(Message.NO_WIFI, h.line)
        h.power().run(100); assertEquals(Message.NO_WIFI, h.line); assertFalse(h.view.powerResting)
    }

    @Test fun `power pressed while the Wi-Fi is rejoining is kept`() {
        val h = home(); h.engine.wifiIs(null); h.engine.toFront(); h.run(500)
        h.power().run(1500); h.engine.wifiIs(h.wifi); h.run(4000)
        assertEquals(1, h.powerKeys)
    }

    @Test fun `on another Wi-Fi nothing at all is sent`() {
        val h = home(); h.engine.wifiIs(Wifi("198.51.100.7", 24)); h.engine.toFront(); h.run(3000)
        assertEquals(Message.OTHER_WIFI, h.line)
        h.power().run(1000); h.engine.press(TvApp.NETFLIX); h.engine.press(Key.UP); h.run(20_000)
        assertEquals(0, h.link.sent); assertEquals(Message.OTHER_WIFI, h.line)
    }

    @Test fun `a new address is found and kept`() {
        val h = home { ip = "192.0.2.99" }.open(15_000)
        assertTrue(h.view.connected); assertNull(h.line); assertEquals("192.0.2.99", h.store.pairing!!.ip)
    }

    @Test fun `another TV at the old address is left alone`() {
        val h = home { ip = "192.0.2.99"; state = State.SILENT }
        val other = SimTv(h.loop, "192.0.2.10", "uuid:another"); h.link.tvs.add(other)
        h.open(12_000); assertEquals(Message.TV_IS_OFF, h.line)
        h.engine.press(TvApp.NETFLIX); h.engine.press(Key.VOLUME_UP); h.power().run(20_000)
        assertTrue(other.keys.isEmpty()); assertTrue(other.launched.isEmpty()); assertTrue(other.lines.isEmpty())
        assertEquals(State.ON, h.tv.state); assertEquals("192.0.2.99", h.store.pairing!!.ip)
    }

    @Test fun `short breaks are not mentioned`() {
        val h = home().open().run(1000); h.lines.clear()
        h.tv.lines.first().lose(); h.run(2500)
        assertTrue(h.view.connected); assertTrue(h.lines.toString(), h.lines.isEmpty())
    }

    @Test fun `an early press on a TV that is off is answered with the reason`() {
        val h = home { state = State.SILENT }.open(100)
        h.engine.press(TvApp.NETFLIX); h.run(3100); assertEquals(Message.TV_IS_OFF, h.line)
    }

    // ---------------------------------------------------------------- refusals

    @Test fun `refused twice asks for Setup, and opening again tries once more`() {
        val h = home { verdict = LinkEvent.Refused }.open(6000)
        assertEquals(Message.SETUP_NEEDED, h.line); assertEquals(Refusal.TOKEN, h.view.refusal)
        val before = h.link.sent; h.run(60_000); assertEquals("no more attempts", before, h.link.sent)
        h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.engine.toBack(); h.open(3000)
        assertTrue(h.view.connected); assertNull(h.line)
    }

    @Test fun `another certificate asks for Setup at once`() {
        val h = home { verdict = LinkEvent.OtherCertificate }.open()
        assertEquals(Message.SETUP_NEEDED, h.line); assertEquals(Refusal.CERTIFICATE, h.view.refusal)
    }

    @Test fun `under Setup is needed the TV can still be turned on, never off`() {
        val h = home { verdict = LinkEvent.Refused }.open(6000)
        h.power().run(2000); assertEquals(State.ON, h.tv.state); assertEquals(Message.SETUP_NEEDED, h.line)
        h.tv.turnOffByHand(); h.run(5000); h.power().run(15_000)
        assertEquals(State.ON, h.tv.state); assertEquals(0, h.powerKeys)
    }

    @Test fun `a question on the TV is mentioned, and not asked again and again`() {
        val h = home { verdict = null }.open(1000)
        h.run(6000); assertNotEquals(Message.CHOOSE_ALLOW, h.line)
        h.run(3000); assertEquals("a TV that was on all along is asking", Message.CHOOSE_ALLOW, h.line); assertEquals(1, h.link.opened)
        h.run(40_000); assertNull(h.line)
        val before = h.link.opened; h.run(60_000); assertEquals(before, h.link.opened)
        h.tv.verdict = LinkEvent.Allowed("new", SimTv.PRINT); h.engine.press(Key.UP); h.run(2500)
        assertEquals(listOf("KEY_UP"), h.tv.keys); assertEquals("new", h.store.pairing!!.token)
    }

    @Test fun `a TV that has just woken gets half a minute before its silence counts as a question`() {
        for (was in listOf(State.SILENT, State.STANDBY)) {
            val h = home { state = was; verdict = null }.open(12_000); h.tv.turnOnByHand(); h.run(25_000)
            assertTrue(h.notes.any { "trying again" in it }); assertNotEquals(Message.CHOOSE_ALLOW, h.line)
            h.run(25_000); assertEquals(Message.CHOOSE_ALLOW, h.line)
        }
    }

    @Test fun `a TV that refuses only while it wakes is not given up`() {
        val h = home { state = State.SILENT }.open(12_000); h.tv.verdict = LinkEvent.Refused; h.tv.turnOnByHand(); h.run(20_000)
        assertNotEquals(Message.SETUP_NEEDED, h.line); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.run(6000); assertTrue(h.view.connected)
        val never = home { state = State.SILENT }.open(12_000); never.tv.verdict = LinkEvent.Refused; never.tv.turnOnByHand(); never.run(60_000)
        assertEquals(Message.SETUP_NEEDED, never.line)
    }

    @Test fun `a TV that refuses while it stands in standby is not given up during the turn-on`() {
        val h = home { state = State.STANDBY; heedsWake = false; verdict = LinkEvent.Refused }.open(3000); val before = h.link.opened
        h.power().run(25_000); assertNotEquals(Message.SETUP_NEEDED, h.line); assertTrue("${h.link.opened - before} connections", h.link.opened - before in 2..5)
        h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.tv.turnOnByHand(); h.run(12_000); assertTrue(h.view.connected)
    }

    @Test fun `power pressed while a refusing TV's lost connection comes back ends in Setup is needed`() {
        val h = home().open(); h.tv.verdict = LinkEvent.Refused; h.tv.lines.toList().forEach { it.lose() }; h.run(300); val before = h.link.opened
        h.power().run(6000); assertEquals(Message.SETUP_NEEDED, h.line); assertTrue(h.link.opened - before <= 4)
        val woken = home { state = State.SILENT }.open(12_000); woken.tv.verdict = LinkEvent.Refused; woken.tv.turnOnByHand(); woken.run(20_000)
        val then = woken.link.opened; woken.power().run(15_000)
        assertNotEquals("it may still be starting", Message.SETUP_NEEDED, woken.line); assertTrue("${woken.link.opened - then} connections", woken.link.opened - then <= 4)
        woken.run(20_000); assertEquals(Message.SETUP_NEEDED, woken.line)
    }

    @Test fun `power pressed at a TV that still refuses because it is starting turns it off once it accepts`() {
        for (wait in listOf(1000L, 3000L, 6000L)) {
            val h = home { state = State.SILENT }.open(12_000); h.tv.verdict = LinkEvent.Refused; h.power().run(20_000); assertEquals(SimTv.State.ON, h.tv.state)
            h.engine.pressPower(Engine.Want.OFF); h.run(wait); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.run(12_000)
            assertEquals("$wait", listOf("KEY_POWER"), h.tv.keys)
        }
    }

    @Test fun `presses at a waking TV that refuses do not add up to many connections`() {
        val h = home { state = State.SILENT }.open(12_000); h.tv.verdict = LinkEvent.Refused; h.tv.turnOnByHand(); h.run(7000); val before = h.link.opened
        repeat(6) { h.engine.press(Key.UP); h.run(1000) }; h.run(10_000); assertTrue("${h.link.opened - before} connections", h.link.opened - before <= 10)
    }

    @Test fun `a TV that wakes into a long standby and refuses is not given up`() {
        val h = home { state = State.SILENT; standbyWhileWaking = 60_000; verdict = LinkEvent.Refused }.open(45_000)
        h.power().run(35_000); assertNull(h.view.refusal)
    }

    @Test fun `after a question that nobody answered, power asks again and turns the TV off`() {
        val h = home { verdict = LinkEvent.NobodyChose }.open(10_000); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT)
        h.power().run(8000); assertEquals(1, h.powerKeys); assertNotEquals(State.ON, h.tv.state)
    }

    @Test fun `power pressed while the TV asks does not take the question away`() {
        val h = home { verdict = null }.open(500).power().run(10_000); assertEquals(1, h.link.opened)
    }

    @Test fun `a turn-on that failed is remembered when the app is opened again`() {
        val h = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(20_000)
        h.engine.toBack(); h.run(27_000); h.tv.turnOnByHand(); h.restart(); h.run(100)
        h.power().run(8000); assertEquals("it was meant to go on", 0, h.powerKeys); assertEquals(State.ON, h.tv.state)
    }

    @Test fun `the saved token is kept out of the log from the start`() {
        val word = "saved-word-of-the-tv"; val loop = VirtualLoop()
        val h = Home(loop, store = MemoryStore(Home.PAIRED.copy(token = word))).open(10)
        assertFalse(word in h.redactor.clean("a trouble with $word"))
    }

    @Test fun `after a question that nobody answered the TV is still looked at`() {
        val h = home { verdict = LinkEvent.NobodyChose }.open(10_000); val before = h.link.opened
        h.tv.turnOffByHand(); h.run(20_000); assertEquals(Message.TV_IS_OFF, h.line); assertEquals("no new question", before, h.link.opened)
    }

    @Test fun `a volume press soon after Mute that ends the silence is seen`() {
        for (gap in 50L..1000L step 50) {
            val h = home().open(); h.engine.press(Key.MUTE); h.run(gap); h.engine.press(Key.VOLUME_UP); h.loop.after(200) { h.tv.muted = false }; h.run(1700)
            assertFalse("$gap ms", h.view.muted); assertNotEquals("$gap ms", Message.SOUND_OFF, h.line)
        }
    }

    @Test fun `a press on power at a TV that refuses this device ends in Setup is needed`() {
        for (wait in listOf(300L, 1000L, 1900L)) {
            val h = home { verdict = LinkEvent.Refused }.open(wait).power().run(5000)
            assertEquals("$wait", Message.SETUP_NEEDED, h.line); assertTrue("${h.link.opened} connections", h.link.opened <= 4); assertEquals(0, h.powerKeys)
        }
    }

    @Test fun `one lost answer, or a press on power, does not hide the question on the TV`() {
        var lose = 1; val h = home { verdict = null }; h.link.losesAnswers = { lose-- > 0 }; h.open(13_000)
        assertEquals(Message.CHOOSE_ALLOW, h.line); assertEquals(1, h.link.opened)
        h.power(); var t = 0; while (h.line != Message.CHOOSE_ALLOW || t == 0) { h.run(500); t += 500; assertTrue("not asked again after $t ms", t < 25_000) }
        assertTrue("${h.link.opened} connections", h.link.opened <= 2)
    }

    @Test fun `after a turn-on that failed the TV is soon found at a new address`() {
        val h = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(65_000); assertEquals(Message.DID_NOT_TURN_ON, h.line)
        h.tv.ip = "192.0.2.77"; h.tv.turnOnByHand(); h.run(60_000)
        assertEquals("192.0.2.77", h.store.pairing!!.ip); assertTrue(h.line in listOf(null, Message.TV_IS_ON))
    }

    @Test fun `a TV that goes off forgets that something was paused`() {
        val h = home().open(); h.engine.press(Key.PAUSE); h.run(500); assertTrue(h.view.showPlay)
        h.power().run(20_000); assertFalse(h.view.showPlay)
        val away = home().open(); away.engine.press(Key.PAUSE); away.run(500); away.engine.toBack(); away.tv.turnOffByHand(); away.run(60_000)
        away.engine.toFront(); away.run(100); away.power().run(20_000); assertTrue(away.view.connected); assertFalse(away.view.showPlay)
    }

    @Test fun `a volume press that ends the silence is seen at once`() {
        val h = home().open(); h.engine.press(Key.MUTE); h.run(3000); assertTrue(h.view.muted)
        h.run(3000); h.engine.press(Key.VOLUME_UP); h.tv.muted = false; h.run(900); assertFalse(h.view.muted); assertEquals(Message.VOLUME_UP, h.line)
        for (moment in 0L..5000L step 100) {
            val p = home().open(); p.engine.press(Key.MUTE); p.run(3000 + moment); p.engine.press(Key.VOLUME_UP); p.run(300); p.tv.muted = false; p.run(600)
            assertFalse("$moment ms", p.view.muted)
        }
        for (gap in listOf(100L, 400L, 650L, 690L)) {
            val m = home().open(); m.engine.press(Key.VOLUME_UP); m.run(gap); m.engine.press(Key.MUTE); m.run(2500)
            assertEquals("$gap ms after a volume press", Message.SOUND_OFF, m.line)
        }
    }

    // ---------------------------------------------------------------- setup

    @Test fun `finding and pairing for the first time`() {
        val h = Home(store = MemoryStore(null)); h.open(500)
        var found: FindResult? = null; h.engine.find { found = it }; h.run(7000)
        val tv = (found as FindResult.Tvs).found.single()
        var result: PairingResult? = null; h.engine.pair(tv) { result = it }; h.run(2500)
        assertEquals(PairingResult.DONE, result); assertTrue(h.view.connected)
        assertEquals(Pairing("192.0.2.10", "uuid:the-right-tv", "02:00:00:00:00:01", "SIM", "sim", SimTv.PRINT, "192.0.2.0/24"), h.store.pairing)
    }

    @Test fun `every way in which pairing can fail keeps the old pairing`() {
        for ((verdict, expected) in listOf(LinkEvent.Refused to PairingResult.REFUSED, LinkEvent.NobodyChose to PairingResult.NOBODY_CHOSE,
            null to PairingResult.NOBODY_CHOSE, LinkEvent.Lost("x") to PairingResult.FAILED)) {
            val h = home().open(); h.tv.verdict = verdict; var result: PairingResult? = null
            h.engine.pair(TvDetails("192.0.2.10", "uuid:x", "S", "n", "m", true)) { result = it }; h.run(41_000)
            assertEquals(expected, result); assertEquals(Home.PAIRED, h.store.pairing)
        }
    }

    @Test fun `find again after a new router renews the address and the network`() {
        val h = home { ip = "198.51.100.20" }; h.engine.wifiIs(Wifi("198.51.100.7", 24)); h.engine.toFront(); h.run(3000)
        assertEquals(Message.OTHER_WIFI, h.line)
        var found: FindResult? = null; h.engine.find { found = it }; h.run(9000)
        assertEquals(FindResult.StillPaired, found); assertNull(h.line); assertTrue(h.view.connected)
        assertEquals("198.51.100.0/24", h.store.pairing!!.range)
    }

    @Test fun `find again offers a new pairing when the TV has changed`() {
        val h = home { verdict = LinkEvent.OtherCertificate }.open()
        var found: FindResult? = null; h.engine.find { found = it }; h.run(9000)
        assertTrue(found is FindResult.Changed)
        h.engine.wifiIs(null); h.engine.find { found = it }; h.run(10); assertEquals(FindResult.NoWifi, found)
    }

    @Test fun `a TV that is silent in standby is not called changed`() {
        val h = home { state = State.STANDBY; verdict = null }.open()
        var found: FindResult? = null; h.engine.find { found = it }; h.run(15_000); assertEquals(FindResult.Tvs(emptyList()), found)
    }

    @Test fun `another TV inherits nothing from the old one`() {
        val h = home { state = State.SILENT }.open(12_000); assertEquals(Message.TV_IS_OFF, h.line)
        val other = SimTv(h.loop, "192.0.2.20", "uuid:another-tv"); h.link.tvs.add(other)
        h.engine.pair(TvDetails(other.ip, other.duid, "SIM", "Other", "02:00:00:00:00:01", true)) { }; h.run(4000)
        assertTrue(h.view.connected); assertNull("it was not off", h.line)
        h.power().run(3000); assertEquals("so a press turns it off", listOf("KEY_POWER"), other.keys)
        val late = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(45_000); val next = SimTv(late.loop, "192.0.2.20", "uuid:another-tv"); late.link.tvs.add(next)
        late.engine.pair(TvDetails(next.ip, next.duid, "SIM", "Other", "02:00:00:00:00:01", true)) { }; late.run(4000); late.engine.toBack(); late.run(500); late.engine.toFront(); late.run(3000)
        assertNull("nothing is left of the old TV's turn-on", late.line)
    }

    @Test fun `the hint for Setup shows over any message and gives it back`() {
        val h = home { state = State.SILENT }.open(12_000)
        h.engine.holding(true); h.run(10); assertEquals(Message.KEEP_HOLDING, h.line)
        h.engine.holding(false); h.run(10); assertEquals(Message.TV_IS_OFF, h.line)
        val on = home().open()
        on.engine.press(TvApp.NETFLIX); on.run(100); on.engine.holding(true); on.run(300); on.engine.holding(false); on.run(10)
        assertEquals(Message.OPENING_NETFLIX, on.line)
    }

    @Test fun `leaving Setup in the middle gives the remote back`() {
        val h = home().open(); h.tv.verdict = null; var result: PairingResult? = null; val before = h.link.opened
        h.engine.pair(TvDetails("192.0.2.10", "uuid:the-right-tv", "S", "n", "m", true)) { result = it }; h.run(3000)
        h.engine.press(Key.UP); h.run(1500); assertEquals("only the one for pairing", before + 1, h.link.opened)
        h.tv.verdict = LinkEvent.Allowed("late", SimTv.PRINT)
        h.engine.leaveSetup(); h.run(2000)
        assertTrue(h.view.connected); assertNull(result)
        h.engine.press(Key.UP); h.run(100); assertEquals(listOf("KEY_UP"), h.tv.keys)
        var found: FindResult? = null
        h.engine.find { found = it }; h.run(1000); h.engine.leaveSetup(); h.run(9000)
        assertNull(found); assertTrue(h.view.connected)
    }

    // ---------------------------------------------------------------- found by the first review of the code

    @Test fun `turned off and on by its own remote while the app is open`() {
        for (standby in listOf(3000L, SimTv.FOREVER)) {
            val h = home { standbyAfterOff = standby }.open()
            h.tv.turnOffByHand(); h.run(20_000); assertEquals(Message.TV_IS_OFF, h.line)
            assertTrue("standby closes the connection", h.tv.lines.isEmpty())
            h.run(60_000); h.tv.turnOnByHand(); h.run(12_000)
            assertTrue(h.view.connected); assertEquals(Message.TV_IS_ON, h.line)
            h.run(11_000); assertNull(h.line)
            h.engine.press(Key.UP); h.run(100); assertEquals("KEY_UP", h.tv.keys.last())
        }
    }

    @Test fun `two quick taps on Pause are one press`() {
        val h = home().open()
        h.engine.pressPausePlay(); h.run(120); h.engine.pressPausePlay(); h.run(500)
        assertEquals(listOf("KEY_PAUSE"), h.tv.keys); assertTrue(h.view.showPlay)
    }

    @Test fun `a Pause that was never sent does not become Play`() {
        val h = home { verdictDelay = 6000 }.open(10)
        h.engine.pressPausePlay(); h.run(3500); assertFalse(h.view.showPlay); assertTrue(h.tv.keys.isEmpty())
    }

    @Test fun `a second silence is recognised as quickly as the first`() {
        val h = home { state = State.SILENT; standbyAfterOff = 0 }.open(200_000)
        h.tv.turnOnByHand(); h.run(40_000); assertTrue(h.view.connected)
        h.tv.turnOffByHand(); h.run(25_000); assertEquals(Message.TV_IS_OFF, h.line)
        h.tv.turnOnByHand(); h.run(40_000)
        h.tv.lines.toList().forEach { it.lose() }; h.tv.ip = "192.0.2.77"; h.run(25_000)
        assertEquals("192.0.2.77", h.store.pairing!!.ip); assertTrue(h.view.connected)
    }

    @Test fun `the question about the plug is not replaced by a search`() {
        val h = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(42_000)
        assertEquals(Message.DID_NOT_TURN_ON, h.line)
        h.engine.press(Key.VOLUME_UP); h.run(15_000); assertEquals(Message.DID_NOT_TURN_ON, h.line)
        h.run(400_000); assertEquals(Message.DID_NOT_TURN_ON, h.line)
    }

    @Test fun `off, left, opened again and pressed means on`() {
        val h = home { standbyAfterOff = 0 }.open().power().run(4500)
        assertEquals(Message.TV_IS_OFF, h.line)
        h.engine.toBack(); h.run(1000); h.engine.toFront(); h.run(500)
        h.power().run(12_000); assertEquals(State.ON, h.tv.state); assertEquals(1, h.powerKeys)
    }

    @Test fun `off by its own remote and pressed at once means on`() {
        val h = home { standbyAfterOff = 0 }.open()
        h.tv.turnOffByHand(); h.power().run(1000); assertEquals(Message.PLEASE_WAIT, h.line)
        h.run(14_000); assertEquals(State.ON, h.tv.state); assertEquals(0, h.powerKeys)
        assertFalse(Message.TURNING_OFF in h.lines)
    }

    @Test fun `a turn-on that the device slept through is not reported an hour later`() {
        val h = home { state = State.SILENT }.open(12_000).power()
        h.engine.toBack(); h.run(10); h.loop.sleep(3_600_000); h.tv.turnOnByHand(); h.lines.clear()
        h.engine.toFront(); h.run(3000)
        assertNull(h.line); assertFalse(Message.DID_NOT_TURN_ON in h.lines)
        h.power().run(3000); assertEquals(1, h.powerKeys); assertNotEquals(State.ON, h.tv.state)
    }

    @Test fun `the pauses grow, also while the details answer`() {
        val failing = home { verdict = LinkEvent.Lost("x") }.open(60_000)
        failing.link.sent = 0; failing.run(60_000); assertTrue("${failing.link.sent}", failing.link.sent in 5..14)
        val standby = home { state = State.STANDBY }.open(60_000)
        standby.link.sent = 0; standby.run(60_000); assertTrue("${standby.link.sent}", standby.link.sent in 8..13)
    }

    @Test fun `power without Wi-Fi says so at once`() {
        val h = home().open(6000); h.engine.wifiIs(null); h.run(500)
        h.power().run(10); assertEquals(Message.NO_WIFI, h.line); assertFalse(h.view.powerResting)
    }

    @Test fun `mute is answered at whatever moment it is pressed`() {
        for (moment in 0L..5000L step 100) {
            val h = home().open(3000 + moment); h.engine.press(Key.MUTE); h.run(2000)
            assertTrue("at $moment", Message.SOUND_OFF in h.lines)
        }
    }

    @Test fun `closing stays open when turning off is refused`() {
        val h = home().open(); var closed = false
        h.tv.lines.first().tell(LinkEvent.Lost("x")); h.tv.verdict = LinkEvent.OtherCertificate
        h.power(); h.engine.askToClose { closed = true }; h.run(16_000)
        assertFalse(closed); assertEquals(Message.SETUP_NEEDED, h.line)
    }

    // ---------------------------------------------------------------- the rules that guard the power key and the right TV

    @Test fun `killed just after the power key, a second one is never sent`() {
        val h = home { standbyAfterOff = 0 }.open()
        h.power(); while (h.powerKeys == 0) h.run(1)
        h.tv.turnOnByHand()                                                 // as if the TV were slow to go
        h.engine.toBack(); h.restart(); h.run(20_000)
        assertEquals(1, h.powerKeys)
        assertTrue("the change was taken up", h.notes.any { "taken-up" in it && "key-sent, true" in it })
    }

    @Test fun `killed before the power key, turning off goes on`() {
        val h = home().open(); h.power(); h.run(60); assertEquals(0, h.powerKeys)
        h.restart(); h.run(6000); assertEquals(1, h.powerKeys); assertNotEquals(State.ON, h.tv.state)
    }

    @Test fun `no power key on an old reading`() {
        val h = home().open(); h.power(); h.run(10); h.link.detailsTake = 2300
        h.run(20_000); assertEquals(0, h.powerKeys)
        val on = home { state = State.STANDBY; heedsWake = false }.open().power().run(5000)
        on.link.detailsTake = 2300; on.run(60_000); assertEquals(0, on.powerKeys)
    }

    @Test fun `another TV takes the address while connected`() {
        val h = home().open()
        h.tv.ip = "192.0.2.99"; val other = SimTv(h.loop, "192.0.2.10", "uuid:another"); h.link.tvs.add(other)
        h.run(7000); assertFalse("it was taken for ours", h.notes.count { "another TV" in it } == 0)
        h.run(15_000); assertEquals("192.0.2.99", h.store.pairing!!.ip); assertTrue(other.lines.isEmpty())
    }

    @Test fun `another TV at the address when power is pressed counts as silence`() {
        val h = home { state = State.SILENT; ip = "192.0.2.99" }
        val other = SimTv(h.loop, "192.0.2.10", "uuid:another"); h.link.tvs.add(other)
        h.open(100).power().run(15_000)
        assertTrue(other.keys.isEmpty()); assertFalse(Message.TURNING_OFF in h.lines); assertEquals(State.ON, h.tv.state)
    }

    @Test fun `one refusal alone changes nothing`() {
        val h = home { verdict = LinkEvent.Refused }.open(500); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT)
        h.run(4000); assertFalse(Message.SETUP_NEEDED in h.lines); assertTrue(h.view.connected)
    }

    @Test fun `leaving the app ends the connection`() {
        val h = home().open(); h.engine.toBack(); h.run(10); assertTrue(h.tv.lines.isEmpty())
        val before = h.link.sent; h.run(60_000); assertEquals(before, h.link.sent)
    }

    @Test fun `waiting presses go out with a gap`() {
        val h = home().open(10); repeat(3) { h.engine.press(Key.DOWN) }
        while (h.tv.keys.isEmpty()) h.run(1)
        h.run(100); assertEquals(1, h.tv.keys.size); h.run(60); assertEquals(2, h.tv.keys.size)
    }

    @Test fun `no key within a second of connecting`() {
        val off = home().open(10).power().run(5000); assertEquals(1, off.powerKeys); assertTrue(off.tv.soonestKey >= 1000)
        val h = home().open(200); h.engine.press(Key.UP)
        h.run(50); h.tv.lines.first().lose(); h.run(3000)
        assertEquals(listOf("KEY_UP"), h.tv.keys); assertTrue("${h.tv.soonestKey}", h.tv.soonestKey >= 1000)
    }

    @Test fun `a key into silence is noticed within three seconds`() {
        val h = home().open().run(500); h.tv.state = State.SILENT
        h.engine.press(Key.OK); h.run(3100); assertEquals(Message.NO_ANSWER, h.line)
    }

    @Test fun `an answer that comes after the app was left opens nothing`() {
        val h = home(); h.link.detailsTake = 1000; h.open(500); h.engine.toBack(); h.run(5000)
        assertEquals(0, h.link.opened)
    }

    @Test fun `The TV is on does not stand over a TV that has gone off again`() {
        val h = home { state = State.SILENT; standbyAfterOff = SimTv.FOREVER }.open(12_000).power().run(6500)
        assertEquals(Message.TV_IS_ON, h.line); h.tv.turnOffByHand(); h.run(5500); assertEquals(Message.TV_IS_OFF, h.line)
    }

    // ---------------------------------------------------------------- found by the second review of the code

    @Test fun `Wi-Fi lost during a press on power is said, not taken for the TV`() {
        val h = home().open(6000); h.link.wifiUp = false; h.power().run(300); h.engine.wifiIs(null); h.run(6000)
        assertEquals(Message.NO_WIFI, h.line); assertFalse(h.view.powerResting); assertFalse(Message.TURNING_ON in h.lines)
        val back = home().open(6000); back.link.wifiUp = false; back.power().run(300); back.engine.wifiIs(null); back.run(2500)
        back.link.wifiUp = true; back.engine.wifiIs(back.wifi); back.run(5000)
        assertEquals("it goes on when the Wi-Fi is back", 1, back.powerKeys)
    }

    @Test fun `a press just before the TV takes connections still arrives`() {
        for (before in 0L..1000L step 100) {
            val h = home { verdict = LinkEvent.Lost("not yet") }.open(12_000)
            h.engine.press(TvApp.NETFLIX); h.run(before); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.run(3500)
            assertEquals("$before", 1, h.tv.launched.size)
        }
    }

    @Test fun `a question that nobody answered in standby does not leave a false line`() {
        val h = home { state = State.STANDBY; heedsWake = false; verdict = LinkEvent.NobodyChose }.open().power().run(62_000)
        assertEquals(Message.DID_NOT_TURN_ON, h.line)
        h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT); h.tv.turnOnByHand()
        h.engine.press(Key.UP); h.run(3000); assertEquals(Message.TV_IS_ON, h.line)
    }

    @Test fun `closing stays open whenever the line has something to say`() {
        val setup = home { verdict = LinkEvent.OtherCertificate }.open(); var closed = false
        setup.power(); setup.engine.askToClose { closed = true }; setup.run(3000); assertFalse(closed)
        val wifi = home(); wifi.engine.toFront(); wifi.run(1000)
        wifi.power(); wifi.engine.askToClose { closed = true }; wifi.run(6000); assertFalse(closed); assertEquals(Message.NO_WIFI, wifi.line)
    }

    @Test fun `a late on is still on`() {
        val h = home().open(); h.link.detailsTake = 3000; h.power().run(20_000)
        assertFalse(Message.TURNING_ON in h.lines); assertTrue(Message.TURNING_OFF in h.lines); assertEquals(0, h.tv.wakes)
    }

    @Test fun `a reading that hangs does not hold up turning on`() {
        val h = home { state = State.SILENT }; h.link.silenceTakes = 5500; h.open(100).power().run(5500)
        assertEquals(Message.TURNING_ON, h.line)
    }

    @Test fun `a turn-off that the device slept through ends its connection`() {
        val h = home { afterwards() }.open().power().run(100); h.engine.toBack(); h.run(10)
        val old = h.tv.lines.toList(); h.loop.sleep(3_600_000); h.tv.turnOnByHand(); h.engine.toFront(); h.run(3000)
        assertTrue(old.isNotEmpty()); assertTrue(old.none { it in h.tv.lines }); assertTrue(h.view.connected)
    }
    private fun SimTv.afterwards() { standbyAfterOff = SimTv.FOREVER }

    @Test fun `a press looks at once whether the TV is back`() {
        val h = home { state = State.SILENT }.open(100_000); h.tv.turnOnByHand()
        h.engine.press(Key.UP); h.run(400); assertTrue(h.view.connected)
    }

    @Test fun `after a lasting connection the first pause is short again`() {
        val h = home { verdict = LinkEvent.Lost("x") }.open(30_000); h.tv.verdict = LinkEvent.Allowed("sim", SimTv.PRINT)
        h.run(20_000); assertTrue(h.view.connected)
        h.tv.lines.first().lose(); h.run(1000); assertTrue(h.view.connected)
    }

    @Test fun `another Wi-Fi network begins the searches anew`() {
        val h = home { state = State.SILENT }.open(700_000)
        h.engine.wifiIs(null); h.run(1000); h.tv.turnOnByHand(); h.tv.ip = "192.0.2.44"; h.engine.wifiIs(h.wifi); h.run(25_000)
        assertTrue(h.view.connected)
    }

    @Test fun `small things that must not come back`() {
        val h = home().open(); h.engine.holding(true); h.run(10); h.engine.toBack(); h.engine.toFront(); h.run(10); assertNull(h.line)
        assertFalse("0200" in h.redactor.clean("mac 020000000001"))
        var first: FindResult? = null; var second: FindResult? = null
        h.engine.find { first = it }; h.run(1000); h.engine.find { second = it }; h.run(9000)
        assertNull(first); assertEquals(FindResult.StillPaired, second); assertTrue(h.view.connected)
    }

    // ---------------------------------------------------------------- found by the third review of the code

    @Test fun `a press that slept before it was decided is not carried out later`() {
        val h = home().open(6000); h.link.wifiUp = false; h.power().run(300); h.engine.wifiIs(null); h.engine.toBack(); h.run(1000)
        h.loop.sleep(3_600_000); h.tv.state = State.SILENT; h.link.wifiUp = true; h.lines.clear()
        h.engine.wifiIs(h.wifi); h.engine.toFront(); h.run(20_000)
        assertEquals(0, h.tv.wakes); assertEquals(State.SILENT, h.tv.state); assertFalse(Message.TURNING_ON in h.lines)
        val reading = home { state = State.STANDBY }.open(6000); reading.link.detailsTake = 1000; reading.engine.toFront(); reading.power()
        reading.engine.toBack(); reading.run(100); reading.loop.sleep(3_600_000); reading.run(20_000); reading.engine.toFront(); reading.run(9000)
        assertEquals(0, reading.tv.wakes)
        val known = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(41_000)
        known.engine.toBack(); known.engine.wifiIs(null); known.engine.toFront(); known.power().run(500); val wakes = known.tv.wakes
        known.loop.sleep(3_600_000); known.engine.wifiIs(known.wifi); known.run(5000); assertEquals(wakes, known.tv.wakes)
    }

    @Test fun `Wi-Fi lost during a press on power, in whatever order it is noticed`() {
        for (fails in listOf(5L, 1500L)) for (told in listOf(300L, 2000L, 5000L, 7000L)) {
            val h = home().open(6000); h.link.silenceTakes = fails; h.link.wifiUp = false
            h.power().run(told); h.engine.wifiIs(null); h.run(4600)
            assertEquals("$fails $told", Message.NO_WIFI, h.line); assertFalse(h.view.powerResting)
            if (told < 5000) assertFalse("$fails $told", Message.TURNING_ON in h.lines)
            h.link.wifiUp = true; h.engine.wifiIs(h.wifi); h.run(12_000); assertNull(h.line)
            assertFalse("a guess from silence is not a TV that was off", Message.TV_IS_ON in h.lines)
            h.power().run(3000); assertEquals("$fails $told", 1, h.powerKeys)
        }
    }

    @Test fun `closing stays open when turning off fails or another Wi-Fi is met`() {
        var closed = false
        val off = home().open(6000); off.power(); while (off.lines.lastOrNull() != Message.TURNING_OFF) off.run(1)
        off.tv.lines.first().close(); off.engine.askToClose { closed = true }; off.run(17_000)
        assertFalse(closed); assertEquals(State.ON, off.tv.state)
        val other = Wifi("198.51.100.7", 24)
        val on = home { state = State.SILENT; heedsWake = false }.open(12_000).power().run(2000)
        on.engine.askToClose { closed = true }; on.engine.wifiIs(other); on.run(3000); assertFalse(closed); assertEquals(Message.OTHER_WIFI, on.line)
        val early = home().open(6000); early.link.wifiUp = false; early.power().run(100); early.engine.askToClose { closed = true }
        early.engine.wifiIs(other); early.run(3000); assertFalse(closed)
    }

    @Test fun `an unanswered question does not stop the app from looking`() {
        val h = home { state = State.STANDBY; heedsWake = false; verdict = LinkEvent.NobodyChose }.open().power().run(62_000)
        assertEquals(Message.DID_NOT_TURN_ON, h.line); val before = h.link.opened
        h.tv.turnOnByHand(); h.run(8000); assertEquals(Message.TV_IS_ON, h.line); assertEquals("no new question", before, h.link.opened)
    }

    @Test fun `time without Wi-Fi is not time in standby`() {
        val h = home { state = State.STANDBY; heedsWake = false }.open().power().run(3000)
        h.engine.wifiIs(null); h.run(2500); h.engine.wifiIs(h.wifi); h.run(9000); assertEquals(0, h.powerKeys)
        h.run(6000); assertEquals(1, h.powerKeys)
    }

    @Test fun `a silence that comes late is counted once`() {
        val h = home { state = State.SILENT }; h.link.silenceTakes = 3000; h.open(100).power().run(20_000)
        assertEquals(2, h.notes.count { "read, silence" in it })
    }
}
