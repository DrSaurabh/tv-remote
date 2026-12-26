package app.tvremote

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Paint
import android.net.Uri
import android.view.View
import android.view.WindowManager
import app.tvremote.faketv.FakeTv
import app.tvremote.tv.Message
import app.tvremote.tv.OkWay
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

private const val OLD_TABLET = "w711dp-h1138dp-port-360dpi"
private const val TABLET = "w800dp-h1280dp-port-hdpi"
private const val PHONE = "w400dp-h889dp-port-504dpi"

abstract class WithTv {
    protected val tv = FakeTv()
    protected lateinit var bench: Bench

    @Before fun setTv() { TestApp.tv = tv; TestApp.startPairing = null; TestApp.later = 0; TestApp.wifi = Wifi("127.0.0.1", 24) }
    @After fun close() { if (::bench.isInitialized) bench.close(); tv.close() }

    /** Another TV beside the first, on the same ports. */
    protected fun secondTv() = tv.ports.let { FakeTv("127.0.0.3", detailsPort = it[0], remotePort = it[1], soundPort = it[2], wakePort = it[3]) }.apply { name = "The other TV" }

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
@Config(sdk = [29, 36, 37], qualifiers = TABLET)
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
            val more = name in listOf("Prime Video", "YouTube", "JioHotstar")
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
        b.activity.onBackPressed(); b.idle(); assertTrue("Back does not open Setup", b.shows("Then press Find the TV"))
        b.press("Find the TV"); b.waitFor("Wi-Fi") { b.shows("Turn on the Wi-Fi on this device, then try again.") }
        tv.power = FakeTv.Power.OFF
        b.app.changeWifi(Wifi("127.0.0.1", 24)); b.press("Try again"); b.waitFor("none", 20_000) { b.shows("No TV found. Turn the TV on with its own remote") }
    }

    @Test fun `Setup opens after five seconds on the message area, and only then`() {
        val b = paired(); val area = b.all().first { it is MessageLine }
        b.touch(area, 4900); assertTrue(b.shows("Netflix"))
        b.touch(area, 5000); assertTrue(b.shows("Test every button"))
        b.waitFor("the state") { b.shows("Connected. Last answer") }
        val state = b.all().filterIsInstance<Words>().first { "Last answer" in it.text }; state.text = "old"
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1100)); assertTrue("told anew each second", "Last answer" in state.text)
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
        b.press("It did not"); assertTrue("first press, then judge", b.shows("1 of 22"))
        b.press("Start again"); b.waitFor("the key") { tv.keys.lastOrNull() == "KEY_HOME" }; b.press("It worked")
        b.press("Right"); b.press("It did not"); assertTrue(b.shows("what did the TV do instead?")); b.press("Back"); assertTrue(b.shows("2 of 22"))
        b.press("Right"); b.press("It did not"); b.press("Nothing at all"); b.press("Skip")
        assertTrue(b.shows("4 of 22")); b.press("Stop the test")
        assertTrue(b.shows("1 worked, 1 did not, 20 were not tried")); assertTrue(b.shows("Did not work: Right"))
        val log = b.app.journal.newest(100).joinToString("\n")
        assertTrue(log, "name=Start again  answer=worked" in log && "name=Right  answer=did not work  instead=Nothing at all" in log && "name=Left  answer=skipped" in log)
        b.press("Back to Setup"); assertTrue(b.shows("Send the log"))
    }

    @Test fun `the test finds the way of OK that works, and the remote keeps to it`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Test every button"); repeat(5) { b.press("Skip") }
        b.press("OK"); b.waitFor("the first way") { tv.keys.lastOrNull() == "KEY_ENTER" }; b.press("It did not"); b.press("I am not sure"); assertTrue(b.shows("7 of 23")); Thread.sleep(350)
        b.press("OK, way 2"); b.waitFor("the second way") { tv.keys.lastOrNull() == "KEY_OK" }
        assertEquals("only a yes changes it", OkWay.ENTER, b.app.engine.okWay)
        b.press("It worked"); assertTrue(b.shows("8 of 23")); assertTrue("the other ways are left out", b.shows("The TV goes back one step."))
        b.waitFor("the choice") { b.app.engine.okWay == OkWay.OK }
        b.press("Stop the test"); assertTrue(b.shows("1 worked, 0 did not, 21 were not tried")); b.press("Back to Setup"); b.press("Back to the remote")
        Thread.sleep(350); b.press("OK"); b.waitFor("OK") { tv.keys.count { it == "KEY_OK" } == 2 }
        b.app.startNow(); assertEquals("also after a new start", OkWay.OK, b.app.engine.okWay)
    }

    @Test fun `numbers go to the TV and stay to be seen`() {
        val b = paired(); b.press("Numbers"); for (n in listOf("1", "0", "0", "7", "2")) b.press(n)
        b.waitFor("the numbers") { tv.keys.toList() == listOf("KEY_1", "KEY_0", "KEY_0", "KEY_7", "KEY_2") }; assertTrue("the last four", "0072" in b.texts())
        b.press("OK"); b.waitFor("OK") { tv.keys.last() == "KEY_ENTER" }
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(4100)); assertFalse("0072" in b.texts())
        tv.power = FakeTv.Power.STANDBY; b.waitFor("the line in the pop-up", 15_000) { "TV is off. Press TV on / off" in b.texts() }
        b.activity.onBackPressed(); b.idle(); assertTrue(b.shows("Netflix")); assertFalse(b.shows("Back to the remote"))
    }

    @Test fun `a note goes into the log, unless it is not wanted`() {
        val b = paired(); fun field() = b.all().filterIsInstance<android.widget.EditText>().single()
        b.press("Write a note"); field().setText("The picture froze.\nThen it went on."); b.press("Keep it"); assertTrue(b.shows("Netflix"))
        b.press("Write a note"); field().setText("not this one"); b.press("Do not keep it")
        b.touch(b.all().first { it is MessageLine }, 5000); b.press("Write a note"); field().setText("left with Back"); b.activity.onBackPressed(); b.idle()
        assertTrue(b.shows("Send the log")); b.press("Test every button"); b.press("Skip"); b.press("Right"); b.press("It did not"); b.press("Something else")
        field().setText("it went left"); b.press("Keep it"); assertTrue("the test goes on where it was", b.shows("3 of 22"))
        val log = b.app.journal.newest(100).joinToString("\n")
        for (words in listOf("about=the remote  kept=true  words=The picture froze. / Then it went on.", "about=Setup  kept=true  words=left with Back", "about=Right did something else  kept=true  words=it went left"))
            assertTrue("$words in\n$log", words in log)
        assertFalse("not this one" in log); assertTrue("kept=false  words=" in log)
    }

    @Test fun `Back in the test loses no answers`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Test every button"); b.press("Start again"); b.press("It worked")
        b.press("Right"); b.press("It did not"); b.activity.onBackPressed(); b.idle(); assertTrue(b.shows("2 of 22"))
        b.activity.onBackPressed(); b.idle(); assertTrue(b.shows("The test was stopped. 1 worked, 0 did not, 21 were not tried"))
        b.activity.onBackPressed(); b.idle(); assertTrue(b.shows("Test every button"))
    }

    @Test fun `after ten minutes away no pop-up is in the way, and a note half written is in the log`() {
        val b = paired(); b.press("Write a note"); b.all().filterIsInstance<android.widget.EditText>().single().setText("half a")
        b.leave(); assertEquals("before Android can end the app", "half a", b.app.draft.readText())
        b.back(); b.press("Do not keep it"); assertFalse(b.app.draft.exists()); assertFalse("not wanted means not in the log", b.app.journal.newest(100).any { "half a" in it })
        b.app.draft.writeText("half b"); b.app.startNow(); assertTrue(b.app.journal.newest(100).any { "about=unfinished  words=half b" in it }); assertFalse(b.app.draft.exists())
        b.press("Write a note"); assertTrue("ready to type", b.all().filterIsInstance<android.widget.EditText>().single().hasFocus()); b.leave()
        TestApp.later += 11 * 60 * 1000; b.back(); assertTrue(b.shows("Close this app")); assertTrue(b.all().none { it is Note })
        b.waitFor("a connection") { b.app.shown?.connected == true }; b.press("Numbers"); b.leave(); TestApp.later += 11 * 60 * 1000; b.back(); assertTrue(b.all().none { it is Numbers })
    }

    @Test fun `numbers that do not reach the TV are not shown`() {
        val b = paired(); tv.power = FakeTv.Power.STANDBY; b.press("Numbers"); b.waitFor("off", 15_000) { "TV is off. Press TV on / off" in b.texts() }
        val before = b.texts().count { it == "5" }; b.press("5"); assertEquals(before, b.texts().count { it == "5" }); assertTrue(tv.keys.isEmpty())
    }

    @Test fun `trying what is new tries each programme until one way works`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Try what is new"); assertTrue(b.shows("1 of 9"))
        b.press("Skip"); b.press("Numbers"); b.press("7"); b.press("Back to the test"); b.waitFor("the number") { "KEY_7" in tv.keys }; b.press("It worked")
        b.press("Next channel"); b.waitFor("the channel") { "KEY_CHUP" in tv.keys }; b.press("It worked"); repeat(3) { b.press("Skip") }
        b.press("Scam 1992"); b.waitFor("the first way") { tv.asked.size == 1 }; b.press("It did not"); b.press("Nothing at all")
        b.press("Scam 1992, way 2"); b.waitFor("the second way") { tv.asked.size == 2 }; b.press("It did not"); b.press("Nothing at all")
        b.press("Scam 1992, way 3"); b.waitFor("the third way") { tv.asked.size == 3 }; assertTrue(tv.asked[2], "ms.application.start" in tv.asked[2]); b.press("It worked")
        b.press("Sunflower"); b.waitFor("the other programme") { tv.asked.size == 4 }; b.press("It worked"); assertTrue(b.shows("The TV shows its Home screen.")); b.press("Skip")
        assertTrue(b.shows("Everything new has been tried. 4 worked, 0 did not, 5 were not tried"))
    }

    @Test fun `in the test, TV on never turns the TV off, nor TV off on`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Test every button")
        repeat(21) { b.press("Skip") }
        b.press("TV on"); b.waitFor("an answer") { b.shows("The TV is on") }
        assertFalse("KEY_POWER" in tv.keys); assertEquals(FakeTv.Power.ON, tv.power)
        b.press("Stop the test"); b.press("Back to Setup"); b.press("Test every button"); repeat(20) { b.press("Skip") }
        Thread.sleep(350); b.press("TV off"); b.waitFor("off") { b.shows("TV is off") }
        Thread.sleep(350); b.waitFor("the end") { !b.knob("TV off").resting }
        b.press("TV off"); Thread.sleep(700); b.waitFor("an answer") { b.app.shown?.powerResting == false && b.shows("TV is off") }
        assertEquals(1, tv.keys.count { it == "KEY_POWER" }); assertFalse(tv.power == FakeTv.Power.ON)
        b.press("It worked"); b.press("TV on"); b.waitFor("on") { b.shows("The TV is on") }
        b.press("It worked"); assertTrue(b.shows("Every button has been tried. 2 worked"))
    }

    @Test fun `first start with two TVs lets the person choose`() {
        secondTv().use { other ->
            bench = Bench().start(); val b = bench; b.waitFor("first start") { b.shows("Then press Find the TV") }
            b.press("Find the TV"); b.waitFor("the question", 20_000) { b.shows("Which TV is it?") }; assertTrue(b.shows(tv.name))
            b.press("The other TV"); b.waitFor("the remote", 20_000) { b.shows("Netflix") && b.app.shown?.connected == true }
            assertEquals(0, tv.connections); assertTrue(other.connections > 0)
        }
    }

    @Test fun `another TV replaces the known one only after a second question`() {
        secondTv().use { other ->
            val b = paired(); tv.power = FakeTv.Power.OFF; tv.cutConnections()
            b.touch(b.all().first { it is MessageLine }, 5000); b.press("Find the TV again")
            b.waitFor("the choice", 25_000) { b.shows("Or choose another TV") }
            b.doubleTap("The other TV"); assertTrue(b.shows("Use \"The other TV\" from now on?")); assertEquals(0, other.connections)
            fun closed() = b.app.journal.newest(400).count { "closed by the app" in it }
            other.verdict = FakeTv.Verdict.SAY_NOTHING; b.press("Yes, use this TV"); b.waitFor("the question on the TV") { other.connections == 1 }; Thread.sleep(500); val before = closed()
            b.press("Back to Setup"); b.waitFor("the end of the question", 5000) { closed() > before }; other.verdict = FakeTv.Verdict.ALLOW
            b.press("Find the TV again"); b.waitFor("the choice", 25_000) { b.shows("Or choose another TV") }; b.press("The other TV")
            b.press("No, keep the old one"); assertTrue(b.shows("Or choose another TV")); assertEquals(tv.duid, FileStore(b.app, b.app.journal).pairing?.duid)
            b.press("The other TV"); b.press("Yes, use this TV"); b.waitFor("the new TV") { b.shows("The TV is connected.") }
            assertEquals(other.duid, FileStore(b.app, b.app.journal).pairing?.duid)
        }
    }

    @Test fun `a double tap does not press what has just appeared`() {
        val b = paired()
        b.doubleTap("More apps"); assertTrue(b.shows("Prime Video")); Thread.sleep(300); assertEquals(0, tv.launched.size)
        b.doubleTap("Prime Video"); b.waitFor("Prime Video") { tv.launched.size == 1 }; assertFalse("the pop-up stays closed", b.shows("JioHotstar"))
        b.press("More apps"); b.doubleTap("JioHotstar"); b.waitFor("JioHotstar") { tv.launched.size == 2 }; Thread.sleep(300); assertEquals(0, tv.keys.size)
        b.touch(b.all().first { it is MessageLine }, 5000); b.doubleTap("Back to the remote", 5); assertTrue(b.shows("Netflix")); assertFalse(b.activity.isFinishing)
        val looper = shadowOf(android.os.Looper.getMainLooper())
        b.press("More apps"); looper.idleFor(java.time.Duration.ofSeconds(5)); b.activity.onBackPressed(); b.idle(); looper.idleFor(java.time.Duration.ofMillis(300))
        b.touch(b.knob("More apps")); assertTrue("a new press at the same place counts", b.shows("Prime Video")); b.press("Back to the remote")
        b.doubleTap("Up"); b.waitFor("an ordinary double tap still counts twice") { tv.keys.count { it == "KEY_UP" } == 2 }
    }

    @Test fun `first start with the wrong TV chosen finds the way back, and the log tells of it`() {
        secondTv().use { other ->
            other.verdict = FakeTv.Verdict.REFUSE
            bench = Bench().start(); val b = bench; b.waitFor("first start") { b.shows("Then press Find the TV") }
            b.press("Find the TV"); b.waitFor("the question", 20_000) { b.shows("Which TV is it?") }
            b.press("The other TV"); b.waitFor("no") { b.shows("The TV said no") }
            b.press("Look for the TV again"); b.waitFor("the question again", 20_000) { b.shows("Which TV is it?") }
            b.press(tv.name); b.waitFor("the remote") { b.shows("Netflix") }
            val log = b.app.journal.newest(200).joinToString("\n")
            for (page in listOf("start", "looking", "which", "choose Allow", "refused")) assertTrue(page, "page=$page" in log)
            assertFalse(tv.name in log); assertFalse(other.name in log)
        }
    }

    @Test fun `after ten minutes away an app without a TV still shows its first page`() {
        bench = Bench().start(); val b = bench; b.waitFor("first start") { b.shows("Then press Find the TV") }
        b.leave(); TestApp.later += 11 * 60_000; b.back(); assertTrue(b.shows("Then press Find the TV"))
    }

    @Test fun `after ten minutes away the remote is back, not Setup`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000); b.press("Test every button")
        b.leave(); TestApp.later += 9 * 60_000; b.back(); assertTrue(b.shows("1 of 22"))
        b.leave(); TestApp.later += 10 * 60_000; b.back(); assertTrue(b.shows("Netflix"))
        b.waitFor("a connection") { b.app.shown?.connected == true }
    }

    @Test fun `an old window that stops late does not cut off the new one`() {
        val b = paired(); val new = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
        new.setup(); b.idle(); b.leave()
        Thread.sleep(500); b.idle(); assertEquals(true, b.app.shown?.connected)
        new.pause().stop(); b.waitFor("no connection") { b.app.shown?.connected == false }; new.destroy()
    }

    @Test fun `the pairing outlives the app`() {
        bench = Bench().start(); val b = bench; b.waitFor("first start") { b.shows("Then press Find the TV") }
        b.press("Find the TV"); b.waitFor("the remote", 20_000) { b.shows("Netflix") }; b.waitFor("a connection") { b.app.shown?.connected == true }
        Thread.sleep(1050); b.press("TV on / off"); b.waitFor("off") { b.line == "TV is off. Press TV on / off" }; b.press("TV on / off")
        b.waitFor("the change is written down") { FileStore(b.app, b.app.journal).change != null }
        assertEquals(tv.token, FileStore(b.app, b.app.journal).pairing?.token)
        b.waitFor("on") { b.line == "The TV is on" }
        b.leave(); b.waitFor("no connection") { b.app.shown?.connected == false }
        val before = tv.deviceNames.size; tv.allowsNewDevices = false; b.app.startNow(); b.back()                             // a new engine, as after a new start of the app
        b.waitFor("the same TV without asking") { tv.deviceNames.size > before && b.app.shown?.connected == true && b.shows("Netflix") }
    }

    @Test fun `leaving "Find the TV" half-way gives the remote back`() {
        val b = paired(); b.touch(b.all().first { it is MessageLine }, 5000)
        tv.verdict = FakeTv.Verdict.SAY_NOTHING; b.press("Find the TV again")
        b.waitFor("the question") { b.app.journal.newest(20).any { "waiting for the TV" in it } }; b.waitFor("no connection", 500) { b.app.shown?.connected == false }
        tv.verdict = FakeTv.Verdict.ALLOW; b.press("Back to Setup"); b.press("Back to the remote"); b.waitFor("a connection", 3000) { b.app.shown?.connected == true }
    }

    @Test fun `a press vibrates, a long hold says what it is for`() {
        val b = paired(); val motor = shadowOf(b.app.getSystemService(android.os.Vibrator::class.java)); motor.setHasVibrator(true)
        assertEquals(0, motor.milliseconds); b.press("Up"); assertEquals(30, motor.milliseconds)
        val area = b.all().first { it is MessageLine }; val at = b.middle(area); val looper = shadowOf(android.os.Looper.getMainLooper())
        fun send(action: Int) = b.activity.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, action, at.first, at.second, 0))
        b.waitFor("an empty line") { b.line == null }
        send(android.view.MotionEvent.ACTION_DOWN); looper.idleFor(java.time.Duration.ofMillis(1900)); Thread.sleep(100); b.idle(); assertNull(b.line)
        looper.idleFor(java.time.Duration.ofMillis(200)); b.waitFor("the hint") { b.line == "Keep holding for Setup" }
        send(android.view.MotionEvent.ACTION_UP); b.waitFor("nothing again") { b.line == null }; assertTrue(b.shows("Netflix"))
        fun later(action: Int) = b.activity.dispatchTouchEvent(android.view.MotionEvent.obtain(9000, 9000, action, at.first, at.second, 0))
        later(android.view.MotionEvent.ACTION_DOWN); looper.idleFor(java.time.Duration.ofMillis(2100)); b.waitFor("the hint again") { b.line == "Keep holding for Setup" }
        later(android.view.MotionEvent.ACTION_CANCEL); looper.idleFor(java.time.Duration.ofSeconds(6)); assertTrue("Android took the finger away", b.shows("Netflix"))
    }

    @Test fun `the pop-up hides the remote from a screen reader, and the sheet keeps clear of Android's bars`() {
        val b = paired(); val main = b.all().first { it is MainScreen }
        b.press("More apps"); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, main.importantForAccessibility)
        b.press("Back to the remote"); assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, main.importantForAccessibility)
        if (android.os.Build.VERSION.SDK_INT < 30) return
        b.root.dispatchApplyWindowInsets(android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(1, 20, 3, 40)).build())
        assertEquals(listOf(1, 20, 3, 40), b.root.run { listOf(paddingLeft, paddingTop, paddingRight, paddingBottom) })
    }

    @Test fun `waking calls everybody in the Wi-Fi's own range`() {
        assertEquals(listOf("255.255.255.255", "192.0.2.255"), RemoteApp.wakeTargets(Wifi("192.0.2.5", 24)))
        assertEquals(listOf("255.255.255.255", "198.51.101.255"), RemoteApp.wakeTargets(Wifi("198.51.100.7", 23)))
        assertEquals(listOf("255.255.255.255"), RemoteApp.wakeTargets(null))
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
@Config(sdk = [36], qualifiers = TABLET)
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
        b.press("Numbers"); b.press("1"); b.press("0"); b.press("2"); b.picture("$device-numbers"); fits(b); b.press("Back to the remote")
        b.press("Write a note"); b.picture("$device-note"); fits(b); b.press("Do not keep it")
        val main = b.all().first { it is MainScreen }
        for (knob in b.all(main).filterIsInstance<Knob>()) assertFitsInside(b, knob)
        b.touch(b.all().first { it is MessageLine }, 5000)
        b.waitFor("the state") { b.shows("Connected") }; b.picture("$device-setup"); fits(b)
        b.press("Test every button"); b.press("Start again"); Thread.sleep(200); b.picture("$device-test"); fits(b)
        b.press("It did not"); b.picture("$device-test-what-then"); fits(b); b.press("Back")
        repeat(5) { b.press("Skip") }; fits(b); b.press("OK"); b.press("It did not"); b.press("Nothing at all"); fits(b); b.picture("$device-test-ok")
        b.press("Stop the test"); b.picture("$device-test-end"); fits(b); b.press("Back to Setup")
        b.press("Try what is new"); repeat(7) { fits(b); b.press("Skip") }; b.picture("$device-test-new"); fits(b); b.press("Skip"); b.press("Stop the test"); b.press("Back to Setup")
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
        inside(b)
    }

    private fun assertFitsInside(b: Bench, view: View) {
        val (x, y) = b.middle(view)
        val root = b.activity.window.decorView
        val scale = (view.parent as View).scaleX
        assertTrue("${view.contentDescription}", x - view.width * scale / 2 >= -1 && x + view.width * scale / 2 <= root.width + 1 && y - view.height * scale / 2 >= -1 && y + view.height * scale / 2 <= root.height + 1)
    }

    @Test fun `tour of a new tablet`() = tour("tablet")
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi") @Test fun `tour at the size of the agreed pictures`() = tour("design")
    @Config(qualifiers = OLD_TABLET) @Test fun `tour of an older tablet`() = tour("older")
    @Config(qualifiers = PHONE) @Test fun `tour of a tall phone`() = tour("phone")

    @Test fun `every page of finding the TV fits`() {
        bench = Bench().start(); val b = bench
        b.waitFor("first start") { b.shows("Then press") }; b.picture("first-start"); fits(b)
        tv.verdict = FakeTv.Verdict.REFUSE
        b.press("Find the TV"); b.waitFor("no", 20_000) { b.shows("The TV said no") }; b.picture("first-refused"); fits(b)
        tv.verdict = FakeTv.Verdict.TIME_OUT; b.press("Try again"); b.waitFor("nobody") { b.shows("Nobody chose") }; fits(b)
        tv.verdict = FakeTv.Verdict.DROP_IN_MID_MESSAGE; b.press("Try again"); b.waitFor("other") { b.shows("That did not work") }; fits(b)
    }

    @Test fun `choosing another TV fits, also with the longest name`() {
        secondTv().use { other ->
            other.name = "W".repeat(60)
            val b = paired(); tv.power = FakeTv.Power.OFF; tv.cutConnections()
            b.touch(b.all().first { it is MessageLine }, 5000); b.press("Find the TV again")
            b.waitFor("the choice", 25_000) { b.shows("Or choose another TV") }; b.picture("find-another"); fits(b)
            b.press("W".repeat(40)); b.picture("find-another-sure"); fits(b)
        }
    }

    /** Our own words fit into their buttons whole. Only a TV's name may be cut short. */
    private fun inside(b: Bench) = b.all().filterIsInstance<Knob>().forEach { assertTrue("${it.contentDescription} is cut short", it.fits || "WWW" in it.contentDescription) }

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
        val normal = mainAt(1f, TABLET); val large = mainAt(2f, TABLET)
        assertTrue(normal.sameAs(large))
    }

    @Config(qualifiers = "w1200dp-h800dp-land-hdpi") @Test fun `in a wide window the same layout stands upright in the middle`() {
        val b = paired(); b.picture("wide"); fits(b)
        val (x, _) = b.middle(b.knob("Pause")); assertEquals(b.activity.window.decorView.width / 2f, x, 2f)
    }

    @Test fun `words that change are drawn anew`() {
        val words = Words(org.robolectric.RuntimeEnvironment.getApplication(), "Connected.", 28f).apply { layout(0, 0, 400, 60) }
        fun drawn() = android.graphics.Bitmap.createBitmap(400, 60, android.graphics.Bitmap.Config.ARGB_8888).also { words.draw(android.graphics.Canvas(it)) }
        val before = drawn(); assertTrue(before.sameAs(drawn())); shadowOf(words).clearWasInvalidated()
        words.text = "No answer yet."; assertTrue(shadowOf(words).wasInvalidated()); assertFalse(before.sameAs(drawn()))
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
