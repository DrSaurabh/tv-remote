package app.tvremote.tv

/** Thrown for any text that is not JSON within the limits. */
class JsonError(message: String) : Exception(message)

/**
 * A small strict JSON reader for the TV's answers.
 * Objects become Map, arrays List, numbers Double, and the rest String, Boolean or null.
 */
object Json {
    const val MAX_TEXT = 256 * 1024
    const val MAX_DEPTH = 64

    fun parse(text: String): Any? {
        if (text.length > MAX_TEXT) throw JsonError("too long: ${text.length}")
        val reader = Reader(text)
        val value = reader.value(0)
        reader.end()
        return value
    }

    /** The object in [text], or null when it holds anything else. */
    @Suppress("UNCHECKED_CAST")
    fun objectOrNull(text: String): Map<String, Any?>? =
        try { parse(text) as? Map<String, Any?> } catch (_: JsonError) { null }

    fun quote(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' || c == '\u2028' || c == '\u2029' -> append("\\u%04x".format(java.util.Locale.ROOT, c.code))
            else -> append(c)
        }
        append('"')
    }

    private class Reader(val text: String) {
        var at = 0

        fun fail(what: String): Nothing = throw JsonError("$what at $at")
        fun space() { while (at < text.length && text[at] in " \t\r\n") at++ }
        fun peek(): Char = if (at < text.length) text[at] else fail("ended early")
        fun end() { space(); if (at != text.length) fail("extra text") }

        fun take(expected: Char) {
            if (peek() != expected) fail("expected $expected")
            at++
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail("too deep")
            space()
            return when (peek()) {
                '{' -> objectAt(depth)
                '[' -> arrayAt(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> number()
            }
        }

        fun word(word: String, value: Any?): Any? {
            if (!text.startsWith(word, at)) fail("unknown word")
            at += word.length
            return value
        }

        fun objectAt(depth: Int): Map<String, Any?> {
            val result = LinkedHashMap<String, Any?>()
            take('{'); space()
            if (peek() == '}') { at++; return result }
            while (true) {
                space()
                val name = string()
                space(); take(':')
                result[name] = value(depth + 1)
                space()
                if (peek() == ',') { at++; continue }
                take('}')
                return result
            }
        }

        fun arrayAt(depth: Int): List<Any?> {
            val result = ArrayList<Any?>()
            take('['); space()
            if (peek() == ']') { at++; return result }
            while (true) {
                result.add(value(depth + 1))
                space()
                if (peek() == ',') { at++; continue }
                take(']')
                return result
            }
        }

        fun string(): String {
            take('"')
            val out = StringBuilder()
            while (true) {
                val c = peek(); at++
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> out.append(escape())
                    c < ' ' -> fail("control character")
                    else -> out.append(c)
                }
            }
        }

        fun escape(): Char {
            val c = peek(); at++
            return when (c) {
                '"', '\\', '/' -> c
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    if (at + 4 > text.length) fail("ended early")
                    val digits = text.substring(at, at + 4)
                    if (!digits.all { it in "0123456789abcdefABCDEF" }) fail("bad escape")
                    at += 4
                    digits.toInt(16).toChar()
                }
                else -> fail("bad escape")
            }
        }

        fun number(): Double {
            val found = NUMBER.matchAt(text, at) ?: fail("not a value")
            at = found.range.last + 1
            return found.value.toDouble()
        }
    }

    private val NUMBER = Regex("-?(0|[1-9][0-9]{0,30})(\\.[0-9]{1,30})?([eE][+-]?[0-9]{1,3})?")
}
