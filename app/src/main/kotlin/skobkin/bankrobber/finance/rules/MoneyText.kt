package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.normalizeAmount
import skobkin.bankrobber.finance.transactions.AmountFault
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.isAmbiguous
import skobkin.bankrobber.finance.transactions.parseAmount
import java.math.BigDecimal

/**
 * The characters of the Unicode category Sc, written out: the platform of an older phone knows fewer of
 * them, and `\p{Sc}` of the pattern library misses some on every platform.
 */
private val CURRENCY_SIGNS: List<IntRange> = listOf(
    0x24..0x24, 0xA2..0xA5, 0x58F..0x58F, 0x60B..0x60B, 0x7FE..0x7FF, 0x9F2..0x9F3, 0x9FB..0x9FB,
    0xAF1..0xAF1, 0xBF9..0xBF9, 0xE3F..0xE3F, 0x17DB..0x17DB, 0x20A0..0x20C1, 0xA838..0xA838,
    0xFDFC..0xFDFC, 0xFE69..0xFE69, 0xFF04..0xFF04, 0xFFE0..0xFFE1, 0xFFE5..0xFFE6,
    0x11FDD..0x11FE0, 0x1E2FF..0x1E2FF, 0x1ECB0..0x1ECB0,
)

internal val CURRENCY_SIGN_CLASS: String = CURRENCY_SIGNS.joinToString("") {
    if (it.first == it.last) "\\x{%X}".format(java.util.Locale.ROOT, it.first)
    else "\\x{%X}-\\x{%X}".format(java.util.Locale.ROOT, it.first, it.last)
}

internal fun isCurrencySign(code: Int): Boolean = CURRENCY_SIGNS.any { code in it }

private const val PLUS = "+\u2795\uFE62\uFF0B"
private const val MINUS = "-\u2010\u2011\u2012\u2013\u2014\u2212\u2796\uFE63\uFF0D"

/** For a character class of the pattern library; the hyphen is escaped. */
internal const val SIGN_CLASS = "+\u2795\uFE62\uFF0B\\-\u2010\u2011\u2012\u2013\u2014\u2212\u2796\uFE63\uFF0D"

internal fun isSign(char: Char) = char in PLUS || char in MINUS

/**
 * Whether the sign at [at] can as well be a dash between words and the amount, as in "Salary - 250 ₽":
 * text stands before it on the line, and spaces on both sides. U+2212 is never written for a dash.
 */
private fun isDash(text: String, at: Int): Boolean = text[at] in MINUS && text[at] != '\u2212' &&
    text.getOrNull(at - 1) == ' ' && text.getOrNull(at + 1) == ' ' &&
    text.substring(0, at).substringAfterLast('\n').isNotBlank()

/** What may stand between the digits of one number, rightly or not. */
private const val CONNECTORS = " .,'\u2019\u02BC\u00B7_`\u00B4\u066B\u066C"

/** The Armenian full stop and the one dot leader, which is written for another Armenian mark. */
private const val SENTENCE_ENDS = "\u0589\u2024"

private const val MAY_PRECEDE = " \n([{\u00AB\"'\u201C\u201E:="
private const val MAY_FOLLOW = " \n.,;:!?()[]{}\u00BB\"'\u201D\u201C$SENTENCE_ENDS"
private const val ELLIPSIS = '\u2026'

/** What may stand between an amount and a currency that is said of it, besides spaces and brackets. */
private const val BETWEEN = "/:=,.;|\u00B7\u2022\u00AB\u00BB\"'\u201C\u201D\u201E$MINUS$SENTENCE_ENDS"

/** What may stand between two digits only as a part of one number. */
private const val MARKS = ".,;:!?()[]{}\u00AB\u00BB\"'\u201C\u201D\u201E=/|$SENTENCE_ENDS"

// Words of languages, not of any bank. None of them is ever read as a value: they only make an amount
// unreadable, or keep the assumed currency of a rule out.

/** Behind a number or its currency; the single letters only attached to the number. */
private val MAGNITUDE = Regex(
    " *(?:thousand|million|billion|thsd|tsd|mln|bn|mn|тысяч[аи]?|тыс|миллион(?:а|ов)?|млн|миллиард(?:а|ов)?|млрд)" +
        "(?!\\p{L})",
    RegexOption.IGNORE_CASE,
)
private val MAGNITUDE_LETTER = Regex("[kmbкм](?!\\p{L})", RegexOption.IGNORE_CASE)

/**
 * Roubles and drams behind a number, as in "30 р." and "30 др.", but not in "р/с" or "р-н". A capital "Р." is an
 * initial, and before a number "и др." means "and others".
 */
private val SHORT_CURRENCY = Regex(" *(?:р|др)(?![\\p{L}/-])")

/** A second number with a minor unit behind the amount: "100 руб. 50 коп.". */
private val MINOR_UNIT = Regex(
    "[ ,.$SENTENCE_ENDS]*(?:(?:и|and) +)?[0-9]{1,2} *(?:коп\\p{L}*|к\\.|kop\\p{L}*|cents?|цент(?:а|ов)?|тиын\\p{L}*|" +
        "тетри|tetri|თეთრი|լումա|luma|pence|пенс(?:а|ов)?)(?!\\p{L})",
    RegexOption.IGNORE_CASE,
)

/** The endings of Russian words, as in "в долларах": `*` stands for those of "доллар", `~` for those of "рубль". */
private val ENDINGS = mapOf(
    '*' to listOf("", "а", "у", "ом", "е", "ы", "ов", "ам", "ами", "ах"),
    '~' to listOf("ь", "я", "ю", "ем", "ём", "е", "и", "ей", "ям", "ями", "ях"),
)

/**
 * Words for currencies and the ISO code each means. They keep an assumed currency of another code out and
 * show that a number is an amount; none of them ever gives an amount its currency.
 */
private val CURRENCY_WORDS: Map<String, String> = listOf(
    "EUR" to "евро euro euros eur",
    "USD" to "usd доллар* долл dollar dollars",
    "RUB" to "руб рубл~ rub rur ruble rubles rouble roubles",
    "KZT" to "тенге теңге тг tenge",
    // Without "драмы", which a theatre has in its name.
    "AMD" to "драм драма драму драмом драме драмов драмам драмами драмах dram drams դրամ դր",
    "GBP" to "фунт* pound pounds",
    "GEL" to "лари lari ლარი",
    // Without the forms that mean an amount in Ukrainian, as in "Сума: 250".
    "UZS" to "сум сумов сумам сумами сумах",
    "KGS" to "сом* som",
    "CNY" to "юан~ yuan",
    "UAH" to "гривна гривны гривне гривну гривной гривен гривнам гривнами гривнах грн",
    "TRY" to "лира лиры лире лиру лирой лир лирам лирами лирах lira liras",
    "AED" to "дирхам* dirham dirhams",
).flatMap { (code, words) ->
    words.split(' ').flatMap { word -> ENDINGS[word.last()]?.map { word.dropLast(1) + it } ?: listOf(word) }.map { it to code }
}.toMap()

/** Why an amount cannot be used. */
internal enum class MoneyFault {
    PARTIAL,
    MALFORMED,
    TRUNCATED,
    INVALID,
    SIGN,
    TWO_CURRENCIES,
    UNKNOWN_CURRENCY,
    NO_CURRENCY,
    AMBIGUOUS,
}

/**
 * One amount as the text has it. [number] is the whole number found, [start] where the amount begins
 * with its sign or currency. [amount] is set if the number is valid, [currencyId] if the currency is
 * known, whatever else is wrong.
 */
internal class MoneyReading(
    val number: Span,
    val start: Int,
    val end: Int,
    val amount: BigDecimal?,
    /** The other reading of an ambiguous number. */
    val grouped: BigDecimal?,
    val currencyId: CurrencyId?,
    val fault: MoneyFault?,
    val numberFault: AmountFault?,
    /** What the sign says, for a rule that lets it say anything. */
    val signType: TransactionType?,
    val rawCurrency: String?,
    /** Whether that stands in front of the number. */
    val currencyFirst: Boolean,
) {
    val validNumber: Boolean get() = fault != MoneyFault.PARTIAL && fault != MoneyFault.MALFORMED &&
        fault != MoneyFault.TRUNCATED && fault != MoneyFault.INVALID

    override fun toString(): String = "MoneyReading"
}

/** What a rule and the catalog say about reading amounts. */
internal class MoneyRules(
    signs: Map<String, CurrencyId>,
    /** The currencies of the catalog by code. */
    val codes: Map<String, CurrencyId>,
    val format: NumberFormat,
    val assumed: CurrencyId?,
    val signGivesType: Boolean,
) {
    /** Without one that means two currencies, which cannot be saved any more. */
    val signs: Map<String, CurrencyId> = signs.entries.groupBy({ signAsRead(it.key) }, { it.value })
        .filter { (sign, meanings) -> sign.isNotEmpty() && meanings.distinct().size == 1 }
        .mapValues { it.value.first() }
    private val known: Set<CurrencyId> = codes.values.toSet()
    private val withDigit: List<String> = this.signs.keys.filter { it.any(Char::isDigit) }

    fun exists(id: CurrencyId) = id in known

    /** Whether the character at [at] is a digit, and none of a sign like "X5" that stands by itself. */
    fun isDigit(text: String, at: Int): Boolean = isDigitOrHalf(text, at) && withDigit.none { sign ->
        (at - sign.length + 1..at).any { start ->
            text.startsWith(sign, start) && text.getOrNull(start - 1)?.isLetterOrDigit() != true &&
                text.getOrNull(start + sign.length)?.isLetterOrDigit() != true
        }
    }
}

/** Some digits are two characters long, such as the bold ones for formulas. */
private fun isDigitOrHalf(text: String, at: Int): Boolean = text[at].isDigit() || text[at].isSurrogate() &&
    Character.isDigit(text.codePointAt(if (text[at].isLowSurrogate() && at > 0) at - 1 else at))

/** Where an amount is read, and what of the surroundings the pattern itself has taken. */
internal class MoneyPlace(
    val text: String,
    val group: Span,
    /** Characters whose digits belong to something else than the amount. */
    val accounted: (Int) -> Boolean,
    /** Characters that a literal of a template took. */
    val literal: (Int) -> Boolean,
    val literalBefore: Boolean,
    val isTemplate: Boolean,
    /** A merchant or description of the pattern stands directly before the amount, or behind it. */
    val textBefore: Boolean,
    val textAfter: Boolean,
    /** The merchant or description of the pattern that begins there. */
    val textAt: (Int) -> Span? = { null },
    /** Characters in the group of another amount of the match. */
    val ofOther: (Int) -> Boolean = { false },
    /** Free text stands directly before two amounts side by side, and may end in one of their numbers. */
    val textBeforeBoth: Boolean = false,
)

private class Token(val start: Int, val end: Int, val word: String)

private fun isTokenChar(code: Int): Boolean = Character.isLetter(code) || isCurrencySign(code)

/** An emoji, an arrow, a bar and the like, which closes nothing and opens nothing. A phone may not know the emoji. */
private fun isDecoration(code: Int): Boolean = code == '|'.code || code == 0xFE0F ||
    code in 0x2190..0x21FF || code in 0x25A0..0x25FF || code in 0x1F300..0x1FAFF ||
    code >= 0x2300 && Character.getType(code) == Character.OTHER_SYMBOL.toInt()

private fun MoneyRules.tokenAt(text: String, at: Int): Token? {
    val sign = signs.keys.filter { sign ->
        text.startsWith(sign, at) &&
            !(sign.last().isLetter() && text.getOrNull(at + sign.length)?.isLetter() == true)
    }.maxByOrNull { it.length }
    if (sign != null) return Token(at, at + sign.length, sign)
    var end = at
    while (end < text.length && isTokenChar(text.codePointAt(end))) end += Character.charCount(text.codePointAt(end))
    if (end == at) return null
    if (text.getOrNull(end) == '.' && text.getOrNull(end + 1) != '.') end++
    return Token(at, end, text.substring(at, end))
}

private fun MoneyRules.tokenBefore(text: String, end: Int): Token? {
    val sign = signs.keys.filter { sign ->
        val start = end - sign.length
        start >= 0 && text.startsWith(sign, start) &&
            !(sign.first().isLetter() && text.getOrNull(start - 1)?.isLetter() == true)
    }.maxByOrNull { it.length }
    // Letters before a sign that is none make another currency of it: "CA$" is not "$".
    if (sign != null &&
        (sign.first().isLetter() || text.getOrNull(end - sign.length - 1)?.isLetter() != true)
    ) {
        return Token(end - sign.length, end, sign)
    }
    var start = if (text.getOrNull(end - 1) == '.') end - 1 else end
    val last = start
    while (start > 0 && isTokenChar(text.codePointBefore(start))) {
        start -= Character.charCount(text.codePointBefore(start))
    }
    return if (start == last) null else Token(start, end, text.substring(start, end))
}

private const val NUMBER_SEPARATORS = " .,'\u2019"

/**
 * Whether [text] writes one number, with nothing but other characters around it: between its digits stand
 * only single separators. A loop, as a regular expression recurses for each group and overflows the stack.
 */
internal fun holdsOneNumber(text: String): Boolean {
    val first = text.indexOfFirst { it in '0'..'9' }
    if (first < 0) return false
    return (first..text.indexOfLast { it in '0'..'9' }).all {
        text[it] in '0'..'9' || text[it] in NUMBER_SEPARATORS && text[it + 1] in '0'..'9'
    }
}

private fun codeOfWord(word: String): String? =
    CURRENCY_WORDS[word.removeSuffix(".").lowercase(java.util.Locale.ROOT)]

private fun isCurrencyWord(word: String): Boolean = codeOfWord(word) != null

private fun MoneyRules.currencyOf(word: String): CurrencyId? {
    val bare = word.removeSuffix(".")
    return signs[word] ?: signs[bare] ?: codes[word] ?: codes[bare]
}

private fun MoneyRules.isCurrency(word: String): Boolean =
    currencyOf(word) != null || word.codePoints().anyMatch(::isCurrencySign)

/** A word that looks like a currency, although neither the rule nor the catalog can name it. */
private fun MoneyRules.looksLikeCurrency(word: String): Boolean {
    val bare = word.removeSuffix(".")
    return IsoCurrencies.find(bare) != null && bare == bare.uppercase(java.util.Locale.ROOT) ||
        (codes.keys + signs.keys).any { it.equals(bare, ignoreCase = true) }
}

/** A code of ISO 4217 that is not in the catalog and no sign of the rule. */
private fun MoneyRules.onlyLooksLikeCurrency(word: String): Boolean {
    val bare = word.removeSuffix(".")
    return !isCurrency(word) && (codes.keys + signs.keys).none { it.equals(bare, ignoreCase = true) } &&
        looksLikeCurrency(word)
}

/** Whether [word] is said of an amount, or the rule says that one needs no currency. */
internal fun MoneyRules.priced(word: String?): Boolean = assumed != null || word != null && isMoneyWord(word)

/** Whether [word] is a currency or looks like one. */
internal fun MoneyRules.isMoneyWord(word: String): Boolean =
    isCurrency(word) || looksLikeCurrency(word) || isCurrencyWord(word)

/** Where the number that a mark at [at] cuts ends, with its currency. */
internal fun MoneyRules.endOfNumber(text: String, at: Int): Int {
    var end = at
    while (end < text.length && (text[end].isDigit() || isWithin(text, end))) end++
    val behind = text.indexOfNonSpace(end).takeIf { it < text.length }?.let { tokenAt(text, it) }
    return behind?.takeIf { isMoneyWord(it.word) }?.end ?: end
}

/** Where the text behind an amount at the start of [span] begins; the start of [span] without one. */
internal fun MoneyRules.afterLeadingAmount(text: String, span: Span): Int {
    if (!startsAmount(text, span.start)) return span.start
    val written = capturedNumber(text, span.start, span.end) ?: return span.start
    // "900. 200" are two numbers here: the one that a word names ends at a mark with a space.
    val cut = (written.start until written.end - 1)
        .firstOrNull { text[it] != ' ' && text[it] in CONNECTORS && text[it + 1] == ' ' }
    val number = Span(written.start, cut ?: written.end)
    var after = number.end
    while (after < span.end && text[after] == ' ') after++
    val behind = if (after < span.end) tokenAt(text, after) else null
    val currency = behind != null && (isCurrency(behind.word) || looksLikeCurrency(behind.word))
    return if (currency) minOf(behind!!.end, span.end) else number.end
}

/**
 * The numbers in [span] beside a currency that are none of [known], each with that currency. A currency
 * before the number counts only within [span]: the one before a text is that of the amount in front of it.
 */
internal fun MoneyRules.amountsIn(text: String, span: Span, known: List<Span>): Sequence<Span> = sequence {
    fun money(token: Token?) = token != null && isMoneyWord(token.word)
    fun numberBehind(token: Token): Int? {
        var at = token.end
        while (at < text.length && (text[at] == ' ' || isSign(text[at]) || isEmojiMark(text[at]))) at++
        return at.takeIf { text.getOrNull(it)?.isDigit() == true }
    }
    var index = span.start
    // "250 ₽ 22.12": the currency of one number is not that of the next.
    var from = span.start
    while (index < span.end) {
        if (!isDigit(text, index)) {
            index++
            continue
        }
        val number = capturedNumber(text, index, span.end)!!
        var before = number.start
        while (before > 0 && (text[before - 1] == ' ' || isSign(text[before - 1]) || isEmojiMark(text[before - 1]))) {
            before--
        }
        var end = number.end
        while (end < text.length && isEmojiMark(text[end])) end++
        // "Fee 3K RUB"
        var after = if (MAGNITUDE_LETTER.matchesAt(text, end)) end + 1 else end
        while (after < text.length && (text[after] == ' ' || isEmojiMark(text[after]))) after++
        val front = tokenBefore(text, before)?.takeIf { it.start >= from && money(it) }
        // "$10 ₽900", "14:05 ₽900", "*0007 ₽900": the currency is that of the number behind it.
        val behind = (if (after < text.length) tokenAt(text, after) else null)?.takeIf {
            val next = numberBehind(it)
            fun canBeDate(at: Int) = isDateAt(text, at) && known.none { at >= it.start && at < it.end }
            // "22.12 ₽900.00": where the other has cents and is no date, this one has none.
            fun isDate() =
                dateEndsAt(text, number.end, cents = next == null || !CENTS.matchesAt(text, next) || canBeDate(next))
            money(it) && (next == null || front == null && !maskEndsAt(text, number.end) && !isDate())
        }
        if (front == null && behind != null && text.getOrNull(behind.end)?.isDigit() != true) from = behind.end
        val priced = front != null || behind != null || MAGNITUDE.matchesAt(text, end) ||
            SHORT_CURRENCY.matchesAt(text, end)
        if (priced && !isDated(text, number) && known.none { it.start < number.end && number.start < it.end }) {
            yield(Span(front?.start ?: number.start, behind?.end ?: number.end))
        }
        index = number.end
    }
}

internal fun MoneyRules.holdsAmount(text: String, span: Span, known: List<Span>): Boolean =
    amountsIn(text, span, known).any()

/**
 * [number] with the currency beside it, if that can be of nothing else: no other number is on its other side, and
 * [ofOther] does not have it. A code that begins a shop, as in "22.12 TOP SHOP", is none, nor is a word that ends one.
 */
internal fun MoneyRules.withOwnCurrency(text: String, number: Span, ofOther: (Span) -> Boolean): Span? {
    fun isOwn(token: Token) = !ofOther(Span(token.start, token.end))
    val after = text.indexOfNonSpace(number.end)
    val behind = (if (after < text.length) tokenAt(text, after) else null)
        ?.takeIf { isMoneyWord(it.word) && !onlyLooksLikeCurrency(it.word) && isOwn(it) }
    if (behind != null) {
        var next = behind.end
        while (next < text.length && (text[next] == ' ' || isSign(text[next]))) next++
        if (text.getOrNull(next)?.isDigit() != true || isSureDateAt(text, next)) return Span(number.start, behind.end)
    }
    val front = tokenBefore(text, text.substring(0, number.start).trimEnd(' ').length)
        // In "Account RUB. 22.12" the code ends a sentence, while "руб." has the dot itself.
        ?.takeIf { isCurrency(it.word) && isOwn(it) && !(it.word.endsWith('.') && it.word.dropLast(1) in codes) }
        ?: return null
    return Span(front.start, number.end)
        .takeIf { text.substring(0, front.start).trimEnd(' ').lastOrNull()?.isDigit() != true }
}

/** Whether an amount can begin at [at]: with its number, or with a sign or currency before it. */
internal fun MoneyRules.startsAmount(text: String, at: Int): Boolean {
    var index = at
    fun skip() {
        while (index < text.length && (text[index] == ' ' || isSign(text[index]))) index++
    }
    skip()
    val token = if (index < text.length) tokenAt(text, index) else null
    if (token != null && (isCurrency(token.word) || looksLikeCurrency(token.word))) {
        index = token.end
        skip()
    }
    return text.getOrNull(index)?.isDigit() == true
}

/** The first run of digits and connectors in [from] until [to], null without a digit. */
private fun MoneyRules.capturedNumber(text: String, from: Int, to: Int): Span? {
    var start = from
    while (start < to && !isDigit(text, start)) start++
    if (start >= to) return null
    var end = start + 1
    var index = end
    while (index < to && (isDigit(text, index) || text[index] in CONNECTORS)) {
        if (isDigit(text, index)) end = index + 1
        index++
    }
    return Span(start, end)
}

/** Whether the number that ends at [end] has a last part that can be a number by itself, as in "10 900.50". */
private fun endsInNumber(text: String, end: Int): Boolean {
    val part = text.lastIndexOf(' ', end - 1) + 1
    return part in 1 until end && text.substring(0, part).trimEnd(' ').lastOrNull()?.isDigit() == true &&
        text[part].isDigit() && !(text[part] == '0' && text.getOrNull(part + 1)?.isDigit() == true)
}

/** A separator with a digit on both sides. */
internal fun isWithin(text: String, index: Int): Boolean = index > 0 && index + 1 < text.length &&
    text[index] != ' ' && text[index] in CONNECTORS && text[index - 1].isDigit() && text[index + 1].isDigit()

/** U+FE0F and the sign that makes a keycap of what stands before it: neither is seen as a character. */
private fun isEmojiMark(char: Char): Boolean = char == '\uFE0F' || char == '\u20E3'

/** What a number can go on across, apart from one currency. */
private fun isPassed(char: Char): Boolean = isEmojiMark(char) || char in CONNECTORS || char == ':' || char == '|'

/**
 * Whether U+FE0F stands between the number that ends at [end] and digits behind it. It makes an emoji of a digit
 * or sign beside it, so the reading ends there although the number may go on.
 */
internal fun MoneyRules.isSplitByEmojiMark(text: String, end: Int): Boolean {
    var at = end
    var marked = false
    var currency = false
    while (at < text.length) {
        val token = if (currency) null else tokenAt(text, at)?.takeIf { isMoneyWord(it.word) }
        if (token != null) {
            currency = true
            at = token.end
        } else if (isPassed(text[at])) {
            marked = marked || text[at] == '\uFE0F'
            at++
        } else {
            break
        }
    }
    return marked && at < text.length && isDigitOrHalf(text, at)
}

/** The same in front of the number that begins at [start], as the "34" of "12\uFE0F34". */
internal fun MoneyRules.isSplitByEmojiMarkBefore(text: String, start: Int): Boolean {
    var at = start
    var marked = false
    var currency = false
    while (at > 0) {
        val token = if (currency) null else tokenBefore(text, at)?.takeIf { isMoneyWord(it.word) }
        if (token != null) {
            currency = true
            at = token.start
        } else if (isPassed(text[at - 1])) {
            marked = marked || text[at - 1] == '\uFE0F'
            at--
        } else {
            break
        }
    }
    return marked && at > 0 && isDigitOrHalf(text, at - 1)
}

/**
 * [captured] with the digits that a literal of the template has split off by a separator: the template
 * has not caught a part then, it has written a part of the number.
 */
private fun unsplit(place: MoneyPlace, captured: Span): Span {
    val text = place.text
    fun split(index: Int) = isWithin(text, index) && place.literal(index)
    var start = captured.start
    while (split(start - 1) && !place.accounted(start - 2)) {
        start -= 2
        while (start > 0 && text[start - 1].isDigit() && !place.accounted(start - 1)) start--
    }
    var end = captured.end
    while (split(end) && !place.accounted(end + 1)) {
        end += 2
        while (end < text.length && text[end].isDigit() && !place.accounted(end)) end++
    }
    return Span(start, end)
}

/**
 * The whole number around [captured]: digits and what stands between them, as far as nothing takes them.
 * A separator with digits on both sides joins them whatever took it; so do the spaces of a pattern.
 */
private fun MoneyRules.wholeNumber(place: MoneyPlace, captured: Span): Span {
    val text = place.text
    fun joins(index: Int) = text[index] in CONNECTORS &&
        (text[index] == ' ' || isWithin(text, index) || !place.accounted(index))
    // "14:05 · 1500 · 22.12.2026": a middle dot parts the number from a date or time.
    fun hasDot(from: Int, to: Int) = '\u00B7' in text.substring(from, to)
    var start = captured.start
    while (true) {
        var index = start
        while (index > 0 && joins(index - 1)) index--
        if (index == 0 || !isDigit(text, index - 1) || place.accounted(index - 1)) break
        if (hasDot(index, start) && dateEndsAt(text, index, cents = true)) break
        start = index - 1
    }
    var end = captured.end
    while (true) {
        var index = end
        while (index < text.length && joins(index)) index++
        if (index >= text.length || !isDigit(text, index) || place.accounted(index)) break
        if (hasDot(end, index) && isSureDateAt(text, index)) break
        end = index + 1
    }
    return Span(start, end)
}

/**
 * Whether the wording itself writes digits that are one number with [number], as "Pay 1 {booked}" does for
 * "Pay 1 250 ₽". Behind a mask or in a time they are something else.
 */
private fun MoneyRules.isCutByWording(place: MoneyPlace, number: Span): Boolean {
    val text = place.text
    fun joins(at: Int) = at in text.indices && place.literal(at) && (isDigit(text, at) || text[at] in CONNECTORS)
    var start = number.start
    while (joins(start - 1)) start--
    var end = number.end
    while (joins(end)) end++
    val whole = capturedNumber(text, start, end)?.takeIf { it != number } ?: return false
    fun value(span: Span) = (readNumber(text.substring(span.start, span.end)) as? AmountReading.Exact)?.amount
    // "{booked}.00 RUB" says the same.
    if (value(number) != null && value(number)?.compareTo(value(whole) ?: BigDecimal.ZERO) == 0) return false
    val before = text.substring(whole.start, number.start)
    val behind = text.substring(number.end, whole.end)
    if (before.isNotEmpty() && ' ' !in before || behind.isNotEmpty() && ' ' !in behind) return true
    val free = whole.start == 0 ||
        text[whole.start - 1] in MAY_PRECEDE && text.getOrNull(whole.start - 2)?.isDigit() != true
    return free && readNumber(text.substring(whole.start, whole.end)) !is AmountReading.Invalid
}

private fun String.indexOfNonSpace(from: Int): Int {
    var at = from
    while (at < length && this[at] == ' ') at++
    return at
}

/** Null if the group holds no digit. [assume] is whether a missing currency may be taken from the rule. */
internal fun MoneyRules.read(place: MoneyPlace, assume: Boolean): MoneyReading? {
    val text = place.text
    val captured = unsplit(place, capturedNumber(text, place.group.start, place.group.end) ?: return null)
    val number = wholeNumber(place, captured)
    var fault: MoneyFault? = null
    fun fail(reason: MoneyFault) {
        if (fault == null || reason < fault!!) fault = reason
    }
    if (number != captured || isCutByWording(place, number)) fail(MoneyFault.PARTIAL)

    // In front: a sign, a currency and again a sign, any of them.
    val signs = ArrayList<Char>()
    var dash = false
    var start = number.start
    fun takeSign() {
        var index = start
        while (index > 0 && text[index - 1] == ' ') index--
        // Makes an emoji of the sign.
        if (index > 0 && text[index - 1] == '\uFE0F') index--
        if (index > 0 && isSign(text[index - 1]) && !place.accounted(index - 1) && !place.literal(index - 1)) {
            signs += text[index - 1]
            start = index - 1
            dash = dash || isDash(text, start)
        }
    }
    takeSign()
    var front: Token? = null
    var spaced = start
    while (spaced > 0 && text[spaced - 1] == ' ') spaced--

    /** "BAR TOP 250 ₽": a word of a shop name that is also a code. */
    fun endsName(token: Token) = place.textBefore && onlyLooksLikeCurrency(token.word) &&
        text.substring(0, token.start).substringAfterLast('\n').isNotBlank()
    var after = number.end
    while (after < text.length && text[after] == ' ') after++
    val follows = if (after < text.length) tokenAt(text, after) else null
    // "10 USD 900 RUB": the currency of one amount is no second one of the other.
    fun own(token: Token?) = token != null && isCurrency(token.word) && !place.ofOther(token.start)

    /** "Buy 10 USD. 900", "Account RUB. 900 RUB": what ends a sentence is not the currency of the next one. */
    fun endsSentence(token: Token): Boolean {
        if (!token.word.endsWith('.') || token.start >= place.group.start) return false
        val end = text.substring(0, token.start).trimEnd(' ').length
        return own(follows) || end > 0 && isDigit(text, end - 1) && !place.accounted(end - 1) &&
            !maskEndsAt(text, end) && !dateEndsAt(text, end, cents = true)
    }
    val inFront = tokenBefore(text, spaced)?.takeUnless(::endsSentence)
    fun ofOther(token: Token) = place.ofOther(token.start) && !place.textBeforeBoth
    val digit = follows?.let { text.indexOfNonSpace(it.end) }
        ?.takeIf { text.getOrNull(it)?.isDigit() == true && !isSureDateAt(text, it) }
    // "10 USD 900 RUB 5": it may be that of the number behind it, unless the wording says what that is.
    val counted = digit != null && !place.accounted(digit) &&
        !(place.textAfter && text.substring(digit).substringBefore('\n').any(Char::isLetter) &&
            !CENTS.matchesAt(text, digit))
    val word = inFront?.takeUnless { ofOther(it) && own(follows) && !counted }
    val next = follows?.takeUnless { ofOther(it) && own(inFront) }
    // "10 USD 900": nor is it the one that the other lacks.
    if (inFront != null && place.ofOther(inFront.start) && !own(follows)) fail(MoneyFault.NO_CURRENCY)
    // "USD 10 900 RUB 5": the currency between two amounts can be that of 900 as well.
    fun canBeOfPart(currency: Token, end: Int): Boolean {
        val behind = text.indexOfNonSpace(currency.end)
        // "USD 1 200.00 RUB 90 000.00": with cents as well, the number behind it is the amount.
        val cents = end > 3 && text[end - 3] in ".," && CENTS.matchesAt(text, behind) && !isDateAt(text, behind)
        return behind > currency.end && !cents && endsInNumber(text, end)
    }
    if (own(inFront) && follows != null && digit != null && place.ofOther(follows.start) &&
        canBeOfPart(follows, number.end)
    ) {
        fail(MoneyFault.MALFORMED)
    }
    if (inFront != null && !place.literal(inFront.start) && !own(follows) &&
        (isCurrency(inFront.word) || looksLikeCurrency(inFront.word))
    ) {
        val before = text.substring(0, inFront.start).trimEnd(' ').length
        if (before > 0 && place.ofOther(before - 1) && canBeOfPart(inFront, before)) fail(MoneyFault.MALFORMED)
    }
    // "22.12 RUB 250.00": a date before the amount.
    if (digit != null && !own(inFront) && own(follows) && !place.accounted(digit) && !place.ofOther(digit) &&
        CENTS.matchesAt(text, digit) && !isDateAt(text, digit) && dateEndsAt(text, number.end, cents = false)
    ) {
        fail(MoneyFault.MALFORMED)
    }
    if (word != null) {
        val consumed = word.start >= place.group.start
        val taken = place.accounted(word.start) && !place.literal(word.start)
        when {
            // Beside the currency of the amount.
            next != null && isCurrency(next.word) && endsName(word) -> Unit
            isCurrency(word.word) || (!taken && looksLikeCurrency(word.word)) -> front = word
            taken -> Unit
            consumed && (place.literalBefore || !place.isTemplate) -> front = word
            spaced == start && !place.literal(word.start) -> fail(MoneyFault.MALFORMED)
        }
    }
    // A second currency beside the first one.
    var second = false
    if (front != null) {
        start = front.start
        takeSign()
        // "CAD $100". One with a number before it is the currency of that number.
        var at = start
        while (at > 0 && text[at - 1] == ' ') at--
        val more = tokenBefore(text, at)
        if (isCurrency(front.word) && more != null && currencyOf(more.word) != currencyOf(front.word) &&
            (!place.accounted(more.start) || place.literal(more.start)) &&
            text.substring(0, more.start).trimEnd(' ').lastOrNull()?.isDigit() != true &&
            (isCurrency(more.word) || looksLikeCurrency(more.word) && !endsName(more))
        ) {
            second = true
        }
    }

    /** A word that starts what a text placeholder takes, as "TOP SHOP" behind "250 ₽" or "250 RUB. ". */
    fun startsText(token: Token): Boolean = (place.textAfter || place.textAt(token.start) != null) &&
        onlyLooksLikeCurrency(token.word) &&
        text.substring(token.end).substringBefore('\n').any(Char::isLetterOrDigit)

    // Behind: a currency, or an unknown word, which is taken for one unless a literal has it.
    var end = number.end
    var behind: Token? = null
    if (next != null && (isCurrency(next.word) || looksLikeCurrency(next.word) && !(front != null && startsText(next)) ||
            (front == null && !place.literal(after)))
    ) {
        behind = next
        end = next.end
    }
    val first = front?.takeIf { isCurrency(it.word) } ?: behind?.takeIf { isCurrency(it.word) }
    if (first != null) {
        var at = end
        while (at < text.length && text[at] == ' ') at++
        val more = (if (at < text.length) tokenAt(text, at) else null)
            ?.takeUnless { ofOther(it) || next == null && it.start == follows?.start }
        if (more != null && currencyOf(more.word) != currencyOf(first.word) &&
            (isCurrency(more.word) || looksLikeCurrency(more.word) && !startsText(more))
        ) {
            second = true
        }
        // "100 $ (CAD)": one word in brackets says something of the amount.
        if (at < text.length && text[at] in "([") {
            var inside = at + 1
            while (inside < text.length && text[inside] == ' ') inside++
            val named = if (inside < text.length) tokenAt(text, inside) else null
            if (named != null && text.substring(named.end).trimStart(' ').firstOrNull().let { it == ')' || it == ']' } &&
                currencyOf(named.word) != currencyOf(first.word) &&
                (isCurrency(named.word) || looksLikeCurrency(named.word))
            ) {
                second = true
            }
        }
    }
    val closed = first != null
    if (start > 0) {
        val before = text[start - 1]
        val attached = before !in MAY_PRECEDE && !isSign(before) &&
            !(closed && isDecoration(text.codePointBefore(start)))
        if (word == null && attached && !place.accounted(start - 1) && !place.literal(start - 1)) {
            fail(MoneyFault.MALFORMED)
        }
    }
    // A mark with digits on both sides belongs to what reads as one, such as a time.
    fun splits(mark: Int) = mark > 0 && mark + 1 < text.length && text[mark] in MARKS &&
        text[mark - 1].isDigit() && text[mark + 1].isDigit() && !place.literal(mark)
    if (splits(number.start - 1) || splits(number.end)) fail(MoneyFault.MALFORMED)
    // A digit right before the number can only be one that a date or a time has taken.
    if (number.start > 0 && text[number.start - 1].isDigit() && !place.literal(number.start - 1)) {
        fail(MoneyFault.MALFORMED)
    }

    var rest = end
    while (rest < text.length && text[rest] == ' ') rest++
    if (text.getOrNull(rest) == ELLIPSIS || text.startsWith("..", rest)) {
        fail(MoneyFault.TRUNCATED)
    } else if (end < text.length && text[end] !in MAY_FOLLOW && !place.literal(end) && !place.accounted(end) &&
        !(closed && isDecoration(text.codePointAt(end)))
    ) {
        fail(MoneyFault.MALFORMED)
    }
    val scaled = listOf(number.end, end).any { MAGNITUDE.matchesAt(text, it) } ||
        MAGNITUDE_LETTER.matchesAt(text, number.end)
    if (scaled) fail(MoneyFault.MALFORMED)
    // The word behind the number may be one that the template writes, "руб" or "dollars".
    val written = next?.takeIf { place.literal(after) }
    if (closed && MINOR_UNIT.matchesAt(text, end) || written != null && MINOR_UNIT.matchesAt(text, written.end)) {
        fail(MoneyFault.PARTIAL)
    }
    if (!place.isTemplate) {
        val leftBefore = place.group.start < start && text.substring(place.group.start, start).isNotBlank()
        val leftAfter = end < place.group.end && text.substring(end, place.group.end).isNotBlank()
        if (leftBefore || leftAfter) fail(MoneyFault.PARTIAL)
    }

    var amount: BigDecimal? = null
    var grouped: BigDecimal? = null
    var numberFault: AmountFault? = null
    when (val reading = readNumber(text.substring(number.start, number.end))) {
        is AmountReading.Exact -> amount = reading.amount
        is AmountReading.Unresolved -> {
            amount = reading.asDecimal
            grouped = reading.asGrouped
            fail(MoneyFault.AMBIGUOUS)
        }
        is AmountReading.Invalid -> {
            numberFault = reading.reason
            fail(MoneyFault.INVALID)
        }
        AmountReading.Empty -> fail(MoneyFault.INVALID)
    }

    var signType: TransactionType? = null
    if (signs.isNotEmpty()) {
        if (signGivesType && signs.size == 1 && !dash) {
            signType = if (signs.single() in PLUS) TransactionType.INCOME else TransactionType.EXPENSE
        } else {
            fail(MoneyFault.SIGN)
        }
    }

    val token = front ?: behind
    // "100 %" is no more an amount than "100%", whatever currency is assumed.
    if (token == null && rest < text.length && text[rest] in "%\u2030" && !place.literal(rest)) {
        fail(MoneyFault.MALFORMED)
    }
    var currencyId: CurrencyId? = null
    // "$100 CAD" is no amount in the currency of the sign, also if CAD is not in the catalog.
    if (second || front != null && behind != null && (isCurrency(behind.word) || isCurrency(front.word))) {
        fail(MoneyFault.TWO_CURRENCIES)
    } else if (token != null) {
        currencyId = currencyOf(token.word)?.takeIf(::exists)
        if (currencyId == null) fail(MoneyFault.UNKNOWN_CURRENCY)
    } else {
        // Another amount or the shop has such a word for itself: "10 USD (900)", "900, TOP SHOP". A code that
        // stands alone, or of a currency with a word above, says what this amount is: "25, EUR, OZON".
        fun taken(token: Token): Boolean {
            if (place.ofOther(token.start)) return true
            val shop = place.textAt(token.start) ?: return false
            val next = text.indexOfNonSpace(token.end)
            return onlyLooksLikeCurrency(token.word) && token.word !in CURRENCY_WORDS.values &&
                !token.word.endsWith('.') && next in token.end + 1 until shop.end && text[next].isLetter()
        }
        currencyId = assumed?.takeIf { assume && exists(it) && !namesCurrencyNearby(text, start, end, ::taken) }
        if (currencyId == null) fail(MoneyFault.NO_CURRENCY)
    }

    return MoneyReading(
        number, start, end, amount, grouped, currencyId, fault, numberFault, signType,
        token?.word, front != null && (isCurrency(front.word) || looksLikeCurrency(front.word)),
    )
}

/**
 * A currency that is not read as the amount's but is not the assumed one either: behind a bracket or
 * punctuation, as in "250 (USD)", or in front, whoever wrote it. One that means the assumed currency is
 * stepped over, as another may stand behind it. What is [taken] says nothing of this amount.
 */
private fun MoneyRules.namesCurrencyNearby(text: String, start: Int, end: Int, taken: (Token) -> Boolean): Boolean {
    fun means(word: String) = currencyOf(word) ?: codeOfWord(word)?.let(codes::get)
    var after = end
    var passed = " ([{$BETWEEN"
    while (true) {
        while (after < text.length && text[after] in passed) after++
        val next = (if (after < text.length) tokenAt(text, after) else null)?.takeUnless(taken) ?: break
        if (means(next.word) != assumed) {
            if (isMoneyWord(next.word)) return true
            break
        }
        after = next.end
        passed = " ([{)]}$BETWEEN"
    }
    var before = start
    while (true) {
        while (before > 0 && text[before - 1] in " )]}($BETWEEN") before--
        val front = tokenBefore(text, before)?.takeUnless(taken) ?: return false
        if (means(front.word) != assumed) return isMoneyWord(front.word)
        before = front.start
    }
}

/** [parseAmount] with what the rule says about the separators. */
private fun MoneyRules.readNumber(number: String): AmountReading {
    val grouping = when (format) {
        NumberFormat.ASK -> {
            val reading = parseAmount(number)
            if (reading !is AmountReading.Exact || !isAmbiguous(number)) return reading
            val grouped = BigDecimal(number.filterNot { it == '.' || it == ',' })
            return AmountReading.Unresolved(reading.amount, normalizeAmount(grouped))
        }
        NumberFormat.DOT_DECIMAL -> ','
        NumberFormat.COMMA_DECIMAL -> '.'
    }
    if (grouping !in number) return parseAmount(number)
    val decimal = if (grouping == ',') '.' else ','
    val whole = number.substringBefore(decimal)
    val fraction = number.substring(whole.length)
    val separator = Regex.escape(grouping.toString())
    if (grouping in fraction || !Regex("[1-9][0-9]{0,2}($separator[0-9]{3})+").matches(whole)) {
        return AmountReading.Invalid(AmountFault.WRONG_GROUPS)
    }
    return parseAmount(whole.filterNot { it == grouping } + fraction)
}
