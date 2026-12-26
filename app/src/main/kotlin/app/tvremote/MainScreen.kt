package app.tvremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import app.tvremote.tv.Engine
import app.tvremote.tv.Key
import app.tvremote.tv.Message
import app.tvremote.tv.TvApp
import app.tvremote.tv.View as Shown

/** The only screen for everyday use. Places and sizes are those of design/screen-main.html. */
@SuppressLint("ViewConstructor")
class MainScreen(context: Context, engine: Engine, more: () -> Unit, numbers: () -> Unit, setup: () -> Unit, note: (() -> Unit)?, close: () -> Unit) : Sheet(context) {
    private val power: Knob
    private val mute: Knob
    private val pause: Knob
    private val line: MessageLine

    init {
        fun app(app: TvApp, x: Int, y: Int, name: String, look: Look) = put(Knob(context, name, look) { engine.press(app) }, x, y, 368, 118)
        fun key(key: Key, spoken: String, x: Double, y: Double, w: Double, h: Double, look: Look, words: String = "", sign: Sign? = null) =
            put(Knob(context, words, look, sign, spoken) { engine.press(key) }, x, y, w, h)

        power = put(Knob(context, "TV on / off", Look(Ink.RED, Ink.WHITE, 40f, signSize = 48f, gap = 18f), Sign.POWER) { engine.pressPower() }, 24, 24, 368, 116)
        line = put(MessageLine(context, { engine.holding(it) }, setup), 408, 24, 368, 116)

        app(TvApp.NETFLIX, 24, 158, "Netflix", Look(Color.parseColor("#1C1C1C"), Ink.WHITE, 44f))
        app(TvApp.SONYLIV, 408, 158, "SonyLIV", Look(Color.parseColor("#6A2C8C"), Ink.WHITE, 44f))
        app(TvApp.ZEE5, 24, 292, "ZEE5", Look(Color.parseColor("#7A1F5C"), Ink.WHITE, 44f))
        app(TvApp.TVPLUS, 408, 292, "Samsung TV Plus", Look(Color.parseColor("#0F5E9C"), Ink.WHITE, 40f))
        put(Knob(context, "More apps", Look(Ink.CARD, Ink.BLACK, 38f)) { more() }, 24, 426, 368, 86)
        put(Knob(context, "Numbers", Look(Ink.CARD, Ink.BLACK, 38f)) { numbers() }, 408, 426, 368, 86)

        put(Panel(context, Ink.YELLOW, 28f), 24, 530, 232, 482)
        put(Words(context, "Volume", 46f, true, centred = true, spacing = 1.1f), 38, 544, 204, 51)
        val dark = Look(Ink.BLACK, Ink.WHITE, 46f, 20f, signSize = 96f)
        val third = (482 - 28 - 50.6 - 36) / 3
        fun row(n: Int) = 544 + 50.6 + 12 + n * (third + 12)
        key(Key.VOLUME_UP, "Volume up", 38.0, row(0), 204.0, third, dark, sign = Sign.PLUS)
        key(Key.VOLUME_DOWN, "Volume down", 38.0, row(1), 204.0, third, dark, sign = Sign.MINUS)
        mute = key(Key.MUTE, "Mute", 38.0, row(2), 204.0, third, dark, words = "Mute")

        put(Panel(context, Ink.TEAL, 28f), 272, 530, 504, 482)
        val wide = (504 - 28 - 24) / 3.0
        val high = (482 - 28 - 24) / 3.0
        val arrow = Look(Ink.CARD, Ink.TEAL, 52f, 20f, signSize = 72f)
        fun cell(key: Key, spoken: String, column: Int, row: Int, sign: Sign?) = key(key, spoken, 286 + column * (wide + 12), 544 + row * (high + 12), wide, high,
            if (sign == null) Look(Ink.YELLOW, Ink.BLACK, 52f, 20f) else arrow, if (sign == null) "OK" else "", sign)
        cell(Key.UP, "Up", 1, 0, Sign.UP)
        cell(Key.LEFT, "Left", 0, 1, Sign.LEFT)
        cell(Key.OK, "OK", 1, 1, null)
        cell(Key.RIGHT, "Right", 2, 1, Sign.RIGHT)
        cell(Key.DOWN, "Down", 1, 2, Sign.DOWN)

        key(Key.BACK, "Go back", 24.0, 1030.0, 240.0, 124.0, Look(Ink.CARD, Color.parseColor("#08343A"), 38f), "Go back")
        pause = put(Knob(context, "Pause", Look(Ink.GREEN, Ink.WHITE, 42f, signSize = 44f, signAbove = true, gap = 8f), Sign.PAUSE) { engine.pressPausePlay() }, 280, 1030, 240, 124)
        key(Key.START, "Start again", 536.0, 1030.0, 240.0, 124.0, Look(Ink.TEAL, Ink.WHITE, 38f), "Start again")
        put(Knob(context, "Close this app", Look(Ink.PAPER, Ink.BLACK, 34f, edge = Ink.EDGE, edgeWidth = 4f)) { close() }, 24, 1172, if (note == null) 752 else 496, 84)
        // Only in the test version: what the person saw is worth more than anything the log can know.
        if (note != null) put(Knob(context, "Write a note", Look(Ink.YELLOW, Ink.BLACK, 34f)) { note() }, 536, 1172, 240, 84)
    }

    fun show(now: Shown) {
        power.resting = now.powerResting
        mute.words = if (now.muted) "Unmute" else "Mute"
        pause.words = if (now.showPlay) "Play" else "Pause"
        pause.sign = if (now.showPlay) Sign.PLAY else Sign.PAUSE
        line.message = now.message
    }
}

/** The pop-up over the dimmed remote. */
@SuppressLint("ViewConstructor")
class MoreApps(context: Context, engine: Engine, close: () -> Unit) : Sheet(context) {
    init {
        setBackgroundColor(Color.argb(184, 0, 0, 0))
        isClickable = true                                          // nothing behind it can be pressed
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        put(Panel(context, Ink.PAPER, 36f), 24, 272, 752, 737)
        put(Words(context, "More apps", 48f, true, centred = true, spacing = 1.1f), 56, 304, 688, 53)
        fun app(app: TvApp, y: Int, name: String, look: Look) = put(Knob(context, name, look) { close(); engine.press(app) }, 56, y, 688, 130)
        app(TvApp.YOUTUBE, 376, "YouTube", Look(Ink.CARD, Ink.BLACK, 44f, edge = Ink.BLACK, edgeWidth = 5f))
        app(TvApp.JIOHOTSTAR, 526, "JioHotstar", Look(Color.parseColor("#0B3F91"), Ink.WHITE, 44f))
        app(TvApp.PRIME, 676, "Prime Video", Look(Color.parseColor("#00566B"), Ink.WHITE, 44f))
        put(Knob(context, "Back to the remote", Look(Ink.YELLOW, Ink.BLACK, 42f)) { close() }, 56, 846, 688, 130)
    }
}

/** The numbers, for a channel in Samsung TV Plus. It stays open until it is closed, as a channel has several. */
@SuppressLint("ViewConstructor")
class Numbers(context: Context, private val engine: Engine, back: String, close: () -> Unit) : Sheet(context) {
    private val typed: Words
    private val said: Words
    private var ready = false
    private val forget = Runnable { typed.text = "" }

    init {
        setBackgroundColor(Color.argb(184, 0, 0, 0))
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        put(Panel(context, Ink.PAPER, 36f), 24, 148, 752, 984)
        put(Words(context, "Numbers", 48f, true, centred = true, spacing = 1.1f), 56, 176, 688, 53)
        put(Panel(context, Ink.CARD, 20f), 56, 246, 688, 112)
        typed = put(Words(context, "", 72f, true, centred = true, spacing = 1.1f), 72, 262, 656, 80)
        said = put(Words(context, "", 34f, true, Ink.WORDS, centred = true, spacing = 1.15f), 56, 368, 688, 40)
        said.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        val key = Look(Ink.BLACK, Ink.WHITE, 64f, 20f)
        fun place(column: Int, row: Int, knob: Knob) = put(knob, 56 + column * 234, 418 + row * 138, 220, 126)
        for (n in 1..9) place((n - 1) % 3, (n - 1) / 3, Knob(context, "$n", key) { type(n) })
        place(1, 3, Knob(context, "0", key) { type(0) })
        place(2, 3, Knob(context, "OK", Look(Ink.YELLOW, Ink.BLACK, 52f, 20f)) { engine.press(Key.OK) })
        put(Knob(context, back, Look(Ink.YELLOW, Ink.BLACK, 42f)) { close() }, 56, 982, 688, 122)
    }

    private fun type(n: Int) {
        engine.press(Key.NUMBERS[n])
        if (!ready) return                                      // what does not reach the TV is not shown as if it had
        typed.text = (typed.text + n).takeLast(4)
        removeCallbacks(forget)
        postDelayed(forget, FORGET)
    }

    fun show(now: Shown) { ready = now.connected && !now.powerResting; said.text = now.message?.text?.replace('\n', ' ') ?: "" }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(forget) }

    private companion object { const val FORGET = 4000L }
}

/**
 * The message area: two lines at most. A finger held on it for 5 seconds opens Setup,
 * also when it is empty.
 */
@SuppressLint("ViewConstructor")
class MessageLine(context: Context, private val holding: (Boolean) -> Unit, private val setup: () -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Ink.WORDS; textSize = SIZE; textAlign = Paint.Align.CENTER; typeface = Type.of(context, true)
    }
    private val hint = Runnable { holding(true) }
    private val open = Runnable { end(); setup() }
    private var down = false

    var message: Message? = null
        set(new) {
            if (new == field) return
            field = new
            contentDescription = new?.text?.replace('\n', ' ')
            invalidate()
        }

    init { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }

    override fun onDraw(canvas: Canvas) {
        val lines = message?.text?.split('\n') ?: return
        val step = SIZE * 1.15f
        val metrics = paint.fontMetrics
        lines.forEachIndexed { i, text ->
            canvas.drawText(text, width / 2f, height / 2f + (i - (lines.size - 1) / 2f) * step - (metrics.ascent + metrics.descent) / 2, paint)
        }
    }

    private fun end() {
        if (!down) return
        down = false
        removeCallbacks(hint); removeCallbacks(open)
        holding(false)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { down = true; postDelayed(hint, 2000); postDelayed(open, 5000) }
            MotionEvent.ACTION_MOVE -> if (event.x < 0 || event.y < 0 || event.x > width || event.y > height) end()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> end()
        }
        return true
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); end() }

    companion object { const val SIZE = 36f; const val ROOM = 360f }
}
