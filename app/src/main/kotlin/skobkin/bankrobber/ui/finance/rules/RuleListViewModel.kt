package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.institutions.draft

/** The rules, of all institutions or of [institutionId] alone. */
class RuleListViewModel(
    finance: FinanceRepository,
    private val rules: RuleRepository,
    lookups: LookupSource,
    saved: SavedStateHandle,
    val institutionId: InstitutionId?,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : FinanceViewModel(finance) {
    val rulesState: StateFlow<RulesState> = rules.state

    /** Null until the catalog and the rules are there. */
    val list: StateFlow<RuleList?> = combine(finance.state, rules.state, lookups.state) { catalog, stored, items ->
        if (catalog is FinanceState.Ready && stored is RulesState.Ready) {
            ruleList(stored, catalog.catalog, items, institutionId)
        } else {
            null
        }
    }.flowOn(dispatcher).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var ruleDraft: String? by saved.draft("deleteRule")
    private var rowDraft: Long? by saved.draft("deleteRow")

    /** The rule, or the row of an unreadable one, whose deletion waits for a confirmation. */
    val deleteAsked: RuleId? get() = ruleDraft?.let(::RuleId)
    val deleteRowAsked: Long? get() = rowDraft

    /** A read-only catalog does not stop changes to rules. */
    val canChangeRules: Boolean get() = !busy

    /** A copy is saved, which needs the institution. */
    fun canDuplicate(catalog: FinanceCatalog, rule: Rule): Boolean =
        canChangeRules && rule.institutionId in catalog.institutions

    fun askDelete(id: RuleId?) {
        ruleDraft = id?.value
    }

    fun askDeleteRow(row: Long?) {
        rowDraft = row
    }

    fun delete() {
        val id = deleteAsked ?: return
        val stored = (rules.state.value as? RulesState.Ready)?.rules?.find { it.rule.id == id }
        ruleDraft = null
        if (stored != null) changeRule(R.string.rules_failed_delete) { rules.delete(id, stored.revision) }
    }

    fun deleteUnreadable() {
        val row = rowDraft ?: return
        rowDraft = null
        changeRule(R.string.rules_failed_delete) { rules.deleteUnreadable(row) }
    }

    fun setEnabled(stored: StoredRule, enabled: Boolean) {
        // Until the list is made anew, the row shows how the rule was before the last tap.
        val now = (rules.state.value as? RulesState.Ready)?.rules?.find { it.rule.id == stored.rule.id }
        if (now?.rule?.enabled == enabled) return
        changeRule(R.string.rules_failed_switch) { rules.setEnabled(stored.rule.id, stored.revision, enabled) }
    }

    /** A switched off copy of [stored], named by [pattern] with `%1$s` for the name, which is cut to fit. */
    fun duplicate(stored: StoredRule, pattern: String) = changeRule(R.string.rules_failed_duplicate) {
        var cut = stored.rule.name.take(Limits.NAME - pattern.format("").length)
        if (cut.lastOrNull()?.isHighSurrogate() == true) cut = cut.dropLast(1)
        val name = pattern.format(cut.trim())
        rules.save(stored.rule.copy(id = RuleId.random(), name = name, enabled = false), null)
    }

    fun retryRules() = exclusive(R.string.finance_failed_retry) {
        finance.retry()
        check(rules.state.value is RulesState.Ready)
    }

    private fun changeRule(@StringRes failure: Int, block: suspend () -> Unit) = exclusive(failure) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = ruleFailure(e, failure)
        }
    }
}
