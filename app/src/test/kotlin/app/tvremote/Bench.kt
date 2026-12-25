package app.tvremote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import app.tvremote.faketv.FakeTv
import app.tvremote.tv.AddressRule
import app.tvremote.tv.Pairing
import app.tvremote.tv.Ports
import app.tvremote.tv.Wifi
import org.junit.Assert.fail
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.io.File

/** The app with a simulated TV on this computer's own addresses. */
class TestApp : RemoteApp() {
    override fun rule(wifi: Wifi) = object : AddressRule {
        override fun allows(ip: String) = ip in TVS
        override fun allowsWake(ip: String) = ip in TVS
    }
    override val ports get() = tv.ports.let { Ports(it[0], it[1], it[2], it[3]) }
    override fun clock() = System.nanoTime() / 1_000_000 + later
    override fun watchWifi() = wifiIs(null, wifi)
    fun changeWifi(now: Wifi?) = wifiIs(null, now)

    /** Robolectric makes the application before the test can say how it should be, so the test starts it. */
    override fun begin() = Unit
    fun startNow() {
        startPairing?.let { File(noBackupFilesDir.apply { mkdirs() }, "pairing.json").writeText(it.toJson()) }
        super.begin()
    }

    companion object {
        private val TVS = setOf("127.0.0.2", "127.0.0.3")
        /** Milliseconds that the clock is ahead: time that a test does not wait for. */
        @Volatile var later = 0L
        lateinit var tv: FakeTv
        var startPairing: Pairing? = null
        var wifi: Wifi? = Wifi("127.0.0.1", 24)
        fun paired(tv: FakeTv) = Pairing("127.0.0.2", tv.duid, tv.mac, "SIM55", tv.token, app.tvremote.tv.TvTls.fingerprint(tv.certificate.x509.encoded), "127.0.0.0/24")
    }
}

/** Drives the real activity as a person would. */
class Bench(private val controller: ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java)) {
    val activity: MainActivity get() = controller.get()
    val app get() = activity.application as TestApp
    private var begun = false
    val root: ViewGroup get() = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup

    fun start(): Bench { if (!begun) { begun = true; app.startNow() }; controller.setup(); idle(); return this }
    fun leave() { controller.pause().stop(); idle() }
    fun back() { controller.restart().start().resume(); idle() }
    fun idle() = shadowOf(Looper.getMainLooper()).idle()

    fun waitFor(what: String, ms: Long = 10_000, yes: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (true) {
            idle()
            if (yes()) return
            if (System.nanoTime() > end) fail("waited in vain for: $what. On the screen: ${texts()}\n" + app.journal.newest(40).joinToString("\n"))
            Thread.sleep(10)
        }
    }

    fun all(view: View = root): List<View> = listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    fun texts() = all().mapNotNull { (it as? Words)?.text ?: (it as? Knob)?.contentDescription }
    fun shows(text: String) = texts().any { text in it }
    fun knob(name: String): Knob = all().filterIsInstance<Knob>().lastOrNull { it.contentDescription == name } ?: error("no button $name in ${texts()}")
    val line: String? get() = all().filterIsInstance<MessageLine>().firstOrNull()?.message?.text?.replace('\n', ' ')

    /** A finger in the middle of the button: it goes through the window, so a covered button is not reached. */
    fun touch(view: View, holdMs: Long = 0) {
        val at = middle(view); val down = SystemClock.uptimeMillis()
        fun send(action: Int) = activity.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.first, at.second, 0))
        send(MotionEvent.ACTION_DOWN)
        if (holdMs > 0) shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(holdMs))
        send(MotionEvent.ACTION_UP); idle()
    }
    /** After a pause, so that it is never the second tap of a double tap. */
    fun press(name: String) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700)); touch(knob(name)) }
    /** Two or more taps at one place, 150 ms apart. */
    fun doubleTap(name: String, taps: Int = 2) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700)); val at = middle(knob(name))
        repeat(taps) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) activity.dispatchTouchEvent(MotionEvent.obtain(down, down, action, at.first, at.second, 0))
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(150)); Thread.sleep(150)
        }
        idle()
    }

    fun middle(view: View): Pair<Float, Float> {
        val points = floatArrayOf(view.width / 2f, view.height / 2f)
        var now: View? = view
        while (now != null) {
            now.matrix.mapPoints(points); points[0] += now.left.toFloat(); points[1] += now.top.toFloat()
            now = now.parent as? View
        }
        return points[0] to points[1]
    }

    fun picture(name: String): Bitmap {
        idle()
        val window = activity.window.decorView
        val bitmap = Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888)
        window.draw(Canvas(bitmap))
        val folder = File(System.getProperty("pictures")!!).apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bitmap
    }

    fun close() { controller.pause().stop().destroy(); idle() }
}
