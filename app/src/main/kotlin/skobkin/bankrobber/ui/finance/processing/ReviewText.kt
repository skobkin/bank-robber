package skobkin.bankrobber.ui.finance.processing

import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.storage.errorReasons
import skobkin.bankrobber.storage.invalidRules

// What the screens say about decisions and their codes.

/** Why the processor made an item, besides what the evaluation left open. */
private val TASK_CODES = setOf(Decision.POSSIBLE_UPDATE, Decision.POSSIBLE_COUNTERPART, Decision.REFUSED)

private fun reasonText(code: String): Int = when (code) {
    Decision.POSSIBLE_UPDATE -> R.string.review_reason_update
    Decision.POSSIBLE_COUNTERPART -> R.string.review_reason_counterpart
    Decision.REFUSED -> R.string.review_reason_refused
    else -> when (Reason.entries.find { it.name == code }) {
        Reason.ISSUE -> R.string.review_reason_missing
        Reason.ADDITIONAL_AMOUNT -> R.string.review_reason_additional
        Reason.SEVERAL_OPERATIONS -> R.string.review_reason_several
        Reason.INVALID_NUMBER, Reason.PARTIAL_NUMBER, Reason.MALFORMED_NUMBER, Reason.TRUNCATED_NUMBER,
        Reason.AMBIGUOUS_NUMBER, Reason.SIGN -> R.string.review_reason_amount
        Reason.TWO_CURRENCIES, Reason.UNKNOWN_CURRENCY, Reason.NO_CURRENCY -> R.string.review_reason_currency
        Reason.AMBIGUOUS_NAME_END, Reason.UNKNOWN_NAME, Reason.AMBIGUOUS_NAME, Reason.ARCHIVED_NAME ->
            R.string.review_reason_name
        Reason.CONFLICT, Reason.MONEY_FROM_SEVERAL_RULES, Reason.TWO_INSTITUTIONS,
        Reason.EXCLUDED_BY_OTHER_INSTITUTION -> R.string.review_reason_rules
        null -> R.string.review_reason_other
        else -> R.string.review_reason_rule
    }
}

internal fun reasonTexts(reasons: List<String>): List<Int> = reasons.map(::reasonText).distinct()

/**
 * Whether [today]'s evaluation says something else than [noted] at the time. Only codes and rules are kept,
 * so another amount read by the same rules is no difference.
 */
internal fun differs(noted: Decision, today: Evaluation): Boolean {
    if (noted.result == null || Outcome.entries.none { it.name == noted.result }) return false
    if (noted.result != today.outcome.name) return true
    val error = today.outcome == Outcome.ERROR
    val reasons = if (error) today.errorReasons() else today.openPoints.map { it.reason.name }
    val rules = if (error) today.invalidRules() else today.matched.map { it.value }
    return noted.reasons.filterNot { it in TASK_CODES }.toSet() != reasons.toSet() ||
        noted.rules.toSet() != rules.toSet()
}

/** The lines of [current], each with whether [previous] did not have it. Nothing is new without a previous text. */
internal fun changedLines(previous: String?, current: String): List<Pair<String, Boolean>> {
    val before = previous?.lines()?.toSet()
    return current.lines().map { it to (before != null && it !in before) }
}

/** The lines of [previous] that [current] does not have any more. */
internal fun goneLines(previous: String?, current: String): List<String> =
    previous?.lines().orEmpty() - current.lines().toSet()

private val NO_PURCHASE = SkipReason.entries.map { it.name }.toSet()

/** What became of a notification whose row is done. */
internal fun handledText(decision: Decision): Int = when {
    decision.result == Decision.OWNER -> R.string.review_done_owner
    decision.result == Decision.HANDLED -> R.string.review_done_handled
    Decision.DISMISSED in decision.reasons -> R.string.review_done_dismissed
    Decision.LEFT_FOR_MANUAL_USE in decision.reasons -> R.string.review_done_manual
    Decision.BANK_OFF in decision.reasons -> R.string.review_done_bank_off
    Decision.SOURCE_REMOVED in decision.reasons -> R.string.review_done_source_removed
    decision.reasons.any { it in NO_PURCHASE } -> R.string.review_done_no_purchase
    decision.result == Outcome.EXCLUDED.name -> R.string.review_done_excluded
    decision.transactionId != null -> R.string.review_done_prepared
    else -> R.string.review_done_manual
}
