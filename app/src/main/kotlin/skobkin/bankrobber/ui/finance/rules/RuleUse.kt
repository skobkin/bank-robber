package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.RulesState

/** An entry of the catalog that rules may name. */
sealed interface RuleTargetEntry {
    data class OfAccount(val id: AccountId) : RuleTargetEntry
    data class OfCard(val id: CardId) : RuleTargetEntry
    data class OfCurrency(val id: CurrencyId) : RuleTargetEntry
    data class OfInstitution(val id: InstitutionId) : RuleTargetEntry
}

/**
 * [count] rules refer to an entry; [uncounted] ones may too, but cannot be read. [unreadableOfIt] are unreadable
 * rules known to be of the institution, which is the entry.
 */
data class RuleUse(val count: Int, val uncounted: Boolean, val unreadableOfIt: Int = 0)

/** Null while the rules cannot be looked at, which does not mean that there are none. */
internal fun ruleUse(state: RulesState, catalog: FinanceCatalog, entry: RuleTargetEntry): RuleUse? {
    if (state !is RulesState.Ready) return null
    val count = state.rules.count { (rule) ->
        when (entry) {
            is RuleTargetEntry.OfAccount -> entry.id in rule.accountRefs()
            is RuleTargetEntry.OfCard -> entry.id in rule.cardRefs()
            is RuleTargetEntry.OfCurrency -> entry.id in rule.currencyRefs()
            is RuleTargetEntry.OfInstitution -> entry.id == rule.institutionId
        }
    }
    if (entry !is RuleTargetEntry.OfInstitution) return RuleUse(count, state.unreadable.isNotEmpty())
    // Of an unreadable rule only the institution is known, and sometimes not even that: as in the list, one that
    // is not there may be damaged.
    val unreadable = state.unreadable.count { it.institutionId == entry.id }
    return RuleUse(count, state.unreadable.any { it.institutionId !in catalog.institutions }, unreadable)
}

/** The text of a question about deleting [entry], with what that means for the rules. */
@Composable
internal fun withRuleUse(body: String, state: RulesState, catalog: FinanceCatalog, entry: RuleTargetEntry): String {
    val use = ruleUse(state, catalog, entry) ?: return "$body\n\n${stringResource(R.string.rules_use_unknown)}"
    val count = if (use.count > 0) pluralStringResource(R.plurals.rules_use, use.count, use.count) else null
    val blocking = if (use.unreadableOfIt > 0) {
        pluralStringResource(R.plurals.rules_use_unreadable, use.unreadableOfIt, use.unreadableOfIt)
    } else {
        null
    }
    val uncounted = if (use.uncounted) stringResource(R.string.rules_use_uncounted) else null
    return listOfNotNull(body, count, blocking, uncounted).joinToString("\n\n")
}
