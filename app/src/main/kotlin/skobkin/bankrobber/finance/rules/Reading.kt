package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.AmountFault
import java.util.BitSet

/** Where in a field a money claim was found, in positions of the original, so that rules compare. */
internal class Place(val field: SourceField, val from: Long, val to: Long, val number: Long)

/**
 * How a text writes an amount: where its [number] is, which is comparable between a field and a shortened copy
 * of it, whether the currency is only [assumed], whether an ellipsis [cut] it, and whether a character that
 * is not shown [broken] it apart.
 */
internal class Stated(val number: Span, val assumed: Boolean, val cut: Boolean, val broken: Boolean)

/** Something one rule says about one value: usable if [fault] is null. */
internal class Claim(
    val value: Value,
    val origin: Origin,
    val candidates: List<Candidate>,
    val fault: Reason? = null,
    val raw: String? = null,
    val numberFault: AmountFault? = null,
    val place: Place? = null,
    /** An amount beside the one that is read, which shows that there are several operations. */
    val beyond: Boolean = false,
    /** The whole of what [raw] is the part of that could not be used. */
    val written: String? = raw,
    /** Of an amount that was read. */
    val stated: Stated? = null,
)

/** No number of an amount is longer. */
private const val AMOUNT_TEXT = 200

/** No name is longer, also with more spaces in a text than in the catalog. */
private const val NAME_TEXT = 1000

/**
 * [amounts] are what the match reads, [priced] the numbers of the ones among them that have a currency or
 * need none, [texts] what it takes as text and no more, [names] and [dates] what it takes as those (a time is
 * a date), [unknown] the names that the catalog has not, [currencies] the ones behind its amounts that can be of
 * no other number, [behind] the numbers behind the match that may be the amount instead. With [lacking] a text of
 * it has nothing but a part of an amount, with [overlong] an amount with its currency in front has a word behind.
 */
private class Hit(
    val option: Int,
    val span: Span,
    val claims: List<Claim>,
    val amounts: List<MoneyReading>,
    val priced: List<Span>,
    val texts: List<Span>,
    val names: List<Span>,
    val unknown: List<Span>,
    val dates: List<Span>,
    val currencies: List<Span>,
    val behind: List<Span>,
    /** What {any} takes. */
    val anys: List<Span>,
    val lacking: Boolean,
    val overlong: Boolean,
) {
    val numbers: List<Span> get() = amounts.map { it.number }

    /** Whether [amount] is a number that has nothing but the currency of an amount of this match in front. */
    fun hasCurrencyBefore(amount: MoneyReading) = amount.start < amount.number.start && amount.end == amount.number.end &&
        currencies.any { amount.start >= it.start && amount.start < it.end }

    /**
     * What the match explains although it is not used: not its texts and unknown names, which can hold other amounts,
     * nor its own amounts, which can run on into another one, as "22.12. 900 ₽" does.
     */
    fun wordsOnly(): List<Span> = buildList {
        var start = span.start
        // One group of a regex can be inside another, and a text can end behind what is left of the match.
        for (other in (texts + unknown + amounts.map { Span(it.start, it.end) }).sortedBy { it.start }) {
            if (other.start > start) add(Span(start, other.start))
            start = maxOf(start, other.end)
        }
        if (span.end > start) add(Span(start, span.end))
    }
}

/**
 * What the {any} of one rule take in one field: [anys] those of the matches used, [unused] those of the others.
 * [used] are the matches used.
 */
internal class Anything(
    val rule: RuleId,
    val money: MoneyRules,
    val text: SourceText,
    val anys: List<Span>,
    val unused: List<Span>,
    val used: List<Span>,
)

/** What one read of a rule finds in one field; [matches] are those of all its options, as far as they are read. */
private class Found(
    val patterns: List<ReadPattern>,
    val field: SourceField,
    val text: SourceText,
    val matches: List<Span>,
    val amounts: List<MoneyReading>,
    val texts: List<Span>,
    val dates: List<Span>,
    val anys: List<Span>,
    val unusedAnys: List<Span>,
    val used: List<Span>,
) {
    val numbers: List<Span> get() = amounts.map { it.number }
}

private val DATE_WRITTEN = Regex("([0-9]{1,2})[./-]([0-9]{1,2})(?:[./-](?:[0-9]{4}|[0-9]{2}))?")
private val TIME_WRITTEN = Regex("([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?")

private val ISO_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}(?![0-9])")

/** What can as well be an amount such as 12.50 or 12.5 as a date without a year. */
private val DAY_OR_CENTS = Regex("[0-9]{1,2}[.][0-9]{1,2}(?![0-9]|[.][0-9])")

/** The same if no time behind it tells. */
private val CENTS_OR_DATE = Regex("$DAY_OR_CENTS(?! [0-9]{1,2}:[0-9]{2})")

/** Marks that can stand between an amount and a shop. */
private const val SEPARATORS = ",;:.|/*\u00B7\u2022\u2192"

/** What does not stand inside of a name, except behind an initial. */
private const val SENTENCE_MARKS = ".,;:"

/** What begins with a letter that can be a currency, as in "540р", but is none: "р/с 40817", "р-н Южный". */
private val ABBREVIATION = Regex("\\p{L}[/-]\\p{L}")

/** Faults of an amount that can come from digits or a currency of another one beside it. */
private val MIXED = setOf(MoneyFault.PARTIAL, MoneyFault.MALFORMED, MoneyFault.INVALID, MoneyFault.TWO_CURRENCIES)

/** Behind a name, what is only the last part of a longer number. */
private val LAST_GROUP = Regex(" +0[0-9]")

/** An amount with cents. */
internal val CENTS = Regex("[0-9]+(?:[ .,'\u2019][0-9]{3})*[.,][0-9]{2}(?![0-9]|[.,][0-9])")

/** Day and month in either order. */
private fun isDate(text: String): Boolean {
    val (first, second) = DATE_WRITTEN.matchEntire(text)?.destructured ?: return false
    val numbers = listOf(first.toInt(), second.toInt())
    return numbers.all { it in 1..31 } && numbers.any { it <= 12 }
}

private fun isTime(text: String): Boolean {
    val (hour, minute, second) = TIME_WRITTEN.matchEntire(text)?.destructured ?: return false
    return hour.toInt() <= 23 && minute.toInt() <= 59 && (second.isEmpty() || second.toInt() <= 59)
}

/** Where the date or time ends that is written at [at], if one is. Behind a word, [cents] are no date. */
private fun endOfDate(text: String, at: Int, cents: Boolean = false): Int? {
    fun written(form: Regex, fits: (String) -> Boolean) = form.matchAt(text, at)
        ?.takeIf { fits(it.value) && text.getOrNull(it.range.last + 1)?.isDigit() != true }?.let { it.range.last + 1 }
    return written(ISO_DATE) { true }
        ?: written(DATE_WRITTEN, ::isDate).takeUnless { cents && CENTS_OR_DATE.matchesAt(text, at) }
        ?: written(TIME_WRITTEN, ::isTime)
}

internal fun isDateAt(text: String, at: Int): Boolean = endOfDate(text, at) != null

/** The same for one that can be no amount: with a year or a time, or a time itself. */
internal fun isSureDateAt(text: String, at: Int): Boolean = endOfDate(text, at, cents = true) != null

/** Whether the digits before [end] are the last ones of a date or time. Not a date is what can be [cents]. */
internal fun dateEndsAt(text: String, end: Int, cents: Boolean): Boolean {
    var start = end
    while (start > 0 && (text[start - 1].isDigit() || text[start - 1] in "./:-")) start--
    while (start < end && !text[start].isDigit()) start++
    return start < end && endOfDate(text, start, cents) == end
}

/** Whether [number] is nothing but dates and times that no currency makes an amount, as the "05" of "14:05". */
internal fun isDated(text: String, number: Span): Boolean {
    var at = number.start
    while (at > 0 && (text[at - 1].isDigit() || text[at - 1] in "./:-")) at--
    while (at < number.end) {
        // With a currency, "12.05 14:05" is an amount and a time.
        val date = if (DAY_OR_CENTS.matchesAt(text, at)) null else endOfDate(text, at)
        if (date == null && (text[at].isDigit() || text[at].isSurrogate())) return false
        at = date ?: at + 1
    }
    return true
}

/** Where the mark at [at] stands again on its line, not inside a number. */
private fun nextMark(text: String, at: Int): Int? = (at + 1 until text.length).asSequence()
    .takeWhile { text[it] != '\n' }
    .firstOrNull { text[it] == text[at] && !isWithin(text, it) }

/** The dates and times in [text]. What can as well be cents is none. */
private fun datesIn(text: String): List<Span> = buildList {
    var index = 0
    while (index < text.length) {
        val start = index
        while (index < text.length && text[index].isDigit()) index++
        val end = if (index > start) endOfDate(text, start, cents = true) else null
        if (end != null) add(Span(start, end))
        index = end ?: maxOf(index, start + 1)
    }
}

private fun Placeholder.value(): Value? = when (this) {
    Placeholder.BOOKED -> Value.BOOKED
    Placeholder.RECEIVED -> Value.RECEIVED
    Placeholder.ORIGINAL -> Value.ORIGINAL
    Placeholder.ACCOUNT -> Value.ACCOUNT
    Placeholder.CARD -> Value.CARD
    Placeholder.TO_ACCOUNT -> Value.TO_ACCOUNT
    Placeholder.TO_CARD -> Value.TO_CARD
    Placeholder.MERCHANT -> Value.MERCHANT
    Placeholder.DESCRIPTION -> Value.DESCRIPTION
    Placeholder.DATE, Placeholder.TIME, Placeholder.ANY -> null
}

private fun MoneyFault.reason(): Reason = when (this) {
    MoneyFault.PARTIAL -> Reason.PARTIAL_NUMBER
    MoneyFault.MALFORMED -> Reason.MALFORMED_NUMBER
    MoneyFault.TRUNCATED -> Reason.TRUNCATED_NUMBER
    MoneyFault.INVALID -> Reason.INVALID_NUMBER
    MoneyFault.SIGN -> Reason.SIGN
    MoneyFault.TWO_CURRENCIES -> Reason.TWO_CURRENCIES
    MoneyFault.UNKNOWN_CURRENCY -> Reason.UNKNOWN_CURRENCY
    MoneyFault.NO_CURRENCY -> Reason.NO_CURRENCY
    MoneyFault.AMBIGUOUS -> Reason.AMBIGUOUS_NUMBER
}

/** Finds the places where the patterns of a rule fit and says what each of them claims. */
internal class Reader(
    private val catalog: FinanceCatalog,
    private val budget: MatchBudget,
    private val checkpoint: () -> Unit,
    private val source: (SourceField) -> SourceText?,
) {
    private fun search(
        pattern: SafePattern,
        text: String,
        again: (PatternMatch) -> Int? = { null },
    ): List<PatternMatch> =
        when (val result = pattern.matches(text, EvaluationLimits.MATCHES, budget, checkpoint, again)) {
            is Matches.Found -> result.matches
            Matches.TooMany -> throw Failure(ErrorReason.TOO_MANY_MATCHES)
            Matches.TooMuchWork -> throw Failure(ErrorReason.TOO_MUCH_WORK)
        }

    /**
     * What the reads of the rule find, for the values that are read from texts. [amounts] are where the
     * other rules of the operation read its amounts: in a text of this one they are no other ones.
     * [anything] gets what the {any} of the rule take, for [additional].
     */
    fun read(
        candidate: CompiledRule,
        money: MoneyRules,
        merchant: SourceText?,
        amounts: List<Fragment>,
        anything: MutableList<Anything>,
    ): List<Claim> {
        val rule = candidate.rule
        fun readField(index: Int, field: SourceText): Pair<List<Claim>, Found> {
            val text = field.without(rule.ignoredLines)
            val all = rule.reads[index].options.flatMapIndexed { at, option ->
                val pattern = candidate.reads[index][at]!!
                fun hits(safe: SafePattern) = buildList {
                    search(safe, text.text) { match ->
                        checkpoint()
                        var again: Int? = null
                        hit(rule, money, at, option, pattern, text, match) { again = it }?.let(::add)
                        again
                    }
                }
                val hits = hits(pattern.safe)
                if (hits.any { it.overlong }) pattern.currencyFirst?.let(::hits) ?: hits else hits
            }
            // What else one on a date holds is looked at as if it were not there.
            val hits = all - onDates(text.text, all)
            val (claims, chosen) = atEachPlace(text.text, hits)
            return claims to Found(
                candidate.reads[index].map { it!! }, field.field, text,
                hits.flatMap { if (it in chosen) listOf(it.span) else it.wordsOnly() } + chosen.flatMap { it.behind },
                chosen.flatMap { it.amounts }, chosen.flatMap { it.texts }, chosen.flatMap { it.dates },
                chosen.flatMap { it.anys }, (hits - chosen.toSet()).flatMap { it.anys }, chosen.map { it.span },
            )
        }

        val found = ArrayList<Found>()
        val shortened = ArrayList<Triple<Int, SourceText, List<SourceField>>>()
        val amountsOf = HashMap<SourceField, MutableList<Claim>>()
        val claims = rule.reads.flatMapIndexed { index, read ->
            val present = read.fields.sorted()
                .mapNotNull { if (it == SourceField.FOUND_MERCHANT) merchant else source(it) }
                .filter { it.hasText }
            // A shortened copy of another field adds nothing, but it can say another amount.
            val (short, whole) = present.partition { field -> present.any { it !== field && field.isShortened(it) } }
            val readsMoney = candidate.reads[index].any { pattern -> pattern!!.placeholders.any { it.isMoney } }
            for (field in short.filter { readsMoney && it.text.any(Char::isDigit) }) {
                shortened += Triple(index, field, whole.filter { field.isShortened(it) }.map { it.field })
            }
            whole.flatMap { field ->
                val (read, inField) = readField(index, field)
                // Only here: a shortened field with such a number still disputes another amount.
                val claims = read.map(::unbroken)
                found += inField
                amountsOf.getOrPut(field.field, ::ArrayList) += claims.filter(::isUsableAmount)
                claims
            }
        }
        val disputes = shortened.flatMap { (index, field, longer) ->
            val there = longer.flatMap { amountsOf[it].orEmpty() }
            if (there.isEmpty()) emptyList() else disputes(readField(index, field).first, there)
        }
        // A field where nothing fits says nothing new if it has the words of one where something does.
        fun words(of: Found) = of.text.text.split(' ', '\n').filter { it.isNotEmpty() }
        val (read, unfit) = found.groupBy { it.field }.values.partition { reads -> reads.any { it.amounts.isNotEmpty() } }
        val said = if (unfit.isEmpty()) emptySet() else read.map { words(it.first()) }.toSet()
        for (reads in found.groupBy { it.field }.values) {
            val anys = reads.flatMap { it.anys }
            val unused = reads.flatMap { it.unusedAnys }
            if (anys.isEmpty() && unused.isEmpty()) continue
            anything += Anything(rule.id, money, reads.first().text, anys, unused, reads.flatMap { it.used })
        }
        return claims + disputes + (read + unfit.filter { words(it.first()) !in said }).flatMap { reads ->
            val beside = reads.flatMap { unread(money, it, found, amounts) }
            val text = reads.first().text
            (beside + unexplained(money, reads, beside)).map { second(rule, text, it) }
        }
    }

    /**
     * The fault of a number that a character is gone from. It is given to what is read in the end: all that
     * leads there goes as without the character, so that no other doubt is lost with it.
     */
    private fun unbroken(claim: Claim): Claim {
        if (claim.fault != null || claim.stated?.broken != true) return claim
        return Claim(
            claim.value, claim.origin, claim.candidates, Reason.MALFORMED_NUMBER, claim.raw, claim.numberFault,
            claim.place, claim.beyond, claim.written, claim.stated,
        )
    }

    private fun isUsableAmount(claim: Claim) =
        claim.value in MONEY && claim.fault == null && !claim.beyond && claim.stated != null

    /**
     * What a shortened field says against the amounts of the [longer] ones. It only disputes what they read at
     * the same number: as its own value if they give that one to it, else as theirs. It gives no value of its own.
     */
    private fun disputes(short: List<Claim>, longer: List<Claim>): List<Claim> = short.mapNotNull { claim ->
        val stated = claim.stated?.takeIf { isUsableAmount(claim) && !it.cut } ?: return@mapNotNull null
        val own = claim.candidates.single() as Candidate.Amount
        val sameNumber = longer.filter { overlap(it.stated!!.number, stated.number) }
        val agreed = sameNumber.any {
            val other = it.candidates.single() as Candidate.Amount
            other.amount!!.compareTo(own.amount) == 0 && (stated.assumed || other.currencyId == own.currencyId)
        }
        if (agreed) return@mapNotNull null
        val value = claim.value.takeIf { value -> sameNumber.any { it.value == value } }
            ?: sameNumber.firstOrNull()?.value ?: return@mapNotNull null
        Claim(value, claim.origin, claim.candidates, raw = claim.raw, place = claim.place)
    }

    /** Whether an ellipsis follows [end] with no word or number between. */
    private fun isCut(text: String, end: Int): Boolean = (end until text.length).asSequence()
        .takeWhile { !text[it].isLetterOrDigit() }
        .any { text[it] == '\u2026' || text.startsWith("..", it) }

    /**
     * Amounts of one field that no match of any read covers, if the rule reads money there. [known] are
     * those already found beside the matches.
     */
    private fun unexplained(money: MoneyRules, reads: List<Found>, known: List<Span>): List<Span> {
        if (reads.all { it.numbers.isEmpty() }) return emptyList()
        val text = reads.first().text.text
        val covered = BitSet(text.length)
        for (span in reads.flatMap { it.matches + it.numbers } + known) covered.set(span.start, span.end)
        return amountsOutside(money, text, Span(0, text.length), covered)
    }

    /**
     * A point for each amount that stands on the line of a read one, in an {any} that runs over that one. An
     * {any} that does not run over it names what it takes, as in "Balance {any}". [read] is where all rules
     * read their amounts. For an {any} of a match that is not used, what a used match holds is named too.
     */
    fun additional(anything: List<Anything>, read: List<Fragment>): List<OpenPoint> = anything.flatMap { of ->
        val text = of.text.text
        val covered = of.text.positions(read)
        val named = covered.clone() as BitSet
        for (span in of.used) named.set(span.start, span.end)
        val found = beside(of.money, text, of.anys, covered, covered) +
            beside(of.money, text, of.unused, covered, named)
        found.distinct().map { span ->
            OpenPoint(
                Reason.ADDITIONAL_AMOUNT,
                raw = listOf(text.substring(span.start, span.end)),
                rules = listOf(of.rule),
                places = of.text.fragments(span),
            )
        }
    }

    /** The amounts outside of [skipped] that an {any} of [anys] holds on the line of a digit of a [read] one. */
    private fun beside(money: MoneyRules, text: String, anys: List<Span>, read: BitSet, skipped: BitSet): List<Span> {
        val lines = anys.flatMap { any ->
            generateSequence(read.nextSetBit(any.start)) { read.nextSetBit(it + 1) }
                .takeWhile { it >= 0 && it < any.end }
                .filter { text[it].isDigit() }
                .map { at ->
                    val start = maxOf(any.start, text.lastIndexOf('\n', at) + 1)
                    val end = text.indexOf('\n', at).takeIf { it >= 0 } ?: text.length
                    Span(start, minOf(any.end, end))
                }.toList()
        }
        return lines.distinct().flatMap { amountsOutside(money, text, it, skipped) }.filterNot { span ->
            // The currency of a read amount is not that of digits in front of it, as in "22.12 $25".
            read[span.end - 1] || isMasked(text, span)
        }
    }

    /** Whether the number of [span] is that of a card, as in "*1234 RUB". */
    private fun isMasked(text: String, span: Span): Boolean =
        maskEndsAt(text, (span.end - 1 downTo span.start).first { text[it].isDigit() } + 1)

    /** The amounts in [span] of [text], each between what is [covered]. */
    private fun amountsOutside(money: MoneyRules, text: String, span: Span, covered: BitSet): List<Span> = buildList {
        var start = covered.nextClearBit(span.start)
        while (start < span.end) {
            checkpoint()
            val end = covered.nextSetBit(start).takeIf { it >= 0 && it < span.end } ?: span.end
            val amounts = money.amountsIn(text, Span(start, end), emptyList())
            addAll(amounts.mapNotNull { trimmed(text, beforeDate(text, it)) })
            start = covered.nextClearBit(end)
        }
    }

    /**
     * Matches that overlap are one place, and there the option that comes first is used. A later option that
     * reads another number there reads another operation. The second result has the hits used.
     */
    private fun atEachPlace(text: String, hits: List<Hit>): Pair<List<Claim>, List<Hit>> {
        val claims = ArrayList<Claim>()
        val used = ArrayList<Hit>()
        var place = ArrayList<Hit>()
        var end = 0
        fun close() {
            // A match of nothing but a number that a used one leaves open says nothing of its own.
            val open = used.flatMap { it.behind }
            place.removeAll { hit ->
                hit.numbers.isNotEmpty() && hit.numbers.all { number -> open.any { overlap(it, number) } }
            }
            val chosen = usedAt(place)
            val others = place - chosen.toSet()
            val read = chosen.flatMap { it.numbers }
            claims += chosen.flatMap { it.claims }
            used += chosen
            for (hit in others) {
                // Another reading of the same digits, those of a date or name, or a number that nothing calls an
                // amount.
                val taken = read + chosen.flatMap { it.dates + it.names }
                if (hit.priced.all { number -> taken.any { overlap(it, number) } }) continue
                // "250 ₽ 7-Eleven": nor does the currency of the amount that is read call it one. Cents do.
                fun isBare(amount: MoneyReading) =
                    !CENTS.matchesAt(text, amount.number.start) && chosen.any { it.hasCurrencyBefore(amount) }
                if (hit.amounts.all(::isBare)) continue
                claims += hit.claims.filter { it.value in MONEY }.map(::beyond)
                used += hit
            }
        }
        for (hit in hits.sortedWith(compareBy({ it.span.start }, { it.option }))) {
            if (hit.span.start >= end) {
                close()
                place = ArrayList()
            }
            place += hit
            end = maxOf(end, hit.span.end, hit.span.start + 1)
        }
        close()
        return claims to used
    }

    /**
     * The matches that have dates and times for their amounts: a wording without words of its own also fits behind
     * "OZON 250 ₽ 22.12.2026 14:05". On a date before the amount it does too, but the shop would then begin with the
     * rest of the time.
     */
    private fun onDates(text: String, hits: List<Hit>): Set<Hit> {
        val dates = if (hits.size > 1) datesIn(text) else return emptySet()
        fun isDated(hit: Hit) = hit.amounts.isNotEmpty() && hit.numbers.all { number ->
            (number.start until number.end).none { at ->
                text[at].isDigit() && dates.none { at >= it.start && at < it.end }
            }
        }
        val first = hits.filter { it.amounts.isNotEmpty() && !isDated(it) }.minOfOrNull { it.span.start } ?: text.length
        val readsText = hits.any { hit -> hit.claims.any { it.value == Value.MERCHANT || it.value == Value.DESCRIPTION } }
        return hits.filter { isDated(it) && (it.span.start > first || !readsText && first < text.length) }.toSet()
    }

    /**
     * The matches of the option that comes first. If a text of it got nothing but a part of the amount, it only
     * half fits: a later one that fits is used instead if it says all that and holds the whole match, else both
     * are, and what they say differently asks for review.
     */
    private fun usedAt(place: List<Hit>): List<Hit> {
        val options = place.groupBy { it.option }.toSortedMap().values
        val first = options.firstOrNull() ?: return emptyList()
        val lacking = first.singleOrNull()?.takeIf { it.lacking } ?: return first
        val other = options.drop(1).mapNotNull { it.singleOrNull() }.firstOrNull { other ->
            !other.lacking && other.claims.none { it.value in MONEY && it.fault != null } &&
                // One that sees no more of the text than the first knows no better.
                (other.span.start < lacking.span.start || other.span.end > lacking.span.end) &&
                (other.texts + other.names).none { overlap(it, lacking.span) }
        } ?: return first
        val instead = other.span.start <= lacking.span.start && other.span.end >= lacking.span.end &&
            other.claims.map { it.value }.containsAll(lacking.claims.map { it.value })
        return if (instead) listOf(other) else listOf(lacking, other)
    }

    private fun beyond(claim: Claim) = Claim(
        claim.value, claim.origin, claim.candidates, claim.fault, claim.raw, claim.numberFault, claim.place,
        beyond = true, written = claim.written, stated = claim.stated,
    )

    private fun second(rule: Rule, source: SourceText, span: Span) = Claim(
        Value.BOOKED,
        Origin(rule.id, OriginKind.TEXT, source.fragments(span)),
        emptyList(),
        raw = source.text.substring(span.start, span.end),
        beyond = true,
    )

    /**
     * Amounts that no match of the rule has read: those that the template of an option leads to, and
     * those in a text of a match. Either shows a second operation. [read] are amounts of another rule.
     */
    private fun unread(money: MoneyRules, found: Found, all: List<Found>, read: List<Fragment>): List<Span> {
        val known = all.filter { it.field == found.field }.flatMap { it.numbers }
        val text = found.text.text
        fun unknown(group: Span) = known.none { overlap(it, group) }
        // "for 5.10" can be an amount, unless a wording reads {date} there.
        fun isDate(group: Span) =
            found.dates.any { overlap(it, group) } || startsWithDate(text, group, letters = true)
        fun lineEnd(from: Int) = text.indexOf('\n', from).takeIf { it >= 0 } ?: text.length
        fun amounts(pattern: ReadPattern, match: PatternMatch) =
            pattern.placeholders.filter { it.isMoney }.firstNotNullOfOrNull { match.groups[it.key] }
        val led = found.patterns.flatMap { pattern ->
            val opening = pattern.opening ?: return@flatMap emptyList()
            val priced = search(opening, text).mapNotNull { match ->
                val group = amounts(pattern, match)?.takeIf(::unknown) ?: return@mapNotNull null
                if (money.assumed != null && !isDate(group) || money.holdsAmount(text, group, known)) group
                // "Pay 22.12 ₽ 900.00": the amount behind a date that has its currency in the group.
                else money.amountsIn(text, Span(group.start, lineEnd(group.end)), known).firstOrNull()
                    ?.takeIf { it.start < group.end }
            }
            // Behind the same word again, after the first amount, a number is an amount without a currency.
            val first = known.minOfOrNull { it.end } ?: priced.minOfOrNull { it.end }
            val again = pattern.leading?.takeIf { first != null }?.let { search(it, text) }.orEmpty()
                .filter { it.span.start >= first!! && text[it.span.start - 1].isLetterOrDigit().not() }
                .mapNotNull { match ->
                    amounts(pattern, match)?.takeIf { group ->
                        unknown(group) && money.startsAmount(text, group.start) && !isDate(group)
                    }
                }
            (priced + again).distinct()
        }
        val hidden = found.texts.filter { span ->
            money.amountsIn(text, span, known).any { amount ->
                found.text.fragments(amount).none { part -> read.any { overlap(it, part) } }
            }
        }
        val both = led + hidden.filter { span -> led.none { overlap(it, span) } }
        if (known.isNotEmpty()) return both
        // No option fits here. With one number there are not several operations, and what another field gives as
        // well is no other one.
        val others = all.filter { it.amounts.isNotEmpty() }
        val single = if (others.isEmpty()) holdsOneNumber(text) else repeats(money, text, led, others)
        return if (single) hidden else both
    }

    /** Whether [text] says the one amount that [led] leads to as [others] do, and no amount that they lack. */
    private fun repeats(money: MoneyRules, text: String, led: List<Span>, others: List<Found>): Boolean {
        /** The amount of [group]; the currency of another one of [all] is not its own. */
        fun at(of: String, group: Span, all: List<Span>): MoneyReading? {
            val own = beforeDate(of, group)
            val place = MoneyPlace(
                of,
                own,
                accounted = { it >= own.end && it < group.end },
                literal = { false },
                literalBefore = true,
                isTemplate = true,
                textBefore = false,
                textAfter = false,
                ofOther = { index -> all.any { index >= it.start && index < it.end && !overlap(it, group) } },
            )
            return money.read(place, assume = true)
        }
        fun spans(of: String) = money.amountsIn(of, Span(0, of.length), emptyList()).toList()
        fun amounts(of: String) = spans(of).let { all -> all.mapNotNull { at(of, it, all) } }
        // One without a currency says nothing against another's, but one that is assumed there does.
        fun MoneyReading.isIn(given: List<MoneyReading>) = given.any {
            amount != null && it.amount?.compareTo(amount) == 0 && when {
                rawCurrency == null -> currencyId != null || money.assumed == null
                currencyId == null -> it.rawCurrency == rawCurrency
                else -> it.currencyId == currencyId
            }
        }
        val read = others.flatMap { it.amounts }
        // As [at] sees them, without the words of the wordings: "250 в" of "250 в SHOP".
        val seen = others.flatMap { other -> other.numbers.mapNotNull { at(other.text.text, it, emptyList()) } }
        val own = spans(text)
        val first = led.mapNotNull { at(text, it, own) }.distinctBy { it.number }.singleOrNull() ?: return false
        val there = read + others.flatMap { amounts(it.text.text) }
        return first.isIn(read + seen) && amounts(text).all { it.isIn(there) }
    }

    /**
     * Where a number begins that stands behind [from] with only spaces and signs between, no date or
     * time. Behind a currency in [letters], cents are not taken for a date.
     */
    private fun numberBehind(text: String, from: Int, letters: Boolean): Int? {
        // The dot of an abbreviation such as "р." is a part of the currency.
        var at = if (letters && text.getOrNull(from) == '.') from + 1 else from
        while (at < text.length && (text[at] == ' ' || isSign(text[at]))) at++
        if (text.getOrNull(at)?.isDigit() != true) return null
        return at.takeIf { endOfDate(text, at, letters) == null }
    }

    private fun startsWithDate(text: String, group: Span, letters: Boolean = false): Boolean =
        (group.start until group.end).firstOrNull { text[it].isDigit() }?.let { endOfDate(text, it, letters) } != null

    /** [group] up to a date or time that it holds behind the number, as in "RUB 250.00 22.12.26". */
    private fun beforeDate(text: String, group: Span): Span {
        val number = (group.start until group.end).firstOrNull { text[it].isDigit() } ?: return group
        val date = (number + 1 until group.end)
            .firstOrNull { text[it - 1] == ' ' && text[it].isDigit() && endOfDate(text, it) != null }
        return Span(group.start, date ?: group.end)
    }

    private fun overlap(first: Span, second: Span) = first.start < second.end && second.start < first.end

    private fun overlap(first: Fragment, second: Fragment) = first.field == second.field &&
        first.line == second.line && first.start < second.end && second.start < first.end

    /**
     * Whether the currency [word] beside a [date] can be of a name, as in "22.12 EURO SPAR", "22.12 Р. Иванов" and
     * "ОБМЕН USD 22.12". [group] is what a text of the wording took there; without one it does not read that name.
     */
    private fun isOfName(text: String, word: Span, date: Span, group: Span?): Boolean {
        if (ABBREVIATION.matchesAt(text, word.start)) return true
        if (!text[word.start].isUpperCase()) return false
        if (word.start < date.start) {
            val before = if (group == null) "" else text.substring(group.start, word.start)
            return before.any(Char::isLetter) && before.none { it in SENTENCE_MARKS }
        }
        val bare = text.substring(word.start, word.end).removeSuffix(".")
        val isCode = bare.length == 3 && bare.all(Char::isUpperCase)
        if (group != null && !isCode) return true
        if (group == null && isCode) return false
        // "22.12 KZT TRAVEL" and, where no text reads it, "22.12 Р. Иванов": a name goes on, unlike in "5.10 RUB at".
        val behind = text.substring(word.start + bare.length).substringBefore('\n')
        val next = behind.indexOfFirst(Char::isLetterOrDigit)
        return next >= 0 && behind[next].isLetter() && !behind[next].isLowerCase() &&
            (bare.length == 1 || behind.substring(0, next).none { it in SENTENCE_MARKS })
    }

    /**
     * Whether {any} would have the amount in the place of [date], had it gone on to the next date of the line, as in
     * "Bonus {any} {date}" on "Bonus paid 5.10 ₽ 22.12.2026". Nothing that is read stands behind it.
     */
    private fun isSkipped(text: String, groups: Map<Placeholder, Span>, date: Span): Boolean {
        val any = groups[Placeholder.ANY]?.takeIf { it.end <= date.start } ?: return false
        return text.substring(any.end, date.start).none(Char::isLetterOrDigit) &&
            groups.values.none { it.start >= date.end } &&
            (date.end until text.length).asSequence().takeWhile { text[it] != '\n' }
                .any { !text[it - 1].isDigit() && isDateAt(text, it) }
    }

    /** Null if the option does not fit at this match. [again] gets a place inside of it where it still may. */
    private fun hit(
        rule: Rule,
        money: MoneyRules,
        at: Int,
        option: Option,
        pattern: ReadPattern,
        source: SourceText,
        match: PatternMatch,
        again: (Int) -> Unit,
    ): Hit? {
        val text = source.text
        val groups = pattern.placeholders.mapNotNull { placeholder ->
            val group = match.groups[placeholder.key] ?: return@mapNotNull null
            // The full stop of "Balance {any}." also fits the point in "Balance 900.50 ₽.".
            val cut = placeholder == Placeholder.ANY && pattern.isTemplate && group.end == match.span.end - 1 &&
                isWithin(text, group.end)
            val end = if (cut) nextMark(text, group.end) ?: money.endOfNumber(text, group.end) else group.end
            placeholder to Span(group.start, end)
        }.toMap()
        for (placeholder in listOf(Placeholder.DATE, Placeholder.TIME)) {
            val span = groups[placeholder] ?: continue
            val written = text.substring(span.start, span.end)
            if (text.getOrNull(span.start - 1)?.isDigit() == true || text.getOrNull(span.end)?.isDigit() == true ||
                !(if (placeholder == Placeholder.DATE) isDate(written) else isTime(written))
            ) {
                // "Pay 915.10 ₽. 22.12 OZON": what begins with the date can still fit behind the end of a number.
                if (span.start == match.span.start) again(span.end)
                return null
            }
        }
        fun within(span: Span, index: Int) = index >= span.start && index < span.end
        val literal = { index: Int ->
            pattern.isTemplate && within(match.span, index) && groups.values.none { within(it, index) }
        }
        val accounted = { index: Int ->
            literal(index) || groups.any { (placeholder, span) -> placeholder.accountsForDigits && within(span, index) }
        }
        /** Whether a merchant or description is beside [group], on the side that [before] says. */
        fun textBeside(group: Span, before: Boolean) = groups.any { (placeholder, span) ->
            (placeholder == Placeholder.MERCHANT || placeholder == Placeholder.DESCRIPTION) &&
                if (before) {
                    span.end <= group.start && text.substring(span.end, group.start).isBlank()
                } else {
                    span.start >= group.end && text.substring(group.end, span.start).isBlank()
                }
        }
        val textBeforeBoth = groups.count { it.key.isMoney } > 1 && groups.any { (free, span) ->
            free.isText && groups.any { (other, amount) ->
                other.isMoney && span.end <= amount.start && text.substring(span.end, amount.start).all { it == ' ' }
            }
        }
        fun ofOther(placeholder: Placeholder, index: Int) =
            groups.any { (other, span) -> other.isMoney && other != placeholder && within(span, index) }
        fun readAt(
            placeholder: Placeholder,
            group: Span,
            name: Span?,
            known: (Int) -> Boolean = accounted,
        ) = money.read(
            MoneyPlace(
                text,
                group,
                accounted = { known(it) || name != null && within(name, it) },
                literal = literal,
                literalBefore = placeholder in pattern.literalBefore,
                isTemplate = pattern.isTemplate,
                textBefore = textBeside(group, before = true),
                textAfter = textBeside(group, before = false),
                textAt = { index ->
                    groups.entries.find { (other, span) ->
                        (other == Placeholder.MERCHANT || other == Placeholder.DESCRIPTION) && span.start == index
                    }?.value
                },
                ofOther = { ofOther(placeholder, it) },
                textBeforeBoth = textBeforeBoth,
            ),
            assume = placeholder != Placeholder.ORIGINAL,
        )

        val claims = ArrayList<Claim>()
        val texts = ArrayList<Span>()
        val unparted = HashSet<Placeholder>()
        val readings = HashMap<Placeholder, MoneyReading?>()
        val ambiguousEnd = HashSet<Placeholder>()
        val names = HashMap<Placeholder, Span>()

        /** Only spaces are between the two: a line break parts them. */
        fun beside(first: Span, second: Span) =
            first.end <= second.start && text.substring(first.end, second.start).all { it == ' ' }

        // A name directly before an amount can end at several places.
        for ((placeholder, group) in groups.entries.sortedBy { it.value.start }) {
            if (!placeholder.isName) continue
            // "REFUND 25 USD Visa": with a word in front the currency can have been left to the name. In "25 Visa" the
            // word is the name, or its first one.
            val left = groups.entries.firstOrNull { (other, span) -> other.isMoney && beside(span, group) }
                ?.let { (other, span) -> readings.getOrPut(other) { readAt(other, span, null) } }
            val rest = Span((left?.end ?: 0).coerceIn(group.start, group.end), group.end)
            val whole = left?.takeIf { it.currencyId == null && it.end > it.number.end }
                ?.let { trimmed(text, Span(it.number.end, group.end)) }
            val isWhole = whole != null && (trimmed(text, rest) == null ||
                matches(placeholder, text.substring(whole.start, whole.end), rule.institutionId).isNotEmpty())
            val name = if (isWhole) whole else rest
            names[placeholder] = name
            val (amount, behind) = groups.entries.firstOrNull { (other, span) -> other.isMoney && beside(name, span) }
                ?: continue
            val ends = (behind.start until behind.end)
                .filter { it == behind.start || text[it - 1] == ' ' }
                .filter { money.startsAmount(text, it) }
                .mapNotNull { end ->
                    checkpoint()
                    // As much as one search of a pattern of one instruction.
                    if (!budget.take(text.length.toLong())) throw Failure(ErrorReason.TOO_MUCH_WORK)
                    val called = text.substring(name.start, end).trim()
                    if (called.isEmpty() || '\n' in called) return@mapNotNull null
                    val reading = readAt(amount, Span(end, behind.end), Span(name.start, end)) ?: return@mapNotNull null
                    Span(name.start, name.start + text.substring(name.start, end).trimEnd().length) to reading
                }
            if (ends.size < 2) {
                ends.singleOrNull()?.let { (span, reading) ->
                    names[placeholder] = span
                    readings[amount] = reading
                }
                continue
            }
            val known = ends.filter { (span, reading) ->
                reading.validNumber &&
                    matches(placeholder, text.substring(span.start, span.end), rule.institutionId).isNotEmpty()
            }.distinctBy { (span, reading) ->
                Triple(matches(placeholder, text.substring(span.start, span.end), rule.institutionId),
                    reading.amount, reading.currencyId)
            }
            val same = ends.map { (_, it) -> listOf(it.amount, it.grouped, it.currencyId, it.fault) }.distinct().size == 1
            when {
                known.size == 1 -> {
                    names[placeholder] = known[0].first
                    readings[amount] = known[0].second
                }
                known.size > 1 -> {
                    val value = placeholder.value()!!
                    claims += Claim(
                        value,
                        Origin(rule.id, OriginKind.TEXT, source.fragments(name)),
                        known.flatMap { (span, _) ->
                            matches(placeholder, text.substring(span.start, span.end), rule.institutionId)
                        }.distinct(),
                        Reason.AMBIGUOUS_NAME_END,
                        text.substring(name.start, behind.end),
                    )
                    names.remove(placeholder)
                    readings[amount] = known[0].second
                    ambiguousEnd += amount
                }
                else -> {
                    // No end gives a known name, so the name fails, also if the shortest one is known.
                    val shortest = text.substring(name.start, name.end)
                    if (matches(placeholder, shortest, rule.institutionId).isNotEmpty()) {
                        val origin = Origin(rule.id, OriginKind.TEXT, source.fragments(name))
                        val value = placeholder.value()!!
                        claims += Claim(value, origin, emptyList(), Reason.AMBIGUOUS_NAME_END, shortest)
                        names.remove(placeholder)
                    }
                    readings[amount] = ends.first().second
                    if (!same) ambiguousEnd += amount
                }
            }
        }

        for ((placeholder, group) in groups) {
            if (placeholder.isMoney && placeholder !in readings) readings[placeholder] = readAt(placeholder, group, null)
        }

        // "$0.99 5 RUB 24", "KFC 24 USD 10 900 RUB": of two amounts side by side one has digits or the currency of the
        // other, so if one cannot be read, both are open.
        for ((placeholder, group) in groups) {
            if (!placeholder.isMoney || readings[placeholder]?.fault !in MIXED) continue
            unparted += groups.filter { (other, span) ->
                other.isMoney && other != placeholder && (beside(group, span) || beside(span, group))
            }.keys
        }

        fun worded(from: Int, to: Int) = from < to && text.substring(from, to).any(Char::isLetterOrDigit)

        // "RUB 1 250, SHOP": the space of the wording parts no number. A text that got the rest of it has none of
        // that, and before a shop the wording lacks the mark.
        for ((placeholder, group) in groups.takeIf { pattern.isTemplate }.orEmpty()) {
            val reading = readings[placeholder]?.takeIf { it.fault == MoneyFault.PARTIAL } ?: continue
            val (free, rest) = groups.entries.firstOrNull { (other, span) -> other.isText && beside(group, span) } ?: continue
            val end = minOf(maxOf(reading.number.end, reading.end), rest.end)
            if (end < rest.end && text[end] == ' ') continue
            val whole = readAt(placeholder, Span(group.start, minOf(reading.number.end, rest.end)), null)
                ?.takeIf { it.validNumber } ?: continue
            if (free != Placeholder.ANY && worded(end, rest.end)) return null
            readings[placeholder] = whole
        }

        fun leadsToAmount(span: Span) = groups.any { (other, amount) -> other.isMoney && beside(span, amount) }

        /** Whether the text of [group], which begins at [start], has a mark that parts it from the amount before it. */
        fun isParted(group: Span, start: Int): Boolean {
            val at = (start until text.length).firstOrNull { text[it] != ' ' } ?: return false
            return (text[at] in SEPARATORS || isSign(text[at])) && text.getOrNull(at + 1) == ' ' &&
                groups.any { (other, amount) -> other.isMoney && beside(amount, group) }
        }

        /** Where an amount ends, with the dot of "руб." but without a word that only its group holds. */
        fun endOf(group: Span, reading: MoneyReading): Int {
            if (worded(reading.end, group.end)) return reading.end
            val end = maxOf(reading.end, group.end)
            val hasDot = end == reading.end && text[end - 1].isLetter() && text.getOrNull(end) == '.' &&
                text.getOrNull(end + 1) != '.'
            return if (hasDot) end + 1 else end
        }

        // "$25 Visa Gold", "12:30 REFUND 25 USD": the group of an amount also takes a word beside it. The names and
        // texts next to it get the word back; without one the wording does not fit, as it lacks that word.
        val moved = HashMap<Placeholder, Span>()
        var matchEnd = maxOf(match.span.end, groups[Placeholder.ANY]?.end ?: 0)
        for ((placeholder, group) in groups.takeIf { pattern.isTemplate }.orEmpty()) {
            val reading = readings[placeholder].takeIf { placeholder.isMoney } ?: continue
            if (reading.fault == MoneyFault.MALFORMED) continue
            fun Placeholder.takesWords() = isName || isText
            if (worded(group.start, reading.start) && text.substring(match.span.start, group.start).isNotBlank()) {
                if (groups.none { (other, span) -> other.takesWords() && beside(span, group) }) {
                    // "Purchase\nKFC 24\n250 ₽": the word can be the start of what stands before the amount.
                    again(group.start)
                    return null
                }
            }
            if (endOf(group, reading) >= group.end) continue
            if (text.substring(group.end, match.span.end).all { it == ' ' }) {
                matchEnd = reading.end
                continue
            }
            val row = ArrayList<Placeholder>()
            var last = group
            for ((next, span) in groups.entries.sortedWith(compareBy({ it.value.start }, { it.value.end }))) {
                if (span.start < group.end) continue
                if (!next.takesWords() || !beside(last, span)) break
                row += next
                last = span
            }
            if (row.isEmpty()) return null
            // Each is as short as it can be, so all but the last one now take what the one before them had.
            var free = Span(reading.end, group.end)
            for (next in row) {
                val own = names[next] ?: groups.getValue(next)
                val span = if (next == row.last()) Span(free.start, own.end) else free
                if (next in names) names[next] = span
                moved[next] = span
                free = own
            }
        }

        // The digits of a name that is not known can be those of the amount: in "Card 1 250 ₽" there is no card "1".
        val later = HashMap<Placeholder, List<MoneyReading>>()
        fun unknown(placeholder: Placeholder) = names[placeholder]?.let {
            matches(placeholder, text.substring(it.start, it.end), rule.institutionId).isEmpty()
        } == true
        val doubtful = names.filter { LAST_GROUP.matchesAt(text, it.value.end) || unknown(it.key) }.values
        val certain = { index: Int ->
            (accounted(index) || names.values.any { within(it, index) }) && doubtful.none { within(it, index) }
        }
        for ((placeholder, group) in groups.takeIf { doubtful.isNotEmpty() }.orEmpty()) {
            val reading = readings[placeholder] ?: continue
            val number = readAt(placeholder, reading.number, null, certain)!!.number
            if (number == reading.number) continue
            // "*0008 250 ₽" and "1234 250 ₽" are no numbers as a whole, so those digits are the name.
            val whole = Span(minOf(group.start, number.start), maxOf(group.end, number.end))
            readings[placeholder] = readAt(placeholder, whole, null, certain)?.takeIf { it.validNumber } ?: continue
            later[placeholder] = listOf(reading)
            ambiguousEnd += placeholder
        }

        /** The text directly before [amount], which nothing parts from it: also a name that is not known and no mask. */
        fun freeBefore(amount: Span) = groups.entries.firstOrNull { (other, span) ->
            beside(span, amount) &&
                (other.isText || unknown(other) && !endsInMask(text.substring(span.start, span.end).trim()))
        }?.value

        // Free text directly before a number can end inside it, or take it for the amount.
        val trailing = ArrayList<Span>()
        for ((placeholder, group) in groups) {
            if (!placeholder.isMoney) continue
            val reading = readings[placeholder] ?: continue
            val number = reading.number
            // A sign or currency in front of the number parts it from the text.
            if (reading.start != number.start) continue
            val free = freeBefore(group) ?: continue
            fun from(start: Int, end: Int): MoneyReading? {
                checkpoint()
                return readAt(placeholder, Span(start, end), Span(free.start, start))?.takeIf { it.validNumber }
            }
            val others = (maxOf(number.start + 1, number.end - AMOUNT_TEXT) until minOf(number.end, group.end))
                // Digits that begin with a zero are only a group of a longer number.
                .filter { text[it - 1] == ' ' && text[it].isDigit() }
                .filterNot { text[it] == '0' && text.getOrNull(it + 1)?.isDigit() == true }
                .mapNotNull { from(it, group.end) }
            // "COFFEE 1234 RUB 540.50": behind the currency stands what may be the amount. Behind a number with
            // an assumed one it can only have a sign, as in "COFFEE 1234 -540.50".
            val letters = reading.rawCurrency.orEmpty().any(Char::isLetter)
            val hasCurrency = reading.end > number.end || reading.currencyId != null
            val next = if (hasCurrency) numberBehind(text, reading.end, letters) else null
            // {any} may hold it, and so may a name that is not known, and a shop or description if it has cents.
            val behind = next?.takeIf { at ->
                groups.none { (other, span) ->
                    val named = other == Placeholder.MERCHANT || other == Placeholder.DESCRIPTION
                    at >= span.start && at < span.end && other != Placeholder.ANY && !unknown(other) &&
                        !(named && CENTS.matchesAt(text, at))
                } && !literal(at)
            }
            // "Tele2 500 ₽": the digit may end the name or begin the number.
            val shared = number.start in free.start + 1 until group.start && text[number.start - 1].isLetter() &&
                reading.amount != null
            if (behind == null && others.size + (if (reading.validNumber || shared) 1 else 0) < 2) continue
            val end = text.indexOf('\n', behind ?: 0).takeIf { it >= 0 } ?: text.length
            val instead = behind?.let { from(it, end) }
            // With a currency of its own it is another amount, which is looked for like any other.
            // The currency between is that of the amount read, also where the wording ends before it.
            if (instead != null && instead.end == instead.number.end) {
                trailing += Span(number.end, reading.end)
                trailing += instead.number
            }
            later[placeholder] = later[placeholder].orEmpty() + others + listOfNotNull(instead)
            ambiguousEnd += placeholder
        }

        /** Where the words of the wording that stand behind [name] end. */
        fun wordsBehind(name: Span) =
            groups.values.map { it.start }.filter { it >= name.end }.minOrNull() ?: match.span.end

        /**
         * Whether nothing says where the text in [span] ends or begins: beside another text, before a name that is
         * not known, or behind one that may go on. A mask says it, known or not.
         */
        fun isOpen(placeholder: Placeholder, span: Span) = placeholder in pattern.endless ||
            pattern.isTemplate && names.any { (other, name) ->
                val called = text.substring(name.start, name.end).trim()
                val before = beside(span, name)
                val behind = beside(name, span)
                (before && !isMask(called) || behind && !endsInMask(called)) &&
                    (matches(other, called, rule.institutionId).isEmpty() ||
                        before && earlier(text, span, name, rule.institutionId).isNotEmpty() ||
                        behind && longer(text, name, wordsBehind(name), rule.institutionId).isNotEmpty())
            }

        /** The free text that stands directly before [name], and may have taken the start of it. */
        fun textBefore(name: Span) = groups.entries.filter { pattern.isTemplate && it.key.isText }
            .map { (free, span) -> moved[free] ?: span }.firstOrNull { beside(it, name) }

        val booked = readings[Placeholder.BOOKED]
        val required = option.onlyBookedIn
        // A currency that is gone cannot tell whether the option fits; no later one may take its place.
        if (required != null && money.exists(required) && booked?.currencyId != required) return null

        // The match without a word that only the group of its first or last amount holds, as in "CASH 10 USD".
        val matchStart = groups.entries.firstOrNull { it.key.isMoney && it.value.start == match.span.start }
            ?.let { readings[it.key]?.start } ?: match.span.start
        val used = Span(matchStart.coerceIn(match.span.start, matchEnd), matchEnd)
        var lacking = false
        for ((placeholder, group) in groups) {
            val value = placeholder.value()
            if (value == null && placeholder != Placeholder.ANY) continue
            when {
                placeholder.isMoney -> {
                    val reading = readings[placeholder]
                    value!!
                    val span = reading?.let { Span(it.start, it.end) } ?: group
                    val origin = Origin(rule.id, OriginKind.TEXT, source.fragments(span))
                    val place = place(source, used, reading?.number ?: group)
                    val raw = text.substring(span.start, span.end)
                    // A group that caught nothing, or no digit, is a failed amount and not an absent one.
                    if (reading == null) {
                        claims += Claim(value, origin, emptyList(), Reason.INVALID_NUMBER, raw.ifBlank { null }, place = place)
                        continue
                    }
                    val candidates = (listOf(reading) + later[placeholder].orEmpty())
                        .flatMap { read ->
                            listOfNotNull(read.amount, read.grouped).map { Candidate.Amount(it, read.currencyId) }
                        }
                        .distinct()
                        .ifEmpty { listOf(Candidate.Amount(null, reading.currencyId)) }
                    val fault = if (placeholder in ambiguousEnd) Reason.AMBIGUOUS_NAME_END else reading.fault?.reason()
                        ?: Reason.MALFORMED_NUMBER.takeIf { placeholder in unparted }
                    val unknown = fault == Reason.UNKNOWN_CURRENCY
                    claims += Claim(
                        value, origin, candidates, fault,
                        if (unknown) reading.rawCurrency else raw,
                        reading.numberFault, place, written = raw,
                        stated = Stated(
                            reading.number, reading.rawCurrency == null, isCut(text, reading.end),
                            source.isBroken(reading.number) || money.isSplitByEmojiMark(text, reading.number.end) ||
                                money.isSplitByEmojiMarkBefore(text, reading.number.start),
                        ),
                    )
                    reading.signType?.let {
                        claims += Claim(Value.TYPE, origin.copy(kind = OriginKind.SIGN), listOf(Candidate.OfType(it)))
                    }
                }
                placeholder.isName -> {
                    val span = names[placeholder] ?: continue
                    claims += named(rule, pattern, placeholder, source, span, wordsBehind(span), textBefore(span))
                }
                else -> {
                    val own = moved[placeholder] ?: group
                    var (start, end) = own
                    // The currency of an amount is a part of the text, without a space between it and the rest.
                    var joined = false
                    for ((other, amount) in groups) {
                        val reading = readings[other].takeIf { other.isMoney } ?: continue
                        // Directly behind an amount the text begins where the amount turns out to end. In "100 OZON.RU"
                        // that is no currency but the first part of a word.
                        if (beside(amount, group)) {
                            val behind = endOf(amount, reading)
                            val cut = reading.end > own.start && reading.number.end <= own.start &&
                                text.getOrNull(behind) != ' '
                            if (!cut || money.isMoneyWord(reading.rawCurrency.orEmpty())) start = behind
                            joined = joined || cut && start == behind
                        }
                        // Before an amount it never reaches into it.
                        if (amount.start >= group.end) {
                            val to = if (beside(group, amount)) reading.start else minOf(end, reading.start)
                            joined = joined || to < end && reading.number.start >= own.end &&
                                text.getOrNull(to - 1) != ' '
                            end = to
                        }
                    }
                    end = maxOf(start, end)
                    // "100 ₽." and "100 ₽ -" have no shop, and for "100 ₽, SHOP" and "100 ₽ - SHOP" the wording lacks
                    // the mark.
                    val named = pattern.isTemplate && placeholder != Placeholder.ANY
                    val taken = pattern.isTemplate && (named || start > own.start || end < own.end) && !worded(start, end)
                    if (named && !taken && (joined || isParted(group, start))) return null
                    lacking = lacking || taken
                    val span = trimmed(text, Span(start, end)).takeUnless { taken }
                    // With a template that reads money and does not lead to it by a word, {any} hides as
                    // much; the amount that a word before it names is not hidden. Directly before an amount it can
                    // have taken the right one, as in "Pay 540 ₽ 22.12".
                    if (span != null && placeholder == Placeholder.ANY && leadsToAmount(group)) {
                        texts += span
                    } else if (span != null && placeholder != Placeholder.ANY) {
                        texts += span
                    } else if (span != null && pattern.opening == null && pattern.placeholders.any { it.isMoney }) {
                        val from = if (pattern.anyIsNamed) money.afterLeadingAmount(text, span) else span.start
                        texts += Span(from, span.end)
                    }
                    if (placeholder == Placeholder.ANY) continue
                    val open = isOpen(placeholder, own)
                    val written = span?.let { text.substring(it.start, it.end) }
                    // Such a text can also have come out empty.
                    if (written == null && !open) continue
                    claims += Claim(
                        value!!,
                        Origin(rule.id, OriginKind.TEXT, source.fragments(span ?: own)),
                        listOfNotNull(written?.let(Candidate::Text)),
                        Reason.AMBIGUOUS_NAME_END.takeIf { open },
                        written.takeIf { open },
                    )
                }
            }
        }
        val fragments = source.fragments(match.span)
        option.type?.let {
            claims += Claim(Value.TYPE, Origin(rule.id, OriginKind.RULE, fragments), listOf(Candidate.OfType(it)))
        }
        option.settlement?.let {
            val origin = Origin(rule.id, OriginKind.RULE, fragments)
            claims += Claim(Value.SETTLEMENT, origin, listOf(Candidate.OfSettlement(it)))
        }
        val read = readings.values.filterNotNull()
        val priced = read.filter { money.priced(it.rawCurrency) }.map { it.number }
        // "Fee 5.10 ₽" has an amount in the place of {date}: one more that asks for review.
        val sum = groups[Placeholder.DATE]?.takeIf { CENTS_OR_DATE.matchesAt(text, it.start) }?.let { date ->
            money.withOwnCurrency(text, date) { word ->
                val (free, others) = groups.entries.filter { within(it.value, word.start) }.partition { it.key.isText }
                literal(word.start) || others.isNotEmpty() || isOfName(text, word, date, free.firstOrNull()?.value)
            }?.takeUnless { isSkipped(text, groups, date) }
        }
        if (sum != null) {
            // A shop with the currency of an amount is wrong, also if another wording reads that amount.
            if (texts.any { overlap(it, sum) }) claims += second(rule, source, sum) else texts += sum
        }
        val dates = groups.filterKeys { it == Placeholder.DATE && sum == null || it == Placeholder.TIME }.values.toList()
        val currencies = readings.filterKeys { freeBefore(groups.getValue(it)) == null }.values.filterNotNull()
            .map { Span(it.number.end, it.end) }
        val overlong = pattern.isTemplate && readings.any { (placeholder, reading) ->
            val end = groups.getValue(placeholder).end
            reading != null && reading.currencyFirst && reading.number.end < end &&
                text.substring(reading.number.end, end).isNotBlank()
        }
        return Hit(
            at, used, claims, read, priced, texts, names.values.toList(), names.filterKeys(::unknown).values.toList(),
            dates, currencies, trailing, listOfNotNull(moved[Placeholder.ANY] ?: groups[Placeholder.ANY]),
            lacking, overlong,
        )
    }

    private fun trimmed(text: String, span: Span): Span? {
        var start = span.start
        var end = span.end
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        return Span(start, end).takeIf { start < end }
    }

    /** Null if the match or the number is nowhere in the field, as when a regex caught nothing. */
    private fun place(source: SourceText, match: Span, number: Span): Place? {
        fun position(fragment: Fragment, at: Int) = (fragment.line ?: 0).toLong().shl(32) + at
        val whole = source.fragments(match)
        val first = source.fragments(number).firstOrNull()
        if (first == null || whole.isEmpty()) return null
        return Place(
            source.field,
            position(whole.first(), whole.first().start),
            position(whole.last(), whole.last().end),
            position(first, first.start),
        )
    }

    private fun matches(placeholder: Placeholder, name: String, institution: InstitutionId): List<Candidate> =
        if (placeholder == Placeholder.ACCOUNT || placeholder == Placeholder.TO_ACCOUNT) {
            accountsNamed(name, institution, catalog).map { Candidate.OfAccount(it.id) }
        } else {
            cardsNamed(name, institution, catalog).map { Candidate.OfCard(it.id) }
        }

    /**
     * The accounts and cards with a name or alias that is longer than [span] and also begins there. Up to
     * [until] stand words of the wording, which end the name unless a longer one holds them too.
     */
    private fun longer(text: String, span: Span, until: Int, institution: InstitutionId): List<Candidate> {
        val lineEnd = text.indexOf('\n', span.end).takeIf { it >= 0 } ?: text.length
        fun folded(end: Int) = foldedName(text.substring(span.start, end))
        val line = folded(minOf(lineEnd, span.end + NAME_TEXT))
        val shortest = maxOf(folded(span.end).length + 1, folded(until).length)
        return called(institution) { wanted ->
            wanted.length >= shortest && line.startsWith(wanted) &&
                line.getOrNull(wanted.length)?.isLetterOrDigit() != true
        }
    }

    /** The accounts and cards with a name or alias that ends with [span] and begins in the text [before] it. */
    private fun earlier(text: String, before: Span, span: Span, institution: InstitutionId): List<Candidate> {
        val line = foldedName(text.substring(maxOf(before.start, before.end - NAME_TEXT), span.end))
        val own = foldedName(text.substring(span.start, span.end))
        return called(institution) { wanted ->
            wanted.length > own.length && line.endsWith(wanted) &&
                line.getOrNull(line.length - wanted.length - 1)?.isLetterOrDigit() != true
        }
    }

    private fun called(institution: InstitutionId, fits: (folded: String) -> Boolean): List<Candidate> {
        fun anyFits(names: List<String>) = names.any { fits(foldedName(it)) }
        return catalog.accountsOf(institution).filter { anyFits(it.aliases + it.name) }
            .map { Candidate.OfAccount(it.id) }.sortedBy { it.id.value } +
            catalog.cardsOf(institution).filter { anyFits(it.aliases + it.name) }
                .map { Candidate.OfCard(it.id) }.sortedBy { it.id.value }
    }

    private fun named(
        rule: Rule,
        pattern: ReadPattern,
        placeholder: Placeholder,
        source: SourceText,
        captured: Span,
        next: Int,
        before: Span?,
    ): Claim {
        val text = source.text
        val span = trimmed(text, captured)
        // A place for a name with nothing in it names something unknown: it is no absence.
        if (span == null) {
            val origin = Origin(rule.id, OriginKind.TEXT, source.fragments(captured))
            return Claim(placeholder.value()!!, origin, emptyList(), Reason.UNKNOWN_NAME)
        }
        val name = text.substring(span.start, span.end)
        // The words of a regex are not known to end where its group does.
        val cut = !pattern.isTemplate && (
            text.getOrNull(span.start - 1)?.isLetterOrDigit() == true ||
                text.getOrNull(span.end)?.isLetterOrDigit() == true
            )
        val found = if (cut) emptyList() else matches(placeholder, name, rule.institutionId)
        // Nor are they known to begin with it.
        val front = if (pattern.isTemplate) before else Span(text.lastIndexOf('\n', span.start) + 1, span.start)
        val more = longer(text, span, if (pattern.isTemplate) next else span.end, rule.institutionId) +
            front?.let { earlier(text, it, span, rule.institutionId) - found.toSet() }.orEmpty()
        val archived = found.singleOrNull()?.let { candidate ->
            when (candidate) {
                is Candidate.OfAccount -> catalog.isArchived(catalog.accounts.getValue(candidate.id))
                is Candidate.OfCard -> catalog.isArchived(catalog.cards.getValue(candidate.id))
                else -> false
            }
        } == true
        val fault = when {
            found.isEmpty() -> Reason.UNKNOWN_NAME
            found.size > 1 || more.isNotEmpty() -> Reason.AMBIGUOUS_NAME
            archived -> Reason.ARCHIVED_NAME
            else -> null
        }
        val origin = Origin(rule.id, OriginKind.TEXT, source.fragments(span))
        return Claim(placeholder.value()!!, origin, (found + more).distinct(), fault, name)
    }
}
