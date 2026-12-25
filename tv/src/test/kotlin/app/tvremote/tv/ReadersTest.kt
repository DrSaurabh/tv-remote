package app.tvremote.tv

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

/** Everything that reads bytes from the network: right answers, every limit, and thousands of broken inputs. */
class ReadersTest {
    // ---------------------------------------------------------------- JSON

    @Test fun `reads JSON`() {
        val map = Json.objectOrNull(""" {"a":[1,-2.5e1,true,false,null],"b":{"c":"x\"\\\/\b\f\n\r\t\u0041"},"d":{},"e":[]} """)!!
        assertEquals(listOf(1.0, -25.0, true, false, null), map["a"])
        assertEquals(mapOf("c" to "x\"\\/\b\u000c\n\r\tA"), map["b"])
        assertEquals(emptyMap<String, Any>(), map["d"]); assertEquals(emptyList<Any>(), map["e"])
    }

    @Test fun `refuses what is not JSON`() {
        for (bad in listOf("", " ", "{", "}", "[1,]", "{\"a\":1,}", "{a:1}", "{\"a\" 1}", "01", "+1", "1.", ".5", "NaN", "tru", "\"", "\"\\x\"",
            "\"\\u00g0\"", "\"\\u12\"", "\"a\nb\"", "1 2", "[1}", "nullx", "'a'")) assertThrows(bad, JsonError::class.java) { Json.parse(bad) }
        assertNull(Json.objectOrNull("[1]")); assertNull(Json.objectOrNull("nope"))
    }

    @Test fun `JSON limits`() {
        fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
        Json.parse(nested(Json.MAX_DEPTH + 1))
        assertThrows(JsonError::class.java) { Json.parse(nested(Json.MAX_DEPTH + 2)) }
        assertThrows(JsonError::class.java) { Json.parse("[".repeat(100_000)) }
        fun long(length: Int) = "\"" + "x".repeat(length - 2) + "\""
        Json.parse(long(Json.MAX_TEXT))
        assertThrows(JsonError::class.java) { Json.parse(long(Json.MAX_TEXT + 1)) }
    }

    @Test fun `quoting is undone by reading`() {
        val r = Random(1)
        repeat(3000) {
            val text = String(CharArray(r.nextInt(20)) { (if (r.nextBoolean()) r.nextInt(0, 128) else r.nextInt(0, 0xD800)).toChar() })
            assertEquals(text, Json.parse(Json.quote(text)))
        }
    }

    @Test fun `broken JSON only ever gives a JsonError`() {
        val good = """{"device":{"duid":"uuid:x","PowerState":"on","n":[1,2,{"a":null}]},"b":"\u0041\n","c":-1.5e3}"""
        val r = Random(2)
        repeat(20_000) {
            val text = StringBuilder(good)
            repeat(r.nextInt(1, 5)) {
                val at = r.nextInt(text.length)
                when (r.nextInt(3)) { 0 -> text.deleteCharAt(at); 1 -> text.insert(at, "{}[]\",:\\u0e-".random(r)); else -> text.setCharAt(at, r.nextInt(0, 300).toChar()) }
            }
            try { Json.parse(text.toString()) } catch (_: JsonError) { }
        }
    }

    // ---------------------------------------------------------------- HTTP

    private fun http(text: String) = HttpReader(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1))).answer()
    private fun refused(text: String) { assertThrows(text.take(80), IOException::class.java) { http(text) } }

    @Test fun `reads HTTP answers`() {
        assertEquals(HttpAnswer(200, "hello"), http("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhelloEXTRA"))
        assertEquals(HttpAnswer(404, "to the end"), http("HTTP/1.0 404 Not Found\r\n\r\nto the end"))
        assertEquals(HttpAnswer(200, "Wikipedia"), http("HTTP/1.1 200 OK\nTransfer-Encoding: Chunked\n\n4\r\nWiki\r\n5;x=1\r\npedia\r\n0\r\n\r\n"))
        assertEquals(HttpAnswer(204, ""), http("HTTP/1.1 204 No Content\r\n\r\n"))
        assertEquals(HttpAnswer(200, "x"), http("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 200\r\nCONTENT-LENGTH:1\r\n\r\nx"))
    }

    @Test fun `refuses broken HTTP answers`() {
        refused(""); refused("HTTP/1.1 200"); refused("HTTP/2 200 OK\r\n\r\n"); refused("HTTP/1.1 999 X\r\n\r\n"); refused("ICY 200 OK\r\n\r\n")
        refused("HTTP/1.1 200 OK\r\nno colon\r\n\r\n"); refused("HTTP/1.1 200 OK\r\n: x\r\n\r\n")
        for (length in listOf("-1", "+1", "", "x", "99999999999", "1 1")) refused("HTTP/1.1 200 OK\r\nContent-Length: $length\r\n\r\nab")
        refused("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nabc")
        refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nabc\r\n0\r\n\r\n")
        refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-2\r\nab\r\n")
    }

    @Test fun `HTTP limits`() {
        val body = "b".repeat(HttpReader.MAX_BODY)
        assertEquals(body, http("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body").body)
        refused("HTTP/1.1 200 OK\r\nContent-Length: ${body.length + 1}\r\n\r\n${body}b")
        assertEquals(body, http("HTTP/1.1 200 OK\r\n\r\n$body").body)
        refused("HTTP/1.1 200 OK\r\n\r\n${body}b")
        val half = "8000\r\n" + "b".repeat(0x8000) + "\r\n"
        assertEquals(body, http("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$half${half}0\r\n\r\n").body)
        refused("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n$half${half}1\r\nb\r\n0\r\n\r\n")
        val start = "HTTP/1.1 204 OK\r\nX: "
        http(start + "h".repeat(HttpReader.MAX_HEAD - start.length - 4) + "\r\n\r\n")
        refused(start + "h".repeat(HttpReader.MAX_HEAD - start.length - 3) + "\r\n\r\n")
        refused("HTTP/1.1 100 Continue\r\n\r\n".repeat(2000))
    }

    @Test fun `an answer that trickles in for ever is cut off`() {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            Thread {
                try { server.accept().use { s -> s.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); while (true) { s.getOutputStream().write(65); Thread.sleep(50) } } } catch (_: IOException) { }
            }.apply { isDaemon = true }.start()
            val open = object : AddressRule { override fun allows(ip: String) = true; override fun allowsWake(ip: String) = false }
            val begin = System.nanoTime()
            assertThrows(IOException::class.java) { Http(HomeNetwork({ open }), 500, 700).request("GET", "127.0.0.1", server.localPort, "/") }
            assertTrue((System.nanoTime() - begin) / 1_000_000 in 500..3000)
        }
    }

    // ---------------------------------------------------------------- WebSocket

    private fun frame(first: Int, data: ByteArray): ByteArray = when {
        data.size < 126 -> byteArrayOf(first.toByte(), data.size.toByte())
        data.size < 65536 -> byteArrayOf(first.toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
        else -> byteArrayOf(first.toByte(), 127, 0, 0, 0, 0, (data.size shr 24).toByte(), (data.size shr 16).toByte(), (data.size shr 8).toByte(), data.size.toByte())
    } + data
    private fun frame(first: Int, text: String) = frame(first, text.toByteArray())
    private fun socket(bytes: ByteArray, out: ByteArrayOutputStream = ByteArrayOutputStream()) = WebSocket(ByteArrayInputStream(bytes), out)
    private fun refused(bytes: ByteArray) { assertThrows(IOException::class.java) { socket(bytes).next() } }

    @Test fun `reads messages in pieces and answers pings`() {
        val out = ByteArrayOutputStream()
        val web = socket(frame(0x81, "one") + frame(0x01, "t") + frame(0x89, "p") + frame(0x00, "w") + frame(0x80, "o") + frame(0x81, "é".repeat(100)), out)
        assertEquals(listOf("one", "two", "é".repeat(100)), List(3) { web.next() })
        val pong = out.toByteArray()
        assertEquals(0x8A.toByte(), pong[0]); assertEquals(0x81.toByte(), pong[1])
        assertEquals('p'.code, (pong[6].toInt() xor pong[2].toInt()) and 255)
        assertThrows(IOException::class.java) { web.next() }
    }

    @Test fun `refuses broken frames`() {
        refused(byteArrayOf(0x81.toByte(), 0x81.toByte(), 1, 2, 3, 4, 5))          // masked
        refused(frame(0xC1, "x"))                                                  // reserved bit
        refused(frame(0x83, "x")); refused(frame(0x8B, "x"))                       // unknown kinds
        refused(frame(0x80, "x")); refused(frame(0x01, "x") + frame(0x81, "y"))    // out of order
        refused(frame(0x09, "x")); refused(frame(0x89, "x".repeat(126)))           // control in pieces, control too long
        refused(frame(0x88, "")); refused(byteArrayOf(0x81.toByte(), 5, 1))
        refused(byteArrayOf(0x81.toByte(), 127, -1, -1, -1, -1, -1, -1, -1, -1))   // a negative length
    }

    @Test fun `WebSocket limits`() {
        val most = ByteArray(WebSocket.MAX_MESSAGE) { 65 }
        assertEquals(most.size, socket(frame(0x81, most)).next().length)
        refused(frame(0x81, most + 65)); refused(frame(0x01, most) + frame(0x80, "x"))
    }

    @Test fun `random bytes only ever give an IOException`() {
        val r = Random(3)
        val good = frame(0x01, "{\"event\":") + frame(0x89, "p") + frame(0x80, "\"x\"}") + frame(0x81, "x".repeat(300))
        repeat(20_000) {
            val bytes = if (it % 2 == 0) r.nextBytes(r.nextInt(1, 60)) else good.copyOf().also { b -> repeat(r.nextInt(1, 4)) { b[r.nextInt(b.size)] = r.nextInt().toByte() } }
            val web = socket(bytes)
            try { while (true) web.next() } catch (_: IOException) { }
            try { HttpReader(ByteArrayInputStream("HTTP/1.1 200 OK\r\n".toByteArray() + bytes)).answer() } catch (_: IOException) { }
        }
    }

    @Test fun `the opening is checked, and its error never holds the token`() {
        val path = "/api?token=NOT-A-REAL-ONE"
        fun open(answer: (String) -> String): Throwable? {
            val out = ByteArrayOutputStream()
            val input = object : InputStream() {
                val text by lazy { answer(Regex("Sec-WebSocket-Key: (\\S+)").find(out.toString())!!.groupValues[1]).byteInputStream() }
                override fun read() = text.read()
            }
            return try { WebSocket(input, out).open("h", path); null } catch (error: IOException) { error }
        }
        assertNull(open { "HTTP/1.1 101 X\r\nSec-WebSocket-Accept: ${WebSocket.accept(it)}\r\n\r\n" })
        for (bad in listOf(open { "HTTP/1.1 101 X\r\nSec-WebSocket-Accept: abc\r\n\r\n" }, open { "HTTP/1.1 101 X\r\n\r\n" }, open { "HTTP/1.1 403 X\r\n\r\n" }, open { "" }))
            assertFalse(bad!!.toString().contains("NOT-A-REAL"))
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.accept("dGhlIHNhbXBsZSBub25jZQ=="))   // RFC 6455
    }

    // ---------------------------------------------------------------- the TV's own words

    @Test fun `details, sound, token and wake packet`() {
        fun details(device: String, status: Int = 200) = RealLink.parseDetails("192.0.2.1", HttpAnswer(status, "{\"device\":$device}"))
        val tv = details("""{"duid":"d1234","modelName":"M","name":"N","PowerState":"ON","wifiMac":"02:00:00:00:00:01"}""")!!
        assertEquals(TvDetails("192.0.2.1", "d1234", "M", "N", "02:00:00:00:00:01", true), tv)
        assertFalse(details("""{"duid":"d1234","PowerState":"standby"}""")!!.on)
        assertTrue("an older TV without a power state", details("""{"duid":"d1234"}""")!!.on)
        assertNull(details("""{"duid":"d1234"}""", 500)); assertNull(details("[]")); assertNull(details("{}")); assertNull(details("""{"duid":5}"""))
        fun mute(value: String, status: Int = 200) = RealLink.parseMute(HttpAnswer(status, "<x><CurrentMute>$value</CurrentMute></x>"))
        assertEquals(true, mute("1")); assertEquals(false, mute(" 0 ")); assertEquals(true, mute("True")); assertNull(mute("2")); assertNull(mute("1", 500))
        fun token(json: String) = RealLink.tokenIn(Json.objectOrNull(json))
        assertEquals("12345678", token("""{"data":{"token":"12345678"}}""")); assertEquals("12345678", token("""{"data":{"token":12345678}}"""))
        assertNull(token("""{"data":{"token":""}}""")); assertNull(token("""{"data":"x"}""")); assertNull(token("{}"))
        val packet = RealLink.wakePacket("02:0a:FF:00:10:7f")!!
        assertEquals(102, packet.size)
        assertEquals("ff".repeat(6) + "020aff00107f".repeat(16), packet.joinToString("") { "%02x".format(it) })
        for (bad in listOf("", "none", "02:0a:ff:00:10", "02:0a:ff:00:10:zz", "02:0a:ff:00:10:7f:00")) assertNull(bad, RealLink.wakePacket(bad))
        val message = Json.objectOrNull(RealLink.keyMessage("KEY_\"UP"))!!
        assertEquals("KEY_\"UP", (message["params"] as Map<*, *>)["DataOfCmd"])
    }
}
