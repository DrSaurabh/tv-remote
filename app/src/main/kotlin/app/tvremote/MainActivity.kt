package app.tvremote

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import app.tvremote.tv.View as Shown
import kotlin.math.abs

/** The one window. It shows one screen at a time, and the pop-up over the remote. */
class MainActivity : Activity(), Turning {
    private val app get() = application as RemoteApp
    private lateinit var root: FrameLayout
    private var screen: View? = null
    private var popup: View? = null
    private var leftAt: Long? = null
    private val main = Handler(Looper.getMainLooper())
    private val letSleep = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(null)
        root = FrameLayout(this).apply { setBackgroundColor(Ink.PAPER) }
        root.setOnApplyWindowInsetsListener { view, insets -> fitBetweenBars(view, insets) }
        setContentView(root)
        app.watcher = ::show
        app.shown?.let(::show)
        onUserInteraction()
    }

    override fun onStart() {
        super.onStart()
        // Whoever comes back after a while finds the remote, not a page of Setup that somebody left open.
        val away = leftAt?.let { app.clock() - it } ?: 0
        if (away >= FORGET_SETUP && app.shown?.paired == true && screen != null && (screen !is MainScreen || popup != null)) remote()
        app.cameToFront(this)
    }

    override fun onStop() { (popup as? Note)?.saveDraft(); leftAt = app.clock(); app.wentBack(this); super.onStop() }

    override fun onDestroy() {
        main.removeCallbacks(letSleep)
        if (app.watcher == ::show) app.watcher = null
        super.onDestroy()
    }

    /** Android's own bars stay where they are, and the sheet fits between them. */
    @Suppress("DEPRECATION")
    private fun fitBetweenBars(view: View, insets: WindowInsets): WindowInsets {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        } else view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        return insets
    }

    /** The screen stays on for 10 minutes after the last press, then the device decides. */
    override fun onUserInteraction() {
        super.onUserInteraction()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.removeCallbacks(letSleep)
        main.postDelayed(letSleep, SCREEN_ON)
    }

    // ------------------------------------------------------------ a double tap

    private var turnedAt = Long.MIN_VALUE / 2
    private var lastTap = 0f to 0f
    private var lastTapAt = Long.MIN_VALUE / 2
    private var burstAt = Long.MIN_VALUE / 2      // the first of several quick taps at one place
    private var swallowing = false

    override fun turned() { turnedAt = SystemClock.uptimeMillis() }

    /** Quick taps at one place are meant for what stood there at the first: they do not press what has appeared since. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val near = SAME_PLACE * resources.displayMetrics.density
            val again = event.eventTime - lastTapAt < DOUBLE_TAP && abs(event.x - lastTap.first) < near && abs(event.y - lastTap.second) < near
            if (!again) burstAt = event.eventTime
            swallowing = again && turnedAt >= burstAt
            lastTap = event.x to event.y; lastTapAt = event.eventTime
        }
        if (swallowing && event.actionMasked == MotionEvent.ACTION_DOWN) app.journal.note("touch", "ignored" to "a quick tap after the page changed")
        return swallowing || super.dispatchTouchEvent(event)
    }

    // ------------------------------------------------------------ screens

    private fun go(next: View) {
        app.journal.note("screen", "shown" to next.javaClass.simpleName)
        closePopup()
        turned()
        root.removeAllViews()
        screen = next
        root.addView(next, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        app.shown?.let(::show)
    }

    private fun show(now: Shown) {
        if (screen == null) return if (now.paired) remote() else firstStart()
        (popup as? Numbers)?.show(now)
        when (val it = screen) {
            is MainScreen -> it.show(now)
            is SetupScreen -> it.show(now)
            is TestScreen -> it.show(now)
        }
    }

    private fun remote() = go(MainScreen(this, app.engine, { open(MoreApps(this, app.engine, ::closePopup)) }, { numbers("Back to the remote") }, ::setup,
        if (BuildConfig.DEBUG) ({ note("the remote") }) else null, ::close))
    private fun firstStart() = go(FindScreen(this, app.engine, app.journal, true, ::sendLog, ::remote))
    private fun setup() = go(SetupScreen(this, { go(FindScreen(this, app.engine, app.journal, false, ::sendLog, ::setup)) },
        { test(false) }, if (BuildConfig.DEBUG) ({ test(true) }) else null,
        ::sendLog, { go(LogScreen(this, app, ::setup)) }, { note("Setup") }, ::remote))
    private fun test(news: Boolean) = go(TestScreen(this, app.engine, app.journal, news, { numbers("Back to the test") }, ::note, ::sendLog, ::setup))
    private fun numbers(back: String) = open(Numbers(this, app.engine, back, ::closePopup))
    /** [about] tells the log where the person was. */
    private fun note(about: String) = open(Note(this, app.journal, about, app.draft, ::closePopup))

    private fun open(new: View) {
        if (popup != null) return
        app.journal.note("screen", "shown" to new.javaClass.simpleName)
        turned()
        popup = new
        app.shown?.let(::show)
        screen?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        root.addView(popup, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    private fun closePopup() {
        val open = popup ?: return
        popup = null
        app.journal.note("screen", "closed" to open.javaClass.simpleName)
        turned()
        root.removeView(open)
        screen?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /** "Close this app": waits until a power change has ended, then leaves the recent list too. */
    private fun close() = app.engine.askToClose { main.post { finishAndRemoveTask() } }

    /** The device's own Back never leaves the remote by accident. */
    @Suppress("OVERRIDE_DEPRECATION", "MissingSuperCall")
    override fun onBackPressed() {
        app.journal.note("press", "button" to "the device's Back")
        when {
            popup != null -> closePopup()
            screen is SetupScreen -> remote()
            screen is TestScreen -> (screen as TestScreen).back()
            screen is LogScreen -> setup()
            screen is FindScreen && app.shown?.paired == true -> setup()
        }
    }

    // ------------------------------------------------------------ the log

    private var sending = false

    private fun sendLog() {
        if (sending) return
        sending = true
        app.journal.note("log", "state" to "to be sent")
        Thread {
            val file = try { LogProvider.build(app) } catch (error: java.io.IOException) { app.journal.trouble("the log could not be built", error); null }
            main.post {
                sending = false
                if (isDestroyed) return@post
                if (file == null) Toast.makeText(this, "That did not work. Is this device full?", Toast.LENGTH_LONG).show()
                else startActivity(LogProvider.share(this, file))
            }
        }.start()
    }

    private companion object {
        const val SCREEN_ON = 10 * 60 * 1000L
        const val DOUBLE_TAP = 600L
        const val SAME_PLACE = 48
        const val FORGET_SETUP = 10 * 60 * 1000L
    }
}
