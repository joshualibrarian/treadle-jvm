package dev.everydaythings.treadle

import java.math.BigDecimal
import java.math.BigInteger

/** JSON as the conformance suite compares it: an object's keys in order (SPEC §12.1), and a number by value, so `2` is `2.0`. */
internal sealed interface Json {
    data class Obj(val fields: List<Pair<String, Json>>) : Json {
        operator fun get(key: String): Json? = fields.firstOrNull { it.first == key }?.second

        /** The object at [key]; null where there is none. */
        fun obj(key: String): Obj? = get(key) as? Obj

        /** The array's items at [key]; null where there is none. */
        fun array(key: String): List<Json>? = (get(key) as? Arr)?.items

        /** The string at [key]; null where there is none. */
        fun string(key: String): String? = (get(key) as? Str)?.value

        /** The number at [key]; null where there is none. */
        fun number(key: String): BigDecimal? = (get(key) as? Num)?.value

        /** The objects of the array at [key]; null where there is none. */
        fun objects(key: String): List<Obj>? = array(key)?.map { it as Obj }

        /** The strings of the array at [key]; null where there is none. */
        fun strings(key: String): List<String>? = array(key)?.map { (it as Str).value }

        /** Each field's number, by its key. */
        fun numbers(): List<Pair<String, BigDecimal>> = fields.map { (key, value) -> key to (value as Num).value }

        override fun toString(): String = fields.joinToString(", ", "{", "}") { (key, value) -> "\"$key\": $value" }
    }

    data class Arr(val items: List<Json>) : Json {
        override fun toString(): String = items.joinToString(", ", "[", "]")
    }

    data class Str(val value: String) : Json {
        override fun toString(): String = "\"$value\""
    }

    /** A number, and whether it is written with a fraction or an exponent, which the conformance suite hands over as a float (SPEC §13). */
    class Num(val value: BigDecimal, val isWrittenAsFloat: Boolean = false) : Json {
        override fun equals(other: Any?): Boolean = other is Num && value.compareTo(other.value) == 0

        override fun hashCode(): Int = value.stripTrailingZeros().hashCode()

        override fun toString(): String = value.toPlainString()
    }

    data class Bool(val value: Boolean) : Json {
        override fun toString(): String = value.toString()
    }

    data object Null : Json {
        override fun toString(): String = "null"
    }

    companion object {
        private val SAFE = BigInteger.valueOf(9_007_199_254_740_991L)

        /** A host value as the conformance suite writes it: an integer past ±(2^53 − 1) as its decimal string, to stay exact. */
        fun of(value: Any?): Json = when (value) {
            null -> Null
            is Boolean -> Bool(value)
            is String -> Str(value)
            is Int -> integer(BigInteger.valueOf(value.toLong()))
            is Long -> integer(BigInteger.valueOf(value))
            is BigInteger -> integer(value)
            // No value is ever an infinity or a NaN (SPEC §5.3): one here disagrees, rather than crashing.
            is Double -> if (value.isFinite()) Num(BigDecimal(value.toString()), isWrittenAsFloat = true) else Str("<$value>")
            is Map<*, *> -> Obj(value.entries.map { (key, field) -> key.toString() to of(field) })
            is List<*> -> Arr(value.map { of(it) })
            else -> error("no JSON form for a ${value::class.simpleName}: $value")
        }

        private fun integer(number: BigInteger): Json = if (number.abs() > SAFE) Str(number.toString()) else Num(BigDecimal(number))

        /** [text], which holds a JSON object. */
        fun parseObject(text: String): Obj = parse(text) as Obj

        fun parse(text: String): Json = Reader(text).run {
            value().also {
                space()
                check(at == text.length) { "trailing text at $at" }
            }
        }
    }

    private class Reader(val text: String) {
        var at = 0

        fun space() {
            while (at < text.length && text[at].isWhitespace()) at++
        }

        fun value(): Json {
            space()
            return when (val character = text[at]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> Str(string())
                't' -> word("true", Bool(true))
                'f' -> word("false", Bool(false))
                'n' -> word("null", Null)
                else -> if (character == '-' || character.isDigit()) number() else error("unexpected '$character' at $at")
            }
        }

        private fun word(word: String, value: Json): Json {
            check(text.startsWith(word, at)) { "expected $word at $at" }
            at += word.length
            return value
        }

        /** After an item, a `,` and the next, or [closer], which ends the container: whether it ended. */
        private fun ended(closer: Char): Boolean {
            space()
            val character = text[at++]
            if (character == closer) return true
            check(character == ',') { "expected ',' or '$closer' at ${at - 1}" }
            return false
        }

        private fun obj(): Json {
            at++
            val fields = mutableListOf<Pair<String, Json>>()
            space()
            if (text[at] == '}') return Obj(fields).also { at++ }
            do {
                space()
                val key = string()
                space()
                check(text[at++] == ':') { "expected ':' at ${at - 1}" }
                fields.add(key to value())
            } while (!ended('}'))
            return Obj(fields)
        }

        private fun arr(): Json {
            at++
            val items = mutableListOf<Json>()
            space()
            if (text[at] == ']') return Arr(items).also { at++ }
            do items.add(value()) while (!ended(']'))
            return Arr(items)
        }

        private fun string(): String {
            check(text[at++] == '"') { "expected a string at ${at - 1}" }
            val read = StringBuilder()
            while (true) {
                when (val character = text[at++]) {
                    '"' -> return read.toString()
                    '\\' -> when (val escaped = text[at++]) {
                        'n' -> read.append('\n')
                        't' -> read.append('\t')
                        'r' -> read.append('\r')
                        'b' -> read.append('\b')
                        'f' -> read.append('\u000C')
                        'u' -> read.append(text.substring(at, at + 4).toInt(16).toChar()).also { at += 4 }
                        else -> read.append(escaped)
                    }
                    else -> read.append(character)
                }
            }
        }

        private fun number(): Json {
            val start = at
            while (at < text.length && (text[at].isDigit() || text[at] in "+-.eE")) at++
            val written = text.substring(start, at)
            return Num(BigDecimal(written), isWrittenAsFloat = written.any { it in ".eE" })
        }
    }
}
