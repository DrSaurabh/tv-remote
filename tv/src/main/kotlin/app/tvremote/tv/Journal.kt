package app.tvremote.tv

import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Where everything that happens is written down. */
interface Journal {
    fun note(what: String, vararg details: Pair<String, Any?>)
    fun trouble(what: String, error: Throwable, vararg details: Pair<String, Any?>)

    object None : Journal {
        override fun note(what: String, vararg details: Pair<String, Any?>) = Unit
        override fun trouble(what: String, error: Throwable, vararg details: Pair<String, Any?>) = Unit
    }
}

/**
 * The log on the device: small files in [folder], the oldest dropped first.
 * Lines are queued and written by one thread, so writing never slows a press.
 */
class FileJournal(
    private val folder: File,
    private val redactor: Redactor,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val maxFileBytes: Long = 1024 * 1024,
    private val maxFiles: Int = 10,
    private val maxAgeMs: Long = 14L * 24 * 60 * 60 * 1000,
    private val maxQueue: Int = 10_000,
) : Journal {
    private val lock = Object()
    private val queue = ArrayDeque<String>()
    private var dropped = 0
    private var writing = false
    private val fileLock = Any()

    init {
        Thread({ while (true) writeWaiting() }, "journal").apply { isDaemon = true; start() }
    }

    override fun note(what: String, vararg details: Pair<String, Any?>) = add(line(what, details))

    override fun trouble(what: String, error: Throwable, vararg details: Pair<String, Any?>) =
        add(line(what, details) + "\n" + trace(error))

    /** Writes at once, on the caller's thread. For a crash, when no other thread may get the time. */
    fun lastWords(what: String, error: Throwable) {
        val waiting = synchronized(lock) { queue.toList().also { queue.clear() } }
        write(waiting + redactor.clean(line(what, emptyArray()) + "\n" + trace(error)))
    }

    /** Waits until everything noted so far is in the files. */
    fun flush(timeoutMs: Long = 3000) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(lock) {
            while (queue.isNotEmpty() || writing) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) return
                lock.wait(left)
            }
        }
    }

    /** The log files, oldest first. */
    fun files(): List<File> = (folder.listFiles() ?: emptyArray()).filter { NAME.matches(it.name) }.sortedBy { it.name }

    /** Copies the whole log into one file. */
    fun exportTo(target: File, heading: String) {
        flush()
        synchronized(fileLock) {
            FileOutputStream(target).use { out ->
                out.write((redactor.clean(heading) + "\n\n").toByteArray())
                for (file in files()) file.inputStream().use { it.copyTo(out) }
            }
        }
    }

    /** The newest [count] entries, newest first. An entry that takes several lines, such as a crash, stays in its order. */
    fun newest(count: Int): List<String> {
        flush()
        val entries = ArrayDeque<String>()
        var rest = ""
        synchronized(fileLock) {
            for (file in files().asReversed()) {
                for (line in file.readLines().asReversed()) {
                    if (!BEGINS.containsMatchIn(line)) { rest = "\n" + line + rest; continue }
                    entries.addLast(line + rest); rest = ""
                    if (entries.size >= count) return entries.toList()
                }
            }
        }
        if (rest.isNotEmpty()) entries.addLast(rest.trimStart())        // such as "lines were dropped here"
        return entries.toList()
    }

    private fun line(what: String, details: Array<out Pair<String, Any?>>): String {
        val time = ZonedDateTime.ofInstant(Instant.ofEpochMilli(wallClock()), ZoneId.systemDefault()).format(TIME)
        return "$time  $what" + details.joinToString("") { (name, value) -> "  $name=$value" }
    }

    private fun add(text: String) {
        val clean = redactor.clean(text)
        synchronized(lock) {
            if (queue.size >= maxQueue) { queue.removeFirst(); dropped++ }
            queue.addLast(clean)
            lock.notifyAll()
        }
    }

    private fun writeWaiting() {
        val batch: List<String>
        synchronized(lock) {
            while (queue.isEmpty()) lock.wait()
            batch = (if (dropped > 0) listOf("($dropped lines were dropped here)") else emptyList()) + queue
            dropped = 0
            queue.clear()
            writing = true
        }
        write(batch)
        synchronized(lock) { writing = false; lock.notifyAll() }
    }

    /** A log that cannot be written must not stop the remote, so errors end here. */
    private fun write(lines: List<String>) = synchronized(fileLock) {
        try {
            folder.mkdirs()
            var file = files().lastOrNull()?.takeIf { it.length() < maxFileBytes } ?: newFile()
            var out = FileOutputStream(file, true)
            try {
                for (line in lines) {
                    val bytes = (line.take(MAX_LINE) + "\n").toByteArray()
                    if (file.length() + bytes.size > maxFileBytes && file.length() > 0) {
                        out.close(); file = newFile(); out = FileOutputStream(file, true)
                    }
                    out.write(bytes)
                }
            } finally { out.close() }
            val oldest = wallClock() - maxAgeMs
            val all = files()
            all.forEachIndexed { index, old ->
                if (old != file && (index < all.size - maxFiles || old.lastModified() < oldest)) old.delete()
            }
        } catch (_: java.io.IOException) { }
    }

    /** Names carry a rising number, so that a clock set back cannot change the order. */
    private fun newFile(): File {
        val last = files().lastOrNull()?.name?.let { NAME.matchEntire(it)?.groupValues?.get(1)?.toLong() } ?: 0
        return File(folder, "remote-%08d.log".format(java.util.Locale.ROOT, last + 1))
    }

    companion object {
        private const val MAX_LINE = 20_000
        private val NAME = Regex("remote-([0-9]{8})\\.log")
        private val BEGINS = Regex("^\\d{4}-\\d\\d-\\d\\d ")
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS xxx")
        fun trace(error: Throwable): String = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString().trimEnd()
    }
}
