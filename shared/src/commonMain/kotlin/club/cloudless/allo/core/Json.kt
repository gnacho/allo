package club.cloudless.allo.core

/**
 * A small JSON reader and writer for the core.
 *
 * The core keeps every relationship row exactly as the server sent it (the
 * server is the schema owner, and a field this build does not know must
 * survive a round trip through the phone), so it only ever needs to read a
 * handful of fields out of an object and to write objects back. A full
 * serialization library is used by the UI layer for typed models; the core
 * stays free of dependencies so it compiles and is tested anywhere.
 */
sealed interface JsonValue {
    data class Str(val value: String) : JsonValue
    data class Num(val raw: String) : JsonValue {
        fun toLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
    }
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue {
        operator fun get(key: String): JsonValue? = fields[key]
        fun string(key: String): String? = (fields[key] as? Str)?.value
        fun long(key: String): Long? = (fields[key] as? Num)?.toLong()
        fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value

        /**
         * A value as text, whether it was written as a string or as a number.
         *
         * For the name a row has on the server, which the `prm` module writes
         * as a JSON number and the file fallback as a path. Reading `id` with
         * [long] and converting would pin the wire format to numbers for ever;
         * reading it here means a server that starts sending `"id": "42"`
         * keeps working, and the number is carried as the digits it arrived
         * as rather than through a parse and a print.
         */
        fun text(key: String): String? = when (val v = fields[key]) {
            is Str -> v.value
            is Num -> v.raw
            else -> null
        }
        fun obj(key: String): Obj? = fields[key] as? Obj
        fun array(key: String): List<JsonValue>? = (fields[key] as? Arr)?.items
    }
}

class JsonException(message: String) : IllegalArgumentException(message)

object Json {
    fun parse(text: String): JsonValue {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (!p.atEnd()) throw JsonException("trailing data at ${p.pos}")
        return v
    }

    fun parseObject(text: String): JsonValue.Obj =
        parse(text) as? JsonValue.Obj ?: throw JsonException("not a JSON object")

    fun write(value: JsonValue): String = StringBuilder().also { writeTo(value, it) }.toString()

    private fun writeTo(v: JsonValue, out: StringBuilder) {
        when (v) {
            is JsonValue.Str -> quote(v.value, out)
            is JsonValue.Num -> out.append(v.raw)
            is JsonValue.Bool -> out.append(if (v.value) "true" else "false")
            JsonValue.Null -> out.append("null")
            is JsonValue.Arr -> {
                out.append('[')
                v.items.forEachIndexed { i, item ->
                    if (i > 0) out.append(',')
                    writeTo(item, out)
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((k, item) in v.fields) {
                    if (!first) out.append(',')
                    first = false
                    quote(k, out)
                    out.append(':')
                    writeTo(item, out)
                }
                out.append('}')
            }
        }
    }

    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (c < ' ') {
                    out.append("\\u")
                    out.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
    }

    private class Parser(val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun ws() {
            while (pos < s.length && s[pos] in " \t\r\n") pos++
        }

        fun value(): JsonValue {
            if (atEnd()) throw JsonException("unexpected end")
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> JsonValue.Str(str())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> if (c == '-' || c.isDigit()) num() else throw JsonException("unexpected '$c' at $pos")
            }
        }

        private fun literal(word: String, v: JsonValue): JsonValue {
            if (!s.startsWith(word, pos)) throw JsonException("bad literal at $pos")
            pos += word.length
            return v
        }

        private fun num(): JsonValue {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            val raw = s.substring(start, pos)
            if (raw == "-" || raw.toDoubleOrNull() == null) throw JsonException("bad number '$raw'")
            return JsonValue.Num(raw)
        }

        private fun str(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonException("unterminated string")
                val c = s[pos++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) throw JsonException("bad escape")
                        when (val e = s[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonException("bad unicode escape")
                                out.append(s.substring(pos, pos + 4).toInt(16).toChar())
                                pos += 4
                            }
                            else -> throw JsonException("bad escape \\$e")
                        }
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun arr(): JsonValue {
            pos++
            val items = mutableListOf<JsonValue>()
            ws()
            if (!atEnd() && s[pos] == ']') {
                pos++
                return JsonValue.Arr(items)
            }
            while (true) {
                ws()
                items += value()
                ws()
                if (atEnd()) throw JsonException("unterminated array")
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return JsonValue.Arr(items)
                    else -> throw JsonException("expected , or ] at ${pos - 1}")
                }
            }
        }

        private fun obj(): JsonValue {
            pos++
            val fields = LinkedHashMap<String, JsonValue>()
            ws()
            if (!atEnd() && s[pos] == '}') {
                pos++
                return JsonValue.Obj(fields)
            }
            while (true) {
                ws()
                if (atEnd() || s[pos] != '"') throw JsonException("expected key at $pos")
                val key = str()
                ws()
                if (atEnd() || s[pos++] != ':') throw JsonException("expected : at ${pos - 1}")
                ws()
                fields[key] = value()
                ws()
                if (atEnd()) throw JsonException("unterminated object")
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return JsonValue.Obj(fields)
                    else -> throw JsonException("expected , or } at ${pos - 1}")
                }
            }
        }
    }
}

/** Shorthand for building objects in the core and in tests. */
fun jsonObj(vararg pairs: Pair<String, Any?>): JsonValue.Obj =
    JsonValue.Obj(pairs.associate { (k, v) -> k to toJson(v) })

fun toJson(v: Any?): JsonValue = when (v) {
    null -> JsonValue.Null
    is JsonValue -> v
    is String -> JsonValue.Str(v)
    is Boolean -> JsonValue.Bool(v)
    is Int, is Long -> JsonValue.Num(v.toString())
    is Double -> JsonValue.Num(v.toString())
    is List<*> -> JsonValue.Arr(v.map { toJson(it) })
    else -> throw JsonException("cannot encode ${v::class.simpleName}")
}

/** A copy of this object with [key] set to [value]. */
fun JsonValue.Obj.with(key: String, value: Any?): JsonValue.Obj =
    JsonValue.Obj(LinkedHashMap(fields).also { it[key] = toJson(value) })

/**
 * A copy of this object with [key] gone.
 *
 * Not the same as setting it to null, which this app means literally: the
 * server's PUT replaces the row, so `completed_at: null` is how a finished
 * task is reopened. A field that should not be sent at all has to be absent,
 * not present and empty (#142).
 */
fun JsonValue.Obj.without(key: String): JsonValue.Obj =
    JsonValue.Obj(LinkedHashMap(fields).also { it.remove(key) })
