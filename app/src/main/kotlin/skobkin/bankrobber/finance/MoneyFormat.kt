package skobkin.bankrobber.finance

import java.text.DecimalFormat
import java.text.NumberFormat
import java.util.Locale

/** The amount with at least the currency's precision, never rounded, then its symbol or code. */
fun formatMoney(money: Money, currency: Currency, locale: Locale): String {
    require(money.currencyId == currency.id) { "Not the currency of the amount" }
    val digits = maxOf(currency.precision, money.amount.scale())
    val format = NumberFormat.getNumberInstance(locale) as DecimalFormat
    // The maximum first: a minimum above the current maximum would be cut back by some runtimes.
    format.maximumFractionDigits = digits
    format.minimumFractionDigits = digits
    return "${format.format(money.amount)}\u00a0${currency.symbol ?: currency.code}"
}
