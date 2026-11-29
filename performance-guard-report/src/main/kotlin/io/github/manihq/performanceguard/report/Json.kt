package io.github.manihq.performanceguard.report

/**
 * Minimal JSON reader/writer. Performance Guard's files are small and machine-written, so
 * a 150-line parser is preferable to a dependency (and keeps the CLI a single jar).
 *
 * Values map to: `Map<String, Any?>`, `List<Any?>`, `String`, `Long`, `Double`, `Boolean`, `null`.
 */
public object Json {

    public class ParseException(message: String) : IllegalArgumentException(message)

    public fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.value()
        parser.skipWhitespace()
        if (!parser.atEnd()) throw ParseException("Unexpected content at offset ${parser.pos}")
        return value
    }

    public fun write(value: Any?, indent: Boolean = true): String = StringBuilder().also { writeValue(it, value, if (indent) 0 else -1) }.toString()

    private fun writeValue(sb: StringBuilder, value: Any?, level: Int) {
        when (value) {
            null -> sb.append("null")
            is String -> writeString(sb, value)
            is Boolean -> sb.append(value)
            is Double -> sb.append(if (value.isFinite()) value.toString() else "null")
            is Float -> writeValue(sb, value.toDouble(), level)
            is Number -> sb.append(value.toLong())
            is Map<*, *> -> {
                if (value.isEmpty()) { sb.append("{}"); return }
                sb.append('{')
                value.entries.forEachIndexed { i, (k, v) ->
                    if (i > 0) sb.append(',')
                    newline(sb, level + 1)
                    writeString(sb, k.toString())
                    sb.append(if (level >= 0) ": " else ":")
                    writeValue(sb, v, if (level >= 0) level + 1 else -1)
                }
                newline(sb, level)
                sb.append('}')
            }
            is Iterable<*> -> {
                val items = value.toList()
                if (items.isEmpty()) { sb.append("[]"); return }
                // Short lists of numbers (histogram buckets) stay on one line.
                val compact = level < 0 || items.all { it is Number || it is String } && items.size <= 4
                sb.append('[')
                items.forEachIndexed { i, v ->
                    if (i > 0) sb.append(if (compact && level >= 0) ", " else ",")
                    if (!compact) newline(sb, level + 1)
                    writeValue(sb, v, if (level >= 0) level + 1 else -1)
                }
                if (!compact) newline(sb, level)
                sb.append(']')
            }
            else -> writeString(sb, value.toString())
        }
    }

    private fun newline(sb: StringBuilder, level: Int) {
        if (level < 0) return
        sb.append('\n')
        repeat(level) { sb.append("  ") }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u").append(c.code.toString(16).padStart(4, '0')) else sb.append(c)
            }
        }
        sb.append('"')
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun value(): Any? {
            skipWhitespace()
            if (atEnd()) throw ParseException("Unexpected end of input")
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) number() else throw ParseException("Unexpected '$c' at offset $pos")
            }
        }

        private fun obj(): Map<String, Any?> {
            pos++ // {
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') { pos++; return map }
            while (true) {
                skipWhitespace()
                if (peek() != '"') throw ParseException("Expected a key at offset $pos")
                val key = string()
                skipWhitespace()
                expect(':')
                map[key] = value()
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw ParseException("Expected ',' or '}' at offset ${pos - 1}")
                }
            }
        }

        private fun array(): List<Any?> {
            pos++ // [
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') { pos++; return list }
            while (true) {
                list.add(value())
                skipWhitespace()
                when (next()) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw ParseException("Expected ',' or ']' at offset ${pos - 1}")
                }
            }
        }

        private fun string(): String {
            expect('"')
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw ParseException("Unterminated string")
                when (val c = s[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s[pos++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw ParseException("Bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun number(): Any {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val text = s.substring(start, pos)
            return if (text.any { it == '.' || it == 'e' || it == 'E' }) text.toDouble() else text.toLongOrNull() ?: text.toDouble()
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!s.startsWith(word, pos)) throw ParseException("Unexpected token at offset $pos")
            pos += word.length
            return value
        }

        private fun peek(): Char = if (atEnd()) throw ParseException("Unexpected end of input") else s[pos]
        private fun next(): Char = peek().also { pos++ }
        private fun expect(c: Char) {
            if (next() != c) throw ParseException("Expected '$c' at offset ${pos - 1}")
        }
    }
}

// Typed accessors used when reading Performance Guard files.
internal fun Map<String, Any?>.str(key: String): String = this[key] as? String ?: throw Json.ParseException("Missing string '$key'")
internal fun Map<String, Any?>.strOrNull(key: String): String? = this[key] as? String
internal fun Map<String, Any?>.long(key: String): Long = (this[key] as? Number)?.toLong() ?: 0L
internal fun Map<String, Any?>.longOrNull(key: String): Long? = (this[key] as? Number)?.toLong()
internal fun Map<String, Any?>.bool(key: String): Boolean = this[key] as? Boolean ?: false
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.obj(key: String): Map<String, Any?> = this[key] as? Map<String, Any?> ?: emptyMap()
@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.list(key: String): List<Any?> = this[key] as? List<Any?> ?: emptyList()
