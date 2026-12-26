package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FinanceViewModel
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** How a screen about one entity ends. */
enum class Outcome { SAVED, CLOSED }

/** Where a violation is shown. */
enum class FormField { NAME, NOTES, ALIASES, CURRENCY, LAST_FOUR, ACCOUNTS, FORM }

internal fun fieldOf(violation: Violation): FormField = when (violation) {
    Violation.NameBlank -> FormField.NAME
    is Violation.TooLong -> when (violation.field) {
        TextField.NAME -> FormField.NAME
        TextField.NOTES -> FormField.NOTES
        TextField.ALIAS -> FormField.ALIASES
        TextField.SYMBOL -> FormField.FORM
    }
    is Violation.TooManyAliases, Violation.AliasBlank, is Violation.AliasRepeated -> FormField.ALIASES
    Violation.LastFourInvalid -> FormField.LAST_FOUR
    is Violation.AccountArchived, is Violation.AccountElsewhere -> FormField.ACCOUNTS
    is Violation.NotFound -> when (violation.kind) {
        EntityKind.CURRENCY -> FormField.CURRENCY
        EntityKind.ACCOUNT -> FormField.ACCOUNTS
        else -> FormField.FORM
    }
    // Of an account this is mostly its currency; a refused deletion is shown there as well.
    is Violation.UsedByTransactions ->
        if (violation.kind == EntityKind.ACCOUNT) FormField.CURRENCY else FormField.FORM
    else -> FormField.FORM
}

/** A value that is written to saved state as it changes, null while never set. */
internal fun <T : Any> SavedStateHandle.draft(key: String): ReadWriteProperty<Any?, T?> =
    object : ReadWriteProperty<Any?, T?> {
        private var current by mutableStateOf(get<T>(key))

        override fun getValue(thisRef: Any?, property: KProperty<*>): T? = current

        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T?) {
            current = value
            set(key, value)
        }
    }

/** Base of the screens about one entity: they end after a save or when the entity is gone. */
abstract class EntityViewModel(finance: FinanceRepository) : FinanceViewModel(finance) {
    var outcome: Outcome? by mutableStateOf(null)
        private set

    /** Set once a save is done or the entity is gone. Nothing is changed after that. */
    protected val ending: Boolean get() = outcome != null

    var violation: Violation? by mutableStateOf(null)
        private set

    protected fun finish(result: Outcome) {
        if (outcome == null) outcome = result
    }

    /**
     * Closes the screen as soon as [gone] is true of the catalog. In a read-only catalog the entity may
     * only be unreadable.
     */
    protected fun closeWhen(gone: (FinanceCatalog) -> Boolean) {
        viewModelScope.launch {
            finance.state.collect { if (it is FinanceState.Ready && !it.readOnly && gone(it.catalog)) finish(Outcome.CLOSED) }
        }
    }

    protected fun currentCatalog(): FinanceCatalog? = (finance.state.value as? FinanceState.Ready)?.catalog

    protected fun report(refused: Violation) {
        violation = refused
    }

    protected fun clearViolation() {
        violation = null
    }

    /** A violation is no longer shown once its field is edited. */
    protected fun edited(field: FormField) {
        if (violation?.let(::fieldOf) == field) violation = null
    }
}
