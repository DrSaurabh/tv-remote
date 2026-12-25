package app.tvremote.tv

import app.tvremote.tv.SimTv.State
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * Hundreds of evenings with random events in random order. What must always hold:
 * the power button never does the opposite of what the line said, one press sends at most one power key,
 * a waking TV is never interrupted, nothing rests for ever, and in the end everything works.
 */
class RandomOrderTest {
    private val onOnlyLines = setOf(Message.TV_IS_OFF, Message.DID_NOT_TURN_ON)

    private var home: Home? = null

    private fun evening(seed: Int) {
        val r = Random(seed)
        val h = Home().also { home = it }
        h.tv.state = State.entries.random(r)
        h.tv.heedsWake = r.nextInt(10) > 0
        h.tv.wakeDelay = listOf(1000L, 5000L, 12_000L, 30_000L, 45_000L, 55_000L).random(r)
        h.tv.standbyWhileWaking = listOf(0L, 2000L, 9000L).random(r)
        h.tv.remoteInStandby = r.nextBoolean()
        h.tv.standbyAfterOff = listOf(0L, 1000L, 4000L, 30_000L, SimTv.FOREVER).random(r)
        val loss = listOf(0, 0, 5, 20).random(r)
        h.link.losesAnswers = { r.nextInt(100) < loss }
        h.open(r.nextLong(0, 9000))
        var pressesTaken = 0
        var restingSince: Long? = null
        repeat(60) {
            val before = h.line
            val keysBefore = h.powerKeys
            val offBefore = h.tv.powerKeysWhileOn
            when (r.nextInt(14)) {
                in 0..4 -> {
                    val resting = h.view.powerResting
                    if (!resting) pressesTaken++
                    val front = h.loop.now()
                    h.power()
                    val justOn = before == Message.TV_IS_ON && front - h.toldOnAt < 10_000
                    if (!resting && (before in onOnlyLines || justOn)) {
                        while (h.view.powerResting && h.loop.now() - front < 70_000) h.run(100)
                        assertEquals("the line said $before, yet the TV was turned off", offBefore, h.tv.powerKeysWhileOn)
                    }
                    assertEquals("a waking TV was interrupted", 0, h.tv.powerKeysWhileWaking)
                    assertTrue("more than one key for a press", h.powerKeys - keysBefore <= 1)
                }
                5 -> h.engine.press(Key.entries.random(r))
                6 -> h.engine.press(TvApp.entries.random(r))
                7 -> h.tv.turnOffByHand()
                8 -> h.tv.turnOnByHand()
                9 -> { h.engine.toBack(); h.run(r.nextLong(0, 30_000)); h.engine.toFront() }
                10 -> { h.engine.wifiIs(null); h.link.wifiUp = false; h.run(r.nextLong(0, 8000)); h.link.wifiUp = true; h.engine.wifiIs(h.wifi) }
                11 -> h.tv.lines.toList().forEach { it.lose() }
                12 -> { h.tv.ip = "192.0.2." + r.nextInt(2, 40) }
                else -> { }
            }
            repeat(r.nextInt(1, 40)) {
                h.run(250)
                assertEquals("a waking TV was interrupted", 0, h.tv.powerKeysWhileWaking)
                if (h.view.powerResting) {
                    val since = restingSince ?: h.loop.now().also { restingSince = it }
                    assertTrue("the power button rests for ever", h.loop.now() - since <= 72_000)
                } else restingSince = null
            }
        }
        assertTrue("${h.powerKeys} keys for $pressesTaken presses", h.powerKeys <= pressesTaken)
        assertEquals("a waking TV was interrupted", 0, h.tv.powerKeysWhileWaking)
        assertTrue("a key ${h.tv.soonestKey} ms after connecting", h.tv.soonestKey >= 1000)
        // Calm returns.
        h.link.losesAnswers = { false }
        h.run(75_000)
        if (seed % 2 == 0 && h.tv.ip == h.store.pairing!!.ip) {                 // nobody touches anything: it must find its own way
            h.tv.turnOnByHand(); h.run(45_000)
            assertNull("left alone, the line", h.line); assertTrue("left alone, connected", h.view.connected)
        }
        h.engine.toBack(); h.run(100); h.tv.turnOnByHand(); h.open(20_000)
        if (h.view.message == Message.TV_IS_OFF) h.run(11_000)
        h.run(11_000)
        assertNull("the line", h.line); assertTrue("connected", h.view.connected)
        h.engine.press(Key.UP); h.run(100); assertEquals("KEY_UP", h.tv.keys.last())
        h.power().run(5000); assertNotEquals(State.ON, h.tv.state)
    }

    @Test fun `random evenings`() {
        for (seed in 1..3000) try { evening(seed) } catch (error: Throwable) { throw AssertionError("evening $seed: ${error.message}\n" + (home?.notes?.takeLast(45)?.joinToString("\n") ?: ""), error) }
    }
}
