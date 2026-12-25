package app.tvremote

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.net.Uri
import android.view.View
import android.view.WindowManager
import app.tvremote.faketv.FakeTv
import app.tvremote.tv.Message
import app.tvremote.tv.Wifi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val TAB_S6 = "w711dp-h1138dp-port-360dpi"
private const val TAB_A9 = "w800dp-h1280dp-port-hdpi"
private const val PHONE = "w400dp-h889dp-port-504dpi"

abstract class WithTv {
    protected val tv = FakeTv()
    protected lateinit var bench: Bench

    @Before fun setTv() { TestApp.tv = tv; TestApp.startPairing = null; TestApp.wifi = Wifi("127.0.0.1", 24) }
    @After fun close() { if (::bench.isInitialized) bench.close(); tv.close() }

    protected fun paired(): Bench {
        TestApp.startPairing = TestApp.paired(tv)
        bench = Bench().start()
        bench.waitFor("the remote") { bench.app.shown?.connected == true }
        Thread.sleep(1050)                          // the TV takes no key in the first second
        return bench
    }
}

/** The whole app against the simulated TV, on the oldest and the newest Androids. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36, 37], qualifiers = TAB_A9)
class WholeAppTest : WithTv() {

    @Test fun `every button does its work`() {
        val b = paired()
        val keys = linkedMapOf("Volume up" to "KEY_VOLUP", "Volume down" to "KEY_VOLDOWN", "Up" to "KEY_UP", "Down" to "KEY_DOWN", "Left" to "KEY_LEFT",
            "Right" to "KEY_RIGHT", "OK" to "KEY_ENTER", "Go back" to "KEY_RETURN", "Pause" to "KEY_PAUSE", "Play" to "KEY_PLAY", "Start again" to "KEY_HOME", "Mute" to "KEY_MUTE")
        for ((name, key) in keys) {
            val before = tv.keys.size
            b.waitFor("a button $name") { b.all().any { it.contentDescription == name } }
            b.press(name); b.waitFor(name) { tv.keys.size > before }
            assertEquals(name, key, tv.keys.last())
            if (name == "Pause") Thread.sleep(350)       // the same button again
        }
        b.waitFor("the word Unmute") { b.shows("Unmute") }
        assertEquals("Sound is off", b.line)
        val apps = linkedMapOf("Netflix" to "3201907018807", "YouTube" to "111299001912", "JioHotstar" to "fiZNCxMH9Y.Hotstar", "SonyLIV" to "EUKHUxrGQA.SonyLIV",
            "Prime Video" to "3201910019365", "Samsung TV Plus" to "3202405035480", "ZEE5" to "3201810017104")
        for ((name, id) in apps) {
            val more = name in listOf("Prime Video", "Samsung TV Plus", "ZEE5")
            if (more) b.press("More apps")
            b.press(name)
            assertFalse("the pop-up closes", more && b.shows("Back to the remote"))
            b.waitFor(name) { tv.launched.lastOrNull() == id }
            b.waitFor("a message") { b.line == "Opening $name" }
        }
        b.press("TV on / off"); b.waitFor("off") { b.line == "TV is off. Press TV on / off" }
        assertEquals("KEY_POWER", tv.keys.last())
        b.press("TV on / off"); b.waitFor("on") { b.line == "The TV is on" }
    }

    @Test fun `first start finds the TV, pairs and shows the remote`() {
        bench = Bench().start(); val b = bench
        b.waitFor("first start") { b.shows("Then press Find the TV") }
        tv.verdict = FakeTv.Verdict.REFUSE
        b.press("Find the TV"); b.waitFor("no", 20_000) { b.shows("The TV said no") }
        tv.verdict = FakeTv.Verdict.ALLOW; tv.delayMs = 400
        b.press("Try again"); assertTrue(b.shows("Now choose Allow on the TV"))
        b.waitFor("the remote") { b.shows("Netflix") }
        assertTrue(tv.deviceNames.last().startsWith("TV Remote test "))
        b.waitFor("connected") { b.app.shown?.connected == true }
    }

    @Test fun `first start without Wi-Fi, or without a TV, says what to do`() {
        TestApp.wifi = null; bench = Bench().start(); val b = bench
        b.app.changeWifi(null)
        b.waitFor("first start") { b.shows("Then press Find the TV") }
        b.press("Find the TV"); b.waitFor("Wi-Fi") { b.shows("Turn on the Wi-Fi on this device, then try again.") }
        tv.power = FakeTv.Power.OFF
        b.app.changeWifi(Wifi("127.0.0.1", 24)); b.press("Try again"); b.waitFor("none", 20_000) { b.shows("No TV found. Turn the TV on with its own remote") }
    }

    @Test fun `Setup opens after five seconds on the message area, and only then`() {
        val b = paired(); val area = b.all().first { it is MessageLine }
        b.touch(area, 4900); assertTrue(b.shows("Netflix"))
        b.touch(area, 5000); assertTrue(b.shows("Test every button"))
        b.waitFor("the state") { b.shows("Connected. Last answer") }
        b.press("Back to the remote"); assertTrue(b.shows("Netflix"))
        b.touch(area.let { b.all().first { v -> v is MessageLine } }, 5000); b.activity.onBackPressed(); b.idle(); assertTrue(b.shows("Netflix"))
    }

    @Test fun `the device's Back closes the pop-up and never the app`() {
        val b = paired()
        b.press("More apps"); assertTrue(b.shows("Prime Video"))
        val before = tv.launched.size; b.touch(b.knob("Netflix")); Thread.sleep(300); b.idle()
        assertEquals("what is behind the pop-up cannot be pressed", before, tv.launched.size); assertTrue(b.shows("Prime Video"))
        b.activity.onBackPressed(); b.idle(); assertFalse(b.shows("Prime Video"))
        b.activity.onBackPressed(); b.idle(); assertFalse(b.activity.isFinishing); assertTrue(b.shows("Netflix"))
    }

    @Test fun `Close this app closes it and leaves the TV as it is`() {
        val b = paired(); val before = tv.keys.size
        b.press("Close this app"); b.waitFor("the end") { b.activity.isFinishing }
        assertEquals(before, tv.keys.size); assertEquals(FakeTv.Power.ON, tv.power)
    }

    @Test fun `leaving disconnects, coming back connects`() {
        val b = paired(); b.leave(); b.waitFor("no connection") { b.app.shown?.connected == false }
        b.back(); b.waitFor("a connection") { b.app.shown?.connected == true }
    }

    @Test fun `the log is sent as one file that holds no token`() {
        val b = paired(); b.press("Up"); b.touch(b.all().first { it is MessageLine }, 5000)
        b.press("Send the log"); var chooser: Intent? = null
        b.waitFor("the share menu") { chooser = shadowOf(b.activity).nextStartedActivity; chooser != null }
        @Suppress("DEPRECATION") val send = chooser!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION") val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val provider = LogProvider().also { it.attachInfo(b.app, android.content.pm.ProviderInfo().apply { authority = uri.authority; grantUriPermissions = true }) }
        val text = android.os.ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(uri, "r")).use { String(it.readBytes()) }
        assertTrue(uri.lastPathSegment!!, Regex("tv-remote-log_.+_\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d\\.txt").matches(uri.lastPathSegment!!))
        for (part in listOf("start", "app=", "android=", "zone=", "press", "connection")) assertTrue(part, part in text)
        for (secret in listOf(tv.token, tv.mac, tv.duid.removePrefix("uuid:"), tv.name)) assertFalse(text.contains(secret, ignoreCase = true))
        provider.query(uri, null, null, null, null).use { it.moveToFirst(); assertEquals(uri.lastPathSegment, it.getString(0)); assertEquals(text.toByteArray().size, it.getInt(1)) }
        for (bad in listOf("pairing.json", "../no_backup/pairing.json", "..%2Fx", "")) assertThrows(java.io.FileNotFoundException::class.java) {
            provider.openFile(Uri.parse("content://${uri.authority}/$bad"), "r") }
        assertThrows(java.io.FileNotFoundException::class.java) { provider.openFile(uri, "rw") }
        b.press("Look at the log"); b.waitFor("lines") { b.all().filterIsInstance<android.widget.TextView>().any { "start" in it.text } }
    }

    @Test fun `testing every button writes the answers into the log`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Test every button")
        assertTrue(b.shows("1 of 22")); b.press("It worked"); assertTrue("first press, then judge", b.shows("1 of 22"))
        b.press("Start again"); b.waitFor("the key") { tv.keys.lastOrNull() == "KEY_HOME" }; b.press("It worked")
        b.press("Right"); b.press("It did not"); b.press("Skip")
        assertTrue(b.shows("4 of 22")); b.press("Stop the test")
        assertTrue(b.shows("1 worked, 1 did not, 20 were not tried")); assertTrue(b.shows("Did not work: Right"))
        val log = b.app.journal.newest(100).joinToString("\n")
        assertTrue(log, "name=Start again  answer=worked" in log && "name=Right  answer=did not work" in log && "name=Left  answer=skipped" in log)
        b.press("Back to Setup"); assertTrue(b.shows("Send the log"))
    }

    @Test fun `the screen stays on for ten minutes after the last press`() {
        val b = paired(); fun on() = b.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        val looper = shadowOf(android.os.Looper.getMainLooper())
        assertTrue(on()); looper.idleFor(java.time.Duration.ofMinutes(9)); assertTrue(on())
        b.activity.onUserInteraction(); looper.idleFor(java.time.Duration.ofMinutes(9)); assertTrue(on())
        looper.idleFor(java.time.Duration.ofMinutes(2)); assertFalse(on())
    }

    @Test fun `a crash is written down before the app stops`() {
        val b = paired(); var passedOn = false
        val app = b.app
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> passedOn = true }
        app.startNow()
        Thread { throw IllegalStateException("made for the test") }.apply { start(); join() }
        assertTrue(passedOn); assertTrue(app.journal.newest(60).any { "made for the test" in it })
    }
}

/** How it looks: the same on every device and at every font size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = TAB_A9)
class LookTest : WithTv() {

    @Test fun `every message fits two lines of the space`() {
        val app = RuntimeEnvironment.getApplication()
        val paint = Paint().apply { textSize = MessageLine.SIZE; typeface = Type.of(app, true) }
        for (message in Message.entries) {
            val lines = message.text.split("\n")
            assertTrue(message.name, lines.size <= 2)
            for (line in lines) assertTrue("$line is ${paint.measureText(line)} wide", paint.measureText(line) <= MessageLine.ROOM)
        }
    }

    private fun tour(device: String) {
        val b = paired()
        b.picture("$device-main")
        b.press("Pause"); b.press("Mute"); b.waitFor("muted") { b.shows("Unmute") && b.line == "Sound is off" }; Thread.sleep(400)
        b.picture("$device-main-after-presses")
        b.press("More apps"); b.picture("$device-more-apps"); b.press("Back to the remote")
        val main = b.all().first { it is MainScreen }
        for (knob in b.all(main).filterIsInstance<Knob>()) assertFitsInside(b, knob)
        b.touch(b.all().first { it is MessageLine }, 5000)
        b.waitFor("the state") { b.shows("Connected") }; b.picture("$device-setup"); fits(b)
        b.press("Test every button"); b.press("Start again"); Thread.sleep(200); b.picture("$device-test"); fits(b)
        b.press("Stop the test"); b.picture("$device-test-end"); fits(b); b.press("Back to Setup")
        b.press("Look at the log"); b.waitFor("lines") { b.all().filterIsInstance<android.widget.TextView>().any { "start" in it.text } }; b.picture("$device-log")
        b.press("Back to Setup")
        tv.delayMs = 700; b.press("Find the TV again"); b.picture("$device-looking"); tv.delayMs = 0
        b.waitFor("found", 20_000) { b.shows("The TV is connected.") }; b.picture("$device-found"); fits(b)
    }

    /** Words must stay inside the box they were given. */
    private fun fits(b: Bench) {
        for (words in b.all().filterIsInstance<Words>()) if (words.text.isNotEmpty()) {
            val layout = words.lay(words.width)
            assertTrue("\"${words.text}\" is ${layout.height} high in ${words.height}", layout.height <= words.height + 14)
        }
        for (knob in b.all().filterIsInstance<Knob>()) assertFitsInside(b, knob)
    }

    private fun assertFitsInside(b: Bench, view: View) {
        val (x, y) = b.middle(view)
        val root = b.activity.window.decorView
        val scale = (view.parent as View).scaleX
        assertTrue("${view.contentDescription}", x - view.width * scale / 2 >= -1 && x + view.width * scale / 2 <= root.width + 1 && y - view.height * scale / 2 >= -1 && y + view.height * scale / 2 <= root.height + 1)
    }

    @Test fun `tour of the A9 size`() = tour("a9")
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi") @Test fun `tour at the size of the agreed pictures`() = tour("design")
    @Config(qualifiers = TAB_S6) @Test fun `tour of the S6 size`() = tour("s6")
    @Config(qualifiers = PHONE) @Test fun `tour of a tall phone`() = tour("phone")

    @Test fun `every page of finding the TV fits`() {
        bench = Bench().start(); val b = bench
        b.waitFor("first start") { b.shows("Then press") }; b.picture("first-start"); fits(b)
        tv.verdict = FakeTv.Verdict.REFUSE
        b.press("Find the TV"); b.waitFor("no", 20_000) { b.shows("The TV said no") }; b.picture("first-refused"); fits(b)
        tv.verdict = FakeTv.Verdict.TIME_OUT; b.press("Try again"); b.waitFor("nobody") { b.shows("Nobody chose") }; fits(b)
        tv.verdict = FakeTv.Verdict.DROP_IN_MID_MESSAGE; b.press("Try again"); b.waitFor("other") { b.shows("That did not work") }; fits(b)
    }

    @Test fun `a changed TV is explained`() {
        val b = paired(); tv.certificate = app.tvremote.faketv.Certificate("another"); tv.cutConnections()
        b.waitFor("Setup is needed") { b.line == "Setup is needed. Please ask for help" }; b.picture("setup-needed")
        b.touch(b.all().first { it is MessageLine }, 5000); b.waitFor("why") { b.shows("The TV has changed") }; b.picture("setup-changed"); fits(b)
        b.press("Find the TV again"); b.waitFor("the offer", 20_000) { b.shows("Set up again") }; b.picture("find-changed"); fits(b)
        b.press("Set up again"); b.waitFor("connected") { b.shows("The TV is connected.") }
    }

    private fun mainAt(font: Float, wide: String): Bitmap {
        RuntimeEnvironment.setQualifiers(wide); RuntimeEnvironment.setFontScale(font)
        val b = Bench().start(); b.waitFor("a screen") { b.root.childCount > 0 }
        return b.picture("font-$font").also { b.close() }
    }

    @Test fun `the device's font size changes nothing`() {
        val normal = mainAt(1f, TAB_A9); val large = mainAt(2f, TAB_A9)
        assertTrue(normal.sameAs(large))
    }

    @Config(qualifiers = "w1200dp-h800dp-land-hdpi") @Test fun `in a wide window the same layout stands upright in the middle`() {
        val b = paired(); b.picture("wide"); fits(b)
        val (x, _) = b.middle(b.knob("Close this app")); assertEquals(b.activity.window.decorView.width / 2f, x, 2f)
    }

    @Test fun `a pressed button and a resting one look different`() {
        val b = paired(); val at = b.middle(b.knob("Netflix")); val still = b.picture("still")
        val event = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, at.first, at.second, 0)
        b.activity.dispatchTouchEvent(event); val pressed = b.picture("pressed")
        assertNotEquals(still.getPixel(at.first.toInt() - 150, at.second.toInt()), pressed.getPixel(at.first.toInt() - 150, at.second.toInt()))
        b.activity.dispatchTouchEvent(event.apply { action = android.view.MotionEvent.ACTION_CANCEL })
        val power = b.middle(b.knob("TV on / off")); tv.delayMs = 1200; b.press("TV on / off"); b.waitFor("resting") { b.app.shown?.powerResting == true }; Thread.sleep(200)
        val resting = b.picture("resting"); assertNotEquals(still.getPixel(power.first.toInt() - 170, power.second.toInt()), resting.getPixel(power.first.toInt() - 170, power.second.toInt()))
    }
}
