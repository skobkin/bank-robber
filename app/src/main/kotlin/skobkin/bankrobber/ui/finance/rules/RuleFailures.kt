package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.StringRes
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.storage.InvalidRuleException
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.RuleGoneException
import skobkin.bankrobber.storage.RuleInstitutionGoneException
import skobkin.bankrobber.storage.RuleInstitutionUnreadableException
import skobkin.bankrobber.storage.StaleRuleException
import skobkin.bankrobber.storage.UnreadableRuleException

/** What to say when a change of a rule failed. The exception's message is never shown: it may quote data. */
@StringRes
internal fun ruleFailure(failure: Exception, @StringRes otherwise: Int): Int = when (failure) {
    is StaleRuleException, is RuleGoneException, is UnreadableRuleException -> R.string.rules_failed_changed
    is RuleInstitutionGoneException -> R.string.rules_failed_institution_gone
    is RuleInstitutionUnreadableException -> R.string.rules_failed_institution_unreadable
    is NotWritableException -> R.string.finance_failed_not_writable
    is InvalidRuleException ->
        if (failure.errors.any { it.problem is RuleProblem.TooMany }) R.string.rules_failed_limit else otherwise
    else -> otherwise
}
