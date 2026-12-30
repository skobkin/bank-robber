package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleError
import skobkin.bankrobber.finance.rules.RuleId

/** [revision] rises with every saved change; a change is only accepted on top of the latest one. */
data class StoredRule(val rule: Rule, val revision: Long)

/**
 * A row that cannot be read. It is kept until it is deleted by [row]. [institutionId] is what the row
 * says in the clear, null where that cannot be read either or the payload names another one.
 */
data class UnreadableRule(val row: Long, val institutionId: InstitutionId?)

sealed interface RulesState {
    /** Not opened yet. */
    data object Loading : RulesState

    /** Nothing can be shown. The stored data was left as it is. */
    data class Unavailable(val problem: StorageProblem) : RulesState

    data class Ready(val rules: List<StoredRule>, val unreadable: List<UnreadableRule> = emptyList()) : RulesState
}

/** The rule was saved by somebody else in the meantime, or exists already, or can be read after all. */
class StaleRuleException : IllegalStateException("The rule was changed")

class RuleGoneException : IllegalStateException("The rule does not exist")

class UnreadableRuleException : IllegalStateException("The rule cannot be read")

class InvalidRuleException(val errors: List<RuleError>) : IllegalArgumentException("The rule was refused")

/** The institution of a rule that is to be saved does not exist. */
class RuleInstitutionGoneException : IllegalStateException("The institution does not exist")

/** The institution of a rule that is to be saved is stored but cannot be read. */
class RuleInstitutionUnreadableException : IllegalStateException("The institution cannot be read")

/**
 * Notification rules in the database of [FinanceRepository], held in memory as a whole. All functions
 * are main-safe. A read-only catalog does not stop changes to rules.
 *
 * A change is made as a whole or not at all. Besides the exceptions above it throws what the storage
 * fails with. If it throws, [state] shows what is really stored.
 */
interface RuleRepository {
    val state: StateFlow<RulesState>

    /** Opens the storage unless that was done before. The outcome is in [state]. */
    suspend fun open()

    /**
     * Stores [rule] as new if [base] is null, else in the place of the revision [base]. The store sets
     * [Rule.editedAt].
     */
    suspend fun save(rule: Rule, base: Long?): StoredRule

    /** Also for a rule that could not be saved as it is now. Leaves [Rule.editedAt] alone. */
    suspend fun setEnabled(id: RuleId, base: Long, enabled: Boolean): StoredRule

    suspend fun delete(id: RuleId, base: Long)

    /** Deletes the row of an [UnreadableRule], only if it still cannot be read. */
    suspend fun deleteUnreadable(row: Long)
}
