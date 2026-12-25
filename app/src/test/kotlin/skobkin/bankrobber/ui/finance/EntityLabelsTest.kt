package skobkin.bankrobber.ui.finance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.ui.finance.Distinction.Detail
import skobkin.bankrobber.ui.finance.Distinction.IdPart

class EntityLabelsTest {
    private val bank = InstitutionId.random()
    private val euro = CurrencyId.random()
    private val dollar = CurrencyId.random()
    private val base = FinanceCatalog()
        .addInstitution(bank, "Example Bank", null)
        .useTemplate(checkNotNull(IsoCurrencies.find("EUR")), euro)
        .useTemplate(checkNotNull(IsoCurrencies.find("USD")), dollar)

    private fun uuid(start: String) = "$start-0000-4000-8000-000000000000"

    private val one = AccountId(uuid("11111111"))
    private val two = AccountId(uuid("22222222"))
    private val three = AccountId(uuid("33333333"))

    private fun FinanceCatalog.main(
        id: AccountId,
        aliases: List<String> = emptyList(),
        notes: String? = null,
        institution: InstitutionId = bank,
        currency: CurrencyId = euro,
        name: String = "Main",
    ) = addAccount(id, institution, AccountDetails(name, currency, aliases, notes))

    private fun FinanceCatalog.of(id: AccountId) = distinction(accounts.getValue(id), this)

    @Test
    fun withoutATwinNothingIsAdded() {
        val catalog = base.main(one, listOf("*1"), "Notes").main(two, name = "Other")
        assertNull(catalog.of(one))
        assertNull(catalog.of(two))
    }

    @Test
    fun anAliasNoTwinHasIsShown() {
        val catalog = base.main(one, listOf("*1"), "Notes").main(two, listOf("*2"))
        assertEquals(Detail("*1"), catalog.of(one))
        assertEquals(Detail("*2"), catalog.of(two))
    }

    @Test
    fun aSharedAliasIsPassedOver() {
        val catalog = base.main(one, listOf("shared", "*1")).main(two, listOf("shared"), "\n  Holiday \nmore")
        assertEquals(Detail("*1"), catalog.of(one))
        assertEquals(Detail("Holiday"), catalog.of(two))
    }

    @Test
    fun anAliasThatIsTheNoteOfATwinIsPassedOver() {
        val catalog = base.main(one, listOf("Holiday"), "Rent").main(two, notes = "Holiday")
        assertEquals(Detail("Rent"), catalog.of(one))
        assertEquals(IdPart("2222"), catalog.of(two))
    }

    @Test
    fun withoutDetailsPartsOfTheIdsAreShown() {
        val two = base.main(one).main(this.two)
        assertEquals(IdPart("1111"), two.of(one))
        assertEquals(IdPart("2222"), two.of(this.two))
        val more = two.main(three)
        assertEquals(IdPart("1111"), more.of(one))
        assertEquals(IdPart("2222"), more.of(this.two))
        assertEquals(IdPart("3333"), more.of(three))
    }

    @Test
    fun aPartSharedByATwinIsMadeLonger() {
        val first = AccountId("abcd1234-5000-4000-8000-000000000000")
        val second = AccountId("abcd1234-6000-4000-8000-000000000000")
        val third = AccountId("abcdf000-0000-4000-8000-000000000000")
        val catalog = base.main(first).main(second).main(third)
        assertEquals(IdPart("abcd12345"), catalog.of(first))
        assertEquals(IdPart("abcd12346"), catalog.of(second))
        assertEquals(IdPart("abcdf"), catalog.of(third))
    }

    @Test
    fun textsAreComparedInTheShapeInWhichTheyAreShown() {
        val long = "x".repeat(40)
        val cut = base.main(one, listOf(long + "a")).main(two, listOf(long + "b"))
        assertEquals(IdPart("1111"), cut.of(one))
        assertEquals(IdPart("2222"), cut.of(two))
        val spaced = base.main(one, listOf(" My \t\u00a0 card ")).main(two, listOf("My card"))
        assertEquals(IdPart("1111"), spaced.of(one))
        // Stored records are not checked against the rules again, so a blank alias has to be passed over.
        val pair = base.main(one).main(two)
        val blank = pair.accounts.getValue(one).copy(aliases = listOf(" \u00a0 ", "\u3164", " My \t card "))
        assertEquals(Detail("My card"), pair.copy(accounts = pair.accounts + (one to blank)).of(one))
        val unseen = base.main(one, notes = "\u200B\nHoliday").main(two, notes = "\uFEFF ")
        assertEquals(Detail("Holiday"), unseen.of(one))
        assertEquals(IdPart("2222"), unseen.of(two))
        // Only the part before the cut is shown.
        val hidden = base.main(one, listOf("\u200B".repeat(40) + "Blue")).main(two)
        assertEquals(IdPart("1111"), hidden.of(one))
    }

    @Test
    fun aLongTextIsCutBetweenCodePoints() {
        val catalog = base.main(one, listOf("x".repeat(39) + "\ud83d\ude00\ud83d\ude00")).main(two)
        assertEquals(Detail("x".repeat(39) + "\ud83d\ude00\u2026"), catalog.of(one))
        val whole = base.main(one, listOf("x".repeat(39) + "\ud83d\ude00")).main(two)
        assertEquals(Detail("x".repeat(39) + "\ud83d\ude00"), whole.of(one))
    }

    @Test
    fun institutionsOfTheSameNameShareTheirTwins() {
        val other = InstitutionId.random()
        val catalog = base.addInstitution(other, "Example Bank", null).main(one).main(two, institution = other)
        assertEquals(IdPart("1111"), catalog.of(one))
        assertEquals(IdPart("2222"), catalog.of(two))
    }

    @Test
    fun anotherCurrencyMakesNoTwin() {
        val catalog = base.main(one).main(two, currency = dollar)
        assertNull(catalog.of(one))
    }

    @Test
    fun anArchivedTwinCounts() {
        val catalog = base.main(one).main(two).setAccountArchived(two, true)
        assertEquals(IdPart("1111"), catalog.of(one))
    }

    @Test
    fun theOrderOfTheCatalogDoesNotMatter() {
        val catalog = base.main(one, listOf("a", "b")).main(two, listOf("a")).main(three, listOf("b"))
        val reversed = catalog.copy(accounts = catalog.accounts.entries.reversed().associate { it.toPair() })
        for (id in listOf(one, two, three)) assertEquals(catalog.of(id), reversed.of(id))
        assertNotEquals(catalog.of(two), catalog.of(three))
    }

    @Test
    fun cardsAreTwinsByNameAndDigits() {
        val first = CardId(uuid("44444444"))
        val second = CardId(uuid("55555555"))
        val other = CardId(uuid("66666666"))
        val catalog = base
            .addCard(first, bank, CardDetails("Debit", "0042", aliases = listOf("Blue")))
            .addCard(second, bank, CardDetails("Debit", "0042"))
            .addCard(other, bank, CardDetails("Debit", "0043"))
        fun of(id: CardId) = distinction(catalog.cards.getValue(id), catalog)
        assertEquals(Detail("Blue"), of(first))
        assertEquals(IdPart("5555"), of(second))
        assertNull(of(other))
    }

    @Test
    fun labelsEndWithWhatTellsThemApart() {
        val card = CardId.random()
        val catalog = base.main(one).addCard(card, bank, CardDetails("Debit", "0042"))
        val account = catalog.accounts.getValue(one)
        assertEquals("Example Bank · Main · EUR · ID 1111", accountLabel(account, catalog, "ID 1111"))
        assertEquals(
            "Example Bank · Debit · ends in 0042 · Blue",
            cardLabel(catalog.cards.getValue(card), catalog, "ends in 0042", "Blue"),
        )
    }
}
