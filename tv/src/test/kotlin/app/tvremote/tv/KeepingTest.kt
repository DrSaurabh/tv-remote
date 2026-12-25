package app.tvremote.tv

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** The log, what is kept out of it, what is remembered, and which addresses are allowed. */
class KeepingTest {
    @get:Rule val folder = TemporaryFolder()
    private val secret = "sample+token/1"
    private var clock = System.currentTimeMillis()

    private fun journal(redactor: Redactor = Redactor(), bytes: Long = 1000, files: Int = 3, queue: Int = 10_000) =
        FileJournal(File(folder.root, "log"), redactor, { clock }, bytes, files, maxQueue = queue)

    @Test fun `the token goes in no form into the log`() {
        val r = Redactor().apply { addSecret(secret); addIdentifier("uuid:01234567-89ab-cdef-0123-456789abcdef") }
        val url = java.net.URLEncoder.encode(secret, "UTF-8")
        for (text in listOf("x $secret y", "wss://h/p?name=a&token=$url", "{\"token\":\"$secret\"}", "{\\\"token\\\":\\\"$secret\\\"}")) {
            val out = r.clean(text)
            assertFalse(out, out.contains(secret) || out.contains(url)); assertTrue(out, out.contains("[token]"))
        }
        val unknown = Redactor()
        assertEquals("a?token=[token]&b=1", unknown.clean("a?token=abc123&b=1"))
        for (json in listOf("{\"token\":\"abc123\"}", "{\"token\" : 12345678}", "{\\\"token\\\":\\\"abc123\\\"}", "{\"Token\":\"abc123"))
            unknown.clean(json).let { assertFalse(it, it.contains("abc123") || it.contains("12345678")) }
        assertEquals("tv ...cdef mac ...6677", unknown.clean("tv 01234567-89ab-cdef-0123-456789abcdef mac 22:33:44:55:66:77"))
        assertEquals("...cdef ...cdef", r.clean("uuid:01234567-89ab-cdef-0123-456789abcdef 01234567-89AB-CDEF-0123-456789ABCDEF".lowercase()))
        assertEquals("a plain line at 12:30:45.123", r.clean("a plain line at 12:30:45.123"))
    }

    @Test fun `the token stays out of files, errors and the export`() {
        val redactor = Redactor().apply { addSecret(secret) }
        val journal = journal(redactor)
        journal.note("open", "path" to "/x?token=$secret", "who" to Pairing("192.0.2.1", "d", "", "M", secret, "00", ""))
        journal.trouble("bad", IllegalStateException("with $secret", RuntimeException(secret)))
        journal.lastWords("crash", IllegalArgumentException(secret))
        val out = folder.newFile()
        journal.exportTo(out, "heading $secret")
        val all = out.readText()
        assertFalse(all, all.contains(secret))
        assertTrue(all.contains("heading [token]")); assertTrue(all.contains("IllegalStateException")); assertTrue(all.contains("crash"))
        assertFalse(Pairing("192.0.2.1", "d", "", "M", secret, "00", "").toString().contains(secret))
    }

    @Test fun `small files, the oldest dropped first, and the newest lines first`() {
        val journal = journal()
        repeat(200) { journal.note("line", "n" to it); if (it % 20 == 0) journal.flush() }
        journal.flush()
        assertEquals(3, journal.files().size)
        assertTrue(journal.files().all { it.length() <= 1000 })
        val newest = journal.newest(5)
        assertEquals(5, newest.size); assertTrue(newest[0].endsWith("n=199")); assertTrue(newest[4].endsWith("n=195"))
        val export = folder.newFile().also { journal.exportTo(it, "h") }.readLines().filter { "n=" in it }
        assertEquals("in order", export.sortedBy { it.substringAfter("n=").toInt() }, export)
    }

    @Test fun `a note without a time at the very beginning is kept`() {
        val journal = journal(bytes = 100_000); journal.note("one"); journal.flush()
        val file = journal.files()[0]; file.writeText("(46 lines were dropped here)\n" + file.readText())
        assertEquals(listOf("(46 lines were dropped here)"), journal.newest(9).drop(1))
    }

    @Test fun `a crash keeps the order of its lines among the newest`() {
        val journal = journal(bytes = 100_000)
        journal.note("before"); journal.trouble("fell over", IllegalStateException("made for the test")); journal.note("after"); journal.flush()
        val newest = journal.newest(3)
        assertTrue(newest[0].endsWith("after")); assertTrue(newest[2].endsWith("before"))
        val crash = newest[1].lines()
        assertTrue(newest[1], crash.size > 2 && "fell over" in crash[0] && crash.indexOfFirst { "made for the test" in it } < crash.indexOfFirst { it.trim().startsWith("at ") })
    }

    @Test fun `old files go, and a clock set back changes no order`() {
        val journal = journal(files = 10)
        repeat(30) { journal.note("line", "n" to it) }; journal.flush()
        val before = journal.files(); assertTrue(before.size > 1)
        clock -= 3L * 24 * 60 * 60 * 1000
        journal.note("after the clock went back"); journal.flush()
        assertTrue(journal.newest(1)[0].contains("went back")); assertEquals(before[0], journal.files()[0])
        before[0].setLastModified(clock - 15L * 24 * 60 * 60 * 1000)
        journal.note("one more"); journal.flush()
        assertFalse(before[0].exists())
    }

    @Test fun `a new start goes on in the same log`() {
        journal().run { note("first"); flush() }
        val again = journal(); again.note("second"); again.flush()
        assertEquals(1, again.files().size); assertEquals(2, again.newest(9).size)
    }

    @Test fun `a full queue drops the oldest lines and says so`() {
        val blocked = File(folder.root, "log")
        val journal = journal(bytes = 1_000_000, queue = 50)
        repeat(20_000) { journal.note("line", "n" to it) }
        journal.flush()
        val lines = journal.newest(100_000)
        assertTrue(lines[0].endsWith("n=19999"))
        val dropped = lines.mapNotNull { Regex("\\((\\d+) lines were dropped here\\)").find(it)?.groupValues?.get(1)?.toInt() }.sum()
        assertEquals("every line is there or counted", 20_000, dropped + lines.count { "n=" in it })
        assertTrue(blocked.exists())
    }

    @Test fun `a log that cannot be written stops nothing`() {
        File(folder.root, "log").writeText("a file where the folder should be")
        val journal = journal()
        journal.note("x"); journal.flush(); journal.lastWords("y", RuntimeException()); assertEquals(emptyList<String>(), journal.newest(5))
    }

    @Test fun `what is remembered comes back whole, and damage gives nothing`() {
        val pairing = Pairing("192.0.2.7", "uuid:\"odd\\one\n", "02:00:00:00:00:01", "M", secret, "0a".repeat(32), "192.0.2.0/24")
        assertEquals(pairing, Pairing.fromJson(pairing.toJson()))
        assertEquals(pairing.copy(token = null), Pairing.fromJson(pairing.copy(token = null).toJson()))
        val change = SavedChange(7, 1234567890123, true, true, false, 1234567890999, false)
        assertEquals(change, SavedChange.fromJson(change.toJson()))
        assertEquals(change.copy(onSeenAt = null), SavedChange.fromJson(change.copy(onSeenAt = null).toJson()))
        for (text in listOf("", "{}", "[]", pairing.toJson().dropLast(1), pairing.toJson().replace("192.0.2.7", "tv.example"), pairing.toJson().replace("0a0a", "0A0A")))
            assertNull(text, Pairing.fromJson(text))
        assertNull(SavedChange.fromJson("{\"boot\":1}"))
        val r = Random(4)
        for (json in listOf(pairing.toJson(), change.toJson())) repeat(5000) {
            val text = StringBuilder(json).apply { setCharAt(r.nextInt(length), r.nextInt(32, 127).toChar()) }.toString()
            Pairing.fromJson(text); SavedChange.fromJson(text)
        }
    }

    /** Real home addresses must not stand in the repository, so they are put together here. */
    private fun at(vararg parts: Int) = parts.joinToString(".")

    @Test fun `only private addresses in the own network are allowed`() {
        for (net in listOf(intArrayOf(192, 168, 7), intArrayOf(10, 1, 2), intArrayOf(172, 16, 0), intArrayOf(172, 31, 9))) {
            fun host(n: Int) = at(net[0], net[1], net[2], n)
            val rule = HomeRule(Wifi(host(20), 24))
            assertTrue(rule.allows(host(1))); assertTrue(rule.allows(host(254)))
            for (no in listOf(host(0), host(255), host(20), at(net[0], net[1], net[2] + 1, 5), "8.8.8.8", "127.0.0.1", "255.255.255.255", "0.0.0.0", "", "tv.example", host(1) + " ", host(300)))
                assertFalse(no, rule.allows(no))
            assertTrue(rule.allowsWake(host(255))); assertTrue(rule.allowsWake("255.255.255.255")); assertTrue(rule.allowsWake(host(5)))
            assertFalse(rule.allowsWake(at(net[0], net[1], net[2] + 1, 255)))
        }
        for (public in listOf(at(172, 32, 0), at(172, 15, 0), at(11, 0, 0), at(192, 169, 1), at(100, 64, 0))) {
            assertFalse(public, HomeRule(Wifi("$public.20", 24)).allows("$public.21")); assertFalse(HomeRule(Wifi("$public.20", 24)).allowsWake("$public.255"))
        }
        val wide = HomeRule(Wifi(at(10, 1, 2, 3), 8)); assertTrue(wide.allows(at(10, 200, 0, 1)))
        for (prefix in listOf(0, 7, 31, 32)) assertFalse(HomeRule(Wifi(at(10, 1, 2, 3), prefix)).allows(at(10, 1, 2, 4)))
        assertNull(Wifi("fe80::1", 64).range); assertFalse(HomeRule(Wifi("fe80::1", 64)).allows(at(10, 1, 2, 3)))
        assertEquals("192.0.2.0/24", Wifi("192.0.2.77", 24).range)
        for (odd in listOf("1.2.3", "1.2.3.4.5", "01.2.3.4", "1.2.3.256", "a.b.c.d", "1..2.3", "-1.2.3.4")) assertNull(odd, Ip.parse(odd))
    }
}
