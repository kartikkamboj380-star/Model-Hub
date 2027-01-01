package com.modelhub.app.core.tokenizer

/** Thrown when a chat template uses Jinja constructs this renderer does not support. */
class ChatTemplateException(message: String) : Exception(message)

/**
 * Minimal Jinja renderer covering the constructs used by real GGUF chat
 * templates (LLaMA 3, Qwen2.5 ChatML, Mistral, Phi-3, ...):
 *
 *  - `{{ expr }}` output, `{% if/elif/else/endif %}`, `{% for x in xs %}` with
 *    `loop.index/index0/first/last/length`, `{% set name = expr %}`
 *  - whitespace control (`{{-`, `{%-`, `-%}`, `-}}`)
 *  - expressions: literals, `+ - * / % ~`, comparisons, `and/or/not/in`,
 *    `is defined/undefined/string/number/none/iterable`, indexing,
 *    attribute access, common filters (trim, lower, upper, replace, join,
 *    default, length, tojson, ...), list literals, string `.strip()`-style
 *    method calls, and `range()` / `raise_exception()`
 *
 * Undefined variables are lenient (falsy, render empty, attribute/index of
 * undefined is undefined), matching Jinja's default Undefined and llama.cpp's
 * minja behaviour, so templates guarded by `{% if tools %}` work when no
 * tools are provided.
 */
object ChatTemplate {

    fun render(
        template: String,
        messages: List<Map<String, String>>,
        addGenerationPrompt: Boolean,
        bosToken: String?,
        eosToken: String?,
        extraVars: Map<String, Any?> = emptyMap(),
    ): String {
        val vars = HashMap<String, Any?>()
        vars["messages"] = messages.map { m -> m.entries.associate { it.key to it.value } }
        vars["add_generation_prompt"] = addGenerationPrompt
        vars["bos_token"] = bosToken ?: Undefined
        vars["eos_token"] = eosToken ?: Undefined
        vars.putAll(extraVars)
        return render(template, vars)
    }

    fun render(template: String, vars: Map<String, Any?>): String {
        val chunks = lex(template)
        val parser = NodeParser(chunks)
        val nodes = parser.parseAll()
        val out = StringBuilder()
        val env = Env(vars)
        for (node in nodes) node.render(env, out)
        return out.toString()
    }

    // ------------------------------------------------------------- values

    /** Sentinel for Jinja's Undefined. */
    object Undefined {
        override fun toString(): String = ""
    }

    private fun truthy(v: Any?): Boolean = when (v) {
        null, Undefined -> false
        is Boolean -> v
        is Number -> v.toDouble() != 0.0
        is String -> v.isNotEmpty()
        is List<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    private fun stringify(v: Any?): String = when (v) {
        null -> "None"
        Undefined -> ""
        is Boolean -> if (v) "True" else "False"
        is Int, is Long -> v.toString()
        is Double, is Float -> {
            val d = (v as Number).toDouble()
            if (d == Math.floor(d) && !d.isInfinite()) "${d.toLong()}.0" else d.toString()
        }
        is String -> v
        is List<*> -> v.joinToString(prefix = "[", postfix = "]") { repr(it) }
        is Map<*, *> -> v.entries.joinToString(prefix = "{", postfix = "}") { "${repr(it.key)}: ${repr(it.value)}" }
        else -> v.toString()
    }

    private fun repr(v: Any?): String = when (v) {
        is String -> "'" + v.replace("\\", "\\\\").replace("'", "\\'") + "'"
        else -> stringify(v)
    }

    private fun toJson(v: Any?): String {
        val sb = StringBuilder()
        writeJson(sb, v)
        return sb.toString()
    }

    private fun writeJson(sb: StringBuilder, v: Any?) {
        when (v) {
            null, Undefined -> sb.append("null")
            is String -> sb.append('"').append(escapeJson(v)).append('"')
            is Boolean -> sb.append(v.toString())
            is Number -> {
                val d = v.toDouble()
                if (d == Math.floor(d) && !d.isInfinite() && Math.abs(d) < 1e15) sb.append(d.toLong())
                else sb.append(d)
            }
            is List<*> -> {
                sb.append('[')
                v.forEachIndexed { i, e -> if (i > 0) sb.append(", "); writeJson(sb, e) }
                sb.append(']')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(", ")
                    first = false
                    sb.append('"').append(escapeJson(k.toString())).append("\": ")
                    writeJson(sb, value)
                }
                sb.append('}')
            }
            else -> sb.append('"').append(escapeJson(v.toString())).append('"')
        }
    }

    private fun escapeJson(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }

    private fun numEquals(a: Number, b: Number): Boolean = a.toDouble() == b.toDouble()

    private fun valuesEqual(a: Any?, b: Any?): Boolean {
        if (a is Number && b is Number) return numEquals(a, b)
        if (a === Undefined || b === Undefined) return a === b
        return a == b
    }

    private fun compare(op: String, a: Any?, b: Any?): Boolean {
        return when (op) {
            "==" -> valuesEqual(a, b)
            "!=" -> !valuesEqual(a, b)
            "<", ">", "<=", ">=" -> {
                val c = when {
                    a is Number && b is Number -> a.toDouble().compareTo(b.toDouble())
                    a is String && b is String -> a.compareTo(b)
                    else -> return false
                }
                when (op) {
                    "<" -> c < 0
                    ">" -> c > 0
                    "<=" -> c <= 0
                    else -> c >= 0
                }
            }
            "in" -> when {
                b is List<*> -> b.any { valuesEqual(it, a) }
                b is String && a is String -> a in b
                b is Map<*, *> -> a != null && b.containsKey(a)
                else -> false
            }
            else -> throw ChatTemplateException("Unsupported operator '$op'")
        }
    }

    private fun add(a: Any?, b: Any?): Any? {
        if (a is String && b is String) return a + b
        if (a is String || b is String) return stringify(a) + stringify(b)
        if (a is Number && b is Number) {
            return if (a is Double || b is Double || a is Float || b is Float) a.toDouble() + b.toDouble()
            else a.toLong() + b.toLong()
        }
        if (a is List<*> && b is List<*>) return a + b
        throw ChatTemplateException("Unsupported operands for '+': ${repr(a)} and ${repr(b)}")
    }

    private fun numericOp(op: String, a: Any?, b: Any?): Any? {
        if (a !is Number || b !is Number) throw ChatTemplateException("Unsupported operands for '$op'")
        val asDouble = a is Double || b is Double || a is Float || b is Float || op == "/"
        return if (asDouble) {
            val x = a.toDouble(); val y = b.toDouble()
            when (op) {
                "*" -> x * y
                "/" -> x / y
                "%" -> x % y
                "-" -> x - y
                else -> throw ChatTemplateException("Unsupported operator '$op'")
            }
        } else {
            val x = a.toLong(); val y = b.toLong()
            when (op) {
                "*" -> x * y
                "%" -> if (y == 0L) throw ChatTemplateException("Division by zero") else x % y
                "-" -> x - y
                else -> throw ChatTemplateException("Unsupported operator '$op'")
            }
        }
    }

    // ------------------------------------------------------------- environment

    private class Env(private val root: Map<String, Any?>) {
        val locals = HashMap<String, Any?>()

        fun lookup(name: String): Any? {
            if (locals.containsKey(name)) return locals[name] ?: Undefined
            if (root.containsKey(name)) return root[name] ?: Undefined
            return Undefined
        }
    }

    // ------------------------------------------------------------- template lexer

    private sealed interface Chunk {
        data class Text(val text: String) : Chunk
        data class Output(val expr: String) : Chunk
        data class Tag(val content: String) : Chunk
    }

    /** Finds the tag closer, ignoring occurrences inside string literals (real templates contain e.g. "}}" in examples). */
    private fun findTagEnd(template: String, from: Int, close: String): Int {
        var i = from
        var quote: Char? = null
        while (i < template.length) {
            val c = template[i]
            if (quote != null) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == quote) quote = null
                i++
                continue
            }
            if (c == '\'' || c == '"') {
                quote = c
                i++
                continue
            }
            if (template.startsWith(close, i)) return i
            i++
        }
        return -1
    }

    private fun lex(template: String): List<Chunk> {
        val chunks = ArrayList<Chunk>()
        var i = 0
        var trimNextLeft = false
        fun appendText(raw: String) {
            var t = raw
            if (trimNextLeft) {
                t = t.trimStart()
                trimNextLeft = false
            }
            if (t.isNotEmpty()) chunks.add(Chunk.Text(t))
        }
        while (i < template.length) {
            val nextOut = template.indexOf("{{", i)
            val nextTag = template.indexOf("{%", i)
            val next = when {
                nextOut < 0 -> nextTag
                nextTag < 0 -> nextOut
                else -> minOf(nextOut, nextTag)
            }
            if (next < 0) {
                appendText(template.substring(i))
                break
            }
            appendText(template.substring(i, next))
            val isOutput = template.startsWith("{{", next)
            var p = next + 2
            val trimLeftTag = p < template.length && template[p] == '-'
            if (trimLeftTag) {
                p++
                val last = chunks.lastOrNull() as? Chunk.Text
                if (last != null) {
                    chunks[chunks.lastIndex] = Chunk.Text(last.text.trimEnd())
                    if (last.text.trimEnd().isEmpty()) chunks.removeAt(chunks.lastIndex)
                }
            }
            val close = if (isOutput) "}}" else "%}"
            val end = findTagEnd(template, p, close)
            if (end < 0) throw ChatTemplateException("Unclosed ${if (isOutput) "{{" else "{%"} in chat template")
            var contentEnd = end
            val trimRightTag = end > p && template[end - 1] == '-'
            if (trimRightTag) contentEnd = end - 1
            val content = template.substring(p, contentEnd).trim()
            chunks.add(if (isOutput) Chunk.Output(content) else Chunk.Tag(content))
            if (trimRightTag) trimNextLeft = true
            i = end + 2
        }
        return chunks
    }

    // ------------------------------------------------------------- nodes

    private interface Node {
        fun render(env: Env, out: StringBuilder)
    }

    private class TextNode(private val text: String) : Node {
        override fun render(env: Env, out: StringBuilder) { out.append(text) }
    }

    private class OutputNode(private val expr: Expr) : Node {
        override fun render(env: Env, out: StringBuilder) { out.append(stringify(expr.eval(env))) }
    }

    private class SetNode(private val name: String, private val expr: Expr) : Node {
        override fun render(env: Env, out: StringBuilder) { env.locals[name] = expr.eval(env) }
    }

    private class IfNode(private val branches: List<Pair<Expr?, List<Node>>>) : Node {
        override fun render(env: Env, out: StringBuilder) {
            for ((cond, body) in branches) {
                if (cond == null || truthy(cond.eval(env))) {
                    for (node in body) node.render(env, out)
                    return
                }
            }
        }
    }

    private class ForNode(private val varName: String, private val iterableExpr: Expr, private val body: List<Node>) : Node {
        override fun render(env: Env, out: StringBuilder) {
            val items: List<Any?> = when (val v = iterableExpr.eval(env)) {
                is List<*> -> v.toList()
                Undefined, null -> emptyList()
                else -> throw ChatTemplateException("{% for %} cannot iterate over ${repr(v)}")
            }
            val previousVar = env.locals[varName]
            val previousLoop = env.locals["loop"]
            val len = items.size
            items.forEachIndexed { idx, item ->
                env.locals[varName] = item
                env.locals["loop"] = mapOf(
                    "index" to idx + 1,
                    "index0" to idx,
                    "revindex" to len - idx,
                    "revindex0" to len - idx - 1,
                    "first" to (idx == 0),
                    "last" to (idx == len - 1),
                    "length" to len,
                )
                for (node in body) node.render(env, out)
            }
            if (previousVar == null) env.locals.remove(varName) else env.locals[varName] = previousVar
            if (previousLoop == null) env.locals.remove("loop") else env.locals["loop"] = previousLoop
        }
    }

    private class NodeParser(private val chunks: List<Chunk>) {
        private var pos = 0

        fun parseAll(): List<Node> {
            val nodes = parseNodes(emptySet())
            return nodes
        }

        private fun parseNodes(stops: Set<String>): List<Node> {
            val nodes = ArrayList<Node>()
            while (pos < chunks.size) {
                when (val chunk = chunks[pos]) {
                    is Chunk.Text -> {
                        nodes.add(TextNode(chunk.text)); pos++
                    }
                    is Chunk.Output -> {
                        nodes.add(OutputNode(ExprParser(chunk.expr).parseFull())); pos++
                    }
                    is Chunk.Tag -> {
                        val keyword = chunk.content.substringBefore(' ').trim()
                        if (keyword in stops) return nodes
                        when (keyword) {
                            "if" -> nodes.add(parseIf())
                            "for" -> nodes.add(parseFor())
                            "set" -> nodes.add(parseSet(chunk.content))
                            "" -> pos++
                            else -> throw ChatTemplateException("Unsupported template tag '{% ${chunk.content} %}'")
                        }
                    }
                }
            }
            if (stops.isNotEmpty()) {
                throw ChatTemplateException("Unclosed block in chat template (expected one of $stops)")
            }
            return nodes
        }

        private fun currentTag(): String? = (chunks.getOrNull(pos) as? Chunk.Tag)?.content
        private fun currentKeyword(): String? = currentTag()?.substringBefore(' ')?.trim()

        private fun parseIf(): Node {
            val first = currentTag()!! // "if <expr>"
            val branches = ArrayList<Pair<Expr?, List<Node>>>()
            var condSrc = first.removePrefix("if").trim()
            pos++
            while (true) {
                val cond: Expr? = if (condSrc.isEmpty()) null else ExprParser(condSrc).parseFull()
                val body = parseNodes(setOf("elif", "else", "endif"))
                branches.add(cond to body)
                when (currentKeyword()) {
                    "elif" -> {
                        condSrc = currentTag()!!.removePrefix("elif").trim()
                        pos++
                    }
                    "else" -> {
                        pos++
                        val elseBody = parseNodes(setOf("endif"))
                        branches.add(null to elseBody)
                        expectTag("endif")
                        return IfNode(branches)
                    }
                    "endif" -> {
                        pos++
                        return IfNode(branches)
                    }
                    else -> throw ChatTemplateException("Unclosed {% if %} block in chat template")
                }
            }
        }

        private fun parseFor(): Node {
            val header = currentTag()!!.removePrefix("for").trim()
            val match = FOR_HEADER.matchEntire(header)
                ?: throw ChatTemplateException("Unsupported {% for %} header: '$header'")
            val varName = match.groupValues[1]
            val exprSrc = match.groupValues[2]
            pos++
            val body = parseNodes(setOf("endfor"))
            expectTag("endfor")
            return ForNode(varName, ExprParser(exprSrc).parseFull(), body)
        }

        private fun parseSet(content: String): Node {
            pos++
            val rest = content.removePrefix("set").trim()
            val eq = rest.indexOf('=')
            if (eq <= 0) throw ChatTemplateException("Unsupported {% set %} syntax: '$content'")
            val name = rest.substring(0, eq).trim()
            if (!NAME_REGEX.matches(name)) {
                throw ChatTemplateException("Unsupported {% set %} target: '$name'")
            }
            return SetNode(name, ExprParser(rest.substring(eq + 1).trim()).parseFull())
        }

        private fun expectTag(keyword: String) {
            if (currentKeyword() != keyword) throw ChatTemplateException("Expected {% $keyword %} in chat template")
            pos++
        }

        companion object {
            private val FOR_HEADER = Regex("""^([A-Za-z_][A-Za-z0-9_]*)\s+in\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
            private val NAME_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_]*$""")
        }
    }

    // ------------------------------------------------------------- expressions

    private sealed interface Expr {
        fun eval(env: Env): Any?
    }

    private class LiteralExpr(private val value: Any?) : Expr {
        override fun eval(env: Env): Any? = value
    }

    private class NameExpr(private val name: String) : Expr {
        override fun eval(env: Env): Any? = env.lookup(name)
    }

    private class ListExpr(private val items: List<Expr>) : Expr {
        override fun eval(env: Env): Any? = items.map { it.eval(env) }
    }

    private class UnaryExpr(private val op: String, private val expr: Expr) : Expr {
        override fun eval(env: Env): Any? = when (op) {
            "not" -> !truthy(expr.eval(env))
            "-" -> {
                val v = expr.eval(env)
                if (v is Number) {
                    if (v is Double || v is Float) -v.toDouble() else -v.toLong()
                } else throw ChatTemplateException("Unsupported operand for unary '-'")
            }
            else -> throw ChatTemplateException("Unsupported unary operator '$op'")
        }
    }

    private class BinaryExpr(private val op: String, private val left: Expr, private val right: Expr) : Expr {
        override fun eval(env: Env): Any? {
            return when (op) {
                "and" -> {
                    val l = left.eval(env)
                    if (!truthy(l)) l else right.eval(env)
                }
                "or" -> {
                    val l = left.eval(env)
                    if (truthy(l)) l else right.eval(env)
                }
                "+", "-", "*", "/", "%" -> {
                    val l = left.eval(env); val r = right.eval(env)
                    if (op == "+") add(l, r) else numericOp(op, l, r)
                }
                "~" -> stringify(left.eval(env)) + stringify(right.eval(env))
                "==", "!=", "<", ">", "<=", ">=", "in" -> compare(op, left.eval(env), right.eval(env))
                else -> throw ChatTemplateException("Unsupported operator '$op'")
            }
        }
    }

    private class IsTestExpr(private val expr: Expr, private val test: String, private val negate: Boolean) : Expr {
        override fun eval(env: Env): Any? {
            val v = expr.eval(env)
            val result = when (test) {
                "defined" -> v !== Undefined
                "undefined" -> v === Undefined
                "none" -> v == null
                "string" -> v is String
                "number" -> v is Number
                "iterable" -> v is List<*> || v is Map<*, *> || v is String
                "mapping" -> v is Map<*, *>
                "sequence" -> v is List<*> || v is String
                else -> throw ChatTemplateException("Unsupported test 'is $test'")
            }
            return if (negate) !result else result
        }
    }

    private class AttrExpr(private val target: Expr, private val name: String) : Expr {
        override fun eval(env: Env): Any? {
            val t = target.eval(env)
            return when (t) {
                is Map<*, *> -> t[name] ?: Undefined
                Undefined, null -> Undefined
                else -> Undefined
            }
        }
    }

    private class IndexExpr(private val target: Expr, private val index: Expr) : Expr {
        override fun eval(env: Env): Any? {
            val t = target.eval(env)
            val idx = index.eval(env)
            return when (t) {
                is List<*> -> {
                    val i = (idx as? Number)?.toInt() ?: return Undefined
                    val real = if (i < 0) t.size + i else i
                    t.getOrNull(real) ?: Undefined
                }
                is Map<*, *> -> t[idx] ?: Undefined
                is String -> {
                    val i = (idx as? Number)?.toInt() ?: return Undefined
                    val real = if (i < 0) t.length + i else i
                    if (real in t.indices) t[real].toString() else Undefined
                }
                else -> Undefined
            }
        }
    }

    private class CallExpr(private val name: String, private val args: List<Expr>) : Expr {
        override fun eval(env: Env): Any? {
            return when (name) {
                "raise_exception" -> {
                    val msg = args.firstOrNull()?.eval(env)?.toString() ?: "template raised an exception"
                    throw ChatTemplateException(msg)
                }
                "range" -> {
                    val a = args.map { it.eval(env) }
                    val ints = a.filterIsInstance<Number>().map { it.toInt() }
                    val range = when (ints.size) {
                        1 -> 0 until ints[0]
                        2 -> ints[0] until ints[1]
                        3 -> {
                            val step = ints[2]
                            if (step > 0) (ints[0] until ints[1] step step).toList() else emptyList()
                        }
                        else -> throw ChatTemplateException("range() expects 1-3 arguments")
                    }
                    range.map { it }
                }
                else -> throw ChatTemplateException("Unsupported function '$name()' in chat template")
            }
        }
    }

    private class MethodCallExpr(private val target: Expr, private val method: String, private val args: List<Expr>) : Expr {
        override fun eval(env: Env): Any? {
            val t = target.eval(env)
            if (t !is String) return Undefined
            val argVals = args.map { it.eval(env) }
            return when (method) {
                "strip" -> t.trim()
                "lstrip" -> t.trimStart()
                "rstrip" -> t.trimEnd()
                "lower" -> t.lowercase()
                "upper" -> t.uppercase()
                "title" -> t.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                "capitalize" -> t.lowercase().replaceFirstChar { it.uppercase() }
                "replace" -> {
                    val old = argVals.getOrNull(0).toString()
                    val new = argVals.getOrNull(1)?.toString() ?: ""
                    t.replace(old, new)
                }
                "split" -> {
                    val sep = argVals.getOrNull(0)?.toString()
                    if (sep.isNullOrEmpty()) t.split(' ') else t.split(sep)
                }
                "join" -> {
                    val sep = argVals.getOrNull(0)?.toString() ?: ""
                    t // strings have no join in practice; return receiver
                }
                else -> throw ChatTemplateException("Unsupported string method '.$method()' in chat template")
            }
        }
    }

    private class FilterExpr(private val target: Expr, private val name: String, private val args: List<Expr>) : Expr {
        override fun eval(env: Env): Any? {
            val v = target.eval(env)
            val argVals = args.map { it.eval(env) }
            fun arg(index: Int): Any? = argVals.getOrNull(index)
            return when (name) {
                "trim" -> stringify(v).trim()
                "lstrip" -> stringify(v).trimStart()
                "rstrip" -> stringify(v).trimEnd()
                "lower" -> stringify(v).lowercase()
                "upper" -> stringify(v).uppercase()
                "capitalize" -> stringify(v).lowercase().replaceFirstChar { it.uppercase() }
                "title" -> stringify(v).lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                "replace" -> stringify(v).replace(arg(0)?.toString() ?: "", arg(1)?.toString() ?: "")
                "default", "d" -> if (v === Undefined || v == null) arg(0) else v
                "length", "count" -> when (v) {
                    is List<*> -> v.size
                    is Map<*, *> -> v.size
                    is String -> v.length
                    Undefined, null -> 0
                    else -> stringify(v).length
                }
                "join" -> {
                    val sep = arg(0)?.toString() ?: ""
                    when (v) {
                        is List<*> -> v.joinToString(sep) { stringify(it) }
                        else -> stringify(v)
                    }
                }
                "first" -> when (v) {
                    is List<*> -> v.firstOrNull() ?: Undefined
                    is String -> v.firstOrNull()?.toString() ?: Undefined
                    else -> Undefined
                }
                "last" -> when (v) {
                    is List<*> -> v.lastOrNull() ?: Undefined
                    is String -> v.lastOrNull()?.toString() ?: Undefined
                    else -> Undefined
                }
                "string" -> stringify(v)
                "int" -> (v as? Number)?.toInt() ?: v.toString().toIntOrNull() ?: 0
                "float" -> (v as? Number)?.toDouble() ?: v.toString().toDoubleOrNull() ?: 0.0
                "tojson" -> toJson(v)
                "indent" -> throw ChatTemplateException("Filter 'indent' is not supported in chat templates")
                else -> throw ChatTemplateException("Unsupported filter '$name' in chat template")
            }
        }
    }

    // ------------------------------------------------------------- expression lexer/parser

    private sealed interface Tok {
        data class Str(val value: String) : Tok
        data class Num(val value: Number, val isFloat: Boolean) : Tok
        data class Name(val value: String) : Tok
        data class Op(val value: String) : Tok
    }

    private fun lexExpr(src: String): List<Tok> {
        val toks = ArrayList<Tok>()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '\'' || c == '"' -> {
                    val quote = c
                    i++
                    val sb = StringBuilder()
                    var closed = false
                    while (i < src.length) {
                        val ch = src[i]
                        if (ch == '\\' && i + 1 < src.length) {
                            when (src[i + 1]) {
                                'n' -> sb.append('\n')
                                't' -> sb.append('\t')
                                'r' -> sb.append('\r')
                                '\\' -> sb.append('\\')
                                '\'' -> sb.append('\'')
                                '"' -> sb.append('"')
                                else -> sb.append(src[i + 1])
                            }
                            i += 2
                        } else if (ch == quote) {
                            closed = true
                            i++
                            break
                        } else {
                            sb.append(ch)
                            i++
                        }
                    }
                    if (!closed) throw ChatTemplateException("Unterminated string literal in chat template")
                    toks.add(Tok.Str(sb.toString()))
                }
                c.isDigit() -> {
                    var j = i
                    var isFloat = false
                    while (j < src.length && (src[j].isDigit() || src[j] == '.')) {
                        if (src[j] == '.') isFloat = true
                        j++
                    }
                    val text = src.substring(i, j)
                    toks.add(
                        if (isFloat) Tok.Num(text.toDouble(), true)
                        else Tok.Num(text.toLong(), false)
                    )
                    i = j
                }
                c.isLetter() || c == '_' -> {
                    var j = i
                    while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_')) j++
                    toks.add(Tok.Name(src.substring(i, j)))
                    i = j
                }
                else -> {
                    val two = if (i + 1 < src.length) src.substring(i, i + 2) else ""
                    if (two in setOf("==", "!=", "<=", ">=")) {
                        toks.add(Tok.Op(two)); i += 2
                    } else {
                        toks.add(Tok.Op(c.toString())); i++
                    }
                }
            }
        }
        return toks
    }

    private class ExprParser(src: String) {
        private val toks: List<Tok> = lexExpr(src)
        private var pos = 0

        fun parseFull(): Expr {
            if (toks.isEmpty()) throw ChatTemplateException("Empty expression in chat template")
            val e = parseOr()
            if (pos < toks.size) throw ChatTemplateException("Unexpected trailing token in expression: ${toks[pos]}")
            return e
        }

        private fun peek(): Tok? = toks.getOrNull(pos)
        private fun next(): Tok? = toks.getOrNull(pos++)
        private fun peekOp(op: String): Boolean = (peek() as? Tok.Op)?.value == op
        private fun peekName(name: String): Boolean = (peek() as? Tok.Name)?.value == name
        private fun eatOp(op: String): Boolean = if (peekOp(op)) { pos++; true } else false
        private fun eatName(name: String): Boolean = if (peekName(name)) { pos++; true } else false

        private fun parseOr(): Expr {
            var left = parseAnd()
            while (eatName("or")) {
                left = BinaryExpr("or", left, parseAnd())
            }
            return left
        }

        private fun parseAnd(): Expr {
            var left = parseNot()
            while (eatName("and")) {
                left = BinaryExpr("and", left, parseNot())
            }
            return left
        }

        private fun parseNot(): Expr {
            return if (eatName("not")) UnaryExpr("not", parseNot()) else parseComparison()
        }

        private fun parseComparison(): Expr {
            val left = parseAdditive()
            val t = peek()
            if (t is Tok.Name && t.value == "is") {
                pos++
                val negate = eatName("not")
                val test = (next() as? Tok.Name)?.value
                    ?: throw ChatTemplateException("Expected a test name after 'is'")
                return IsTestExpr(left, test, negate)
            }
            if (t is Tok.Name && t.value == "in") {
                pos++
                return BinaryExpr("in", left, parseAdditive())
            }
            if (t is Tok.Op && t.value in setOf("==", "!=", "<", ">", "<=", ">=")) {
                pos++
                return BinaryExpr(t.value, left, parseAdditive())
            }
            return left
        }

        private fun parseAdditive(): Expr {
            var left = parseMultiplicative()
            while (true) {
                left = when {
                    eatOp("+") -> BinaryExpr("+", left, parseMultiplicative())
                    eatOp("-") -> BinaryExpr("-", left, parseMultiplicative())
                    eatOp("~") -> BinaryExpr("~", left, parseMultiplicative())
                    else -> return left
                }
            }
        }

        private fun parseMultiplicative(): Expr {
            var left = parseUnary()
            while (true) {
                left = when {
                    eatOp("*") -> BinaryExpr("*", left, parseUnary())
                    eatOp("/") -> BinaryExpr("/", left, parseUnary())
                    eatOp("%") -> BinaryExpr("%", left, parseUnary())
                    else -> return left
                }
            }
        }

        private fun parseUnary(): Expr {
            return if (eatOp("-")) UnaryExpr("-", parseUnary()) else parsePostfix()
        }

        private fun parsePostfix(): Expr {
            var expr = parsePrimary()
            while (true) {
                when {
                    eatOp(".") -> {
                        val name = (next() as? Tok.Name)?.value
                            ?: throw ChatTemplateException("Expected a name after '.' in expression")
                        if (eatOp("(")) {
                            val args = parseArgs()
                            expr = MethodCallExpr(expr, name, args)
                        } else {
                            expr = AttrExpr(expr, name)
                        }
                    }
                    eatOp("[") -> {
                        val index = parseOr()
                        if (!eatOp("]")) throw ChatTemplateException("Expected ']' in expression")
                        expr = IndexExpr(expr, index)
                    }
                    eatOp("|") -> {
                        val filterName = (next() as? Tok.Name)?.value
                            ?: throw ChatTemplateException("Expected a filter name after '|'")
                        val args = if (eatOp("(")) parseArgs() else emptyList()
                        expr = FilterExpr(expr, filterName, args)
                    }
                    else -> return expr
                }
            }
        }

        /** Parses `(...)` arguments; the opening '(' was just consumed. */
        private fun parseArgs(): List<Expr> {
            val args = ArrayList<Expr>()
            if (eatOp(")")) return args
            while (true) {
                args.add(parseOr())
                if (eatOp(",")) continue
                if (eatOp(")")) return args
                throw ChatTemplateException("Expected ',' or ')' in function call")
            }
        }

        private fun parsePrimary(): Expr {
            val t = next() ?: throw ChatTemplateException("Unexpected end of expression")
            return when (t) {
                is Tok.Str -> LiteralExpr(t.value)
                is Tok.Num -> LiteralExpr(t.value)
                is Tok.Name -> {
                    when (t.value) {
                        "true", "True" -> LiteralExpr(true)
                        "false", "False" -> LiteralExpr(false)
                        "none", "None" -> LiteralExpr(null)
                        else -> {
                            if (eatOp("(")) {
                                CallExpr(t.value, parseArgs())
                            } else {
                                NameExpr(t.value)
                            }
                        }
                    }
                }
                is Tok.Op -> {
                    when (t.value) {
                        "(" -> {
                            val e = parseOr()
                            if (!eatOp(")")) throw ChatTemplateException("Expected ')' in expression")
                            e
                        }
                        "[" -> {
                            val items = ArrayList<Expr>()
                            if (!eatOp("]")) {
                                while (true) {
                                    items.add(parseOr())
                                    if (eatOp(",")) continue
                                    if (eatOp("]")) break
                                    throw ChatTemplateException("Expected ',' or ']' in list literal")
                                }
                            }
                            ListExpr(items)
                        }
                        else -> throw ChatTemplateException("Unexpected token '${t.value}' in expression")
                    }
                }
            }
        }
    }
}

/**
 * Built-in chat templates used when a GGUF file has no usable
 * `tokenizer.chat_template`. Chosen from the special tokens present in the
 * model's vocabulary.
 */
object ChatTemplates {

    val CHATML: String =
        "{% for message in messages %}{{ '<|im_start|>' + message.role + '\\n' + message.content + '<|im_end|>' + '\\n' }}{% endfor %}" +
            "{% if add_generation_prompt %}{{ '<|im_start|>assistant\\n' }}{% endif %}"

    val LLAMA3: String =
        "{% set loop_messages = messages %}" +
            "{% for message in loop_messages %}" +
            "{% set content = message['content'] %}" +
            "{% if message['role'] == 'system' %}" +
            "{% if loop.index == 1 %}{{ '<|begin_of_text|>' }}{% endif %}" +
            "{{ '<|start_header_id|>system<|end_header_id|>\\n\\n' }}" +
            "{% if content is string %}{{ content }}{% else %}{{ content | join('') }}{% endif %}{{ '<|eot_id|>' }}" +
            "{% elif message['role'] == 'user' %}" +
            "{% if loop.index == 1 %}{{ '<|begin_of_text|>' }}{% endif %}" +
            "{{ '<|start_header_id|>user<|end_header_id|>\\n\\n' }}" +
            "{% if content is string %}{{ content }}{% else %}{{ content | join('') }}{% endif %}{{ '<|eot_id|>' }}" +
            "{% elif message['role'] == 'assistant' %}" +
            "{{ '<|start_header_id|>assistant<|end_header_id|>\\n\\n' }}" +
            "{% if content is string %}{{ content }}{% else %}{{ content | join('') }}{% endif %}{{ '<|eot_id|>' }}" +
            "{% endif %}" +
            "{% endfor %}" +
            "{% if add_generation_prompt %}{{ '<|start_header_id|>assistant<|end_header_id|>\\n\\n' }}{% endif %}"

    val MISTRAL: String =
        "{{ bos_token }}" +
            "{% for message in messages %}" +
            "{% if message.role == 'user' %}" +
            "{% if loop.index0 == 0 %}{{ '[INST] ' }}{% else %}{{ '[INST] ' }}{% endif %}" +
            "{% if message.content %}{{ message.content }}{% else %}{{ '...' }}{% endif %}" +
            "{{ ' [/INST]' }}" +
            "{% elif message.role == 'assistant' %}" +
            "{{ ' ' + message.content.strip() + ' ' + eos_token }}" +
            "{% endif %}" +
            "{% endfor %}"

    val LLAMA2: String =
        "{{ bos_token }}" +
            "{% for message in messages %}" +
            "{% if message.role == 'system' %}" +
            "{{ '[INST] <<SYS>>\\n' + message.content + '\\n<</SYS>>\\n\\n' }}" +
            "{% elif message.role == 'user' %}" +
            "{% if loop.index0 == 1 %}{{ '' }}{% endif %}" +
            "{{ message.content + ' [/INST]' }}" +
            "{% elif message.role == 'assistant' %}" +
            "{{ ' ' + message.content + ' ' + eos_token }}" +
            "{% endif %}" +
            "{% endfor %}"

    /** Picks the best built-in template for a model's vocabulary/architecture. */
    fun fallbackFor(tokens: List<String>, architecture: String?): String {
        val hasImStart = tokens.any { it == "<|im_start|>" }
        val hasBeginOfText = tokens.any { it == "<|begin_of_text|>" }
        val hasInst = tokens.any { it.contains("[INST]") }
        return when {
            hasImStart -> CHATML
            hasBeginOfText -> LLAMA3
            hasInst -> MISTRAL
            architecture == "llama" -> LLAMA2
            else -> CHATML
        }
    }
}
