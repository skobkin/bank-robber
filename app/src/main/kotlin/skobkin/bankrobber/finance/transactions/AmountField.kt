package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AmountSerializer
import skobkin.bankrobber.finance.normalizeAmount
import java.math.BigDecimal

// Reading an amount takes only its text: no currency, display precision or locale plays a part.

enum class AmountFault {
    NOT_A_NUMBER,
    SIGN,
    SEVERAL_SEPARATORS,
    MISSING_DIGIT,
    WRONG_GROUPS,
    NOT_POSITIVE,
    OUT_OF_RANGE,
}

sealed interface AmountReading {
    data object Empty : AmountReading

    data class Exact(val amount: BigDecimal) : AmountReading {
        override fun toString(): String = "Exact"
    }

    /** Pasted text that could mean two amounts, until the user says which. */
    data class Unresolved(val asDecimal: BigDecimal, val asGrouped: BigDecimal) : AmountReading {
        override fun toString(): String = "Unresolved"
    }

    data class Invalid(val reason: AmountFault) : AmountReading
}

private const val DECIMAL_SEPARATORS = ".,"
private const val SIGNS = "+-\u2212"

/** Far above any amount in range, so that a huge paste costs nothing. */
private const val MAX_TEXT = 200

private val WHOLE = Regex("[0-9]+|[1-9][0-9]{0,2}(\\p{Zs}[0-9]{3})+")
private val FRACTION = Regex("[0-9]+")
private val AMBIGUOUS = Regex("[1-9][0-9]{0,2}[$DECIMAL_SEPARATORS][0-9]{3}")

private fun String.trimSpaces() = trim { it.isWhitespace() || Character.isSpaceChar(it) }

/** Any space: banks use the usual one, no-break ones, thin ones and others. */
private fun Char.isGroupSeparator() = category == CharCategory.SPACE_SEPARATOR

/** A dot or a comma separates decimals, spaces group thousands. Never [AmountReading.Unresolved]. */
fun parseAmount(text: String): AmountReading {
    val trimmed = text.trimSpaces()
    fun invalid(reason: AmountFault) = AmountReading.Invalid(reason)
    if (trimmed.isEmpty()) return AmountReading.Empty
    if (trimmed.length > MAX_TEXT) return invalid(AmountFault.OUT_OF_RANGE)
    if (trimmed.any { it !in '0'..'9' && it !in DECIMAL_SEPARATORS && !it.isGroupSeparator() && it !in SIGNS }) {
        return invalid(AmountFault.NOT_A_NUMBER)
    }
    if (trimmed.any { it in SIGNS }) return invalid(AmountFault.SIGN)
    if (trimmed.count { it in DECIMAL_SEPARATORS } > 1) return invalid(AmountFault.SEVERAL_SEPARATORS)
    val at = trimmed.indexOfFirst { it in DECIMAL_SEPARATORS }
    val whole = if (at < 0) trimmed else trimmed.substring(0, at)
    val fraction = if (at < 0) null else trimmed.substring(at + 1)
    if (whole.isEmpty() || fraction?.isEmpty() == true) return invalid(AmountFault.MISSING_DIGIT)
    if (!WHOLE.matches(whole) || (fraction != null && !FRACTION.matches(fraction))) {
        return invalid(AmountFault.WRONG_GROUPS)
    }
    val digits = whole.filterNot { it.isGroupSeparator() } + if (fraction == null) "" else ".$fraction"
    val value = BigDecimal(digits)
    if (value.signum() == 0) return invalid(AmountFault.NOT_POSITIVE)
    return try {
        AmountReading.Exact(normalizeAmount(value))
    } catch (_: IllegalArgumentException) {
        invalid(AmountFault.OUT_OF_RANGE)
    }
}

/** Whether the separator of [text] could as well be a thousands separator. */
fun isAmbiguous(text: String): Boolean = AMBIGUOUS.matches(text.trimSpaces())

/** The state of one input field: its text, where it came from and what the user said about it. */
@Serializable
class AmountField private constructor(
    val text: String,
    /** The text shown for [stored], which is never parsed again. */
    private val shown: String?,
    @Serializable(with = AmountSerializer::class) private val stored: BigDecimal?,
    private val pasted: Boolean,
    private val answered: Boolean,
) {
    /**
     * [replaced] is the length of the selection that [newText] replaced: without it a paste that
     * resembles the old text looks like typing. Identical text pasted over itself cannot be told from
     * a moved cursor and changes nothing.
     */
    fun edited(newText: String, replaced: Int): AmountField {
        if (newText == text) return this
        val selected = replaced.coerceIn(0, text.length)
        val shortest = minOf(text.length, newText.length)
        var prefix = 0
        while (prefix < shortest && text[prefix] == newText[prefix]) prefix++
        var suffix = 0
        while (suffix < shortest - prefix && text[text.lastIndex - suffix] == newText[newText.lastIndex - suffix]) {
            suffix++
        }
        // Either measure can fall short of what came in, so the larger one counts.
        val inserted = maxOf(newText.length - prefix - suffix, newText.length - (text.length - selected))
        val typedOverAll = newText.length == 1 && selected == text.length || prefix == 0 && suffix == 0
        val mark = when {
            newText.isEmpty() -> false
            // More than one character at once was pasted.
            inserted >= 2 -> true
            typedOverAll -> false
            else -> pasted
        }
        return AmountField(newText, shown, stored, mark, answered = false)
    }

    /** The answer to [AmountReading.Unresolved]; without that question nothing changes. */
    fun answered(grouped: Boolean): AmountField {
        if (read() !is AmountReading.Unresolved) return this
        return if (grouped) {
            AmountField(text.filterNot { it in DECIMAL_SEPARATORS }, shown, stored, pasted, answered = false)
        } else {
            AmountField(text, shown, stored, pasted, answered = true)
        }
    }

    fun read(): AmountReading {
        if (stored != null && text == shown) return AmountReading.Exact(stored)
        val reading = parseAmount(text)
        return if (pasted && !answered && reading is AmountReading.Exact && isAmbiguous(text)) {
            val grouped = BigDecimal(text.trimSpaces().filterNot { it in DECIMAL_SEPARATORS })
            AmountReading.Unresolved(reading.amount, normalizeAmount(grouped))
        } else {
            reading
        }
    }

    override fun equals(other: Any?): Boolean = other is AmountField && text == other.text && shown == other.shown &&
        stored == other.stored && pasted == other.pasted && answered == other.answered

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = "AmountField"

    companion object {
        /** A stored, copied or moved amount, which counts as confirmed. */
        fun of(amount: BigDecimal?, separator: Char): AmountField {
            require(separator in DECIMAL_SEPARATORS) { "Not a decimal separator" }
            val stored = amount?.let(::normalizeAmount)
            val shown = stored?.toPlainString()?.replace('.', separator)
            return AmountField(shown.orEmpty(), shown, stored, pasted = false, answered = false)
        }
    }
}
