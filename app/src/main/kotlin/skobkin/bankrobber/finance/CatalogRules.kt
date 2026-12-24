package skobkin.bankrobber.finance

/** Lengths are in UTF-16 units. They keep every record small enough for SQLite to read back. */
object Limits {
    const val NAME = 200
    const val NOTES = 10_000
    const val ALIAS = 200
    const val ALIASES = 100
    const val SYMBOL = 20
    const val CODE = 20
    const val PRECISION = 30
    const val PACKAGE = 255
    const val PACKAGES = 500
}

/** What a user edits of an account. */
data class AccountDetails(
    val name: String,
    val currencyId: CurrencyId,
    val aliases: List<String> = emptyList(),
    val notes: String? = null,
)

data class CardDetails(
    val name: String,
    val lastFour: String? = null,
    val accountIds: Set<AccountId> = emptySet(),
    val aliases: List<String> = emptyList(),
    val notes: String? = null,
)

data class CurrencyDetails(val code: String, val name: String, val symbol: String? = null, val precision: Int)

internal fun refuse(violation: Violation): Nothing = throw RuleViolation(violation)

private fun isInvisible(codePoint: Int): Boolean = Character.isWhitespace(codePoint) ||
    Character.isSpaceChar(codePoint) ||
    Character.getType(codePoint).toByte().let { it == Character.CONTROL || it == Character.FORMAT } ||
    isFiller(codePoint)

/**
 * The empty Braille cell and what Unicode lists as Default_Ignorable_Code_Point outside of FORMAT:
 * fillers of Hangul and Khmer, variation selectors, and numbers reserved for more of the kind.
 */
private fun isFiller(codePoint: Int): Boolean = when (codePoint) {
    0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, in 0x180B..0x180F, 0x2065, 0x2800, 0x3164,
    in 0xFE00..0xFE0F, 0xFFA0, in 0xFFF0..0xFFF8, in 0xE0000..0xE0FFF,
    -> true
    else -> false
}

/** Whether [text] is blank or made only of characters that show nothing. */
internal fun showsNothing(text: String): Boolean = text.codePoints().allMatch(::isInvisible)

/** UNASSIGNED is not among them: it depends on the Unicode version of the device. */
private val refusedInCodes = setOf(
    Character.CONTROL,
    Character.FORMAT,
    Character.SURROGATE,
    Character.PRIVATE_USE,
    Character.LINE_SEPARATOR,
    Character.PARAGRAPH_SEPARATOR,
    Character.SPACE_SEPARATOR,
    // Some of these marks show nothing, so a code could look like another one.
    Character.NON_SPACING_MARK,
    Character.ENCLOSING_MARK,
)

private fun checkLength(text: String, field: TextField, limit: Int) {
    if (text.length > limit) refuse(Violation.TooLong(field, limit))
}

internal fun checkedName(name: String): String {
    val trimmed = name.trim()
    if (showsNothing(trimmed)) refuse(Violation.NameBlank)
    checkLength(trimmed, TextField.NAME, Limits.NAME)
    return trimmed
}

internal fun checkedNotes(notes: String?): String? =
    notes?.takeUnless(::showsNothing)?.also { checkLength(it, TextField.NOTES, Limits.NOTES) }

internal fun checkedAliases(aliases: List<String>): List<String> {
    if (aliases.size > Limits.ALIASES) refuse(Violation.TooManyAliases(Limits.ALIASES))
    val seen = HashSet<String>()
    for (alias in aliases) {
        if (showsNothing(alias)) refuse(Violation.AliasBlank)
        checkLength(alias, TextField.ALIAS, Limits.ALIAS)
        if (!seen.add(alias)) refuse(Violation.AliasRepeated(alias))
    }
    return aliases.toList()
}

internal fun checkedLastFour(lastFour: String?): String? {
    if (lastFour != null && !(lastFour.length == 4 && lastFour.all { it in '0'..'9' })) {
        refuse(Violation.LastFourInvalid)
    }
    return lastFour
}

internal fun checkedCode(code: String): String {
    val normalized = normalizeCurrencyCode(code)
    val unusable = normalized.codePoints().anyMatch {
        isInvisible(it) || Character.getType(it).toByte() in refusedInCodes
    }
    if (normalized.length !in 1..Limits.CODE || unusable) refuse(Violation.CodeInvalid)
    return normalized
}

internal fun checkedSymbol(symbol: String?): String? =
    symbol?.trim()?.takeUnless(::showsNothing)?.also { checkLength(it, TextField.SYMBOL, Limits.SYMBOL) }

internal fun checkedPrecision(precision: Int): Int {
    if (precision !in 0..Limits.PRECISION) refuse(Violation.PrecisionInvalid)
    return precision
}

internal fun checkedPackage(packageName: String): String {
    if (packageName.length !in 1..Limits.PACKAGE || packageName.any { it.isWhitespace() }) {
        refuse(Violation.PackageInvalid)
    }
    return packageName
}
