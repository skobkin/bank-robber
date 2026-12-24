package skobkin.bankrobber.ui.finance

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.InstitutionId

/** Two accounts and two cards that differ in nothing but their IDs. */
@RunWith(AndroidJUnit4::class)
class FinanceDuplicatesTest : FinanceUiTest() {
    private val firstAccount = AccountId("aaaa1111-0000-4000-8000-000000000001")
    private val secondAccount = AccountId("bbbb2222-0000-4000-8000-000000000002")
    private val firstCard = CardId("cccc3333-0000-4000-8000-000000000003")
    private val secondCard = CardId("dddd4444-0000-4000-8000-000000000004")

    private fun seedDuplicates() {
        val bank = InstitutionId.random()
        val card = CardDetails("Debit", "0042", setOf(firstAccount))
        seed {
            it.addInstitution(bank, "Example Bank", null)
                .account(firstAccount, bank, "Main", "EUR")
                .account(secondAccount, bank, "Main", "EUR")
                .addCard(firstCard, bank, card)
                .addCard(secondCard, bank, card)
        }
        openInstitution("Example Bank")
    }

    private fun awaitInDialog(text: String) = await(hasText(text) and hasAnyAncestor(isDialog()))

    private fun row(text: String) = hasText(text) and hasClickAction()

    @Test
    fun theInstitutionScreenAndTheCardFormTellThemApart() {
        seedDuplicates()
        await(row("EUR \u00b7 ID aaaa"))
        await(row("EUR \u00b7 ID bbbb"))
        await(row("ends in 0042 \u00b7 ID cccc"))
        await(row("ends in 0042 \u00b7 ID dddd"))

        tap(row("ends in 0042 \u00b7 ID cccc"))
        for (part in listOf("ID aaaa", "ID bbbb")) {
            await(hasText("Main \u00b7 EUR") and hasText(part) and isToggleable())
        }
    }

    @Test
    fun blockedDeletionOfTheInstitutionTellsThemApart() {
        seedDuplicates()
        tap("Delete")
        awaitInDialog("Example Bank \u00b7 Main \u00b7 EUR \u00b7 ID aaaa")
        awaitInDialog("Example Bank \u00b7 Main \u00b7 EUR \u00b7 ID bbbb")
        awaitInDialog("Example Bank \u00b7 Debit \u00b7 ends in 0042 \u00b7 ID cccc")
        awaitInDialog("Example Bank \u00b7 Debit \u00b7 ends in 0042 \u00b7 ID dddd")
    }

    @Test
    fun blockedDeletionOfAnAccountTellsItsCardsApart() {
        seedDuplicates()
        tap(row("EUR \u00b7 ID aaaa"))
        tap("Delete")
        awaitInDialog("Example Bank \u00b7 Debit \u00b7 ends in 0042 \u00b7 ID cccc")
        awaitInDialog("Example Bank \u00b7 Debit \u00b7 ends in 0042 \u00b7 ID dddd")
    }

    @Test
    fun blockedDeletionOfACurrencyTellsItsAccountsApart() {
        seedDuplicates()
        tapIcon("Back")
        tap("Currencies")
        tapIcon("Delete EUR")
        awaitInDialog("Example Bank \u00b7 Main \u00b7 EUR \u00b7 ID aaaa")
        awaitInDialog("Example Bank \u00b7 Main \u00b7 EUR \u00b7 ID bbbb")
    }
}
