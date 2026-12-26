package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.RelationConflictException
import skobkin.bankrobber.storage.StaleRelationException
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome

/** The two are related in another way already: [existing], and [wanted] may take its place. */
data class RelationClash(val existing: Relation, val wanted: Relation, val other: Transaction? = null)

/** Relates the shown entry to one picked from the list, in the way chosen before. */
class RelateViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    val shown: TransactionId,
    val choice: RelationChoice,
) : EntityViewModel(finance) {
    var clash: RelationClash? by mutableStateOf(null)
        private set

    fun pick(picked: String) {
        if (ending || picked == shown.value) return
        val wanted = choice.relation(shown, TransactionId(picked))
        change {
            try {
                transactions.relate(wanted)
                finish(Outcome.SAVED)
            } catch (e: RelationConflictException) {
                val other = transactions.find(TransactionId(picked)) as? TransactionLookup.Found
                clash = RelationClash(e.existing, wanted, other?.stored?.transaction)
            }
        }
    }

    fun replace() {
        val asked = clash ?: return
        clash = null
        change {
            try {
                transactions.replaceRelation(asked.existing, asked.wanted)
                finish(Outcome.SAVED)
            } catch (_: StaleRelationException) {
                error = R.string.transaction_relation_changed
            }
        }
    }

    fun keep() {
        clash = null
    }

    private fun change(block: suspend () -> Unit) {
        if (ending) return
        exclusive(R.string.transaction_failed_change) {
            try {
                block()
            } catch (e: TransactionGoneException) {
                // The screen of an entry that is gone says so itself.
                if (e.id == shown) finish(Outcome.CLOSED) else error = R.string.transaction_other_gone
            } catch (_: NotWritableException) {
                error = R.string.finance_failed_not_writable
            } catch (_: ReadOnlyCatalogException) {
                error = R.string.finance_failed_read_only
            }
        }
    }
}
