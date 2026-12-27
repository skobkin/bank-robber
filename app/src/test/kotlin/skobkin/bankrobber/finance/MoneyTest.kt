package skobkin.bankrobber.finance

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.util.Locale

class MoneyTest {
    private val id = CurrencyId("00000000-0000-0000-0000-000000000001")
    private val other = CurrencyId("00000000-0000-0000-0000-000000000002")

    private fun money(amount: String, currency: CurrencyId = id) = Money.of(BigDecimal(amount), currency)

    private fun json(amount: String) = """{"amount":$amount,"currencyId":"${id.value}"}"""

    private fun encode(money: Money) = Json.encodeToString(Money.serializer(), money)

    private fun decode(amount: String) = Json.decodeFromString(Money.serializer(), json(amount))

    private fun refused(block: () -> Any?) {
        val failure = runCatching(block).exceptionOrNull()
        assertTrue("Threw $failure", failure is IllegalArgumentException)
    }

    @Test
    fun trailingZerosDoNotChangeTheValue() {
        assertEquals(money("10.0"), money("10.00"))
        assertEquals(money("10.0").hashCode(), money("10.00").hashCode())
        assertEquals(json("\"10\""), encode(money("10.0")))
        assertEquals(json("\"10\""), encode(money("10.00")))
        assertEquals(money("10"), decode("\"10.00\""))
    }

    @Test
    fun differentAmountsAndCurrenciesAreNotEqual() {
        assertNotEquals(money("1"), money("2"))
        assertNotEquals(money("1"), money("1", other))
    }

    @Test
    fun longFractionsSurviveARoundTrip() {
        for (amount in listOf("1234.123456789012345678", "-0.000000000000000000000000000001")) {
            val original = money(amount)
            assertEquals(json("\"$amount\""), encode(original))
            assertEquals(original, Json.decodeFromString(Money.serializer(), encode(original)))
        }
    }

    @Test
    fun arithmeticIsExact() {
        assertEquals(money("0.3"), money("0.1") + money("0.2"))
        assertEquals(money("-0.1"), money("0.1") - money("0.2"))
        assertEquals(money("-5"), -money("5"))
        assertEquals(money("10"), money("9.5") + money("0.5"))
        assertTrue(money("2") > money("1.999"))
        assertEquals(0, money("1.0").compareTo(money("1")))
    }

    @Test
    fun zeroHasOneForm() {
        for (zero in listOf("-0", "0E+10", "0.000", "0E-1000000000")) {
            assertEquals(json("\"0\""), encode(money(zero)))
            assertEquals(money("0"), money(zero))
        }
        assertEquals(money("0"), decode("\"-0.00\""))
    }

    @Test
    fun exponentsAreWrittenOut() {
        assertEquals(json("\"1000\""), encode(money("1E+3")))
        assertEquals("1000", money("1E+3").amount.toPlainString())
        assertEquals(0, money("1E+3").amount.scale())
    }

    @Test
    fun differentCurrenciesDoNotMix() {
        val one = money("1")
        val foreign = money("1", other)
        refused { one + foreign }
        refused { one - foreign }
        refused { one.compareTo(foreign) }
    }

    @Test
    fun acceptsTheWidestAmount() {
        val widest = "-" + "9".repeat(40) + "." + "9".repeat(30)
        assertEquals(72, widest.length)
        assertEquals(money(widest), decode("\"$widest\""))
        assertEquals("1" + "0".repeat(39), money("1E+39").amount.toPlainString())
        assertEquals(money("1"), money("1." + "0".repeat(60)))
    }

    @Test(timeout = 5_000)
    fun refusesAmountsOutOfRange() {
        val outOfRange = listOf(
            "1E+40", "1E-31", "1e1000000000", "-1e1000000000", "1e-1000000000",
        )
        for (value in outOfRange.map(::BigDecimal) + BigDecimal.valueOf(100, Int.MIN_VALUE)) {
            refused { Money.of(value, id) }
        }
        val highest = money("9".repeat(40))
        val lowest = money("-" + "9".repeat(40))
        val one = money("1")
        refused { highest + one }
        refused { lowest - one }
        refused { decode("\"1" + "0".repeat(40) + "\"") }
        refused { decode("\"0." + "0".repeat(30) + "1\"") }
    }

    @Test
    fun refusesMalformedAmounts() {
        val malformed = listOf(
            "\"\"", "\"1e3\"", "\"1E+3\"", "\"+1\"", "\" 1\"", "\"1 \"", "\"1.\"", "\".5\"", "\"1,5\"",
            "\"--1\"", "\"NaN\"", "\"١\"", "\"" + "0".repeat(72) + "1\"", "1", "1.5", "null",
        )
        for (amount in malformed) {
            assertThrows(amount, IllegalArgumentException::class.java) { decode(amount) }
        }
        refused { Json.decodeFromJsonElement(Money.serializer(), Json.parseToJsonElement(json("1"))) }
    }

    @Test
    fun textFormHidesTheAmount() {
        assertFalse(money("987654.321").toString().contains("987"))
    }

    private fun format(amount: String, precision: Int, locale: Locale = Locale.US, symbol: String? = null) =
        formatMoney(money(amount), Currency(id, "XTS", "Test", symbol, precision), locale)

    @Test
    fun formattingPadsToThePrecision() {
        assertEquals("1,234.50\u00a0XTS", format("1234.5", 2))
        assertEquals("-3.00\u00a0XTS", format("-3", 2, symbol = "$"))
        assertEquals("5\u00a0XTS", format("5", 0))
        assertEquals("1.500\u00a0XTS", format("1.5", 3))
        assertEquals("1.500000000000000000\u00a0XTS", format("1.5", 18))
    }

    @Test
    fun formattingNeverRounds() {
        assertEquals("2.5\u00a0XTS", format("2.5", 0))
        assertEquals("0.1234\u00a0XTS", format("0.1234", 3))
        assertEquals("0.000000000000000000000000000001\u00a0XTS", format("1E-30", 18))
        val widest = "9".repeat(40) + "." + "9".repeat(30)
        assertEquals(widest, format(widest, 2).removeSuffix("\u00a0XTS").replace(",", ""))
    }

    @Test
    fun formattingFollowsTheLocale() {
        assertEquals("1.234.567,80\u00a0XTS", format("1234567.8", 2, Locale.GERMANY, "€"))
    }

    @Test
    fun currenciesThatShareASymbolReadDifferently() {
        val dollars = Currency(id, "USD", "US Dollar", "$", 2)
        val loonies = Currency(other, "CAD", "Canadian Dollar", "$", 2)

        assertEquals("100.00\u00a0USD", formatMoney(money("100"), dollars, Locale.US))
        assertEquals("100.00\u00a0CAD", formatMoney(money("100", other), loonies, Locale.US))
    }

    @Test
    fun formattingRefusesAnotherCurrency() {
        val foreign = money("1", other)
        val currency = Currency(id, "XTS", "Test", null, 2)
        refused { formatMoney(foreign, currency, Locale.US) }
    }
}
