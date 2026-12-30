package dev.localaudio.player.data.store

/**
 * 极简、严格、无 Android 依赖的 JSON 读写器。
 *
 * v1.5 的播放记忆、歌单备份和人工校正备份都使用它，避免为几个小文件引入新的
 * 序列化依赖。解析器拒绝重复键、尾随内容、非法转义和过度嵌套；调用方仍需在
 * 解析前限制输入大小。
 */
sealed interface JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Str(val value: String) : JsonValue
    /**
     * [raw] keeps the exact JSON number lexeme so 64-bit integer IDs survive
     * parse/stringify without passing through a lossy Double round-trip.
     */
    data class Num(val value: Double, val raw: String? = null) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue
}

class JsonParseException(message: String) : Exception(message)

object Json {
    const val DEFAULT_MAX_DEPTH = 24
    const val DEFAULT_MAX_CHARS = 16 * 1024 * 1024

    fun parse(
        text: String,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        maxChars: Int = DEFAULT_MAX_CHARS,
    ): JsonValue {
        require(text.length <= maxChars) { "JSON 文本超过上限" }
        val parser = Parser(text, maxDepth)
        val value = parser.parseValue(0)
        parser.skipSpace()
        if (!parser.atEnd()) throw JsonParseException("JSON 末尾存在多余内容")
        return value
    }

    fun parseOrNull(text: String, maxDepth: Int = DEFAULT_MAX_DEPTH, maxChars: Int = DEFAULT_MAX_CHARS): JsonValue? =
        try {
            parse(text, maxDepth, maxChars)
        } catch (_: JsonParseException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    fun stringify(value: JsonValue): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(out: StringBuilder, value: JsonValue) {
        when (value) {
            is JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
            is JsonValue.Num -> {
                val raw = value.raw
                if (raw != null) {
                    out.append(raw)
                    return
                }
                val number = value.value
                require(!number.isNaN() && !number.isInfinite()) { "JSON 不支持非有限数值" }
                if (number == number.toLong().toDouble() && kotlin.math.abs(number) < 9.0e15) {
                    out.append(number.toLong())
                } else {
                    out.append(number)
                }
            }
            is JsonValue.Str -> quote(out, value.value)
            is JsonValue.Arr -> {
                out.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    write(out, item)
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((key, item) in value.fields) {
                    if (!first) out.append(',')
                    first = false
                    quote(out, key)
                    out.append(':')
                    write(out, item)
                }
                out.append('}')
            }
        }
    }

    private fun quote(out: StringBuilder, text: String) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch < ' ') {
                    out.append("\\u")
                    out.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val source: String, private val maxDepth: Int) {
        private var index = 0

        fun atEnd(): Boolean = index >= source.length

        fun skipSpace() {
            while (index < source.length && source[index].let { it == ' ' || it == '\n' || it == '\r' || it == '\t' }) index++
        }

        fun parseValue(depth: Int): JsonValue {
            if (depth > maxDepth) throw JsonParseException("JSON 嵌套过深")
            skipSpace()
            if (atEnd()) throw JsonParseException("JSON 意外结束")
            return when (val ch = source[index]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> JsonValue.Str(parseString())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> if (ch == '-' || ch in '0'..'9') parseNumber() else throw JsonParseException("非法 JSON 字符")
            }
        }

        private fun literal(word: String, value: JsonValue): JsonValue {
            if (!source.startsWith(word, index)) throw JsonParseException("非法 JSON 字面量")
            index += word.length
            return value
        }

        private fun parseObject(depth: Int): JsonValue.Obj {
            index++ // {
            skipSpace()
            val fields = LinkedHashMap<String, JsonValue>()
            if (peek() == '}') {
                index++
                return JsonValue.Obj(fields)
            }
            while (true) {
                skipSpace()
                if (peek() != '"') throw JsonParseException("对象键必须是字符串")
                val key = parseString()
                if (fields.containsKey(key)) throw JsonParseException("JSON 存在重复键")
                skipSpace()
                if (peek() != ':') throw JsonParseException("对象键后缺少冒号")
                index++
                fields[key] = parseValue(depth + 1)
                skipSpace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return JsonValue.Obj(fields)
                    }
                    else -> throw JsonParseException("对象缺少逗号或右花括号")
                }
            }
        }

        private fun parseArray(depth: Int): JsonValue.Arr {
            index++ // [
            skipSpace()
            val items = ArrayList<JsonValue>()
            if (peek() == ']') {
                index++
                return JsonValue.Arr(items)
            }
            while (true) {
                items.add(parseValue(depth + 1))
                skipSpace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return JsonValue.Arr(items)
                    }
                    else -> throw JsonParseException("数组缺少逗号或右方括号")
                }
            }
        }

        private fun parseString(): String {
            index++ // opening quote
            val out = StringBuilder()
            while (index < source.length) {
                val ch = source[index++]
                when {
                    ch == '"' -> return out.toString()
                    ch == '\\' -> {
                        if (index >= source.length) throw JsonParseException("转义序列不完整")
                        when (val esc = source[index++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 > source.length) throw JsonParseException("Unicode 转义不完整")
                                val hex = source.substring(index, index + 4)
                                val code = hex.toIntOrNull(16) ?: throw JsonParseException("Unicode 转义非法")
                                out.append(code.toChar())
                                index += 4
                            }
                            else -> throw JsonParseException("不支持的转义字符 $esc")
                        }
                    }
                    ch < ' ' -> throw JsonParseException("字符串含未转义控制字符")
                    else -> out.append(ch)
                }
            }
            throw JsonParseException("字符串未闭合")
        }

        private fun parseNumber(): JsonValue.Num {
            val start = index
            if (peek() == '-') index++
            if (atEnd()) throw JsonParseException("数值不完整")
            if (peek() == '0') {
                index++
            } else if (peek() in '1'..'9') {
                while (index < source.length && source[index] in '0'..'9') index++
            } else {
                throw JsonParseException("数值格式非法")
            }
            if (peek() == '.') {
                index++
                if (atEnd() || source[index] !in '0'..'9') throw JsonParseException("小数部分非法")
                while (index < source.length && source[index] in '0'..'9') index++
            }
            if (peek() == 'e' || peek() == 'E') {
                index++
                if (peek() == '+' || peek() == '-') index++
                if (atEnd() || source[index] !in '0'..'9') throw JsonParseException("指数部分非法")
                while (index < source.length && source[index] in '0'..'9') index++
            }
            val raw = source.substring(start, index)
            val value = raw.toDoubleOrNull() ?: throw JsonParseException("数值超出范围")
            if (value.isNaN() || value.isInfinite()) throw JsonParseException("数值超出范围")
            return JsonValue.Num(value, raw)
        }

        private fun peek(): Char? = if (index < source.length) source[index] else null
    }
}

fun jsonValue(value: String?): JsonValue = if (value == null) JsonValue.Null else JsonValue.Str(value)
fun jsonValue(value: Long?): JsonValue = if (value == null) JsonValue.Null else JsonValue.Num(value.toDouble(), value.toString())
fun jsonValue(value: Int?): JsonValue = if (value == null) JsonValue.Null else JsonValue.Num(value.toDouble(), value.toString())
fun jsonValue(value: Boolean): JsonValue = JsonValue.Bool(value)
fun jsonObject(vararg pairs: Pair<String, JsonValue>): JsonValue.Obj = JsonValue.Obj(linkedMapOf(*pairs))
fun jsonArray(items: List<JsonValue>): JsonValue.Arr = JsonValue.Arr(items)
fun jsonStrings(items: Iterable<String>): JsonValue.Arr = JsonValue.Arr(items.map { JsonValue.Str(it) })
fun jsonLongs(items: Iterable<Long>): JsonValue.Arr = JsonValue.Arr(items.map { JsonValue.Num(it.toDouble(), it.toString()) })

fun JsonValue?.asObject(): JsonValue.Obj? = this as? JsonValue.Obj
fun JsonValue?.asArray(): JsonValue.Arr? = this as? JsonValue.Arr
fun JsonValue?.asString(): String? = (this as? JsonValue.Str)?.value
fun JsonValue?.asLong(): Long? {
    val num = this as? JsonValue.Num ?: return null
    val raw = num.raw
    if (raw != null) {
        raw.toLongOrNull()?.let { return it }
        if (raw.none { it == '.' || it == 'e' || it == 'E' }) return null
    }
    return num.value.takeIf { it.isFinite() }?.toLong()
}
fun JsonValue?.asInt(): Int? = asLong()?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()
fun JsonValue?.asDouble(): Double? = (this as? JsonValue.Num)?.value?.takeIf { it.isFinite() }
fun JsonValue?.asBool(): Boolean? = (this as? JsonValue.Bool)?.value

/**
 * Preserve exact JSON integer values even in decimal and exponent notation.
 * Legacy/in-memory Double values are accepted only inside the 2^53 safe range.
 */
fun JsonValue?.exactLong(): Long? {
    val num = this as? JsonValue.Num ?: return null
    val raw = num.raw
    if (raw != null) {
        raw.toLongOrNull()?.let { return it }
        // Never round a parsed ID through Double. Bound both the coefficient and
        // the scale before asking BigDecimal to materialize an integer.
        if (raw.length > 128 || raw.none { it == '.' || it == 'e' || it == 'E' }) return null
        return try {
            val decimal = java.math.BigDecimal(raw).stripTrailingZeros()
            if (decimal.scale() > 0 || decimal.precision().toLong() - decimal.scale() > 19) null
            else decimal.longValueExact()
        } catch (_: ArithmeticException) {
            null
        } catch (_: NumberFormatException) {
            null
        }
    }
    val number = num.value
    if (!number.isFinite()) return null
    if (number != kotlin.math.floor(number)) return null
    if (number > 9.007199254740992E15 || number < -9.007199254740992E15) return null
    return number.toLong()
}

fun JsonValue.Obj.field(name: String): JsonValue? = fields[name]
fun JsonValue.Obj.string(name: String): String? = fields[name].asString()
fun JsonValue.Obj.long(name: String): Long? = fields[name].asLong()
fun JsonValue.Obj.int(name: String): Int? = fields[name].asInt()
fun JsonValue.Obj.bool(name: String): Boolean? = fields[name].asBool()
fun JsonValue.Obj.array(name: String): List<JsonValue>? = fields[name].asArray()?.items
fun JsonValue.Obj.obj(name: String): JsonValue.Obj? = fields[name].asObject()
fun JsonValue.Obj.longList(name: String): List<Long> = array(name).orEmpty().mapNotNull { it.asLong() }
fun JsonValue.Obj.stringList(name: String): List<String> = array(name).orEmpty().mapNotNull { it.asString() }
