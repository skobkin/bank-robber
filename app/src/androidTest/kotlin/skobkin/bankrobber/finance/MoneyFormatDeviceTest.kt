package skobkin.bankrobber.finance

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.util.Locale

/** Android formats numbers with other code than the JVM the unit tests run on. */
@RunWith(AndroidJUnit4::class)
class MoneyFormatDeviceTest {
    @Test
    fun keepsEveryDigitOfTheWidestAmount() {
        val currency = Currency(CurrencyId.random(), "POINTS", "Points", precision = 2)
        val amount = BigDecimal("1234567890123456789012345678901234567890.123456789012345678901234567891")
        val money = Money.of(amount, currency.id)
        assertEquals(
            "1,234,567,890,123,456,789,012,345,678,901,234,567,890.123456789012345678901234567891\u00a0POINTS",
            formatMoney(money, currency, Locale.US),
        )
        assertEquals(
            "-1.234.567.890.123.456.789.012.345.678.901.234.567.890,123456789012345678901234567891\u00a0POINTS",
            formatMoney(-money, currency, Locale.GERMANY),
        )
    }
}
