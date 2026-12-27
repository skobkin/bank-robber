package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import skobkin.bankrobber.R
import org.junit.Test
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.card
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.moreRubles
import skobkin.bankrobber.finance.transactions.rubles
import skobkin.bankrobber.finance.transactions.tenge

private val wallet = InstitutionId("50000000-0000-0000-0000-000000000001")
private val spare = AccountId("50000000-0000-0000-0000-000000000002")
private val other = CardId("50000000-0000-0000-0000-000000000003")

class EditorChoicesTest {
    private val two = catalog()
        .addInstitution(wallet, "Example Wallet", null)
        .addAccount(spare, wallet, AccountDetails("Spare", amd))
        .addCard(other, wallet, CardDetails("Another card"))

    @Test
    fun withoutACurrencyTheLineSaysThatItIsMissingAndRepeatsNoNumber() {
        assertEquals(
            AmountLine(R.string.transaction_amount_no_currency_yet, null),
            amountLine("100", "100", null, currencyChosen = false),
        )
        // What was read another way than it looks is still told.
        assertEquals(
            AmountLine(R.string.transaction_amount_read_no_currency, "1234"),
            amountLine("1 234", "1234", null, currencyChosen = false),
        )
        assertNull(amountLine("100", "100", "KZT", currencyChosen = true))
        assertEquals(
            AmountLine(R.string.transaction_amount_read, "1234 KZT"),
            amountLine("1 234", "1234", "KZT", currencyChosen = true),
        )
        // A currency that cannot be shown is not a missing one.
        assertEquals(AmountLine(R.string.transaction_amount_read, "100"), amountLine("100", "100", null, true))
    }

    @Test
    fun theSuggestedInstitutionOnlyComesFirst() {
        val names = { suggested: InstitutionId? -> accountChoices(two, emptySet(), suggested).map { it.name } }

        assertEquals(listOf("Drams", "More rubles", "Rubles", "Tenge", "Spare"), names(null))
        assertEquals(listOf("Spare", "Drams", "More rubles", "Rubles", "Tenge"), names(wallet))
    }

    @Test
    fun archivedAccountsAreNotOfferedExceptThoseTheEntryHas() {
        val archived = two.setAccountArchived(drams, true).setAccountArchived(tenge, true)
        fun offered(kept: Set<AccountId>) = accountChoices(archived, kept, null).map { it.id }

        assertEquals(listOf(moreRubles, rubles, spare), offered(emptySet()))
        assertEquals(listOf(drams, moreRubles, rubles, spare), offered(setOf(drams)))
        assertEquals(listOf(drams, moreRubles, rubles, tenge, spare), offered(setOf(drams, tenge)))
    }

    @Test
    fun cardsOfTheAccountComeFirstAndArchivedOnesOnlyIfTheEntryHasThem() {
        val archived = two.setCardArchived(card, true)
        assertEquals(listOf(card, other), cardChoices(two, rubles, emptySet()).map { it.id })
        assertEquals(listOf(other), cardChoices(archived, rubles, emptySet()).map { it.id })
        assertEquals(listOf(card, other), cardChoices(archived, rubles, setOf(card)).map { it.id })
    }

    @Test
    fun saveButtonsFollowTheStateOfTheEntry() {
        fun options(review: Review?, changed: Boolean = false) = saveOptions(review, changed).map { it.saveAs }
        val all = listOf(SaveAs.DRAFT, SaveAs.NEEDS_REVIEW, SaveAs.APPROVED)

        assertEquals(all, options(null))
        assertEquals(all, options(Review.DRAFT, true))
        assertEquals(listOf(SaveAs.KEEP, SaveAs.APPROVED), options(Review.NEEDS_REVIEW, true))
        assertEquals(listOf(SaveAs.KEEP), options(Review.APPROVED))
        assertEquals(listOf(SaveAs.APPROVED, SaveAs.NEEDS_REVIEW), options(Review.APPROVED, true))
        assertEquals(listOf(SaveAs.KEEP), options(Review.IGNORED, true))
    }
}
