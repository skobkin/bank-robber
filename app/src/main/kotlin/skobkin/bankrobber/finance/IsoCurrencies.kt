package skobkin.bankrobber.finance

import java.util.Locale

/** An entry of the bundled ISO 4217 list. Using it copies it into a [Currency] with its own ID. */
data class CurrencyTemplate(val code: String, val numericCode: String, val name: String, val precision: Int)

/** The form in which currency codes are stored and compared. */
fun normalizeCurrencyCode(code: String): String = code.trim().uppercase(Locale.ROOT)

object IsoCurrencies {
    val all: List<CurrencyTemplate> = listOf(
        CurrencyTemplate("EUR", "978", "Euro", 2),
        CurrencyTemplate("JPY", "392", "Yen", 0),
        CurrencyTemplate("RSD", "941", "Serbian Dinar", 2),
        CurrencyTemplate("USD", "840", "US Dollar", 2),
    )

    private val byCode = all.associateBy { it.code }

    fun find(code: String): CurrencyTemplate? = byCode[normalizeCurrencyCode(code)]
}
