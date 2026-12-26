package skobkin.bankrobber.ui.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.ui.finance.institutions.FormField
import skobkin.bankrobber.ui.finance.institutions.fieldOf
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.StorageProblem

class FinanceUiLogicTest {
    private val app = "com.example.bank"

    @Test
    fun collectionOfALinkedApp() {
        fun of(enabled: Boolean, vararg selected: String) =
            linkedAppCollection(app, AppSettings(enabled, selected.toSet()))
        assertEquals(LinkedAppCollection.COLLECTED, of(true, app))
        assertEquals(LinkedAppCollection.COLLECTION_OFF, of(false, app))
        assertEquals(LinkedAppCollection.NOT_SELECTED, of(true))
        // Selecting comes first: turning collection on alone would not record this app.
        assertEquals(LinkedAppCollection.NOT_SELECTED, of(false))
    }

    @Test
    fun erasingIsOfferedOnlyWhereItHelps() {
        assertFalse(canErase(FinanceState.Loading))
        assertFalse(canErase(FinanceState.Ready(FinanceCatalog())))
        assertTrue(canErase(FinanceState.Ready(FinanceCatalog(), unreadable = 1)))
        val offered = StorageProblem.entries.filter { canErase(FinanceState.Unavailable(it)) }
        // Everything but a database that can be read and not written.
        assertEquals(StorageProblem.entries - StorageProblem.NOT_WRITABLE, offered)
    }

    @Test
    fun erasingDataThatMayBeIntactNeedsATick() {
        assertTrue(eraseNeedsTick(null, 36))
        assertTrue(eraseNeedsTick(StorageProblem.DATABASE_UNAVAILABLE, 36))
        assertTrue(eraseNeedsTick(StorageProblem.KEYSTORE_UNAVAILABLE, 36))
        assertTrue(eraseNeedsTick(StorageProblem.KEY_LOST, 30))
        assertFalse(eraseNeedsTick(StorageProblem.KEY_LOST, 31))
    }

    @Test
    fun aliasErrorGoesToTheFieldAtFault() {
        val aliases = listOf("*1234", " ", "*1234", "x".repeat(201))
        assertEquals(1, faultyAlias(aliases, Violation.AliasBlank))
        assertEquals(1, faultyAlias(listOf("*1234", "\u200B"), Violation.AliasBlank))
        assertEquals(2, faultyAlias(aliases, Violation.AliasRepeated("*1234")))
        assertEquals(3, faultyAlias(aliases, Violation.TooLong(TextField.ALIAS, 200)))
        assertNull(faultyAlias(aliases, Violation.TooManyAliases(100)))
        assertNull(faultyAlias(emptyList(), Violation.AliasBlank))
        assertNull(faultyAlias(aliases, null))
        // Once corrected, the error of a field has nowhere to go and is not shown.
        assertNull(faultyAlias(listOf("*1234"), Violation.AliasRepeated("*1234")))
        assertNull(faultyAlias(listOf("*1234"), Violation.AliasBlank))
        assertNull(faultyAlias(listOf("*1234"), Violation.TooLong(TextField.ALIAS, 200)))
        assertTrue(isAboutOneAlias(Violation.AliasBlank))
        assertFalse(isAboutOneAlias(Violation.TooManyAliases(100)))
    }

    @Test
    fun hugePasteIsCutButStaysTooLong() {
        assertEquals("x".repeat(400), capInput("x".repeat(10_000), "", 200))
        assertEquals("x".repeat(400), capInput("x".repeat(400), "", 200))
        // A surrogate pair is not split.
        assertEquals("x".repeat(3), capInput("xxx\ud83d\ude00", "", 2))
        // Text that is longer already can still be shortened.
        assertEquals("x".repeat(500), capInput("x".repeat(500), "x".repeat(501), 200))
    }

    @Test
    fun aFieldOfOneLineHandsOnWhatItShows() {
        val inputs = mapOf(
            "" to "",
            // What can be typed stays as it is, spaces included.
            " *1234  " to " *1234  ",
            "*1234\n" to "*1234",
            "*1234\nPurchase 250.00" to "*1234 Purchase 250.00",
            "\r\n*1234\r\nPurchase 250.00\r\n" to "*1234 Purchase 250.00",
            "\n a\n\nb \n" to " a  b ",
            "a\rb\u000Bc\u000Cd\u0085e\u2028f\u2029g" to "a b c d e f g",
            "\n\r\n\u2029" to "",
        )
        for ((input, expected) in inputs) assertEquals(expected, lineInput(input, "", 200))
        // The cut comes last, so that a huge paste is still too long.
        val cut = lineInput("x".repeat(200) + "\n".repeat(250) + "x", "", 200)
        assertEquals("x".repeat(200) + " ".repeat(200), cut)
    }

    @Test
    fun entitiesOfTheSameNameAreToldApart() {
        val bank = InstitutionId.random()
        val euro = CurrencyId.random()
        val account = AccountId.random()
        val card = CardId.random()
        val catalog = FinanceCatalog()
            .addInstitution(bank, "Example Bank", null)
            .useTemplate(checkNotNull(IsoCurrencies.find("EUR")), euro)
            .addAccount(account, bank, AccountDetails("Main", euro))
            .addCard(card, bank, CardDetails("Debit", "0042"))
        assertEquals("Example Bank · Main · EUR", accountLabel(catalog.accounts.getValue(account), catalog))
        val debit = catalog.cards.getValue(card)
        assertEquals("Example Bank · Debit · ends in 0042", cardLabel(debit, catalog, "ends in 0042"))
        assertEquals("Example Bank · Debit", cardLabel(debit, catalog, null))
    }

    @Test
    fun violationsCarryTheirArguments() {
        assertEquals(
            ViolationMessage.Counted(R.plurals.finance_notes_too_long, 10_000),
            violationMessage(Violation.TooLong(TextField.NOTES, 10_000)),
        )
        val euro = checkNotNull(IsoCurrencies.find("EUR"))
        assertEquals(
            ViolationMessage.Plain(R.string.finance_code_reserved, "EUR"),
            violationMessage(Violation.CodeReserved(euro)),
        )
    }

    @Test
    fun aUseByTransactionsIsNamedByWhatIsUsed() {
        assertEquals(
            listOf(R.plurals.finance_account_used, R.plurals.finance_card_used, R.plurals.finance_currency_used)
                .map { ViolationMessage.Counted(it, 3) },
            listOf(EntityKind.ACCOUNT, EntityKind.CARD, EntityKind.CURRENCY)
                .map { violationMessage(Violation.UsedByTransactions(it, 3)) },
        )
        // The currency of an account is what a form can ask to change.
        assertEquals(FormField.CURRENCY, fieldOf(Violation.UsedByTransactions(EntityKind.ACCOUNT, 1)))
        assertEquals(FormField.FORM, fieldOf(Violation.UsedByTransactions(EntityKind.CARD, 1)))
    }
}
