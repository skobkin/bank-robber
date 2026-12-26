package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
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
    fun theSuggestedInstitutionOnlyComesFirst() {
        val names = { suggested: InstitutionId? -> accountChoices(two, null, suggested).map { it.name } }

        assertEquals(listOf("Drams", "More rubles", "Rubles", "Tenge", "Spare"), names(null))
        assertEquals(listOf("Spare", "Drams", "More rubles", "Rubles", "Tenge"), names(wallet))
    }

    @Test
    fun archivedAccountsAreNotOfferedExceptTheCurrentOne() {
        val archived = two.setAccountArchived(drams, true).setAccountArchived(tenge, true)

        assertEquals(listOf(drams, moreRubles, rubles, spare), accountChoices(archived, drams, null).map { it.id })
    }

    @Test
    fun cardsOfTheAccountComeFirstAndArchivedOnesOnlyIfChosen() {
        assertEquals(listOf(card, other), cardChoices(two, rubles, null).map { it.id })
        assertEquals(listOf(other), cardChoices(two.setCardArchived(card, true), rubles, null).map { it.id })
        assertEquals(listOf(card, other), cardChoices(two.setCardArchived(card, true), rubles, card).map { it.id })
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
