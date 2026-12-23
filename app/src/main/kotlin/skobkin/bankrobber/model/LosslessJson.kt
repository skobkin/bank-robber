package skobkin.bankrobber.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * JSON that survives being written as UTF-8. Android text may hold unpaired surrogates (for example
 * an emoji cut in half by truncation), which UTF-8 cannot represent and would turn into `?`. They
 * are written as `\uXXXX` escapes instead, which [decode] reads back. Some other parsers do not.
 */
object LosslessJson {
    private val json = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
    }

    fun <T> encode(serializer: KSerializer<T>, value: T): String =
        escapeUnpairedSurrogates(json.encodeToString(serializer, value))

    fun <T> decode(serializer: KSerializer<T>, text: String): T = json.decodeFromString(serializer, text)

    // Works on the whole document: non-ASCII characters only ever occur inside JSON strings.
    private fun escapeUnpairedSurrogates(text: String): String {
        if (text.none { it.isSurrogate() }) return text
        return buildString(text.length + 16) {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    !c.isSurrogate() -> append(c)
                    c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                        append(c).append(text[i + 1])
                        i++
                    }
                    else -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
                }
                i++
            }
        }
    }
}
