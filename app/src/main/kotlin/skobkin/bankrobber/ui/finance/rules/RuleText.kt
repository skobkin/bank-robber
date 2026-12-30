package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.StringRes
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.rules.Candidate
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Origin
import skobkin.bankrobber.finance.rules.OriginKind
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.PatternError
import skobkin.bankrobber.finance.rules.PatternProblem
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.finance.rules.UnusedReason
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.ValuePart
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.transactions.gaps
import skobkin.bankrobber.ui.finance.transactions.issueText
import skobkin.bankrobber.ui.finance.transactions.settlementText
import skobkin.bankrobber.ui.finance.transactions.typeText
import java.math.BigDecimal

// What the editor says about a rule and its results, apart from how it looks.

/** A text of the app with what goes into it; an argument may be another one. */
data class Words(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    constructor(id: Int, arg: Any) : this(id, listOf(arg))

    override fun toString(): String = "Words"
}

/** Something of a result, still to be put into words. */
sealed interface Shown {
    data class Of(val words: Words) : Shown
    data class Plain(val text: String) : Shown {
        override fun toString(): String = "Plain"
    }

    data class Money(val money: PartialMoney) : Shown

    /** An amount as one of the things it could be: without grouping, which would look like a decimal point. */
    data class Reading(val amount: BigDecimal?, val currencyId: CurrencyId?) : Shown {
        override fun toString(): String = "Reading"
    }

    data class Account(val id: AccountId) : Shown
    data class Card(val id: CardId) : Shown
    data class Item(val ref: LookupRef) : Shown
}

data class ReportValue(val label: Words, val shown: List<Shown>, val origins: List<Words>) {
    override fun toString(): String = "ReportValue"
}

/** Something that is open: [found] are the things it could be, [raw] the parts of the text that were not usable. */
data class ReportPoint(
    val value: Words?,
    val text: Words,
    val found: List<Shown>,
    val raw: List<String>,
    val rules: List<Words>,
    val hint: Words?,
    /** [found] are what it could be; otherwise they were left out. */
    val alternatives: Boolean,
    val reason: Reason,
    /** The rules that the open point is about, the edited one included. */
    val about: List<RuleId>,
) {
    override fun toString(): String = "ReportPoint"
}

data class ReportUnused(val rule: Words, val reason: Words)

/** One evaluation in words. [missing] are the short names of what a transaction still lacks, [unfit] what does not fit. */
data class Report(
    val headline: Words,
    val detail: Words? = null,
    val values: List<ReportValue> = emptyList(),
    val points: List<ReportPoint> = emptyList(),
    val missing: List<Int> = emptyList(),
    val unfit: List<Int> = emptyList(),
    val excluding: List<Words> = emptyList(),
    val unused: List<ReportUnused> = emptyList(),
) {
    override fun toString(): String = "Report"
}

@StringRes
internal fun reasonText(reason: Reason, value: Value? = null): Int = when (reason) {
    Reason.CONFLICT -> R.string.rules_reason_conflict
    Reason.SEVERAL_OPERATIONS -> R.string.rules_reason_several_operations
    Reason.ADDITIONAL_AMOUNT -> R.string.rules_reason_additional_amount
    Reason.MONEY_FROM_SEVERAL_RULES -> R.string.rules_reason_money_from_several_rules
    Reason.TWO_INSTITUTIONS -> R.string.rules_reason_two_institutions
    Reason.EXCLUDED_BY_OTHER_INSTITUTION -> R.string.rules_reason_excluded_by_other_institution
    Reason.INVALID_NUMBER -> R.string.rules_reason_invalid_number
    Reason.PARTIAL_NUMBER -> R.string.rules_reason_partial_number
    Reason.MALFORMED_NUMBER -> R.string.rules_reason_malformed_number
    Reason.TRUNCATED_NUMBER -> R.string.rules_reason_truncated_number
    Reason.AMBIGUOUS_NUMBER -> R.string.rules_reason_ambiguous_number
    Reason.SIGN -> R.string.rules_reason_sign
    Reason.TWO_CURRENCIES -> R.string.rules_reason_two_currencies
    Reason.UNKNOWN_CURRENCY -> R.string.rules_reason_unknown_currency
    // No currency is assumed for the other amount.
    Reason.NO_CURRENCY ->
        if (value == Value.ORIGINAL) R.string.rules_reason_no_currency_original else R.string.rules_reason_no_currency
    Reason.AMBIGUOUS_NAME_END -> R.string.rules_reason_ambiguous_name_end
    Reason.UNKNOWN_NAME -> R.string.rules_reason_unknown_name
    Reason.AMBIGUOUS_NAME -> R.string.rules_reason_ambiguous_name
    Reason.ARCHIVED_NAME -> R.string.rules_reason_archived_name
    Reason.BROKEN_REFERENCE -> R.string.rules_reason_broken_reference
    Reason.NOT_ONE_ACCOUNT_FOR_CARD -> R.string.rules_reason_not_one_account_for_card
    Reason.CONFLICTING_DEFAULTS -> R.string.rules_reason_conflicting_defaults
    Reason.DEFAULT_IN_OTHER_CURRENCY -> R.string.rules_reason_default_in_other_currency
    Reason.SAME_ACCOUNT -> R.string.rules_reason_same_account
    Reason.ACCOUNT_IN_OTHER_CURRENCY -> R.string.rules_reason_account_in_other_currency
    Reason.CARD_NOT_LINKED -> R.string.rules_reason_card_not_linked
    Reason.NOT_A_TRANSFER -> R.string.rules_reason_not_a_transfer
    Reason.CLASSIFIED_TRANSFER -> R.string.rules_reason_classified_transfer
    Reason.CATEGORY_DIRECTION -> R.string.rules_reason_category_direction
    Reason.UNVERIFIABLE_CLASSIFICATION -> R.string.rules_reason_unverifiable_classification
    Reason.ARCHIVED_CLASSIFICATION -> R.string.rules_reason_archived_classification
    Reason.MISSING_CLASSIFICATION -> R.string.rules_reason_missing_classification
    Reason.TEXT_TOO_LONG -> R.string.rules_reason_text_too_long
    Reason.ISSUE -> R.string.rules_reason_issue
}

@StringRes
internal fun unusedText(reason: UnusedReason): Int = when (reason) {
    UnusedReason.DISABLED -> R.string.rules_unused_disabled
    UnusedReason.INSTITUTION_MISSING -> R.string.rules_unused_institution_missing
    UnusedReason.INSTITUTION_ARCHIVED -> R.string.rules_unused_institution_archived
    UnusedReason.NOT_LINKED -> R.string.rules_unused_not_linked
    UnusedReason.INVALID -> R.string.rules_unused_invalid
    UnusedReason.CONDITIONS_NOT_MET -> R.string.rules_unused_conditions
    UnusedReason.NO_OPERATION -> R.string.rules_unused_no_operation
    UnusedReason.EXCLUDED -> R.string.rules_unused_excluded
}

/** [value] says which side a copied amount came from. */
@StringRes
internal fun originText(kind: OriginKind, value: Value): Int = when (kind) {
    OriginKind.TEXT -> R.string.rules_origin_text
    OriginKind.RULE -> R.string.rules_origin_rule
    OriginKind.SIGN -> R.string.rules_origin_sign
    OriginKind.DEFAULT -> R.string.rules_origin_default
    OriginKind.COPIED ->
        if (value == Value.RECEIVED) R.string.rules_origin_copied_sent else R.string.rules_origin_copied_received
    OriginKind.CARD -> R.string.rules_origin_card
}

@StringRes
internal fun errorReasonText(reason: ErrorReason): Int = when (reason) {
    ErrorReason.INCOMPLETE_CATALOG -> R.string.rules_error_incomplete_catalog
    ErrorReason.UNREADABLE_RULE -> R.string.rules_error_unreadable_rule
    ErrorReason.INVALID_RULE -> R.string.rules_error_invalid_rule
    ErrorReason.TOO_MANY_RULES -> R.string.rules_error_too_many_rules
    ErrorReason.TEXT_TOO_LONG -> R.string.rules_error_text_too_long
    ErrorReason.TOO_MANY_MATCHES -> R.string.rules_error_too_many_matches
    ErrorReason.TOO_MUCH_WORK -> R.string.rules_error_too_much_work
    ErrorReason.REFUSED -> R.string.rules_error_refused
}

@StringRes
internal fun skipText(reason: SkipReason): Int = when (reason) {
    SkipReason.REMOVAL -> R.string.rules_skip_removal
    SkipReason.GROUP_SUMMARY -> R.string.rules_skip_group_summary
}

@StringRes
internal fun patternText(problem: PatternProblem): Int = when (problem) {
    PatternProblem.UNKNOWN_PLACEHOLDER -> R.string.rules_pattern_unknown_placeholder
    PatternProblem.UNCLOSED_BRACE -> R.string.rules_pattern_unclosed_brace
    PatternProblem.STRAY_BRACE -> R.string.rules_pattern_stray_brace
    PatternProblem.REPEATED_PLACEHOLDER -> R.string.rules_pattern_repeated_placeholder
    PatternProblem.NO_PLACEHOLDER -> R.string.rules_pattern_no_placeholder
    PatternProblem.PLACEHOLDER_NOT_FOR_PURPOSE -> R.string.rules_pattern_not_for_purpose
    PatternProblem.INVALID -> R.string.rules_pattern_invalid
    PatternProblem.TOO_LONG -> R.string.rules_pattern_too_long
    PatternProblem.TOO_LARGE -> R.string.rules_pattern_too_large
}

/** What is said at [place] for [problem]. */
internal fun problemWords(place: RulePlace, problem: RuleProblem): Words = when (problem) {
    // Of the whole rule, only the number of rules of its app can be too high.
    is RuleProblem.TooMany -> if (place == RulePlace.Whole) {
        Words(R.string.rules_failed_limit)
    } else {
        Words(R.string.rules_problem_too_many, problem.limit)
    }
    is RuleProblem.TooLong -> Words(R.string.rules_problem_too_long, problem.limit)
    RuleProblem.TooLarge -> Words(R.string.rules_problem_too_large)
    RuleProblem.Missing -> when {
        place == RulePlace.Conditions -> Words(R.string.rules_problem_no_condition)
        place is RulePlace.ConditionAt || place is RulePlace.ReadAt -> Words(R.string.rules_problem_incomplete)
        else -> Words(R.string.rules_problem_missing)
    }
    RuleProblem.Blank -> Words(R.string.rules_problem_blank)
    RuleProblem.Untrimmed -> Words(R.string.rules_problem_untrimmed)
    RuleProblem.Repeated -> Words(R.string.rules_problem_repeated)
    RuleProblem.TextsNotUsed -> Words(R.string.rules_problem_texts_not_used)
    RuleProblem.InvalidPackage -> Words(R.string.rules_problem_package)
    RuleProblem.InvalidReference -> Words(R.string.rules_problem_reference)
    RuleProblem.NotForPurpose -> Words(R.string.rules_problem_not_for_purpose)
    RuleProblem.FoundMerchantOutsideAddition -> Words(R.string.rules_problem_found_merchant)
    RuleProblem.DestinationConditionNotPrimary -> Words(R.string.rules_problem_destination_condition)
    RuleProblem.OnlyForTransfer -> Words(R.string.rules_problem_only_transfer)
}

internal fun patternWords(error: PatternError): Words {
    val text = Words(patternText(error.problem))
    val position = error.position ?: return text
    return Words(R.string.rules_pattern_at, listOf(text, position + 1))
}

/** The text that shows what a placeholder looks like fits the rule and the wording at fault. */
private fun noPlaceholderWords(fault: DraftError.OfPattern, draft: RuleDraft): Words {
    val place = fault.fault.place as? RulePlace.ReadAt
    val regex = place?.option?.let { draft.reads.getOrNull(place.read)?.options?.getOrNull(it) }?.pattern?.regex != null
    val addition = draft.purpose == Purpose.ADDITION
    return Words(
        when {
            regex && addition -> R.string.rules_pattern_no_group_addition
            regex -> R.string.rules_pattern_no_group
            addition -> R.string.rules_pattern_no_placeholder_addition
            else -> R.string.rules_pattern_no_placeholder
        },
    )
}

internal fun errorWords(error: DraftError, draft: RuleDraft? = null): Words = when (error) {
    DraftError.NoInstitution -> Words(R.string.rules_problem_institution)
    is DraftError.OfRule -> problemWords(error.error.place, error.error.problem)
    is DraftError.OfPattern ->
        if (draft != null && error.fault.error.problem == PatternProblem.NO_PLACEHOLDER) {
            noPlaceholderWords(error, draft)
        } else {
            patternWords(error.fault.error)
        }
}

internal fun DraftError.place(): RulePlace? = when (this) {
    DraftError.NoInstitution -> null
    is DraftError.OfRule -> error.place
    is DraftError.OfPattern -> fault.place
}

/** The parts of the editor, in the order they are shown. */
enum class Section { SOURCE, NAME, CONDITIONS, OPERATION, DETAILS, READS, IGNORED, DEFAULTS, SIGNS, NUMBERS }

/** Name stands for name, on or off and purpose. */
internal fun sectionsOf(purpose: Purpose): List<Section> = when (purpose) {
    Purpose.OPERATION -> Section.entries
    Purpose.EXCLUSION -> listOf(Section.SOURCE, Section.NAME, Section.CONDITIONS)
    Purpose.ADDITION -> listOf(
        Section.SOURCE, Section.NAME, Section.CONDITIONS, Section.DETAILS, Section.READS, Section.IGNORED,
    )
}

/** Where [error] is shown. */
internal fun sectionOf(error: DraftError): Section {
    val place = error.place() ?: return Section.SOURCE
    return when (place) {
        RulePlace.PackageName -> Section.SOURCE
        RulePlace.Whole, RulePlace.Name -> Section.NAME
        RulePlace.Conditions, is RulePlace.ConditionAt -> Section.CONDITIONS
        RulePlace.Reads, is RulePlace.ReadAt -> Section.READS
        RulePlace.IgnoredLines, is RulePlace.IgnoredLineAt -> Section.IGNORED
        is RulePlace.Value -> when (place.part) {
            ValuePart.TYPE, ValuePart.ACCOUNT, ValuePart.TO_ACCOUNT -> Section.OPERATION
            else -> Section.DETAILS
        }
        RulePlace.Labels, is RulePlace.LabelAt -> Section.DETAILS
        RulePlace.SameAmountOnBothSides -> Section.OPERATION
        RulePlace.Defaults, is RulePlace.DefaultAt -> Section.DEFAULTS
        RulePlace.CurrencySigns, is RulePlace.CurrencySignAt -> Section.SIGNS
        RulePlace.Numbers, RulePlace.AssumedCurrency, RulePlace.SignGivesType -> Section.NUMBERS
    }
}

/** What is only not filled in yet is marked once a save was [tried]; the rest as it is typed. */
internal fun shownErrors(errors: List<DraftError>, tried: Boolean): List<DraftError> {
    if (tried) return errors
    return errors.filterNot { error ->
        when (error) {
            DraftError.NoInstitution -> true
            is DraftError.OfRule -> when (error.error.problem) {
                RuleProblem.Blank, RuleProblem.InvalidPackage -> true
                // A condition or pattern is added with a place to look in, so one without has lost it.
                RuleProblem.Missing -> error.error.place !is RulePlace.ConditionAt && error.error.place !is RulePlace.ReadAt
                else -> false
            }
            is DraftError.OfPattern -> false
        }
    }
}

/** Short word for the line that is always in view. */
@StringRes
internal fun statusText(outcome: Outcome): Int = when (outcome) {
    Outcome.COMPLETE -> R.string.rules_status_complete
    Outcome.REVIEW -> R.string.rules_status_review
    Outcome.EXCLUDED -> R.string.rules_status_excluded
    Outcome.UNMATCHED -> R.string.rules_status_unmatched
    Outcome.SKIPPED -> R.string.rules_status_skipped
    Outcome.ERROR -> R.string.rules_status_error
}

/** For these, what was found are things the value could be; for the others it was left out. */
private val ALTERNATIVES = setOf(
    Reason.CONFLICT,
    Reason.AMBIGUOUS_NUMBER,
    Reason.AMBIGUOUS_NAME,
    Reason.AMBIGUOUS_NAME_END,
    Reason.CONFLICTING_DEFAULTS,
    Reason.NOT_ONE_ACCOUNT_FOR_CARD,
)

private val NUMBER_REASONS = setOf(Reason.INVALID_NUMBER, Reason.PARTIAL_NUMBER, Reason.MALFORMED_NUMBER)

/** `12,500.00` and the like, which is read only with a chosen number format. */
private val GROUPED = Regex("[0-9][.,][0-9]{3}")

/**
 * [evaluation] in words. [draft] is the rule being edited, [alone] whether it was evaluated by itself, and
 * [names] those of the other rules.
 */
internal fun report(
    evaluation: Evaluation,
    draft: RuleId,
    alone: Boolean,
    names: Map<RuleId, String>,
    unfinished: Boolean = false,
): Report {
    fun rule(id: RuleId) =
        if (id == draft) Words(R.string.rules_this_rule) else Words(R.string.rules_named, names[id].orEmpty())

    val ownMistakes = evaluation.error == ErrorReason.INVALID_RULE && evaluation.unused.any { it.rule == draft }
    val addsOnly = alone && evaluation.unused.any { it.reason == UnusedReason.NO_OPERATION }
    val headline = when (evaluation.outcome) {
        Outcome.COMPLETE -> Words(R.string.rules_outcome_complete)
        Outcome.REVIEW -> Words(R.string.rules_outcome_review)
        Outcome.EXCLUDED ->
            Words(if (alone) R.string.rules_outcome_excludes else R.string.rules_outcome_excluded)
        Outcome.UNMATCHED -> Words(
            when {
                addsOnly -> R.string.rules_outcome_addition_alone
                alone -> R.string.rules_outcome_unmatched_alone
                else -> R.string.rules_outcome_unmatched
            },
        )
        Outcome.SKIPPED -> Words(skipText(evaluation.skipped!!))
        Outcome.ERROR ->
            Words(
                when {
                    !ownMistakes -> R.string.rules_outcome_error
                    unfinished -> R.string.rules_outcome_unfinished
                    else -> R.string.rules_outcome_own_mistakes
                },
            )
    }
    val transaction = evaluation.proposal
    val transfer = transaction?.type == TransactionType.TRANSFER
    val values = if (transaction == null) {
        emptyList()
    } else {
        Value.entries.mapNotNull { value ->
            val origins = evaluation.origins[value] ?: return@mapNotNull null
            val said = origins.map { originWords(it, value, draft, ::rule) }.distinct()
            ReportValue(Words(valueText(value, transfer)), transaction.shown(value), said)
        }
    }
    val points = evaluation.openPoints.filter { it.reason != Reason.ISSUE }.map { point ->
        ReportPoint(
            point.value?.let { Words(valueText(it, transfer)) },
            Words(reasonText(point.reason, point.value)),
            point.candidates.flatMap(::shown),
            point.raw,
            point.rules.filter { it != draft || point.rules.size > 1 }.map(::rule),
            hint(point),
            point.reason in ALTERNATIVES,
            point.reason,
            point.rules,
        )
    }.groupBy { it.value to it.text }.values.map { same ->
        same.first().copy(
            found = same.flatMap { it.found }.distinct(),
            raw = same.flatMap { it.raw }.distinct(),
            rules = same.flatMap { it.rules }.distinct(),
            hint = same.firstNotNullOfOrNull { it.hint },
            about = same.flatMap { it.about }.distinct(),
        )
    }
    val open = evaluation.openPoints.mapNotNull { it.value }.toSet()
    val issues = evaluation.openPoints.mapNotNull { it.issue }
        // Not once more what a point above says already.
        .filterNot { issue -> issue.values().any { it in open } }
    val gaps = gaps(issues, readOnly = false)
    fun named(issues: List<Issue>) = issues.map { issueText(it, transfer) }.distinct()
    return Report(
        headline,
        evaluation.error?.takeUnless { ownMistakes }?.let { Words(errorReasonText(it)) },
        values,
        points,
        named(gaps.missing),
        named(gaps.other),
        evaluation.excluding.map(::rule),
        // Its own mistakes are said by the headline.
        evaluation.unused.filterNot { ownMistakes && it.rule == draft }
            .map { ReportUnused(rule(it.rule), Words(unusedText(it.reason))) },
    )
}

private fun originWords(origin: Origin, value: Value, draft: RuleId, rule: (RuleId) -> Words): Words {
    var words = Words(originText(origin.kind, value))
    val another = origin.rule != draft
    // "Fixed by this rule" of another one would send the user to the wrong rule.
    if (origin.kind == OriginKind.RULE && another) words = Words(R.string.rules_origin_rule_by, rule(origin.rule))
    if (origin.lastKnownList) words = Words(R.string.rules_origin_last_list, words)
    if (!another || origin.kind == OriginKind.RULE) return words
    return Words(R.string.rules_origin_by, listOf(words, rule(origin.rule)))
}

private fun hint(point: OpenPoint): Words? {
    val grouped = point.reason == Reason.AMBIGUOUS_NUMBER ||
        point.reason in NUMBER_REASONS && point.raw.any { GROUPED.containsMatchIn(it) }
    return if (grouped) Words(R.string.rules_hint_number_format) else null
}

/** The values that a missing or wrong [this] is about. */
private fun Issue.values(): List<Value> = when (this) {
    Issue.MissingType -> listOf(Value.TYPE)
    is Issue.MissingAccount -> listOf(if (role == SideRole.PRIMARY) Value.ACCOUNT else Value.TO_ACCOUNT)
    is Issue.MissingAmount -> listOf(if (role == SideRole.PRIMARY) Value.BOOKED else Value.RECEIVED)
    is Issue.MissingCurrency -> listOf(if (role == SideRole.PRIMARY) Value.BOOKED else Value.RECEIVED)
    else -> emptyList()
}

@StringRes
internal fun valueText(value: Value, transfer: Boolean): Int = when (value) {
    Value.TYPE -> R.string.rules_value_type
    Value.SETTLEMENT -> R.string.rules_value_settlement
    Value.BOOKED -> if (transfer) R.string.rules_value_amount_sent else R.string.rules_value_amount
    Value.RECEIVED -> R.string.rules_value_amount_received
    Value.ORIGINAL -> R.string.rules_value_original
    Value.ACCOUNT -> if (transfer) R.string.rules_value_from_account else R.string.rules_value_account
    Value.CARD -> if (transfer) R.string.rules_value_from_card else R.string.rules_value_card
    Value.TO_ACCOUNT -> R.string.rules_value_to_account
    Value.TO_CARD -> R.string.rules_value_to_card
    Value.MERCHANT -> R.string.rules_value_merchant
    Value.DESCRIPTION -> R.string.rules_value_description
    Value.PAYEE -> R.string.rules_value_payee
    Value.CATEGORY -> R.string.rules_value_category
    Value.BUDGET_TAG -> R.string.rules_value_budget_tag
    Value.LABELS -> R.string.rules_value_labels
}

private fun Transaction.shown(value: Value): List<Shown> {
    fun text(text: String?) = listOfNotNull(text?.let { Shown.Plain(it) })
    fun item(ref: LookupRef?) = listOfNotNull(ref?.let { Shown.Item(it) })
    fun account(id: AccountId?) = listOfNotNull(id?.let { Shown.Account(it) })
    fun card(id: CardId?) = listOfNotNull(id?.let { Shown.Card(it) })
    return when (value) {
        Value.TYPE -> listOf(Shown.Of(Words(typeText(type))))
        Value.SETTLEMENT -> listOf(Shown.Of(Words(settlementText(settlement))))
        Value.BOOKED -> listOf(Shown.Money(primary.money))
        Value.RECEIVED -> listOf(Shown.Money(destination.money))
        Value.ORIGINAL -> listOf(Shown.Money(original))
        Value.ACCOUNT -> account(primary.accountId)
        Value.CARD -> card(primary.cardId)
        Value.TO_ACCOUNT -> account(destination.accountId)
        Value.TO_CARD -> card(destination.cardId)
        Value.MERCHANT -> text(merchant)
        Value.DESCRIPTION -> text(description)
        Value.PAYEE -> item(payee)
        Value.CATEGORY -> item(category)
        Value.BUDGET_TAG -> item(budgetTag)
        Value.LABELS -> labels.map { Shown.Item(it) }
    }
}

private fun shown(candidate: Candidate): List<Shown> = when (candidate) {
    is Candidate.Amount -> listOfNotNull(
        Shown.Reading(candidate.amount, candidate.currencyId)
            .takeIf { candidate.amount != null || candidate.currencyId != null },
    )
    is Candidate.OfAccount -> listOf(Shown.Account(candidate.id))
    is Candidate.OfCard -> listOf(Shown.Card(candidate.id))
    is Candidate.Text -> listOf(Shown.Plain(candidate.text))
    is Candidate.OfType -> listOf(Shown.Of(Words(typeText(candidate.type))))
    is Candidate.OfSettlement -> listOf(Shown.Of(Words(settlementText(candidate.settlement))))
    is Candidate.Item -> listOf(Shown.Item(candidate.ref))
    is Candidate.Labels -> candidate.refs.map { Shown.Item(it) }
}

/** Everything that is wrong is only not filled in yet, so that nothing is marked before a save was [tried]. */
internal fun unfinished(errors: List<DraftError>, tried: Boolean): Boolean =
    errors.isNotEmpty() && shownErrors(errors, tried).isEmpty()

/** Why the sample cannot be read by the rule, whatever its wording says. */
internal fun sampleNotice(preview: PreviewResult): Words? {
    val draft = preview.input.draft
    val event = preview.input.event ?: return null
    val institution = draft.institutionId?.let(preview.input.catalog.institutions::get) ?: return null
    val app = draft.packageName.trim()
    return when {
        app.isEmpty() -> null
        event.packageName != app -> Words(R.string.rules_notice_other_app)
        institution.archived -> Words(R.string.rules_institution_archived)
        app !in institution.packages -> Words(R.string.rules_notice_not_linked)
        else -> null
    }
}

/** The line that is always in view. [preview] is null while one is made. */
internal fun statusWords(
    preview: PreviewResult?,
    draft: RuleDraft,
    sampled: Boolean,
    tried: Boolean,
    elsewhere: Boolean,
): Words {
    if (elsewhere) return Words(R.string.rules_status_elsewhere)
    if (!sampled) return Words(R.string.rules_status_no_sample)
    if (draft.institutionId == null) return Words(R.string.rules_result_no_institution)
    if (preview == null) return Words(R.string.rules_result_checking)
    if (preview.failed) return Words(R.string.rules_result_failed)
    sampleNotice(preview)?.let { return it }
    val alone = preview.alone
    val together = preview.together
    if (alone == null || together == null) return Words(R.string.rules_status_no_result)
    if (alone.error == ErrorReason.INVALID_RULE && unfinished(preview.errors, tried)) {
        return Words(R.string.rules_status_unfinished)
    }
    val all = Words(statusText(together.outcome))
    // By itself an addition recognizes nothing, so whether it was used says more.
    if (draft.purpose == Purpose.ADDITION && alone.error == null && alone.skipped == null) {
        val used = draft.id in together.matched
        return Words(if (used) R.string.rules_status_addition_used else R.string.rules_status_addition_unused, all)
    }
    val own = Words(statusText(alone.outcome))
    if (alone.outcome == together.outcome) return Words(R.string.rules_status_line, own)
    return Words(R.string.rules_status_both, listOf(own, all))
}
