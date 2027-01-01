package org.json

/**
 * Minimal org.json shim for the local test harness only (parse + serialize +
 * opt/get accessors used by the app's pure-Kotlin modules). On Android the
 * real platform org.json is used instead — this shim exists so the same tests
 * run on a bare JVM in CI-less sandboxes.
 */
class JSONException(message: String) : Exception(message)

class NullSentinel {
    override fun toString(): String = "null"
}

class JSONObject() {
    companion object {
        val NULL = NullSentinel()
    }

    private val map = LinkedHashMap<String, Any?>()

    constructor(source: String) : this() {
        val p = Parser(source)
        p.skipWs()
        p.expectObject(this)
        p.skipWs()
        if (!p.atEnd()) throw JSONException("trailing content in JSON object")
    }

    fun has(key: String): Boolean = map.containsKey(key)
    fun isNull(key: String): Boolean = !map.containsKey(key) || map[key] is NullSentinel
    fun opt(key: String): Any? = map[key]

    fun getString(key: String): String {
        val v = map[key] ?: throw JSONException("JSONObject[$key] not found")
        return v as? String ?: throw JSONException("JSONObject[$key] is not a string: $v")
    }
    fun optString(key: String, default: String = ""): String {
        val v = map[key] ?: return default
        if (v is NullSentinel) return default
        return v?.toString() ?: default
    }
    fun getLong(key: String): Long = when (val v = map[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        else -> throw JSONException("JSONObject[$key] is not a number")
    }
    fun optLong(key: String, default: Long = 0L): Long = when (val v = map[key]) {
        null, is NullSentinel -> default
        is Long -> v
        is Int -> v.toLong()
        is Double -> v.toLong()
        else -> default
    }
    fun optDouble(key: String, default: Double = Double.NaN): Double = when (val v = map[key]) {
        null -> default
        is Number -> v.toDouble()
        else -> v.toString().toDoubleOrNull() ?: default
    }

    fun optInt(key: String, default: Int = 0): Int = when (val v = map[key]) {
        null -> default
        is Number -> v.toInt()
        else -> v.toString().toIntOrNull() ?: default
    }

    fun optBoolean(key: String, default: Boolean = false): Boolean = when (val v = map[key]) {
        is Boolean -> v
        else -> default
    }
    fun getBoolean(key: String): Boolean = map[key] as? Boolean ?: throw JSONException("JSONObject[$key] is not a boolean")
    fun getInt(key: String): Int = when (val v = map[key]) {
        is Int -> v
        is Long -> v.toInt()
        is Double -> v.toInt()
        else -> throw JSONException("JSONObject[$key] is not a number")
    }
    fun getDouble(key: String): Double = when (val v = map[key]) {
        is Double -> v
        is Float -> v.toDouble()
        is Int -> v.toDouble()
        is Long -> v.toDouble()
        else -> throw JSONException("JSONObject[$key] is not a number")
    }
    fun getJSONObject(key: String): JSONObject = map[key] as? JSONObject ?: throw JSONException("JSONObject[$key] not found")
    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun getJSONArray(key: String): JSONArray = optJSONArray(key) ?: throw JSONException("JSONObject[$key] not found")

    fun put(key: String, value: Any?): JSONObject {
        map[key] = if (value == null || value is NullSentinel) NullSentinel() else value
        return this
    }

    fun keys(): Iterator<String> = map.keys.iterator()

    override fun toString(): String {
        val sb = StringBuilder()
        sb.append('{')
        var first = true
        for ((k, v) in map) {
            if (!first) sb.append(',')
            first = false
            sb.append(jsonQuote(k)).append(':')
            sb.append(jsonSerialize(v))
        }
        sb.append('}')
        return sb.toString()
    }
}

class JSONArray() {
    private val list = ArrayList<Any?>()

    constructor(source: String) : this() {
        val p = Parser(source)
        p.skipWs()
        p.expectArray(this)
        p.skipWs()
        if (!p.atEnd()) throw JSONException("trailing content in JSON array")
    }

    fun length(): Int = list.size
    fun get(i: Int): Any? = list[i]
    fun opt(i: Int): Any? = list.getOrNull(i)
    fun getJSONObject(i: Int): JSONObject = list[i] as? JSONObject ?: throw JSONException("JSONArray[$i] is not an object")
    fun optJSONObject(i: Int): JSONObject? = list.getOrNull(i) as? JSONObject
    fun getString(i: Int): String = list[i] as? String ?: throw JSONException("JSONArray[$i] is not a string")
    fun optString(i: Int): String = list.getOrNull(i)?.toString() ?: ""
    fun put(value: Any?): JSONArray {
        list.add(if (value == null || value is NullSentinel) null else value)
        return this
    }

    override fun toString(): String {
        val sb = StringBuilder()
        sb.append('[')
        list.forEachIndexed { i, v ->
            if (i > 0) sb.append(',')
            sb.append(jsonSerialize(v))
        }
        sb.append(']')
        return sb.toString()
    }
}

private fun jsonSerialize(v: Any?): String = when (v) {
    null, is NullSentinel -> "null"
    is String -> jsonQuote(v)
    is Boolean -> v.toString()
    is Int, is Long -> v.toString()
    is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    is Float -> jsonSerialize(v.toDouble())
    is JSONObject -> v.toString()
    is JSONArray -> v.toString()
    else -> jsonQuote(v.toString())
}

private fun jsonQuote(s: String): String {
    val sb = StringBuilder(s.length + 2)
    sb.append('"')
    for (ch in s) {
        when (ch) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '/' -> sb.append("\\/")
            '\b' -> sb.append("\\b")
            '\u000C' -> sb.append("\\f")
            '\n' -> sb.append("\\n")
            '\n' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (ch < ' ') sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
        }
    }
    sb.append('"')
    return sb.toString()
}

private class Parser(private val src: String) {
    private var pos = 0

    fun atEnd(): Boolean = pos >= src.length
    fun skipWs() { while (pos < src.length && src[pos].isWhitespace()) pos++ }
    fun expect(c: Char) {
        if (pos >= src.length || src[pos] != c) throw JSONException("expected '$c' at $pos in: ${src.take(80)}")
        pos++
    }

    fun expectObject(obj: JSONObject) {
        expect('{')
        skipWs()
        if (pos < src.length && src[pos] == '}') { pos++; return }
        while (true) {
            skipWs()
            val key = parseString()
            skipWs()
            expect(':')
            skipWs()
            obj.put(key, parseValue())
            skipWs()
            if (pos >= src.length) throw JSONException("unterminated object")
            when (src[pos]) {
                ',' -> { pos++; continue }
                '}' -> { pos++; return }
                else -> throw JSONException("expected ',' or '}' at $pos")
            }
        }
    }

    fun expectArray(arr: JSONArray) {
        expect('[')
        skipWs()
        if (pos < src.length && src[pos] == ']') { pos++; return }
        while (true) {
            skipWs()
            arr.put(parseValue())
            skipWs()
            if (pos >= src.length) throw JSONException("unterminated array")
            when (src[pos]) {
                ',' -> { pos++; continue }
                ']' -> { pos++; return }
                else -> throw JSONException("expected ',' or ']' at $pos")
            }
        }
    }

    private fun parseValue(): Any? {
        skipWs()
        if (pos >= src.length) throw JSONException("unexpected end of input")
        return when (val c = src[pos]) {
            '{' -> JSONObject().also { expectObject(it) }
            '[' -> JSONArray().also { expectArray(it) }
            '"' -> parseString()
            't' -> { expectWord("true"); true }
            'f' -> { expectWord("false"); false }
            'n' -> { expectWord("null"); NullSentinel() }
            else -> if (c == '-' || c.isDigit()) parseNumber() else throw JSONException("unexpected character '$c' at $pos")
        }
    }

    fun expectWord(word: String) {
        if (!src.startsWith(word, pos)) throw JSONException("invalid literal at $pos")
        pos += word.length
    }

    fun parseString(): String {
        expect('"')
        val sb = StringBuilder()
        while (pos < src.length) {
            val c = src[pos++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    if (pos >= src.length) throw JSONException("unterminated escape")
                    when (val e = src[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        '\b' -> sb.append('\b')
                        '\u000C' -> sb.append('\u000C')
                        '\n' -> sb.append('\n')
                        '\n' -> sb.append('\n')
                        '\t' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw JSONException("bad unicode escape")
                            val hex = src.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> throw JSONException("bad escape '\\$e'")
                    }
                }
                else -> sb.append(c)
            }
        }
        throw JSONException("unterminated string")
    }

    private fun parseNumber(): Any {
        val start = pos
        if (pos < src.length && src[pos] == '-') pos++
        var isDouble = false
        while (pos < src.length) {
            val c = src[pos]
            if (c.isDigit()) { pos++; continue }
            if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                isDouble = true; pos++; continue
            }
            break
        }
        val token = src.substring(start, pos)
        if (token.isEmpty() || token == "-") throw JSONException("invalid number at $start")
        return if (isDouble) token.toDouble() else (token.toLongOrNull() ?: token.toDouble())
    }
}
