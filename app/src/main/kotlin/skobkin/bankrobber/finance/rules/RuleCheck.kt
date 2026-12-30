package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.showsNothing
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.isValidAs
import skobkin.bankrobber.model.LosslessJson

/**
 * Lengths are in UTF-16 units. Names, descriptions and labels have the limits they have elsewhere. A
 * stored rule has to pass [structureErrors] to be readable, so without a migration its rules and these
 * limits may only be loosened.
 */
object RuleLimits {
    /** Of [Rule.all] and [Rule.none] together. */
    const val CONDITIONS = 20
    const val READS = 10
    const val OPTIONS = 10

    /** Each of: texts of a condition, skipped lines, currency signs, defaults. */
    const val ENTRIES = 20
    const val TEXT = 200

    /** Of one app at one institution, switched off ones included. More are refused on saving and an error when evaluating. */
    const val RULES_PER_SOURCE = 100
    const val PATTERN = SafePattern.MAX_LENGTH

    /** The whole rule as stored, checked on saving only: a later field makes every stored rule larger. */
    const val BYTES = 32 * 1024
}

enum class ValuePart {
    TYPE, SETTLEMENT, ACCOUNT, CARD, TO_ACCOUNT, TO_CARD, DESCRIPTION, PAYEE, CATEGORY, BUDGET_TAG
}

/** A place in a rule, for the editor to show a problem at. Indexes count from zero. */
sealed interface RulePlace {
    data object Whole : RulePlace
    data object Name : RulePlace
    data object PackageName : RulePlace
    data object Conditions : RulePlace

    /** A condition of [Rule.all], or of [Rule.none] if [negated]; [text] is one of its texts. */
    data class ConditionAt(val negated: Boolean, val index: Int, val text: Int? = null) : RulePlace
    data object Reads : RulePlace
    data class ReadAt(val read: Int, val option: Int? = null) : RulePlace
    data object IgnoredLines : RulePlace
    data class IgnoredLineAt(val index: Int) : RulePlace
    data class Value(val part: ValuePart) : RulePlace
    data object Labels : RulePlace
    data class LabelAt(val index: Int) : RulePlace
    data object Defaults : RulePlace
    data class DefaultAt(val index: Int) : RulePlace
    data object Numbers : RulePlace
    data object CurrencySigns : RulePlace

    /** In the order of [Rule.currencyTokens]. */
    data class CurrencySignAt(val index: Int) : RulePlace
    data object AssumedCurrency : RulePlace
    data object SignGivesType : RulePlace
    data object SameAmountOnBothSides : RulePlace
}

sealed interface RuleProblem {
    data class TooMany(val limit: Int) : RuleProblem
    data class TooLong(val limit: Int) : RuleProblem

    /** More than [RuleLimits.BYTES] as stored. */
    data object TooLarge : RuleProblem

    /** Nothing where something is needed: conditions, fields, texts or options. */
    data object Missing : RuleProblem
    data object Blank : RuleProblem
    data object Untrimmed : RuleProblem
    data object Repeated : RuleProblem

    /** Texts beside a test for presence, which would look as if they narrowed it. */
    data object TextsNotUsed : RuleProblem
    data object InvalidPackage : RuleProblem
    data object InvalidReference : RuleProblem

    /** Only an operation has it, or, for an exclusion, only a rule that reads something. */
    data object NotForPurpose : RuleProblem
    data object FoundMerchantOutsideAddition : RuleProblem
    data object DestinationConditionNotPrimary : RuleProblem
    data object OnlyForTransfer : RuleProblem
}

data class RuleError(val place: RulePlace, val problem: RuleProblem)

/**
 * Everything that keeps [rule] from being saved: [structureErrors], currency signs that are the same when
 * read, and the size it has as stored.
 */
fun saveErrors(rule: Rule): List<RuleError> {
    val signs = HashSet<String>()
    val repeated = rule.currencyTokens.keys.mapIndexedNotNull { index, sign ->
        RuleError(RulePlace.CurrencySignAt(index), RuleProblem.Repeated).takeUnless { signs.add(signAsRead(sign)) }
    }
    // The time of saving comes later: counted at its longest, so that saving cannot outgrow the limit.
    val stored = LosslessJson.encode(Rule.serializer(), rule.copy(editedAt = Long.MAX_VALUE))
    val tooLarge = stored.toByteArray(Charsets.UTF_8).size > RuleLimits.BYTES
    val whole = listOfNotNull(RuleError(RulePlace.Whole, RuleProblem.TooLarge).takeIf { tooLarge })
    return (structureErrors(rule) + repeated + whole).distinct()
}

/** [sign] without what cannot be seen in it: two that look the same are one. */
internal fun signAsRead(sign: String): String = normalizedText(sign).trim()

/**
 * Everything that is wrong with the structure of [rule] by itself, which reading a stored rule checks
 * too. Neither the catalog is consulted nor a pattern compiled. Like [RuleLimits], it may only be
 * loosened without a migration.
 */
fun structureErrors(rule: Rule): List<RuleError> = buildList {
    fun report(place: RulePlace, problem: RuleProblem) {
        add(RuleError(place, problem))
    }

    fun count(place: RulePlace, size: Int, limit: Int) {
        if (size > limit) report(place, RuleProblem.TooMany(limit))
    }

    fun text(place: RulePlace, text: String, limit: Int, trimmed: Boolean = false) {
        if (showsNothing(text)) {
            report(place, RuleProblem.Blank)
        } else if (trimmed && text != text.trim()) {
            report(place, RuleProblem.Untrimmed)
        }
        if (text.length > limit) report(place, RuleProblem.TooLong(limit))
    }

    fun fields(place: RulePlace, fields: Set<SourceField>) {
        if (fields.isEmpty()) report(place, RuleProblem.Missing)
        if (SourceField.FOUND_MERCHANT in fields && rule.purpose != Purpose.ADDITION) {
            report(place, RuleProblem.FoundMerchantOutsideAddition)
        }
    }

    text(RulePlace.Name, rule.name, Limits.NAME, trimmed = true)
    if (rule.packageName.length !in 1..Limits.PACKAGE || rule.packageName.any { it.isWhitespace() }) {
        report(RulePlace.PackageName, RuleProblem.InvalidPackage)
    }

    count(RulePlace.Conditions, rule.all.size + rule.none.size, RuleLimits.CONDITIONS)
    // With nothing that must hold, a rule would fit nearly every notification.
    if (rule.all.isEmpty()) report(RulePlace.Conditions, RuleProblem.Missing)
    for ((negated, conditions) in listOf(false to rule.all, true to rule.none)) {
        conditions.forEachIndexed { index, condition ->
            val place = RulePlace.ConditionAt(negated, index)
            fields(place, condition.fields)
            if (condition.test == ConditionTest.PRESENT || condition.test == ConditionTest.ABSENT) {
                if (condition.texts.isNotEmpty()) report(place, RuleProblem.TextsNotUsed)
                return@forEachIndexed
            }
            if (condition.texts.isEmpty()) report(place, RuleProblem.Missing)
            count(place, condition.texts.size, RuleLimits.ENTRIES)
            val limit = if (condition.test == ConditionTest.PATTERN) RuleLimits.PATTERN else RuleLimits.TEXT
            condition.texts.forEachIndexed { at, it -> text(place.copy(text = at), it, limit) }
        }
    }

    count(RulePlace.Reads, rule.reads.size, RuleLimits.READS)
    rule.reads.forEachIndexed { index, read ->
        val place = RulePlace.ReadAt(index)
        fields(place, read.fields)
        if (read.options.isEmpty()) report(place, RuleProblem.Missing)
        count(place, read.options.size, RuleLimits.OPTIONS)
        read.options.forEachIndexed { at, option ->
            val pattern = option.pattern.template ?: option.pattern.regex.orEmpty()
            text(place.copy(option = at), pattern, RuleLimits.PATTERN)
        }
    }

    count(RulePlace.IgnoredLines, rule.ignoredLines.size, RuleLimits.ENTRIES)
    rule.ignoredLines.forEachIndexed { index, line -> text(RulePlace.IgnoredLineAt(index), line, RuleLimits.TEXT) }

    count(RulePlace.CurrencySigns, rule.currencyTokens.size, RuleLimits.ENTRIES)
    val signs = HashSet<String>()
    rule.currencyTokens.keys.forEachIndexed { index, sign ->
        val place = RulePlace.CurrencySignAt(index)
        text(place, sign, RuleLimits.TEXT, trimmed = true)
        if (!signs.add(sign.trim())) report(place, RuleProblem.Repeated)
    }

    val values = rule.values
    values.description?.let {
        text(RulePlace.Value(ValuePart.DESCRIPTION), it, TransactionLimits.DESCRIPTION, trimmed = true)
    }
    for ((part, ref, kind) in listOf(
        Triple(ValuePart.PAYEE, values.payee, LookupKind.PAYEE),
        Triple(ValuePart.CATEGORY, values.category, LookupKind.CATEGORY),
        Triple(ValuePart.BUDGET_TAG, values.budgetTag, LookupKind.BUDGET_TAG),
    )) {
        if (ref != null && !ref.isValidAs(kind)) report(RulePlace.Value(part), RuleProblem.InvalidReference)
    }
    count(RulePlace.Labels, values.labels.size, TransactionLimits.LABELS)
    values.labels.forEachIndexed { index, label ->
        val place = RulePlace.LabelAt(index)
        if (!label.isValidAs(LookupKind.LABEL)) report(place, RuleProblem.InvalidReference)
        if (values.labels.take(index).any(label::isSameItem)) report(place, RuleProblem.Repeated)
    }

    count(RulePlace.Defaults, rule.defaults.size, RuleLimits.ENTRIES)

    if (rule.purpose == Purpose.OPERATION) {
        rule.defaults.forEachIndexed { index, default ->
            if (default.onlyIfDestination != null && default.role != SideRole.PRIMARY) {
                report(RulePlace.DefaultAt(index), RuleProblem.DestinationConditionNotPrimary)
            }
        }
        if (values.type == TransactionType.EXPENSE || values.type == TransactionType.INCOME) {
            for (place in transferParts(rule)) report(place, RuleProblem.OnlyForTransfer)
        }
    } else {
        for (place in partsBeyondPurpose(rule)) report(place, RuleProblem.NotForPurpose)
    }
}

private fun transferParts(rule: Rule): List<RulePlace> = buildList {
    if (rule.values.toAccount != null) add(RulePlace.Value(ValuePart.TO_ACCOUNT))
    if (rule.values.toCard != null) add(RulePlace.Value(ValuePart.TO_CARD))
    if (rule.sameAmountOnBothSides) add(RulePlace.SameAmountOnBothSides)
    rule.defaults.forEachIndexed { index, default ->
        if (default.role == SideRole.DESTINATION) add(RulePlace.DefaultAt(index))
    }
}

/** What [rule] carries although its purpose, an exclusion or an addition, has no use for it. */
private fun partsBeyondPurpose(rule: Rule): List<RulePlace> = buildList {
    val values = rule.values
    fun value(part: ValuePart, set: Any?) {
        if (set != null) add(RulePlace.Value(part))
    }
    value(ValuePart.TYPE, values.type)
    value(ValuePart.SETTLEMENT, values.settlement)
    value(ValuePart.ACCOUNT, values.account)
    value(ValuePart.CARD, values.card)
    value(ValuePart.TO_ACCOUNT, values.toAccount)
    value(ValuePart.TO_CARD, values.toCard)
    rule.defaults.indices.forEach { add(RulePlace.DefaultAt(it)) }
    if (rule.numbers != NumberFormat.ASK) add(RulePlace.Numbers)
    if (rule.currencyTokens.isNotEmpty()) add(RulePlace.CurrencySigns)
    if (rule.assumedCurrency != null) add(RulePlace.AssumedCurrency)
    if (rule.signGivesType) add(RulePlace.SignGivesType)
    if (rule.sameAmountOnBothSides) add(RulePlace.SameAmountOnBothSides)

    if (rule.purpose == Purpose.EXCLUSION) {
        if (rule.reads.isNotEmpty()) add(RulePlace.Reads)
        if (rule.ignoredLines.isNotEmpty()) add(RulePlace.IgnoredLines)
        value(ValuePart.DESCRIPTION, values.description)
        value(ValuePart.PAYEE, values.payee)
        value(ValuePart.CATEGORY, values.category)
        value(ValuePart.BUDGET_TAG, values.budgetTag)
        if (values.labels.isNotEmpty()) add(RulePlace.Labels)
    } else {
        rule.reads.forEachIndexed { index, read ->
            read.options.forEachIndexed { at, option ->
                if (option.onlyBookedIn != null || option.type != null || option.settlement != null) {
                    add(RulePlace.ReadAt(index, at))
                }
            }
        }
    }
}
