package app.tvremote

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Network
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import app.tvremote.faketv.FakeTv
import app.tvremote.tv.AddressRule
import app.tvremote.tv.HomeRule
import app.tvremote.tv.Ports
import app.tvremote.tv.Wifi
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Starts the app with a simulated TV that runs in the same process. */
class Runner : AndroidJUnitRunner() {
    override fun newApplication(loader: ClassLoader, name: String, context: Context): Application =
        super.newApplication(loader, EmulatorApp::class.java.name, context)
}

class EmulatorApp : RemoteApp() {
    /** What the device's own Wi-Fi was reported to be. The app under test is told another one. */
    @Volatile var realWifi: Wifi? = null
    @Volatile var firstWifi: Wifi? = null
    override fun rule(wifi: Wifi) = object : AddressRule {
        override fun allows(ip: String) = ip == "127.0.0.2"
        override fun allowsWake(ip: String) = ip == "127.0.0.2"
    }
    override val ports get() = tv.ports.let { Ports(it[0], it[1], it[2], it[3]) }
    override fun begin() = Unit
    override fun wifiIs(through: Network?, now: Wifi?) {
        realWifi = now; if (firstWifi == null) firstWifi = now
        super.wifiIs(null, if (now == null && firstWifi != null) null else Wifi("127.0.0.1", 24))
    }
    fun startNow() { super.begin(); super.wifiIs(null, Wifi("127.0.0.1", 24)) }
    companion object { lateinit var tv: FakeTv }
}

/** On a real Android with real touches: first start, pairing, and every button. One long visit, as a person would. */
class EmulatorTest {
    private val device: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = device.targetContext.applicationContext as EmulatorApp
    private val tv = FakeTv()
    private lateinit var activity: MainActivity

    private fun <T> onScreen(ask: () -> T): T { var answer: T? = null; device.runOnMainSync { answer = ask() }; @Suppress("UNCHECKED_CAST") return answer as T }
    private fun all(view: View): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private val root get() = activity.findViewById<View>(android.R.id.content)
    private fun texts() = onScreen { all(root).mapNotNull { (it as? Words)?.text ?: (it as? Knob)?.contentDescription?.toString() } }
    private fun line() = onScreen { all(root).filterIsInstance<MessageLine>().firstOrNull()?.message?.text?.replace('\n', ' ') }

    private fun waitFor(what: String, ms: Long = 20_000, yes: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!yes()) {
            if (SystemClock.uptimeMillis() > end) { picture("failed"); fail("waited in vain for: $what. On the screen: ${texts()}, line ${line()}\n" + app.journal.newest(60).joinToString("\n")) }
            SystemClock.sleep(30)
        }
    }
    private fun shows(text: String) = waitFor("the words $text") { texts().any { text in it } }

    private val screenSize by lazy { String(shell("wm size")) }

    private fun touch(holdMs: Long = 60, which: (View) -> Boolean) {
        waitFor("a view to touch") { onScreen { all(root).any(which) } }
        device.waitForIdleSync()
        val place = onScreen {
            val view = all(root).last(which)
            val at = IntArray(2).also(view::getLocationOnScreen)
            val scale = (view.parent as View).scaleX
            at[0] + view.width * scale / 2 to at[1] + view.height * scale / 2
        }
        val down = SystemClock.uptimeMillis()
        fun send(action: Int) = device.sendPointerSync(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, place.first, place.second, 0))
        try { send(MotionEvent.ACTION_DOWN) } catch (error: IllegalArgumentException) {
            val own = activity.window.decorView; val at = IntArray(2).also(own::getLocationOnScreen)
            val windows = String(shell("dumpsys input")).lines().dropWhile { "Windows:" !in it }.filter { "name=" in it || "frame=" in it }.take(24)
            throw AssertionError("The touch at $place met another window. The app says it is at ${at.toList()}, ${own.width}x${own.height}, on $screenSize\n" + windows.joinToString("\n") { it.take(330) }, error)
        }
        SystemClock.sleep(holdMs); send(MotionEvent.ACTION_UP)
        device.waitForIdleSync()
    }
    private fun press(name: String) { touch { it is Knob && it.contentDescription == name && it.isEnabled }; SystemClock.sleep(700) }

    private fun back() { device.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); device.waitForIdleSync() }
    private fun shell(command: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(device.uiAutomation.executeShellCommand(command)).use { it.readBytes() }

    private fun picture(name: String) {
        device.waitForIdleSync(); SystemClock.sleep(300)
        val folder = File(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return).apply { mkdirs() }
        val shot = device.uiAutomation.takeScreenshot() ?: return
        File(folder, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun everything() {
        EmulatorApp.tv = tv
        app.startNow()
        activity = device.startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        shows("Then press Find the TV"); picture("1-first-start")
        tv.delayMs = 1500
        press("Find the TV"); shows("Now choose Allow on the TV"); picture("2-choose-allow")
        shows("Netflix"); tv.delayMs = 0
        waitFor("a connection") { app.shown?.connected == true }; SystemClock.sleep(1100); picture("3-main")

        val keys = linkedMapOf("Volume up" to "KEY_VOLUP", "Volume down" to "KEY_VOLDOWN", "Up" to "KEY_UP", "Down" to "KEY_DOWN", "Left" to "KEY_LEFT", "Right" to "KEY_RIGHT",
            "OK" to "KEY_ENTER", "Go back" to "KEY_RETURN", "Pause" to "KEY_PAUSE", "Play" to "KEY_PLAY", "Start again" to "KEY_HOME", "Mute" to "KEY_MUTE")
        for ((name, key) in keys) { val before = tv.keys.size; press(name); waitFor(name) { tv.keys.size == before + 1 }; assertEquals(name, key, tv.keys.last()) }
        shows("Unmute"); picture("4-muted")
        for (name in listOf("Netflix", "YouTube", "JioHotstar", "SonyLIV", "Prime Video", "Samsung TV Plus", "ZEE5")) {
            if (name in listOf("Prime Video", "YouTube", "JioHotstar")) { press("More apps"); if (name == "YouTube") picture("5-more-apps") }
            val before = tv.launched.size; press(name); waitFor(name) { tv.launched.size == before + 1 && line() == "Opening $name" }
        }
        press("Numbers"); press("4"); press("2"); waitFor("the numbers") { tv.keys.takeLast(2) == listOf("KEY_4", "KEY_2") }; picture("5a-numbers"); press("Back to the remote")
        press("Write a note"); SystemClock.sleep(1500); device.sendStringSync("seen"); picture("5b-note"); press("Keep it"); shows("Netflix")
        waitFor("the note in the log") { app.journal.newest(40).any { "words=seen" in it.lowercase() } }
        press("TV on / off"); waitFor("off") { line() == "TV is off. Press TV on / off" }; picture("6-off")
        press("TV on / off"); waitFor("on") { line() == "The TV is on" }

        press("More apps"); back(); waitFor("the pop-up to close") { texts().none { it == "Prime Video" } }
        back(); SystemClock.sleep(500); assertFalse("Back never leaves the remote", activity.isFinishing); shows("Netflix")
        touch(5400) { it is MessageLine }; shows("Test every button"); waitFor("the state") { texts().any { "Connected. Last answer" in it } }; picture("7-setup")
        press("Test every button"); shows("1 of 22"); press("Start again"); press("It worked"); shows("2 of 22"); picture("8-test"); press("Stop the test"); shows("1 worked"); press("Back to Setup")
        press("Find the TV again"); shows("The TV is connected."); picture("8a-found"); press("Done")
        press("Send the log"); waitFor("Android's share menu") { !onScreen { activity.hasWindowFocus() } }; SystemClock.sleep(1500); picture("8b-share")
        val sent = app.contentResolver.openInputStream(android.net.Uri.parse("content://${app.packageName}.log/" + File(app.cacheDir, "sent-log").list()!!.single()))!!.use { it.readBytes() }
        assertTrue("the file can be read through the provider", sent.size > 1000)
        device.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        waitFor("the app in front again") { onScreen { activity.hasWindowFocus() } }

        press("Look at the log"); SystemClock.sleep(1000); picture("9-log"); press("Back to Setup")

        val log = LogProvider.build(app).readText()
        for (secret in listOf(tv.token, tv.mac, tv.duid.removePrefix("uuid:"), tv.name)) assertFalse("the log holds something private", log.contains(secret, ignoreCase = true))
        press("Back to the remote")
        waitFor("the device's own Wi-Fi") { app.realWifi != null }
        shell("svc wifi disable"); waitFor("the lost Wi-Fi to be noticed", 60_000) { app.realWifi == null && line() == "Turn on the Wi-Fi on this device" }; picture("10-no-wifi")
        shell("svc wifi enable"); waitFor("the Wi-Fi to be back", 90_000) { app.realWifi != null && app.shown?.connected == true && line() == null }

        press("Close this app"); waitFor("the end") { activity.isFinishing }
        waitFor("the app to leave the recent list") { app.getSystemService(android.app.ActivityManager::class.java).appTasks.none { it.taskInfo.baseIntent.component?.className == MainActivity::class.java.name } }

        // The device's own Wi-Fi was seen, and the real rule works with it.
        waitFor("the device's own Wi-Fi") { app.firstWifi != null }
        val wifi = app.firstWifi!!
        assertFalse(HomeRule(wifi).allows(wifi.address)); assertFalse(HomeRule(wifi).allows("127.0.0.2")); assertEquals(2, RemoteApp.wakeTargets(wifi).size)
    }
}
