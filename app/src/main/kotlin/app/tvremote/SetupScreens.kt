package app.tvremote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import app.tvremote.tv.Engine
import app.tvremote.tv.FindResult
import app.tvremote.tv.Journal
import app.tvremote.tv.Key
import app.tvremote.tv.OkWay
import app.tvremote.tv.PairingResult
import app.tvremote.tv.Refusal
import app.tvremote.tv.Show
import app.tvremote.tv.ShowWay
import app.tvremote.tv.TvApp
import app.tvremote.tv.TvDetails
import app.tvremote.tv.View as Shown

/** Not View.post: from another thread that can lose its task just when the view is being shown. */
private val onMain = Handler(Looper.getMainLooper())

private val MAIN = Look(Ink.YELLOW, Ink.BLACK, 42f)
private val STRONG = Look(Ink.GREEN, Ink.WHITE, 38f, 20f)
private val PLAIN = Look(Ink.TEAL, Ink.WHITE, 30f, 20f)
private val QUIET = Look(Ink.PAPER, Ink.BLACK, 30f, 20f)

/** For whoever sets the remote up. Places and sizes are those of design/screen-setup.html. */
@SuppressLint("ViewConstructor")
class SetupScreen(
    context: Context, find: () -> Unit, test: () -> Unit, news: (() -> Unit)?, send: () -> Unit, look: () -> Unit, note: () -> Unit, back: () -> Unit,
) : Sheet(context) {
    private val state: Words
    private var now = Shown()
    private val tick = object : Runnable { override fun run() { state.text = stateOf(now); postDelayed(this, 1000) } }

    init {
        put(Words(context, "Setup", 56f, true, spacing = 1.1f), 40, 40, 720, 62)
        put(Panel(context, Ink.CARD, 28f), 40, 134, 720, 259)
        put(Words(context, "The TV", 34f, true, spacing = 1.24f), 68, 162, 664, 44)
        state = put(Words(context, "", 28f), 68, 220, 664, 38)
        put(Knob(context, "Find the TV again", PLAIN) { find() }, 68, 273, 324, 92)
        put(Knob(context, "Test every button", PLAIN) { test() }, 408, 273, 324, 92)

        put(Panel(context, Ink.CARD, 28f), 40, 425, 720, 460)
        put(Words(context, "The log", 34f, true, spacing = 1.24f), 68, 453, 664, 44)
        put(Words(context, "Records every press, what was sent, what the TV answered and how long it took. Kept on this device only.", 28f), 68, 511, 664, 114)
        put(Knob(context, "Send the log", STRONG) { send() }, 68, 641, 664, 116)
        put(Knob(context, "Look at the log", QUIET) { look() }, 68, 773, 324, 84)
        put(Knob(context, "Write a note", QUIET) { note() }, 408, 773, 324, 84)
        if (news != null) put(Knob(context, "Try what is new", Look(Ink.TEAL, Ink.WHITE, 38f)) { news() }, 40, 917, 720, 110)

        put(Words(context, "TV Remote, version " + BuildConfig.VERSION_NAME + if (BuildConfig.DEBUG) ". Test version" else "", 26f, centred = true), 40, 1053, 720, 36)
        put(Knob(context, "Back to the remote", MAIN) { back() }, 40, 1120, 720, 120)
    }

    fun show(shown: Shown) { now = shown; state.text = stateOf(shown) }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); tick.run() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick) }

    companion object {
        fun stateOf(shown: Shown, clock: Long = SystemClock.elapsedRealtime()): String {
            val answer = shown.lastAnswerAt?.let { "Last answer ${ago(clock - it)}." } ?: "No answer yet."
            return when {
                shown.refusal == Refusal.CERTIFICATE -> "The TV has changed. Press Find the TV again."
                shown.refusal == Refusal.TOKEN -> "The TV refuses this device. Press Find the TV again."
                shown.connected -> "Connected. $answer"
                else -> "Not connected. $answer"
            }
        }
        fun ago(ms: Long): String {
            fun count(n: Long, what: String) = "$n $what${if (n == 1L) "" else "s"} ago"
            val seconds = maxOf(ms, 0) / 1000
            return if (seconds < 60) count(seconds, "second") else if (seconds < 3600) count(seconds / 60, "minute") else count(seconds / 3600, "hour")
        }
    }
}

/** First start, and "Find the TV again": looks for the TV and pairs with it. */
@SuppressLint("ViewConstructor")
class FindScreen(context: Context, private val engine: Engine, private val journal: Journal, private val first: Boolean, private val send: () -> Unit, private val leave: () -> Unit) : Sheet(context) {
    private var live = true

    init { if (first) start() else find() }

    /** [name] goes into the log; what is on the screen may hold a TV's name and does not. */
    private fun page(name: String, words: String, vararg buttons: Pair<String, () -> Unit>) {
        journal.note("find", "page" to name)
        clear()
        put(Words(context, if (first) "TV Remote" else "Find the TV", 56f, true, spacing = 1.1f), 40, 40, 720, 62)
        put(Panel(context, Ink.CARD, 28f), 40, 134, 720, 310)
        put(Words(context, words, 34f), 68, 162, 664, 260)
        buttons.forEachIndexed { i, (label, act) ->
            put(Knob(context, label, if (label.length > 26) PLAIN else STRONG) { act() }, 40, 476 + i * 124, 720, 108)
        }
        if (first) put(Knob(context, "Send the log", Look(Ink.CARD, Ink.BLACK, 30f)) { send() }, 40, 1152, 720, 88)
        else put(Knob(context, "Back to Setup", MAIN) { leave() }, 40, 1120, 720, 120)
    }

    private fun start() = page("start", "Turn the TV on, with its own remote if need be. Then press Find the TV.", "Find the TV" to ::find)

    private fun find() {
        page("looking", "Looking for the TV...")
        engine.find(this) { result -> onMain.post { if (live) found(result) } }
    }

    private fun found(result: FindResult) = when (result) {
        FindResult.NoWifi -> page("no Wi-Fi", "Turn on the Wi-Fi on this device, then try again.", "Try again" to ::find)
        FindResult.StillPaired -> page("still paired", "The TV is connected.", "Done" to leave)
        is FindResult.Changed -> page("changed", "The TV has changed since it was set up. This is normal after a TV update or reset. " +
            "Press Set up again, then choose Allow on the TV.", "Set up again" to { pair(result.tv) })
        is FindResult.Tvs -> when {
            result.found.isEmpty() -> page("none found", if (first) "No TV found. Turn the TV on with its own remote, then try again."
                else "The TV did not answer. Turn it on, then try again.", "Try again" to ::find)
            result.found.size == 1 && first -> pair(result.found[0])
            else -> page("which", if (first) "Which TV is it?" else "The TV of this app did not answer. Turn it on, then try again. Or choose another TV:",
                *(listOf("Try again" to ::find) + result.found.take(4).map { it.name.take(40) to { choose(it, result) } }).toTypedArray())
        }
    }

    /** On first start a choice is enough. Later it would replace the TV that the app knows, so it is asked once more. */
    private fun choose(tv: TvDetails, from: FindResult) {
        if (first) return pair(tv)
        page("another, sure?", "Use \"${tv.name.take(40)}\" from now on? The app then forgets the TV it has worked with until now.",
            "Yes, use this TV" to { pair(tv) }, "No, keep the old one" to { found(from) })
    }

    private fun pair(tv: TvDetails) {
        page("choose Allow", "Now choose Allow on the TV.")
        engine.pair(tv, this) { result -> onMain.post {
            if (live) when (result) {
                PairingResult.DONE -> if (first) leave() else page("paired", "The TV is connected.", "Done" to leave)
                PairingResult.REFUSED -> page("refused", "The TV said no. Try again, and choose Allow on the TV. If the TV does not ask, look for " +
                    "Device Connection Manager in the TV's settings and allow this device there.", "Try again" to { pair(tv) }, "Look for the TV again" to ::find)
                PairingResult.NOBODY_CHOSE -> page("nobody chose", "Nobody chose Allow on the TV. Try again.", "Try again" to { pair(tv) }, "Look for the TV again" to ::find)
                PairingResult.FAILED -> page("failed", "That did not work. Check that the TV is on, then try again.", "Try again" to ::find)
            }
        } }
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); live = false; engine.leaveSetup(this) }
}

/** Walks through every command, power last, or through what is new. The answers go into the log. */
@SuppressLint("ViewConstructor")
class TestScreen(
    context: Context, private val engine: Engine, private val journal: Journal, private val news: Boolean, private val numbers: () -> Unit,
    private val note: (String) -> Unit, private val send: () -> Unit, private val done: () -> Unit,
) : Sheet(context) {
    /** [worked]: what follows from "It worked". [others]: the ways to try next, only if this one did not work. */
    private class Step(val name: String, val look: String, val base: String = name, val power: Boolean = false, val tip: String = "", val worked: () -> Unit = {}, val others: List<Step> = emptyList(), val act: () -> Unit)

    /** OK as it is sent now, then in every other way until one works. That one is kept. */
    private fun okStep(ways: List<OkWay>, number: Int = 1): Step = Step(if (number == 1) "OK" else "OK, way $number", "What is marked opens.", base = "OK",
        tip = (if (number == 1) "" else "This sends OK in another way. ") + "If nothing is marked, mark an app with the TV's own remote first.", worked = { engine.useForOk(ways[0]) },
        others = if (ways.size == 1) emptyList() else listOf(okStep(ways.drop(1), number + 1))) { engine.pressOk(ways[0]) }

    private fun showStep(show: Show, name: String, app: String, ways: List<ShowWay> = ShowWay.entries): Step = Step(if (ways.size == ShowWay.entries.size) name else "$name, way ${ShowWay.entries.size - ways.size + 1}",
        "$app opens at $name itself, not at its first page.", base = name,
        tip = "Give it half a minute. If it asks who is watching, choose somebody first, then see where it goes.",
        others = if (ways.size == 1) emptyList() else listOf(showStep(show, name, app, ways.drop(1)))) { engine.tryShow(show, ways[0]) }

    private fun newSteps() = listOf(
        Step("Samsung TV Plus", "Samsung TV Plus opens and shows a channel.") { engine.press(TvApp.TVPLUS) },
        Step("Numbers", "The TV goes to the channel whose number you type.") { numbers() },
        Step("Next channel", "The TV goes one channel up.") { engine.press(Key.CHANNEL_UP) },
        Step("Channel before", "The TV goes one channel down.") { engine.press(Key.CHANNEL_DOWN) },
        Step("Netflix", "Netflix opens and asks who is watching.", tip = "If it does not ask, skip this step and the next.") { engine.press(TvApp.NETFLIX) },
        Step("OK", "Netflix goes on with the person who is marked.") { engine.press(Key.OK) },
        showStep(Show.SCAM_1992, "Scam 1992", "SonyLIV"),
        showStep(Show.SUNFLOWER, "Sunflower", "ZEE5"),
        Step("Start again", "The TV shows its Home screen.") { engine.press(Key.START) },
    )

    private fun allSteps() = listOf(
        Step("Start again", "The TV shows its Home screen.") { engine.press(Key.START) },
        Step("Right", "The mark on the Home screen moves to the right.") { engine.press(Key.RIGHT) },
        Step("Left", "The mark moves to the left.") { engine.press(Key.LEFT) },
        Step("Up", "The mark moves up.") { engine.press(Key.UP) },
        Step("Down", "The mark moves down.") { engine.press(Key.DOWN) },
        okStep(listOf(engine.okWay) + (OkWay.entries - engine.okWay)),
        Step("Go back", "The TV goes back one step.") { engine.press(Key.BACK) },
        Step("Volume up", "The volume goes up.") { engine.press(Key.VOLUME_UP) },
        Step("Volume down", "The volume goes down.") { engine.press(Key.VOLUME_DOWN) },
        Step("Mute", "The sound goes off.") { engine.press(Key.MUTE) },
        Step("Unmute", "The sound comes back.") { engine.press(Key.MUTE) },
        Step("Netflix", "Netflix opens.") { engine.press(TvApp.NETFLIX) },
        Step("JioHotstar", "JioHotstar opens.") { engine.press(TvApp.JIOHOTSTAR) },
        Step("SonyLIV", "SonyLIV opens.") { engine.press(TvApp.SONYLIV) },
        Step("Prime Video", "Prime Video opens.") { engine.press(TvApp.PRIME) },
        Step("Samsung TV Plus", "Samsung TV Plus opens.") { engine.press(TvApp.TVPLUS) },
        Step("ZEE5", "ZEE5 opens.") { engine.press(TvApp.ZEE5) },
        Step("YouTube", "YouTube opens. Start any video before you go on.") { engine.press(TvApp.YOUTUBE) },
        Step("Pause", "The video stops.") { engine.press(Key.PAUSE) },
        Step("Play", "The video goes on.") { engine.press(Key.PLAY) },
        Step("TV off", "The TV goes off.", power = true) { engine.pressPower(Engine.Want.OFF) },
        Step("TV on", "The TV comes on. Give it a minute.", power = true) { engine.pressPower(Engine.Want.ON) },
    )
    private val steps = (if (news) newSteps() else allSteps()).toMutableList()
    private var at = 0
    private val answers = LinkedHashMap<Int, Pair<String, String>>()
    private var line: Words? = null
    private var button: Knob? = null
    private var now = Shown()

    init { journal.note("test", "state" to "begun", "what" to (if (news) "new things" else "every button"), "steps" to steps.size); step() }

    /** The device's own Back: one page back where there is one, else like "Stop the test". Nothing that was answered is lost. */
    fun back() = when (page) { Page.STEP -> stop(); Page.WHAT_THEN -> step(); Page.END -> done() }

    private enum class Page { STEP, WHAT_THEN, END }
    private var page = Page.STEP

    private fun stop() { journal.note("test", "state" to "stopped at step ${at + 1}"); summary("The test was stopped.") }

    private fun frame(title: String, words: String) {
        clear()
        put(Words(context, title, 56f, true, spacing = 1.1f), 40, 40, 720, 62)
        put(Panel(context, Ink.CARD, 28f), 40, 134, 720, 310)
        put(Words(context, words, 34f), 68, 162, 664, 260)
    }

    private fun step() {
        val step = steps.getOrNull(at) ?: return summary(if (news) "Everything new has been tried." else "Every button has been tried.")
        page = Page.STEP
        frame("${at + 1} of ${steps.size}", "Press the green button below, then look at the TV.\n\n${step.look}")
        val worked = Knob(context, "It worked", Look(Ink.TEAL, Ink.WHITE, 34f, 20f)) { answer("worked") }
        val failed = Knob(context, "It did not", Look(Ink.TEAL, Ink.WHITE, 34f, 20f)) { whatThen() }
        worked.isEnabled = false; failed.isEnabled = false          // first press, then judge
        button = put(Knob(context, step.name, Look(Ink.GREEN, Ink.WHITE, 48f)) {
            if (rests()) return@Knob
            journal.note("test", "step" to at + 1, "name" to step.name, "state" to "pressed")
            step.act(); worked.isEnabled = true; failed.isEnabled = true
            show(now)
        }, 40, 476, 720, 160)
        line = put(Words(context, "", 30f, true, Ink.WORDS, centred = true), 40, 652, 720, 44).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        put(worked, 40, 716, 352, 130)
        put(failed, 408, 716, 352, 130)
        put(Knob(context, "Skip", Look(Ink.CARD, Ink.BLACK, 34f, 20f)) { answer("skipped") }, 40, 862, 352, 100)
        put(Knob(context, "Write a note", Look(Ink.CARD, Ink.BLACK, 34f, 20f)) { note("step ${at + 1}, ${step.name}") }, 408, 862, 352, 100)
        put(Words(context, step.tip, 28f), 40, 984, 720, 114)
        put(Knob(context, "Stop the test", MAIN) { stop() }, 40, 1120, 720, 120)
        show(now)
    }

    /** One more tap now saves a question later. */
    private fun whatThen() {
        page = Page.WHAT_THEN
        val name = steps[at].name
        line = null; button = null
        frame("It did not", "$name: what did the TV do instead?")
        listOf("Nothing at all", "Something else", "I am not sure").forEachIndexed { i, what ->
            put(Knob(context, what, Look(Ink.TEAL, Ink.WHITE, 38f)) { answer("did not work", what); if (what == "Something else") note("$name did something else") }, 40, 476 + i * 140, 720, 120)
        }
        put(Knob(context, "Back", Look(Ink.CARD, Ink.BLACK, 38f)) { step() }, 40, 896, 720, 100)
    }

    private fun answer(what: String, instead: String? = null) {
        val step = steps[at]
        journal.note("test", "step" to at + 1, "name" to step.name, "answer" to what, "instead" to instead)
        answers[at] = step.base to what
        if (what == "worked") step.worked()
        at++
        if (what == "did not work") steps.addAll(at, step.others)
        step()
    }

    /** The power steps wait for a change that is still running. */
    private fun rests() = steps.getOrNull(at)?.power == true && now.powerResting

    private fun summary(words: String) {
        line = null; button = null
        page = Page.END
        // Several ways of one thing count as one: it works as soon as one of them does.
        val worked = answers.values.filter { it.second == "worked" }.map { it.first }.distinct()
        val failed = answers.values.filter { it.second == "did not work" }.map { it.first }.distinct() - worked.toSet()
        val untried = steps.map { it.base }.distinct().size - worked.size - failed.size
        journal.note("test", "state" to "ended", "worked" to worked.size, "did-not" to failed.joinToString(), "not-tried" to untried)
        frame("The test", "$words ${worked.size} worked, ${failed.size} did not, $untried were not tried.\n\n" +
            "The answers are in the log. Please send it now.")
        put(Words(context, if (failed.isEmpty()) "" else "Did not work: " + failed.joinToString(), 28f), 68, 620, 664, 300)
        put(Knob(context, "Send the log", STRONG) { send() }, 40, 476, 720, 116)
        put(Knob(context, "Back to Setup", MAIN) { done() }, 40, 1120, 720, 120)
    }

    fun show(shown: Shown) { now = shown; line?.text = shown.message?.text?.replace('\n', ' ') ?: ""; button?.resting = rests() }
}

/**
 * What a person saw, in their own words, for the log. Everything stands in the upper half, above the keyboard.
 * Words that were typed are kept however the page is left, unless "Do not keep it" was pressed.
 */
@SuppressLint("ViewConstructor")
class Note(context: Context, private val journal: Journal, private val about: String, private val draft: File, private val close: () -> Unit) : Sheet(context) {
    private var keep = true
    private val field = EditText(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f)
        typeface = Type.of(context, false)
        setTextColor(Ink.BLACK); setHintTextColor(Ink.EDGE); setBackgroundColor(Ink.WHITE)
        hint = "What did you see?"
        gravity = Gravity.TOP or Gravity.START
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        filters = arrayOf(InputFilter.LengthFilter(LONGEST))
        setPadding(20, 16, 20, 16)
    }

    init {
        setBackgroundColor(Ink.PAPER)
        isClickable = true
        put(Words(context, "Write a note", 56f, true, spacing = 1.1f), 40, 40, 720, 62)
        put(field, 40, 120, 720, 290)
        put(Knob(context, "Keep it", STRONG) { close() }, 40, 430, 352, 116)
        put(Knob(context, "Do not keep it", Look(Ink.CARD, Ink.BLACK, 34f, 20f)) { keep = false; close() }, 408, 430, 352, 116)
        put(Words(context, "It goes into the log, with the time. Send the log from Setup.", 28f), 40, 566, 720, 80)
    }

    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        field.requestFocus()
        postDelayed({ if (isAttachedToWindow) keyboard?.showSoftInput(field, 0) }, 200)
    }

    override fun onDetachedFromWindow() {
        keyboard?.hideSoftInputFromWindow(windowToken, 0)
        super.onDetachedFromWindow()
        draft.delete()
        val words = words()
        journal.note("note", "about" to about, "kept" to (keep && words.isNotEmpty()), "words" to if (keep) words else "")
    }

    /** The app is left: Android may end it before it comes back. Then the next start puts the draft into the log. */
    fun saveDraft() { try { draft.writeText(words()) } catch (error: java.io.IOException) { journal.trouble("could not save", error) } }

    private fun words() = field.text.toString().trim().replace(Regex("\\s*\\n\\s*"), " / ")

    private companion object { const val LONGEST = 2000 }
}

/** The newest lines first. The only thing in the app that scrolls. */
@SuppressLint("ViewConstructor")
class LogScreen(context: Context, app: RemoteApp, back: () -> Unit) : Sheet(context) {
    init {
        put(Words(context, "The log, newest first", 44f, true, spacing = 1.1f), 40, 40, 720, 62)
        val text = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
            typeface = Type.of(context, false)
            setTextColor(Ink.BLACK)
            setBackgroundColor(Ink.CARD)
            setPadding(20, 16, 20, 16)
            text = "One moment..."
        }
        put(ScrollView(context).apply { isFillViewport = true; addView(text) }, 40, 120, 720, 970)
        put(Knob(context, "Back to Setup", MAIN) { back() }, 40, 1120, 720, 120)
        Thread { val lines = app.journal.newest(LINES).joinToString("\n\n"); onMain.post { text.text = lines } }.start()
    }
    private companion object { const val LINES = 300 }
}
