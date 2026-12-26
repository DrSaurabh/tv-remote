package app.tvremote

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.AtomicFile
import app.tvremote.tv.AddressRule
import app.tvremote.tv.Engine
import app.tvremote.tv.FileJournal
import app.tvremote.tv.HomeNetwork
import app.tvremote.tv.HomeRule
import app.tvremote.tv.Ip
import app.tvremote.tv.Journal
import app.tvremote.tv.OkWay
import app.tvremote.tv.Pairing
import app.tvremote.tv.Ports
import app.tvremote.tv.RealLink
import app.tvremote.tv.RealLoop
import app.tvremote.tv.Redactor
import app.tvremote.tv.SavedChange
import app.tvremote.tv.Store
import app.tvremote.tv.Wifi
import java.io.File
import java.io.IOException
import java.util.TimeZone
import app.tvremote.tv.View as Shown

/** The app: one engine for as long as Android keeps the process. */
open class RemoteApp : Application() {
    lateinit var journal: FileJournal private set
    lateinit var engine: Engine private set
    @Volatile var shown: Shown? = null
        private set
    /** The screen that is looking, on the main thread. */
    var watcher: ((Shown) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var network: Network? = null
    @Volatile private var wifi: Wifi? = null

    /** Tests replace these three; nothing else does. */
    protected open fun rule(wifi: Wifi): AddressRule = HomeRule(wifi)
    protected open val ports = Ports()
    open fun clock() = SystemClock.elapsedRealtime()     // goes on while the device sleeps

    override fun onCreate() {
        super.onCreate()
        begin()
    }

    protected open fun begin() {
        val redactor = Redactor()
        journal = FileJournal(File(noBackupFilesDir, "log"), redactor)
        logStart()
        logCrashes()
        if (draft.exists()) { journal.note("note", "about" to "unfinished", "words" to draft.readText()); draft.delete() }
        val home = HomeNetwork({ wifi?.let(::rule) }, { network?.bindSocket(it) }, { network?.bindSocket(it) })
        val loop = RealLoop(journal) { clock() }
        val link = RealLink(home, loop, journal, redactor, deviceName(), { wakeTargets(wifi) }, ports)
        engine = Engine(loop, link, FileStore(this, journal), journal, redactor, watchApps = BuildConfig.DEBUG) { now ->
            main.post { shown = now; watcher?.invoke(now) }
        }
        watchWifi()
    }

    /** One can tell the devices apart by this in the TV's list, and the test app from the real one. */
    private fun deviceName() = (if (BuildConfig.DEBUG) "TV Remote test " else "TV Remote ") + Build.MODEL

    private fun logStart() {
        val config = resources.configuration
        val screen = resources.displayMetrics
        journal.note("start", "app" to BuildConfig.VERSION_NAME, "test-version" to BuildConfig.DEBUG,
            "device" to "${Build.MANUFACTURER} ${Build.MODEL}", "android" to Build.VERSION.RELEASE, "api" to Build.VERSION.SDK_INT,
            "zone" to TimeZone.getDefault().id, "language" to config.locales.toLanguageTags(),
            "font-scale" to config.fontScale, "screen" to "${screen.widthPixels}x${screen.heightPixels}", "density" to screen.densityDpi,
            "vibrates" to Buzz.can(this), "folder" to filesDir.path)
    }

    /** A note that was being written when the app was left. */
    val draft get() = File(noBackupFilesDir, "note.txt")

    private fun logCrashes() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { journal.lastWords("crash in ${thread.name}", error) } finally { before?.uncaughtException(thread, error) }
        }
    }

    private var inFront: Any? = null

    /** The window [who] is in front. Android may stop an old window after a new one has started: only the newest counts. */
    fun cameToFront(who: Any) { inFront = who; engine.toFront() }
    fun wentBack(who: Any) { if (inFront === who) { inFront = null; engine.toBack() } }

    protected open fun wifiIs(through: Network?, now: Wifi?) {
        network = through
        wifi = now
        engine.wifiIs(now)
    }

    protected open fun watchWifi() {
        val manager = getSystemService(ConnectivityManager::class.java)
        val known = LinkedHashMap<Network, Wifi>()
        fun tell() {
            val best = known.entries.lastOrNull()
            wifiIs(best?.key, best?.value)
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        manager.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                val own = properties.linkAddresses.firstOrNull { it.address is java.net.Inet4Address && !it.address.isLinkLocalAddress }
                val address = own?.address?.hostAddress
                if (address == null) known.remove(network) else known[network] = Wifi(address, own.prefixLength)
                tell()
            }
            override fun onLost(network: Network) { known.remove(network); tell() }
        }, main)
    }

    companion object {
        /** Everybody, and the Wi-Fi's own broadcast address. */
        fun wakeTargets(wifi: Wifi?): List<String> {
            val own = wifi?.let { Ip.parse(it.address) }
            val near = own?.let { Ip.text((it and Ip.mask(wifi.prefix)) or (Ip.mask(wifi.prefix) xor 0xFFFFFFFFL)) }
            return listOfNotNull(HomeRule.EVERYONE, near)
        }
    }
}

/** A short vibration, on devices that can. */
object Buzz {
    @Suppress("DEPRECATION")
    private fun motor(context: Context) = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    fun can(context: Context) = motor(context)?.hasVibrator() == true
    fun short(context: Context) {
        if (can(context)) motor(context)?.vibrate(VibrationEffect.createOneShot(30, VibrationEffect.DEFAULT_AMPLITUDE))
    }
}

/** What is remembered, in two small files that are left out of Android's backups. Each is replaced as a whole. */
class FileStore(context: Context, private val journal: Journal) : Store {
    private val pairingFile = AtomicFile(File(context.noBackupFilesDir, "pairing.json"))
    private val okFile = AtomicFile(File(context.noBackupFilesDir, "ok.txt"))
    private val changeFile = AtomicFile(File(context.noBackupFilesDir, "power.json"))

    override val boot: Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
    override var pairing: Pairing? = read(pairingFile)?.let { Pairing.fromJson(it) ?: null.also { journal.note("store", "problem" to "the pairing is damaged") } }
        set(new) { field = new; write(pairingFile, new?.toJson()) }
    override var change: SavedChange? = read(changeFile)?.let(SavedChange::fromJson)
        set(new) { field = new; write(changeFile, new?.toJson()) }

    @Volatile override var okWay: OkWay = read(okFile)?.let { saved -> OkWay.entries.firstOrNull { it.name == saved } } ?: OkWay.ENTER
        set(new) { field = new; write(okFile, new.name) }

    private fun read(file: AtomicFile): String? = try { String(file.readFully()) } catch (_: IOException) { null }

    private fun write(file: AtomicFile, text: String?) {
        if (text == null) return file.delete()
        var out: java.io.FileOutputStream? = null
        try {
            out = file.startWrite()
            out.write(text.toByteArray())
            file.finishWrite(out)
        } catch (error: IOException) {
            file.failWrite(out)
            journal.trouble("could not save", error, "file" to file.baseFile.name)
        }
    }
}
