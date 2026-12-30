package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.RuleLimits
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.RuleProblem
import skobkin.bankrobber.finance.rules.saveErrors
import skobkin.bankrobber.storage.InvalidRuleException
import skobkin.bankrobber.storage.RuleGoneException
import skobkin.bankrobber.storage.RuleInstitutionGoneException
import skobkin.bankrobber.storage.RuleInstitutionUnreadableException
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StaleRuleException
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRule
import skobkin.bankrobber.storage.UnreadableRuleException

/** In memory, refusing as the store does and in its order. */
class FakeRuleRepository : RuleRepository {
    private val mutableState = MutableStateFlow<RulesState>(RulesState.Ready(emptyList()))
    override val state = mutableState.asStateFlow()

    val stored = mutableListOf<StoredRule>()

    /** Rows that are stored but cannot be read, with the ID that only the store would know. */
    val unreadable = mutableMapOf<UnreadableRule, RuleId>()

    /** What saving looks at. */
    var catalog: () -> FinanceCatalog = { FinanceCatalog() }

    /** Institutions that are stored but cannot be read, and so are not in [catalog]. */
    val unreadableInstitutions = mutableSetOf<InstitutionId>()

    var now = 6_000L

    /** Thrown by every change before it is looked at, as by a storage that fails. */
    var failure: Exception? = null

    /** While set, changes wait for it. */
    var gate: CompletableDeferred<Unit>? = null

    val calls = mutableListOf<String>()

    fun add(vararg rules: Rule, revision: Long = 1) {
        stored += rules.map { StoredRule(it, revision) }
        publish()
    }

    fun publish() {
        mutableState.value = RulesState.Ready(stored.toList(), unreadable.keys.toList())
    }

    fun unavailable(problem: StorageProblem) {
        mutableState.value = RulesState.Unavailable(problem)
    }

    override suspend fun open() = Unit

    override suspend fun save(rule: Rule, base: Long?): StoredRule {
        begin("save $base")
        val old = if (base == null) {
            if (stored.any { it.rule.id == rule.id } || rule.id in unreadable.values) throw StaleRuleException()
            null
        } else {
            current(rule.id, base)
        }
        require(rule.version == 1) { "A rule of another version" }
        val errors = saveErrors(rule)
        if (errors.isNotEmpty()) throw InvalidRuleException(errors)
        if (rule.institutionId !in catalog().institutions) {
            if (rule.institutionId in unreadableInstitutions) throw RuleInstitutionUnreadableException()
            throw RuleInstitutionGoneException()
        }
        val others = stored.count {
            it.rule.id != rule.id && it.rule.institutionId == rule.institutionId &&
                it.rule.packageName == rule.packageName
        }
        if (others >= RuleLimits.RULES_PER_SOURCE) {
            val error = RuleError(RulePlace.Whole, RuleProblem.TooMany(RuleLimits.RULES_PER_SOURCE))
            throw InvalidRuleException(listOf(error))
        }
        return put(old, StoredRule(rule.copy(editedAt = now), (base ?: 0) + 1))
    }

    override suspend fun setEnabled(id: RuleId, base: Long, enabled: Boolean): StoredRule {
        begin("enable $enabled $base")
        val old = current(id, base)
        if (old.rule.enabled == enabled) return old
        return put(old, StoredRule(old.rule.copy(enabled = enabled), base + 1))
    }

    override suspend fun delete(id: RuleId, base: Long) {
        begin("delete $base")
        stored.remove(current(id, base))
        publish()
    }

    override suspend fun deleteUnreadable(row: Long) {
        begin("delete row $row")
        val entry = unreadable.keys.find { it.row == row } ?: throw RuleGoneException()
        unreadable.remove(entry)
        publish()
    }

    private suspend fun begin(call: String) {
        calls += call
        gate?.await()
        failure?.let { throw it }
    }

    private fun current(id: RuleId, base: Long): StoredRule {
        val found = stored.find { it.rule.id == id }
        if (found == null) {
            if (id in unreadable.values) throw UnreadableRuleException()
            throw RuleGoneException()
        }
        if (found.revision != base) throw StaleRuleException()
        return found
    }

    private fun put(old: StoredRule?, next: StoredRule): StoredRule {
        if (old == null) stored += next else stored[stored.indexOf(old)] = next
        publish()
        return next
    }
}
