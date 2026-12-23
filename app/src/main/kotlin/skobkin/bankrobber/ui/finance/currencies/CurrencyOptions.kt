package skobkin.bankrobber.ui.finance.currencies

import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.normalizeCurrencyCode
import skobkin.bankrobber.ui.finance.CurrencyChoice

/** One row of the currency picker. */
data class CurrencyOption(val choice: CurrencyChoice, val code: String, val name: String, val symbol: String? = null)

/**
 * The stored currencies, then the ISO entries whose codes are not stored, both filtered by [query].
 * Within each of the two, matches of the code come before matches of the name.
 */
fun currencyOptions(catalog: FinanceCatalog, query: String): List<CurrencyOption> {
    val stored = catalog.currencies.values.map {
        CurrencyOption(CurrencyChoice.Stored(it.id), it.code, it.name, it.symbol)
    }
    val storedCodes = stored.mapTo(HashSet()) { it.code }
    val iso = IsoCurrencies.all.filter { it.code !in storedCodes }
        .map { CurrencyOption(CurrencyChoice.Template(it), it.code, it.name) }
    return matching(stored, query.trim()) + matching(iso, query.trim())
}

private fun matching(options: List<CurrencyOption>, query: String): List<CurrencyOption> {
    val code = normalizeCurrencyCode(query)
    return options
        .mapNotNull { option ->
            val rank = when {
                query.isEmpty() || option.code == code -> 0
                option.code.startsWith(code) -> 1
                code in option.code -> 2
                option.name.contains(query, ignoreCase = true) -> 3
                else -> return@mapNotNull null
            }
            rank to option
        }
        .sortedWith(compareBy({ it.first }, { it.second.code }))
        .map { it.second }
}
