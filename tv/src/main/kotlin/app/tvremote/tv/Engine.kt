package app.tvremote.tv

/** Everything the screen needs to draw. */
data class View(
    val message: Message? = null,
    val muted: Boolean = false,
    val showPlay: Boolean = false,
    val powerResting: Boolean = false,
    val paired: Boolean = false,
    val connected: Boolean = false,
    val lastAnswerAt: Long? = null,
    val refusal: Refusal? = null,
)

enum class Refusal { TOKEN, CERTIFICATE }

/** How a try at pairing or finding ended. */
enum class PairingResult { DONE, REFUSED, NOBODY_CHOSE, FAILED }
sealed interface FindResult {
    data object NoWifi : FindResult
    data object StillPaired : FindResult
    data class Changed(val tv: TvDetails) : FindResult
    data class Tvs(val found: List<TvDetails>) : FindResult
}

/**
 * The remote's behaviour: connecting, waiting presses, power and the message line.
 * Lives on one thread, [loop]; every public function may be called from any thread.
 * The rules and their reasons are in docs/design.md.
 */
class Engine(
    private val loop: Loop,
    private val link: TvLink,
    private val store: Store,
    private val journal: Journal,
    private val redactor: Redactor,
    private val watchApps: Boolean = false,     // the test version writes down which apps the TV says are running
    private val show: (View) -> Unit,
) {
    // ------------------------------------------------------------ state

    private var pairing: Pairing? = null
    private var wifi: Wifi? = null
    private var front = false
    private var frontAt = 0L
    private var setupBusy = false
    private var endSetup: (() -> Unit)? = null

    private enum class Line { DOWN, CHECKING, CONNECTING, UP }
    private var line = Line.DOWN
    private var connection: Connection? = null
    private var visit = 0                       // rises with every new attempt; old answers are dropped
    private var attemptAt = 0L
    private var upAt = 0L
    private var failures = 0                    // of any kind, for the pauses between attempts
    private var misses = 0                      // checks of the address without an answer, in a row
    private var silentSince: Long? = null
    private var noWifiSince: Long? = null
    private var retry: Cancel? = null
    private var refusal: Refusal? = null
    private var unauthorized = 0
    private var waitForPress = false            // after an unanswered question: no attempt by itself
    private var lastAnswerAt: Long? = null
    private var quietUntil = 0L                 // a TV that refused is not asked again before this
    private var wokeAt = Long.MIN_VALUE / 2     // when it was last seen to come out of silence or standby
    private var heardSinceFront = false
    private var asking = false                  // the TV is probably showing its question

    private enum class Off { NO, OFF, DID_NOT_TURN_ON }
    private var off = Off.NO
    private var expectOff = false
    private var justOnUntil = 0L
    private var startingUntil = 0L              // it says "on", but does not take buttons yet
    private var takesButtons = false            // since it was last turned on
    private var weTurnedItOffAt: Long? = null   // by our key, and it has answered "standby" since

    private var searching = false
    private var searches = 0
    private var lastSearchAt: Long? = null

    private class Waiting(val at: Long, val name: String, val act: () -> Unit)
    private val waiting = ArrayDeque<Waiting>()
    private var lastSentAt = Long.MIN_VALUE / 2
    private var flushing: Cancel? = null
    private var pressNeedsAnswer = false
    private var missedChecks = 0

    private var passing: Message? = null
    private var passingUntil = 0L
    private var held = false                    // a finger rests on the line
    private var muted = false
    private var muteRound = 0
    private var mutePressUntil = 0L             // the readings that follow a press come first
    private var showPlay = false
    private var lastPress = HashMap<String, Long>()
    private var shown: View? = null

    private enum class Way { DECIDING, ON, OFF }
    /** [knownOff]: the TV was off as far as we knew. */
    private class Change(val startedAt: Long, val knownOff: Boolean, val tries: Int = 2, val want: Want = Want.EITHER) {
        /** This change may turn it on and nothing else. */
        val onOnly get() = want == Want.ON || (want == Want.EITHER && knownOff)

        var way = Way.DECIDING
        var keySent = false
        var answered = false
        var standbySince: Long? = null
        var silences = 0
        var reading = false
        var searchesDone = 0
        var limit = startedAt + DECIDE_LIMIT
        var ticker: Cancel? = null
        var fast = false                        // the TV has only just gone off, by our own key
        var opened = false                      // the connection belongs to this turn-on
    }
    private var change: Change? = null
    private var leaving: (() -> Unit)? = null

    init {
        loop.post {
            pairing = store.pairing
            redactor.addSecret(pairing?.token)
            redactor.addIdentifier(pairing?.duid)
            redactor.addMac(pairing?.mac)
            journal.note("engine", "paired" to (pairing != null), "tv" to pairing)
            takeUpChange()
            refresh()
        }
    }

    // ------------------------------------------------------------ from outside

    /** The app came to the front. */
    fun toFront() = loop.post {
        journal.note("app", "state" to "in front")
        front = true
        frontAt = loop.now()
        leaving = null
        change?.let { if (loop.now() >= it.limit) sleptThrough(it) }
        passing = null
        held = false
        off = Off.NO
        failures = 0
        misses = 0
        searches = 0
        lastSearchAt = null
        silentSince = null
        noWifiSince = if (wifi == null) frontAt else null
        heardSinceFront = false
        startingUntil = 0
        refusal = null
        unauthorized = 0
        waitForPress = false
        val saved = store.change
        // Whoever comes back to a TV that has just said "on" finds it still starting.
        if (!takesButtons && !expectOff && change == null && saved != null && saved.turningOn && saved.boot == store.boot && saved.onSeenAt != null &&
            frontAt - saved.onSeenAt in 0 until STARTING) startUntil(saved.onSeenAt + STARTING)
        expectOff = saved != null && saved.turningOn && saved.onSeenAt == null &&
            saved.boot == store.boot && frontAt - saved.startedAt in 0..REMEMBER_TURN_ON
        tryNow()
        later(WIFI_GRACE) { refresh() }
        refresh()
    }

    /** The app was left. A power change that is running goes on; the rest stops. */
    fun toBack() = loop.post {
        journal.note("app", "state" to "left", "power-change" to change?.way)
        front = false
        startingUntil = 0
        dropWaiting("the app was left")
        if (change == null) hangUp("the app was left")
        refresh()
    }

    /** "Close this app". Calls [close] when nothing would be lost by closing. */
    fun askToClose(close: () -> Unit) = loop.post {
        journal.note("press", "button" to "close", "power-change" to change?.way)
        val now = change
        if (now == null) close() else {
            leaving = close
            loop.after(CLOSE_WAIT) {
                val late = change
                if (leaving != null && (late == null || (late.way != Way.OFF && !late.answered))) leaveNow()
            }
        }
    }

    fun wifiIs(now: Wifi?) = loop.post {
        if (now == wifi) return@post
        journal.note("wifi", "address" to now?.address, "prefix" to now?.prefix)
        wifi = now
        noWifiSince = if (now == null) loop.now() else null
        failures = 0
        misses = 0
        searches = 0
        silentSince = null
        if (now == null) later(PATIENCE) { refresh() }
        hangUp("the Wi-Fi changed")
        change?.let { if (it.way == Way.DECIDING && now != null && !it.reading) decide(it, 1) }
        tryNow()
        refresh()
    }

    fun press(key: Key) = loop.post {
        val button = if (key == Key.PLAY || key == Key.PAUSE) "PAUSE_PLAY" else key.name
        if (!accept(button, key.quick)) return@post
        ordinary(key.name) { sendKey(key) }?.let { say(key.message) }
        refresh()
    }

    /** The one button that reads "Pause" or "Play". */
    fun pressPausePlay() = loop.post { if (showPlay) press(Key.PLAY) else press(Key.PAUSE) }

    fun press(app: TvApp) = loop.post {
        if (!accept(app.name, false)) return@post
        ordinary(app.name) { launch(app, 0) }?.let { say(app.message) }
        refresh()
    }

    /** The one button turns it on or off as the TV needs. The test in Setup says which it wants, and never gets the other. */
    enum class Want { EITHER, ON, OFF }

    fun pressPower(want: Want = Want.EITHER) = loop.post {
        if (!accept("POWER", false)) return@post
        val now = loop.now()
        if (change != null) return@post journal.note("power", "ignored" to "a change is running")
        if (starting()) return@post journal.note("power", "ignored" to "the TV is still starting")
        if (pairing == null) return@post
        journal.note("power", "expect-off" to expectOff, "just-on" to (now < justOnUntil))
        val wifiReady = wifi != null
        if (!wifiReady && now - frontAt >= WIFI_GRACE) { noWifiSince = now - PATIENCE; return@post showAgain() }
        dropWaiting("power was pressed")
        waitForPress = false
        val knownOff = expectOff || now < justOnUntil || now < startingUntil       // the last: still starting, and the Wi-Fi not known yet
        val begun = Change(now, knownOff, if (line == Line.UP) 4 else 2, want)
        change = begun
        loop.after(HOLD_ON) { refresh() }
        if (wifiReady) decide(begun, 1) else waitForWifi(begun, frontAt + WIFI_GRACE - now)
        refresh()
    }

    /** The message area is being held: shows the hint, or takes it away. */
    fun holding(yes: Boolean) = loop.post {
        held = yes
        refresh()
    }

    // ------------------------------------------------------------ setup

    private var setupOwner: Any? = null

    /** The page [who] of Setup was closed. What it was doing ends without an answer, and the old pairing stays. */
    fun leaveSetup(who: Any = this) = loop.post {
        if (who !== setupOwner) return@post                     // another page has begun something since
        setupOwner = null
        endSetup?.invoke() ?: return@post
        journal.note("setup", "step" to "left")
        dropWaiting("Setup was closed")
        tryNow()
        refresh()
    }

    /** Looks for the TV: the known one first, else every one that answers. */
    fun find(who: Any = this, done: (FindResult) -> Unit) = loop.post {
        val here = wifi ?: return@post done(FindResult.NoWifi)
        setupOwner = who
        journal.note("setup", "step" to "find")
        change?.let { finish(it, "Setup took over") }
        endSetup?.invoke()
        setupBusy = true
        var left = false
        endSetup = { left = true; setupBusy = false; endSetup = null }
        hangUp("Setup is looking for the TV")
        refresh()
        link.search(listOfNotNull(here.address, pairing?.ip)) { found ->
            if (left) return@search
            val known = pairing
            val same = known?.let { old -> found.firstOrNull { it.duid == old.duid } }
            if (known == null || same == null) {
                endSetup?.invoke()
                tryNow()
                done(FindResult.Tvs(found))
            } else checkPairing(known.copy(ip = same.ip, range = here.range ?: ""), same, done)
        }
    }

    /** Opens the found TV with the old pairing. The new address is kept only if the TV accepts. */
    private fun checkPairing(candidate: Pairing, tv: TvDetails, done: (FindResult) -> Unit) = tryOpening(tv.ip, candidate, VERDICT_WAIT) { event ->
        val result = when (event) {
            is LinkEvent.Allowed -> { keep(candidate.copy(token = event.token ?: candidate.token)); FindResult.StillPaired }
            null -> if (tv.on) FindResult.Changed(tv) else FindResult.Tvs(emptyList())      // silent in standby is not changed
            LinkEvent.Refused, LinkEvent.OtherCertificate, LinkEvent.NobodyChose -> FindResult.Changed(tv)
            is LinkEvent.Lost -> FindResult.Tvs(emptyList())
        }
        done(result)
    }

    /** Asks the TV to allow this device. The old pairing is replaced only when the TV says yes. */
    fun pair(tv: TvDetails, who: Any = this, done: (PairingResult) -> Unit) = loop.post {
        val here = wifi ?: return@post done(PairingResult.FAILED)
        setupOwner = who
        journal.note("setup", "step" to "pair", "ip" to tv.ip, "model" to tv.model)
        redactor.addIdentifier(tv.duid)
        change?.let { finish(it, "Setup took over") }
        tryOpening(tv.ip, null, ALLOW_WAIT) { event ->
            done(when (event) {
                is LinkEvent.Allowed -> {
                    keep(Pairing(tv.ip, tv.duid, tv.mac, tv.model, event.token, event.fingerprint, here.range ?: ""))
                    PairingResult.DONE
                }
                LinkEvent.Refused -> PairingResult.REFUSED
                LinkEvent.NobodyChose, null -> PairingResult.NOBODY_CHOSE
                else -> PairingResult.FAILED
            })
        }
    }

    /** One connection for Setup alone. Gives the first event, or null after [limit]. */
    private fun tryOpening(ip: String, with: Pairing?, limit: Long, done: (LinkEvent?) -> Unit) {
        endSetup?.invoke()
        setupBusy = true
        hangUp("Setup needs the connection")
        var open = true
        var opened: Connection? = null
        fun close() { open = false; opened?.close(); setupBusy = false; endSetup = null }
        fun end(event: LinkEvent?) {
            if (!open) return
            close()
            journal.note("setup", "result" to (event?.javaClass?.simpleName ?: "no answer in time"))
            done(event)
            tryNow()
            refresh()
        }
        endSetup = { close() }
        opened = link.open(ip, with) { end(it) }
        loop.after(limit) { end(null) }
    }

    private fun keep(new: Pairing) {
        redactor.addSecret(new.token)
        redactor.addIdentifier(new.duid)
        redactor.addMac(new.mac)
        if (new.duid != pairing?.duid) { expectOff = false; justOnUntil = 0; startingUntil = 0; weTurnedItOffAt = null; showPlay = false; muted = false; store.change = null; wokeAt = Long.MIN_VALUE / 2 }
        pairing = new
        store.pairing = new
        refusal = null
        unauthorized = 0
        waitForPress = false
        off = Off.NO
        failures = 0
        silentSince = null
        journal.note("pairing", "saved" to new)
    }

    // ------------------------------------------------------------ connection

    private fun mayRun() = pairing != null && !setupBusy && refusal == null && wifi != null && !otherWifi() && (front || change != null)

    /** Starts an attempt now, unless one is running or the TV may not be talked to. */
    private fun tryNow() {
        if (!mayRun() || line != Line.DOWN) return
        val busy = change
        if (busy != null && (busy.way != Way.OFF || busy.keySent)) return      // a turn-on opens its own
        retry?.cancel()
        line = Line.CHECKING
        val mine = ++visit
        val known = pairing!!
        link.details(known.ip) { tv ->
            if (mine != visit) return@details
            line = Line.DOWN
            if (tv == null || tv.duid != known.duid) { silent(tv != null); return@details }
            heard(tv)
            val running = change
            when {
                tv.on && waitForPress -> retry = loop.after(STANDBY_PACE) { tryNow() }     // only looks: no new question on the TV
                tv.on -> openLine()
                running?.way == Way.OFF && !running.keySent -> isOff(running)    // it went off by itself: no key
            }
        }
    }

    private fun openLine() {
        val known = pairing ?: return
        line = Line.CONNECTING
        attemptAt = loop.now()
        val mine = ++visit
        connection = link.open(known.ip, known) { event -> if (mine == visit) lineEvent(event) }
        loop.after(VERDICT_WAIT) { if (mine == visit && line == Line.CONNECTING) noVerdict(mine) }
        loop.after(ALLOW_WAIT) { if (mine == visit && line == Line.CONNECTING) lineEvent(LinkEvent.NobodyChose) }
    }

    /** The TV took the connection but says nothing: a slow start, or its question is on the screen. */
    private fun noVerdict(mine: Int) {
        val now = loop.now()
        val starting = now - wokeAt < SLOW_START
        journal.note("connection", "no-verdict" to if (starting) "trying again" else "the TV may be asking")
        if (starting) { hangUp("slow start"); pauseThenTry() } else if (mine == visit) { asking = true; refresh() }
    }

    private fun lineEvent(event: LinkEvent) {
        val now = loop.now()
        asking = false
        when (event) {
            is LinkEvent.Allowed -> {
                line = Line.UP
                upAt = now
                unauthorized = 0
                missedChecks = 0
                lastAnswerAt = now
                val old = pairing
                if (old != null && event.token != null && event.token != old.token) keep(old.copy(token = event.token))
                journal.note("connection", "state" to "up")
                if (starting()) ready()
                poll(visit)
                val mine = visit
                loop.after(SETTLE) { if (mine == visit) sendWaiting() }
            }
            LinkEvent.Refused -> {
                hangUp("refused")
                if (starting()) { startingUntil = 0; justOnUntil = now + JUST_ON }      // not merely slow
                // A TV that has just woken may refuse at first. It is believed when it goes on refusing.
                val starting = now - wokeAt < SLOW_START
                val pace = if (starting) REFUSED_PACE else 2000
                quietUntil = now + pace
                if (++unauthorized >= 2 && !starting) refuse(Refusal.TOKEN) else {
                    retry = loop.after(pace) { tryNow() }
                }
            }
            LinkEvent.OtherCertificate -> { hangUp("another certificate"); refuse(Refusal.CERTIFICATE) }
            LinkEvent.NobodyChose -> {
                hangUp("nobody chose on the TV")
                startingUntil = 0
                waitForPress = true
                retry = loop.after(STANDBY_PACE) { tryNow() }           // only looks
                dropWaiting("nobody chose on the TV")
                say(Message.NO_ANSWER)
            }
            is LinkEvent.Lost -> {
                val afterKey = now - lastSentAt < 1000
                hangUp("lost")
                if (afterKey && change == null) say(Message.NO_ANSWER)
                failures++
                if (silentSince == null) silentSince = now
                pauseThenTry()
            }
        }
        refresh()
    }

    private fun refuse(why: Refusal) {
        refusal = why
        journal.note("connection", "refusal" to why)
        dropWaiting("Setup is needed")
        change?.let { if (it.way == Way.OFF) finish(it, "refused", well = false) }
    }

    private fun hangUp(why: String) {
        if (line != Line.DOWN) journal.note("connection", "state" to "down", "why" to why)
        visit++
        connection?.close()
        connection = null
        line = Line.DOWN
        asking = false
        retry?.cancel()
    }

    private fun pauseThenTry() {
        if (!mayRun()) return
        val pause = minOf(PAUSES[failures.coerceIn(0, PAUSES.size - 1)], if (starting()) 1000 else Long.MAX_VALUE)
        retry?.cancel()
        retry = loop.after(pause) { tryNow() }
    }

    /** The known address gave no answer, or another TV answered there. */
    private fun silent(other: Boolean) {
        failures++
        misses++
        val now = loop.now()
        val since = silentSince ?: now.also { silentSince = now }
        if (other) journal.note("connection", "problem" to "another TV at the old address")
        if (change == null && misses >= 2) {
            if (now - since >= PATIENCE) searchIfDue() else later(since + PATIENCE - now) { if (silentSince == since) searchIfDue() }
        }
        pauseThenTry()
        refresh()
    }

    private fun searchIfDue(pressed: Boolean = false) {
        val known = pairing ?: return
        val now = loop.now()
        val last = lastSearchAt
        val gap = if (pressed || searches == 0) 20_000 else SEARCH_GAPS[(searches - 1).coerceAtMost(SEARCH_GAPS.size - 1)]
        if (searching || !front || !mayRun() || silentSince == null || (last != null && now - last < gap)) return
        search(known) { found -> if (!found && change == null && silentSince != null && front) tvIsOff(Off.OFF) }
    }

    /** Looks for the known TV at another address, and takes the address over if it is there. */
    private fun search(known: Pairing, done: (Boolean) -> Unit) {
        val here = wifi ?: return
        searching = true
        searches++
        lastSearchAt = loop.now()
        link.search(listOf(here.address, known.ip)) { tvs ->
            searching = false
            val now = pairing
            val found = tvs.firstOrNull { it.duid == known.duid }
            if (found != null && now != null && now.duid == known.duid && wifi == here) {
                if (found.ip != now.ip) keepAddress(now.copy(ip = found.ip))
                failures = 0
                if (change == null) heard(found)
                tryNow()
            }
            done(found != null)
            refresh()
        }
    }

    private fun keepAddress(new: Pairing) {
        journal.note("pairing", "new-address" to new.ip)
        pairing = new
        store.pairing = new
    }

    /** The known TV answered. */
    private fun heard(tv: TvDetails) {
        val now = loop.now()
        val silent = silentSince                    // one lost answer is not a TV that woke
        if ((silent != null && now - silent >= PATIENCE) || !tv.on || expectOff || change?.way == Way.ON) wokeAt = now
        if (misses > 0) { searches = 0; failures = 0 }              // it was gone and is back: a fresh start
        lastAnswerAt = now
        heardSinceFront = true
        silentSince = null
        missedChecks = 0
        pressNeedsAnswer = false
        misses = 0
        if (tv.on) {
            off = Off.NO
            weTurnedItOffAt = null
            if (expectOff) {
                expectOff = false
                saveOnSeen(now)
                journal.note("power", "tv" to "is on now")
                val connected = line == Line.UP && change?.opened != true        // the one that carried the power key is about to be closed
                if (front && refusal == null && !waitForPress && !connected && change?.way != Way.OFF) startUntil(now + STARTING) else { ready(); takesButtons = connected }
            }
        } else if (change == null) {
            hangUp("the TV is in standby")
            tvIsOff(Off.OFF)
            retry = loop.after(STANDBY_PACE) { tryNow() }       // it may be turned on by its own remote
        }
        refresh()
    }

    /** Between "on" and the first moment in which it takes a button. */
    private fun starting() = loop.now() < startingUntil && refusal == null && wifi != null

    private fun startUntil(end: Long) {
        startingUntil = end
        loop.after(end - loop.now()) {
            if (startingUntil != end) return@after
            startingUntil = 0
            justOnUntil = loop.now() + JUST_ON          // the line has said "on" until now: a press that is on its way must not turn it off
            journal.note("power", "tv" to "takes long to start")
            refresh()
        }
    }

    /** Only now "The TV is on" is of use to anybody. */
    private fun ready() {
        startingUntil = 0
        takesButtons = true
        justOnUntil = loop.now() + JUST_ON
        journal.note("power", "tv" to "is ready")
        if (change?.way != Way.OFF) say(Message.TV_IS_ON, JUST_ON)
    }

    private fun tvIsOff(how: Off) {
        if (off == Off.NO) journal.note("power", "tv" to "seems off")
        if (off != Off.DID_NOT_TURN_ON) off = how               // "Is it plugged in?" stays until the TV answers
        expectOff = true
        startingUntil = 0
        takesButtons = false
        showPlay = false
        passing = null                          // "The TV is on" must not stand over a TV that is off
        dropWaiting("the TV is off")
        refresh()
    }

    /** While connected: every 5 seconds, is the TV still there, and is its sound on? */
    private fun poll(mine: Int) {
        if (mine != visit || line != Line.UP) return
        check(mine)
        if (change == null && loop.now() >= mutePressUntil) readMute(muteRound, null)
        if (++polls % APPS_EVERY == 0) logApps()
        loop.after(POLL) { if (mine == visit) failures = 0; poll(mine) }    // a connection that lasts ends the growing pauses
    }

    private var polls = 0
    private var pressesSoFar = 0

    private fun logApps() { if (watchApps && line == Line.UP && change == null) pairing?.let { link.logApps(it.ip) } }

    /** A little after a press that may have changed what the TV shows, unless another press has followed. */
    private fun logAppsSoon() {
        if (!watchApps) return
        val mine = pressesSoFar
        loop.after(APPS_AFTER) { if (mine == pressesSoFar) logApps() }
    }

    private fun check(mine: Int) {
        val known = pairing ?: return
        link.details(known.ip) { tv ->
            if (mine != visit || line != Line.UP) return@details
            if (tv != null && tv.duid == known.duid) { heard(tv); return@details }
            if (++missedChecks < 2) { check(mine); return@details }
            hangUp("no answer twice")
            if (pressNeedsAnswer && change == null) say(Message.NO_ANSWER)
            pressNeedsAnswer = false
            silent(tv != null)
        }
    }

    // ------------------------------------------------------------ presses

    /** One press is one action: a second one within 300 ms is ignored, except on the quick buttons. */
    private fun accept(name: String, quick: Boolean): Boolean {
        val now = loop.now()
        val before = lastPress.put(name, now)
        val ok = quick || before == null || now - before >= DOUBLE
        if (ok) pressesSoFar++ else lastPress[name] = before
        journal.note("press", "button" to name, "taken" to ok, "line" to line, "showing" to shown?.message)
        return ok
    }

    /** Sends now, waits for the connection, or says why not. Null when the press was not taken. */
    private fun ordinary(name: String, act: () -> Unit): Unit? {
        waitForPress = false
        if (standing() != null || pairing == null) { showAgain(); tryNow(); searchIfDue(pressed = true); return null }
        if (line == Line.UP && waiting.isEmpty() && loop.now() - upAt >= SETTLE) { act(); return Unit }
        val item = Waiting(loop.now(), name, act)
        waiting.addLast(item)
        failures = 0                            // short pauses while a press waits
        loop.after(WAIT_LIMIT) { if (item in waiting) waitedTooLong() }
        if (line == Line.DOWN) { retry?.cancel(); tryNow() }
        return Unit
    }

    private fun waitedTooLong() {
        dropWaiting("3 seconds are over")
        when {
            wifi == null -> { noWifiSince = noWifiSince ?: loop.now(); passing = null }
            line == Line.UP || heardSinceFront -> say(Message.NO_ANSWER)
            else -> { passing = null; tvIsOff(Off.OFF) }
        }
        refresh()
    }

    /** All or none: a later press without the earlier ones would do the wrong thing on the TV. */
    private fun dropWaiting(why: String) {
        if (waiting.isNotEmpty()) journal.note("waiting", "dropped" to waiting.joinToString(" ") { it.name }, "why" to why)
        waiting.clear()
        flushing?.cancel()
    }

    private fun sendWaiting() {
        flushing?.cancel()
        if (line != Line.UP || change != null) return
        waiting.removeFirstOrNull()?.act?.invoke() ?: return
        if (waiting.isNotEmpty()) flushing = loop.after(KEY_GAP) { sendWaiting() }
    }

    private fun sendKey(key: Key, ok: OkWay = store.okWay) {
        val now = loop.now()
        if (key != Key.OK) connection?.send(key.code) else if (ok.held) connection?.hold(ok.code) else connection?.send(ok.code)
        lastSentAt = now
        if (key.message != null || key == Key.OK) logAppsSoon()
        if (key == Key.PAUSE) showPlay = true
        if (key == Key.PLAY) showPlay = false
        if (now - (lastAnswerAt ?: 0) > 2000) { pressNeedsAnswer = true; check(visit) }
        if (key == Key.VOLUME_UP || key == Key.VOLUME_DOWN) {
            val round = muteRound                               // a press on Mute meanwhile has readings of its own
            loop.after(VOLUME_MUTE_READ) { readMute(round, null) }
        }
        if (key == Key.MUTE) {
            val mine = ++muteRound
            mutePressUntil = now + MUTE_READS.last() + 1000
            for (wait in MUTE_READS) loop.after(wait) { readMute(mine, muted) }
        }
    }

    private fun readMute(mine: Int, before: Boolean?) {
        val known = pairing ?: return
        if (line != Line.UP || mine != muteRound) return
        link.muted(known.ip) { now ->
            if (now == null || mine != muteRound || line != Line.UP) return@muted
            // Once the press has shown its effect, its later readings only keep the button right.
            if ((before != null && now != before && mutePressUntil > 0) || (!now && passing == Message.SOUND_OFF)) {
                mutePressUntil = 0
                say(if (now) Message.SOUND_OFF else Message.SOUND_ON)
            }
            muted = now
            refresh()
        }
    }

    /** What OK sends now. */
    val okWay get() = store.okWay

    /** For the test in Setup: one OK, sent in this way. */
    fun pressOk(way: OkWay) = loop.post {
        if (!accept("OK", false)) return@post
        ordinary("OK") { journal.note("ok", "try" to way); sendKey(Key.OK, way) }
        refresh()
    }

    /** For the test in Setup: from now on, this is what OK sends. */
    fun useForOk(way: OkWay) = loop.post {
        journal.note("ok", "from-now-on" to way)
        store.okWay = way
    }

    /** For the trial: closes the app on the TV, then asks for one programme in it. */
    fun tryShow(show: Show, way: ShowWay) = loop.post {
        if (!accept("$show $way", false)) return@post
        ordinary(show.name) {
            val known = pairing ?: return@ordinary
            val id = show.app.ids[0]
            showPlay = false
            link.closeApp(known.ip, id) { loop.after(CLOSED_APP) {
                if (line != Line.UP || change != null) { journal.note("trial", "dropped" to show); if (change == null) say(Message.NO_ANSWER); return@after refresh() }
                journal.note("trial", "show" to show, "way" to way)
                when (way) {
                    ShowWay.TAG_ID -> connection?.openAt(id, show.id)
                    ShowWay.TAG_ADDRESS -> connection?.openAt(id, show.address)
                    ShowWay.DATA -> link.startWith(known.ip, known, id, mapOf("id" to show.id, "contentId" to show.id, "url" to show.address,
                        "PAYLOAD" to "{\"values\":${Json.quote(show.id)}}")) { }
                }
                logAppsSoon()
            } }
        }?.let { say(show.app.message) }
        refresh()
    }

    private fun launch(app: TvApp, attempt: Int) {
        val known = pairing ?: return
        showPlay = false
        logAppsSoon()
        link.launch(known.ip, app.ids[attempt]) { status ->
            when {
                status == 200 -> { }
                status != null && attempt + 1 < app.ids.size -> launch(app, attempt + 1)
                change == null -> { say(if (status == null) Message.NO_ANSWER else Message.DID_NOT_OPEN); refresh() }
            }
        }
    }

    // ------------------------------------------------------------ power

    /** Reads the TV's state, then settles which way this change goes. */
    private fun decide(c: Change, attempt: Int) {
        val known = pairing ?: return finish(c, "not paired", well = false)
        if (otherWifi()) return finish(c, "another Wi-Fi", well = false)
        if (loop.now() >= c.limit) return sleptThrough(c)
        if (expectOff && c.want != Want.OFF) return turnOn(c)                         // nothing to ask: wake it at once
        c.reading = true
        val asked = loop.now()
        var settled = false
        fun silence() { if (!settled && change === c && c.way == Way.DECIDING) { settled = true; settle(c, null, attempt) } }
        link.details(known.ip) { answer ->
            val tv = answer?.takeIf { it.duid == known.duid }
            // Without a network every try fails at once. The pause gives Android the time to say so.
            if (tv == null) { loop.after(asked + TRY_PAUSE - loop.now()) { silence() }; return@details }
            // An "on" that comes late still settles it; anything else late has been counted as silence.
            if (change === c && c.way == Way.DECIDING && (!settled || tv.on)) { settled = true; settle(c, tv, attempt) }
        }
        loop.after(POWER_READING) { silence() }
    }

    private fun settle(c: Change, tv: TvDetails?, attempt: Int) {
        c.reading = false
        if (loop.now() >= c.limit) return sleptThrough(c)
        journal.note("power", "read" to if (tv == null) "silence" else if (tv.on) "on" else "standby", "on-only" to c.onOnly)
        when {
            tv != null && tv.on -> {
                heard(tv)
                when {
                    c.onOnly -> { say(Message.TV_IS_ON); finish(c, "it is on already") }
                    refusal != null -> finish(c, "Setup is needed", well = false)
                    else -> turnOff(c, loop.now())
                }
            }
            tv != null && c.want == Want.OFF -> { finish(c, "it is off already"); tvIsOff(Off.OFF) }
            tv != null -> { lastAnswerAt = loop.now(); heardSinceFront = true; turnOn(c) }
            wifi == null -> waitForWifi(c, PATIENCE)            // not the TV's silence
            attempt < c.tries -> decide(c, attempt + 1)
            c.want == Want.OFF -> { say(Message.NO_ANSWER); finish(c, "no answer", well = false) }
            else -> turnOn(c)
        }
        refresh()
    }

    /** The device slept in the middle of a power change. Nobody remembers that press, so it ends without a word. */
    private fun sleptThrough(c: Change) {
        hangUp("a new start")
        finish(c, "its time passed while the device slept", well = false)
    }

    /** The Wi-Fi may be rejoining: [wifiIs] goes on with the change when it is back. */
    private fun waitForWifi(c: Change, ms: Long) = loop.after(ms) {
        if (change === c && c.way == Way.DECIDING && wifi == null) {
            noWifiSince = loop.now() - PATIENCE
            finish(c, "no Wi-Fi", well = false)
        }
    }

    private fun turnOff(c: Change, now: Long) {
        c.way = Way.OFF
        c.limit = now + OFF_LIMIT
        startingUntil = 0
        journal.note("power", "turning" to "off")
        passing = null
        saveChange(c)
        tick(c)
    }

    private fun turnOn(c: Change) {
        c.way = Way.ON
        takesButtons = false
        c.limit = loop.now() + ON_LIMIT
        c.fast = weTurnedItOffAt.let { it != null && loop.now() - it < JUST_OFF }
        weTurnedItOffAt = null
        expectOff = true
        showPlay = false
        hangUp("turning on")
        journal.note("power", "turning" to "on")
        saveChange(c)
        tick(c)
    }

    private fun tick(c: Change) {
        if (change !== c) return
        c.ticker?.cancel()
        val now = loop.now()
        if (now >= c.limit) return outOfTime(c)
        if (c.way == Way.OFF) offStep(c, now) else onStep(c, now)
        if (change === c) { c.ticker = loop.after(if (c.way == Way.OFF && !c.keySent) 300 else 1000) { tick(c) } }
    }

    private fun outOfTime(c: Change) {
        if (c.way == Way.OFF) {
            hangUp("the TV did not go off")          // the next press gets a new connection
            finish(c, "still not off", well = false)
            say(Message.NO_ANSWER)
            refresh()
        } else {
            tvIsOff(Off.DID_NOT_TURN_ON)
            searches = 0                        // those of the turn-on do not slow down the looking that follows
            finish(c, "it did not turn on")
        }
    }

    private fun offStep(c: Change, now: Long) {
        if (!c.keySent && now - c.startedAt > OFF_KEY_LIMIT) { c.limit = now; return outOfTime(c) }
        if (!c.keySent && line == Line.DOWN && now >= quietUntil) tryNow()
        if (wifi == null || c.reading || (!c.keySent && (line != Line.UP || now - upAt < SETTLE))) return
        read(c) { tv ->
            when {
                tv == null -> if (c.keySent && ++c.silences >= 2) isOff(c)
                !tv.on -> { isOff(c); if (c.keySent) weTurnedItOffAt = loop.now() }
                !c.keySent -> { c.silences = 0; if (loop.now() - now <= FRESH) sendPower(c) }
                else -> c.silences = 0
            }
        }
    }

    private fun isOff(c: Change) {
        finish(c, "it is off")
        hangUp("the TV is off")
        tvIsOff(Off.OFF)
        pauseThenTry()
    }

    private fun onStep(c: Change, now: Long) {
        val known = pairing ?: return finish(c, "not paired", well = false)
        if (otherWifi()) return finish(c, "another Wi-Fi", well = false)
        if (wifi == null) {
            c.standbySince = null
            val gone = noWifiSince
            if (!c.answered && gone != null && now - gone >= PATIENCE) {
                expectOff = c.knownOff                  // it was never the TV's silence
                finish(c, "no Wi-Fi", well = false)
            }
            return
        }
        // A TV that has just gone off does not heed packets. The key alone gets one chance, then all goes on as always.
        if (c.fast && (c.keySent || now - c.startedAt >= FAST_TRY)) { c.fast = false; c.standbySince = null }
        if (!c.fast) link.wake(known.mac, known.ip)
        val due = ON_SEARCHES.getOrNull(c.searchesDone)
        if (due != null && !c.answered && now - c.startedAt >= due && !searching) { c.searchesDone++; search(known) { } }
        if (c.reading) return
        read(c) { tv ->
            when {
                tv == null -> { c.standbySince = null; c.fast = false }     // it may be starting afresh
                tv.on -> { heard(tv); finish(c, "it is on") }
                else -> standby(c, now)
            }
        }
    }

    /** The TV answers, but is not on. It gets the power key only if it stays so, without a silence, for 10 seconds:
     *  it may be waking. One that we have just turned off ourselves is not, so it gets the key at once. */
    private fun standby(c: Change, asked: Long) {
        val now = loop.now()
        wokeAt = now
        if (!c.answered) { c.answered = true; c.limit = c.startedAt + ON_LIMIT_ANSWERED; saveChange(c) }
        val since = c.standbySince ?: asked.also { c.standbySince = asked }
        if (c.keySent || refusal != null || (!c.fast && now - since < STANDBY_LASTS)) return
        when {
            line == Line.DOWN -> if (now >= quietUntil) { journal.note("power", "standby" to "lasts, opening the connection"); c.opened = true; openLine() }
            line == Line.UP && now - upAt >= SETTLE && now - asked <= FRESH -> sendPower(c)
        }
    }

    /** The only place that sends the power key: once for a change, on a reading at most 2 seconds old. */
    private fun sendPower(c: Change) {
        if (c.keySent) return
        c.keySent = true
        saveChange(c)
        journal.note("power", "key" to "sent", "turning" to c.way)
        connection?.send("KEY_POWER")
        lastSentAt = loop.now()
    }

    /** One reading for a change. Another TV at the address counts as silence. */
    private fun read(c: Change, done: (TvDetails?) -> Unit) {
        val known = pairing ?: return
        c.reading = true
        link.details(known.ip) { tv ->
            c.reading = false
            if (change !== c) return@details
            val same = tv?.takeIf { it.duid == known.duid }
            if (same != null) lastAnswerAt = loop.now()
            done(same)
            refresh()
        }
    }

    /** [well] is false when the app must stay open to say why. */
    private fun finish(c: Change, how: String, well: Boolean = true) {
        if (!well) leaving = null
        journal.note("power", "ended" to how, "ms" to loop.now() - c.startedAt, "key-sent" to c.keySent)
        c.ticker?.cancel()
        change = null
        if (c.way != Way.DECIDING) store.change?.let { store.change = it.copy(ended = true) }
        if (c.opened) hangUp("the turn-on is over")
        failures = 0
        if (leaving != null) leaveNow()
        else if (!front) hangUp("the app was left")
        else tryNow()
        refresh()
    }

    private fun leaveNow() { val close = leaving; leaving = null; close?.invoke() }

    private fun saveChange(c: Change) {
        store.change = SavedChange(store.boot, c.startedAt, c.way == Way.ON, c.keySent, c.answered, null, ended = false)
    }

    private fun saveOnSeen(now: Long) { store.change?.let { if (it.turningOn && it.onSeenAt == null) store.change = it.copy(onSeenAt = now) } }

    /** After a restart of the app: goes on with a change that is still within its limit. */
    private fun takeUpChange() {
        val saved = store.change ?: return
        val now = loop.now()
        if (saved.boot != store.boot || now < saved.startedAt) return
        if (saved.turningOn && saved.onSeenAt != null) justOnUntil = minOf(saved.onSeenAt, now) + JUST_ON
        val limit = saved.startedAt + if (!saved.turningOn) OFF_LIMIT else if (saved.answered) ON_LIMIT_ANSWERED else ON_LIMIT
        if (saved.ended || now >= limit || pairing == null) return
        journal.note("power", "taken-up" to if (saved.turningOn) "on" else "off", "key-sent" to saved.keySent)
        val c = Change(saved.startedAt, saved.turningOn)
        c.way = if (saved.turningOn) Way.ON else Way.OFF
        c.keySent = saved.keySent
        c.answered = saved.answered
        c.limit = limit
        change = c
        if (saved.turningOn) expectOff = true
        // The Wi-Fi is not known yet at this moment, so the first step waits a little.
        c.ticker = loop.after(1000) { tick(c) }
    }

    // ------------------------------------------------------------ the line

    private fun otherWifi(): Boolean {
        val here = wifi?.range ?: return false
        val home = pairing?.range ?: return false
        return home.isNotEmpty() && here != home
    }

    /** What stands on the line until its cause is gone. */
    private fun standing(): Message? {
        val now = loop.now()
        val gone = noWifiSince
        return when {
            change?.way == Way.ON || (change?.onOnly == true) -> Message.TURNING_ON
            change?.way == Way.OFF -> Message.TURNING_OFF
            change.let { it != null && now - it.startedAt >= HOLD_ON } -> Message.PLEASE_WAIT
            refusal != null -> Message.SETUP_NEEDED
            wifi == null && gone != null && now - gone >= PATIENCE && now - frontAt >= WIFI_GRACE -> Message.NO_WIFI
            wifi != null && otherWifi() -> Message.OTHER_WIFI
            asking -> Message.CHOOSE_ALLOW
            starting() -> Message.TURNING_ON
            off == Off.DID_NOT_TURN_ON -> Message.DID_NOT_TURN_ON
            off == Off.OFF -> Message.TV_IS_OFF
            else -> null
        }
    }

    private fun showAgain() {
        passing = null
        refresh()
    }

    private fun say(message: Message?, forMs: Long = PASSING) {
        if (message == null) return
        journal.note("message", "passing" to message)
        passing = message
        passingUntil = loop.now() + forMs
        loop.after(forMs) { refresh() }
    }

    private fun later(ms: Long, task: () -> Unit) { loop.after(maxOf(ms, 0) + 1) { task() } }

    private fun refresh() {
        if (loop.now() >= passingUntil) passing = null
        val standing = standing()
        // While the TV is being turned on or off, that is what the line says.
        val message = if (held) Message.KEEP_HOLDING else if (change != null && standing != null) standing else passing ?: standing
        val view = View(message, muted, showPlay, change != null || starting(), pairing != null, line == Line.UP, lastAnswerAt, refusal)
        if (view == shown) return
        if (view.message != shown?.message) journal.note("message", "line" to view.message)
        shown = view
        show(view)
    }

    companion object {
        const val PASSING = 5000L
        const val DOUBLE = 300L
        const val SETTLE = 1000L                // first key after connecting
        const val WAIT_LIMIT = 3000L
        const val KEY_GAP = 150L
        const val POLL = 5000L
        const val PATIENCE = 3000L
        const val WIFI_GRACE = 5000L
        const val VERDICT_WAIT = 8000L
        const val ALLOW_WAIT = 40_000L
        const val SLOW_START = 30_000L
        const val REFUSED_PACE = 5000L
        const val JUST_ON = 10_000L
        const val STARTING = 25_000L            // a real one took 14 seconds from "on" to its first key
        const val JUST_OFF = 20_000L
        const val FAST_TRY = 5000L
        const val CLOSED_APP = 2000L
        const val APPS_AFTER = 4000L
        const val APPS_EVERY = 6
        const val REMEMBER_TURN_ON = 90_000L
        const val FRESH = 2000L
        const val OFF_LIMIT = 15_000L
        const val OFF_KEY_LIMIT = 11_000L
        const val ON_LIMIT = 40_000L
        const val ON_LIMIT_ANSWERED = 60_000L
        const val STANDBY_LASTS = 10_000L
        const val CLOSE_WAIT = 10_000L
        const val STANDBY_PACE = 5000L
        const val POWER_READING = 2500L
        const val TRY_PAUSE = 1500L
        const val DECIDE_LIMIT = 20_000L
        const val HOLD_ON = 500L
        val PAUSES = longArrayOf(500, 500, 1000, 2000, 4000, 8000, 10_000)
        val SEARCH_GAPS = longArrayOf(60_000, 120_000, 300_000, 600_000)
        val ON_SEARCHES = longArrayOf(10_000, 25_000)
        const val VOLUME_MUTE_READ = 700L
        val MUTE_READS = longArrayOf(400, 1000, 1800)
    }
}
