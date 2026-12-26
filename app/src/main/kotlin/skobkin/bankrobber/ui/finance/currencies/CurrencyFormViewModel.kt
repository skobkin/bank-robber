package skobkin.bankrobber.ui.finance.currencies

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FinanceViewModel

enum class CurrencyField { CODE, NAME, SYMBOL, PRECISION }

private const val NEW_ID = "newCurrencyId"

/**
 * Creates a custom currency if [currencyId] is null, else edits that one. Only typed fields are kept
 * as drafts; the others follow the stored currency.
 */
class CurrencyFormViewModel(
    finance: FinanceRepository,
    private val currencyId: CurrencyId?,
    private val saved: SavedStateHandle,
) : FinanceViewModel(finance) {
    // Kept in saved state, so that a save repeated after process death finds the currency.
    private val id = currencyId
        ?: CurrencyId(saved.get<String>(NEW_ID) ?: CurrencyId.random().value.also { saved[NEW_ID] = it })

    private val drafts = mutableStateMapOf<CurrencyField, String>().apply {
        for (field in CurrencyField.entries) saved.get<String>(field.name)?.let { put(field, it) }
    }
    private var violation: Violation? by mutableStateOf(null)
    private var finished = false
    private var closed = false

    val isNew: Boolean get() = currencyId == null

    /** Set by a successful save, until [takeSaved] hands it out. */
    var savedId: CurrencyId? by mutableStateOf(null)
        private set

    /** The id to report as saved, once. */
    fun takeSaved(): CurrencyId? = savedId.also { savedId = null }

    /**
     * True once when the edited currency does not exist (any longer), so that the form closes. In a
     * read-only catalog it may only be unreadable.
     */
    fun takeGone(ready: FinanceState.Ready): Boolean {
        if (closed || ready.readOnly || currencyId == null || currencyId in ready.catalog.currencies) return false
        closed = true
        return true
    }

    fun text(field: CurrencyField, catalog: FinanceCatalog): String =
        drafts[field] ?: storedText(field, catalog.currencies[id])

    fun edit(field: CurrencyField, text: String) {
        drafts[field] = text
        saved[field.name] = text
        if (violation?.let(::fieldOf) == field) violation = null
    }

    /** The violation to show at [field]. */
    fun error(field: CurrencyField): Violation? = violation?.takeIf { fieldOf(it) == field }

    /** The codes of the ISO list cannot be edited. */
    fun codeFixed(catalog: FinanceCatalog): Boolean =
        currencyId != null && catalog.currencies[currencyId]?.let { IsoCurrencies.find(it.code) } != null

    fun dirty(catalog: FinanceCatalog): Boolean =
        !finished && drafts.any { (field, text) -> text != storedText(field, catalog.currencies[id]) } &&
            wouldChange(catalog, ::applied)

    /** Whether something was typed, for when there is no catalog to compare it with. */
    fun hasDraft(): Boolean = !finished && drafts.isNotEmpty()

    fun save() {
        if (busy || finished) return
        violation = null
        change(
            R.string.currency_failed_save,
            onViolation = { if (it !is Violation.NotFound) violation = it },
            onDone = {
                finished = true
                savedId = id
            },
            transform = ::applied,
        )
    }

    private fun applied(catalog: FinanceCatalog): FinanceCatalog {
        val stored = catalog.currencies[id]
        val details = CurrencyDetails(
            code = if (codeFixed(catalog)) checkNotNull(stored).code else text(CurrencyField.CODE, catalog),
            name = text(CurrencyField.NAME, catalog),
            symbol = text(CurrencyField.SYMBOL, catalog),
            // What is not a number is refused by the catalog like a number out of range.
            precision = parsePrecision(text(CurrencyField.PRECISION, catalog)) ?: -1,
        )
        return if (currencyId == null && stored == null) {
            catalog.addCustomCurrency(id, details)
        } else {
            catalog.editCurrency(id, details)
        }
    }

    private fun storedText(field: CurrencyField, currency: Currency?): String = when (field) {
        CurrencyField.CODE -> currency?.code
        CurrencyField.NAME -> currency?.name
        CurrencyField.SYMBOL -> currency?.symbol
        CurrencyField.PRECISION -> currency?.precision?.toString()
    }.orEmpty()
}

private fun parsePrecision(text: String): Int? =
    text.trim().takeIf { digits -> digits.all { it in '0'..'9' } }?.toIntOrNull()

private fun fieldOf(violation: Violation): CurrencyField? = when (violation) {
    Violation.CodeInvalid, is Violation.CodeTaken, is Violation.CodeReserved, Violation.CodeFixed -> CurrencyField.CODE
    // The only one a form can meet: the code of a used currency was changed.
    is Violation.UsedByTransactions -> CurrencyField.CODE
    Violation.NameBlank -> CurrencyField.NAME
    is Violation.TooLong -> if (violation.field == TextField.SYMBOL) CurrencyField.SYMBOL else CurrencyField.NAME
    Violation.PrecisionInvalid -> CurrencyField.PRECISION
    else -> null
}
