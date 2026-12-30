package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.model.CapturedEvent
import java.util.BitSet

/**
 * A part of a source field as it was captured, for marking it there. [line] is the index in
 * `textLines`, null for every other field; [start] and [end] are positions in that line or field.
 */
data class Fragment(val field: SourceField, val line: Int?, val start: Int, val end: Int)

/**
 * The text of one field as rules see it: line breaks are LF, every space is a plain one and invisible
 * format characters are gone. Each position knows where it was.
 */
internal class SourceText private constructor(
    val field: SourceField,
    val text: String,
    private val lines: IntArray,
    private val positions: IntArray,
) {
    val hasText: Boolean get() = text.isNotBlank()

    /** As conditions compare it. */
    val compared: String by lazy { spaced(text).trim() }

    /** Where [span] was; one fragment for each line of `textLines` that it touches. */
    fun fragments(span: Span): List<Fragment> = buildList {
        var index = span.start
        while (index < span.end) {
            val line = lines[index]
            var last = index
            while (last + 1 < span.end && lines[last + 1] == line) last++
            if (line >= 0) {
                val number = line.takeIf { field == SourceField.TEXT_LINES }
                add(Fragment(field, number, positions[index], positions[last] + 1))
            }
            index = last + 1
        }
    }

    /** The positions of [text] that stand in one of [fragments], which are in positions of the original. */
    fun positions(fragments: List<Fragment>): BitSet {
        val result = BitSet(text.length)
        val own = fragments.filter { it.field == field }.groupBy { it.line ?: 0 }
        for (index in text.indices) {
            val there = own[lines[index]] ?: continue
            if (there.any { positions[index] >= it.start && positions[index] < it.end }) result.set(index)
        }
        return result
    }

    /** Whether a character that is gone stood between two digits of [span]. */
    fun isBroken(span: Span): Boolean = (span.start + 1 until span.end).any {
        isDigitOrHalf(it - 1) && isDigitOrHalf(it) && lines[it] == lines[it - 1] && positions[it] - positions[it - 1] > 1
    }

    private fun isDigitOrHalf(index: Int) = text[index].isDigit() || text[index].isSurrogate()

    /** Emptied are the lines that start with one of [prefixes]; their line breaks stay. */
    fun without(prefixes: List<String>): SourceText {
        if (prefixes.isEmpty()) return this
        val starts = prefixes.map { spaced(normalizedText(it)).trim() }.filter { it.isNotEmpty() }
        val kept = StringBuilder()
        val keptLines = ArrayList<Int>()
        val keptPositions = ArrayList<Int>()
        fun keep(index: Int) {
            kept.append(text[index])
            keptLines += lines[index]
            keptPositions += positions[index]
        }
        var start = 0
        while (start <= text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = spaced(text.substring(start, end)).trimStart()
            if (starts.none { line.startsWith(it, ignoreCase = true) }) (start until end).forEach(::keep)
            if (end < text.length) keep(end)
            start = end + 1
        }
        return SourceText(field, kept.toString(), keptLines.toIntArray(), keptPositions.toIntArray())
    }

    /**
     * Whether this is only the beginning of [other], perhaps cut off with an ellipsis. Never true both ways,
     * also not of two texts that end in the same ellipsis: neither of them would be read then.
     */
    fun isShortened(other: SourceText): Boolean {
        fun SourceText.uncut() = text.trimEnd().removeSuffix("\u2026").removeSuffix("...").trimEnd()
        val own = uncut()
        if (!other.text.startsWith(own)) return false
        val more = other.uncut().length - own.length
        // Of the same text with and without an ellipsis, the one without is whole.
        return more > 0 || more == 0 && other.text.trimEnd().length < text.trimEnd().length
    }

    override fun toString(): String = "SourceText($field)"

    companion object {
        /** The field of [event] as captured, the lines of `textLines` apart. Null if it is absent. */
        fun raw(field: SourceField, event: CapturedEvent): List<String>? = when (field) {
            SourceField.TITLE -> event.text.title?.let(::listOf)
            SourceField.TITLE_BIG -> event.text.titleBig?.let(::listOf)
            SourceField.TEXT -> event.text.text?.let(::listOf)
            SourceField.BIG_TEXT -> event.text.bigText?.let(::listOf)
            SourceField.TEXT_LINES -> event.text.textLines?.map { it.orEmpty() }
            SourceField.SUB_TEXT -> event.text.subText?.let(::listOf)
            SourceField.CHANNEL_ID -> event.channelId?.let(::listOf)
            SourceField.FOUND_MERCHANT -> null
        }

        fun of(field: SourceField, parts: List<String>): SourceText {
            val text = StringBuilder()
            val lines = ArrayList<Int>()
            val positions = ArrayList<Int>()
            fun add(char: Char, line: Int, position: Int) {
                text.append(char)
                lines += line
                positions += position
            }
            parts.forEachIndexed { line, part ->
                if (line > 0) add('\n', -1, 0)
                var index = 0
                while (index < part.length) {
                    val code = part.codePointAt(index)
                    val width = Character.charCount(code)
                    when {
                        code == '\r'.code && part.getOrNull(index + 1) == '\n' -> Unit
                        code in LINE_BREAKS -> add('\n', line, index)
                        Character.isSpaceChar(code) || Character.isWhitespace(code) -> add(' ', line, index)
                        Character.getType(code) == Character.FORMAT.toInt() -> Unit
                        else -> repeat(width) { add(part[index + it], line, index + it) }
                    }
                    index += width
                }
            }
            return SourceText(field, text.toString(), lines.toIntArray(), positions.toIntArray())
        }
    }
}

/** LF, vertical tab, form feed, CR, next line and the two Unicode separators. */
private val LINE_BREAKS = setOf(0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x2028, 0x2029)

private val SPACES = Regex(" +")

/** A run of spaces counts as one, and a line break as a space on each side of it. */
internal fun spaced(text: String): String = text.replace("\n", " \n ").replace(SPACES, " ")

/** A text of a rule, brought into the form of a [SourceText]. */
internal fun normalizedText(text: String): String = SourceText.of(SourceField.TEXT, listOf(text)).text
