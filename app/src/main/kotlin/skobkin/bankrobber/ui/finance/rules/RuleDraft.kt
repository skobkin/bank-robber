package skobkin.bankrobber.ui.finance.rules

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Default
import skobkin.bankrobber.finance.rules.NumberFormat
import skobkin.bankrobber.finance.rules.PatternFault
import skobkin.bankrobber.finance.rules.PatternProblem
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.saveErrors
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.showsNothing

/** A currency sign as it is being entered; its currency may not be chosen yet. */
@Serializable
data class DraftSign(val sign: String = "", val currencyId: CurrencyId? = null) {
    override fun toString(): String = "DraftSign"
}

/** A default whose account may not be chosen yet. */
@Serializable
data class DraftDefault(
    val role: SideRole = SideRole.PRIMARY,
    val accountId: AccountId? = null,
    val onlyIfDestination: AccountId? = null,
)

/**
 * A rule as the editor holds it, complete or not. It keeps what the chosen purpose has no use for, so that
 * switching the purpose back brings it back; [toRule] leaves that out.
 */
@Serializable
data class RuleDraft(
    val id: RuleId,
    val version: Int = 1,
    val name: String = "",
    val institutionId: InstitutionId? = null,
    val packageName: String = "",
    val enabled: Boolean = true,
    val purpose: Purpose = Purpose.OPERATION,
    val all: List<Condition> = emptyList(),
    val none: List<Condition> = emptyList(),
    val reads: List<Read> = emptyList(),
    val ignoredLines: List<String> = emptyList(),
    val values: Values = Values(),
    val defaults: List<DraftDefault> = emptyList(),
    val numbers: NumberFormat = NumberFormat.ASK,
    val signs: List<DraftSign> = emptyList(),
    val assumedCurrency: CurrencyId? = null,
    val signGivesType: Boolean = false,
    val sameAmountOnBothSides: Boolean = false,
    val editedAt: Long = 0,
) {
    override fun toString(): String = "RuleDraft(id=${id.value})"

    companion object {
        fun of(rule: Rule) = RuleDraft(
            id = rule.id,
            version = rule.version,
            name = rule.name,
            institutionId = rule.institutionId,
            packageName = rule.packageName,
            enabled = rule.enabled,
            purpose = rule.purpose,
            all = rule.all,
            none = rule.none,
            reads = rule.reads,
            ignoredLines = rule.ignoredLines,
            values = rule.values,
            defaults = rule.defaults.map { DraftDefault(it.role, it.accountId, it.onlyIfDestination) },
            numbers = rule.numbers,
            signs = rule.currencyTokens.map { (sign, currency) -> DraftSign(sign, currency) },
            assumedCurrency = rule.assumedCurrency,
            signGivesType = rule.signGivesType,
            sameAmountOnBothSides = rule.sameAmountOnBothSides,
            editedAt = rule.editedAt,
        )
    }
}

/** What keeps a draft from being saved. Indexes of places are those of the draft. */
sealed interface DraftError {
    data object NoInstitution : DraftError
    data class OfRule(val error: RuleError) : DraftError
    data class OfPattern(val fault: PatternFault) : DraftError
}

sealed interface DraftResult {
    data class Ready(val rule: Rule) : DraftResult
    data class Refused(val errors: List<DraftError>) : DraftResult
}

/** Not an error: the space counts, which is easy to miss. */
data class OuterSpace(val place: RulePlace.ConditionAt, val atStart: Boolean, val atEnd: Boolean)

fun RuleDraft.hints(): List<OuterSpace> = listOf(false to all, true to none).flatMap { (negated, conditions) ->
    conditions.flatMapIndexed { index, condition ->
        // A test for equality drops outer spaces, one for the start those at the start.
        if (!condition.test.takesTexts || condition.test == ConditionTest.EQUALS) return@flatMapIndexed emptyList()
        condition.texts.mapIndexedNotNull { at, text ->
            val start = condition.test != ConditionTest.STARTS_WITH && text.firstOrNull()?.isWhitespace() == true
            val end = text.lastOrNull()?.isWhitespace() == true
            if (start || end) OuterSpace(RulePlace.ConditionAt(negated, index, at), start, end) else null
        }
    }
}

private val ConditionTest.takesTexts: Boolean get() = this != ConditionTest.PRESENT && this != ConditionTest.ABSENT

/**
 * The rule the draft makes, as far as it makes one, with what had to be left out of it. [defaultRows] and
 * [signRows] tell which row of the draft each default and sign of the rule is.
 */
private class Assembled(
    val rule: Rule?,
    val errors: List<DraftError>,
    val defaultRows: List<Int>,
    val signRows: List<Int>,
)

private fun RuleDraft.assemble(): Assembled {
    val errors = ArrayList<DraftError>()
    fun missing(place: RulePlace, problem: RuleProblem = RuleProblem.Missing) {
        errors += DraftError.OfRule(RuleError(place, problem))
    }

    val operation = purpose == Purpose.OPERATION
    val oneSided = values.type == TransactionType.EXPENSE || values.type == TransactionType.INCOME

    val defaultRows = ArrayList<Int>()
    val keptDefaults = ArrayList<Default>()
    if (operation) {
        defaults.forEachIndexed { index, default ->
            if (oneSided && default.role == SideRole.DESTINATION) return@forEachIndexed
            if (default.accountId == null) {
                missing(RulePlace.DefaultAt(index))
            } else {
                defaultRows += index
                keptDefaults += Default(default.role, default.accountId, default.onlyIfDestination)
            }
        }
    }

    val signRows = ArrayList<Int>()
    val tokens = LinkedHashMap<String, CurrencyId>()
    if (operation) {
        signs.forEachIndexed { index, row ->
            val sign = row.sign.trim()
            when {
                row.currencyId == null -> missing(RulePlace.CurrencySignAt(index))
                // Two that are empty yet are not the same sign.
                sign in tokens ->
                    missing(RulePlace.CurrencySignAt(index), if (sign.isEmpty()) RuleProblem.Blank else RuleProblem.Repeated)
                else -> {
                    tokens[sign] = row.currencyId
                    signRows += index
                }
            }
        }
    }

    if (institutionId == null) {
        return Assembled(null, listOf(DraftError.NoInstitution) + errors, defaultRows, signRows)
    }

    // Only an addition can look there; a condition or read left without a field is reported.
    fun Set<SourceField>.fitted() = if (purpose == Purpose.ADDITION) this else this - SourceField.FOUND_MERCHANT
    fun Condition.fitted() = copy(fields = fields.fitted(), texts = texts.takeIf { test.takesTexts }.orEmpty())
    var keptValues = values.copy(description = values.description?.trim()?.ifEmpty { null })
    var keptReads = reads
    when (purpose) {
        Purpose.OPERATION -> if (oneSided) keptValues = keptValues.copy(toAccount = null, toCard = null)
        Purpose.EXCLUSION -> {
            keptValues = Values()
            keptReads = emptyList()
        }
        Purpose.ADDITION -> {
            keptValues = keptValues.copy(
                type = null, settlement = null, account = null, card = null, toAccount = null, toCard = null,
            )
            keptReads = reads.map { read ->
                read.copy(options = read.options.map { it.copy(onlyBookedIn = null, type = null, settlement = null) })
            }
        }
    }
    val rule = Rule(
        id = id,
        version = version,
        name = name.trim(),
        institutionId = institutionId,
        packageName = packageName.trim(),
        enabled = enabled,
        purpose = purpose,
        all = all.map { it.fitted() },
        none = none.map { it.fitted() },
        reads = keptReads.map { it.copy(fields = it.fields.fitted()) },
        ignoredLines = if (purpose == Purpose.EXCLUSION) emptyList() else ignoredLines,
        values = keptValues,
        defaults = keptDefaults,
        numbers = if (operation) numbers else NumberFormat.ASK,
        currencyTokens = tokens,
        assumedCurrency = assumedCurrency.takeIf { operation },
        signGivesType = operation && signGivesType,
        sameAmountOnBothSides = operation && !oneSided && sameAmountOnBothSides,
        editedAt = editedAt,
    )
    return Assembled(rule, errors, defaultRows, signRows)
}

/** What saving the draft would store, but for the time; null with unfinished rows, which saving would not take. */
internal fun RuleDraft.wouldStore(): Rule? = assemble().takeIf { it.errors.isEmpty() }?.rule

/** Compiles the patterns: not for the main thread. */
fun RuleDraft.toRule(): DraftResult {
    val assembled = assemble()
    val rule = assembled.rule ?: return DraftResult.Refused(assembled.errors)

    fun inDraft(place: RulePlace) = when (place) {
        is RulePlace.DefaultAt -> RulePlace.DefaultAt(assembled.defaultRows[place.index])
        is RulePlace.CurrencySignAt -> RulePlace.CurrencySignAt(assembled.signRows[place.index])
        else -> place
    }
    val ofRule = saveErrors(rule)
    // An empty wording is only not filled in yet: that it holds no placeholder says nothing more.
    val blank = ofRule.filter { it.problem == RuleProblem.Blank }.map { it.place }
    val ofPatterns = CompiledRules.of(listOf(rule)).faults(rule.id)?.patterns.orEmpty()
        .filterNot { it.error.problem == PatternProblem.NO_PLACEHOLDER && it.place in blank }
    val errors = assembled.errors +
        ofRule.map { DraftError.OfRule(it.copy(place = inDraft(it.place))) } +
        ofPatterns.map { DraftError.OfPattern(it) }
    return if (errors.isEmpty()) DraftResult.Ready(rule) else DraftResult.Refused(errors)
}

/**
 * What the preview evaluates: the draft without its unfinished rows. It is a test, so a name is not needed
 * for it, and a switched off draft is evaluated as if it were on. Null without an institution.
 */
fun RuleDraft.previewRule(): Rule? = assemble().rule?.let {
    val unnamed = showsNothing(it.name) || it.name.length > Limits.NAME
    it.copy(enabled = true, name = if (unnamed) "Draft" else it.name)
}

/**
 * The draft with the number format and currency signs of the operation rule of its app and institution
 * that was saved last, or with none if there is no such rule.
 */
fun RuleDraft.startedFrom(rules: List<Rule>): RuleDraft {
    val last = rules
        .filter {
            it.purpose == Purpose.OPERATION && it.id != id &&
                it.institutionId == institutionId && it.packageName == packageName
        }
        .maxByOrNull { it.editedAt }
    return copy(
        numbers = last?.numbers ?: NumberFormat.ASK,
        signs = last?.currencyTokens.orEmpty().map { (sign, currency) -> DraftSign(sign, currency) },
    )
}
