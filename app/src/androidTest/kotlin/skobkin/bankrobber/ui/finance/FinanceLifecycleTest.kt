package skobkin.bankrobber.ui.finance

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.InstitutionId

@RunWith(AndroidJUnit4::class)
class FinanceLifecycleTest : FinanceUiTest() {
    private val institution = InstitutionId.random()
    private val everyday = AccountId.random()
    private val old = AccountId.random()
    private val card = CardId.random()

    @Test
    fun archivingAnInstitutionKeepsTheStateOfItsChildren() {
        seed {
            it.addInstitution(institution, "Example Bank", null)
                .account(everyday, institution, "Everyday", "EUR")
                .account(old, institution, "Old", "USD")
                .setAccountArchived(old, true)
                .addCard(card, institution, CardDetails("Travel"))
        }
        openInstitution("Example Bank")
        tap("Archive")
        tapInDialog("Archive")
        awaitText(
            "This institution is archived, so it is hidden from the active list. Restore it to add accounts or cards.",
        )
        tapIcon("Back")
        awaitText("All institutions are archived.")
        awaitGone(hasText("Example Bank"))

        tap("Archived")
        tap("Example Bank")
        tap("Restore")
        awaitText("Archive")
        awaitText("Everyday")
        awaitText("Travel")
        awaitGone(hasText("Old"))

        assertFalse(catalog.institutions.getValue(institution).archived)
        assertFalse(catalog.accounts.getValue(everyday).archived)
        assertTrue(catalog.accounts.getValue(old).archived)
        assertFalse(catalog.cards.getValue(card).archived)
        tapIcon("Back")
        tap("Active")
        awaitText("Example Bank")
    }

    @Test
    fun deletionIsBlockedUntilNothingDependsOnIt() {
        seed {
            it.addInstitution(institution, "Example Bank", null)
                .account(everyday, institution, "Everyday", "EUR")
                .addCard(card, institution, CardDetails("Travel", "0042", setOf(everyday)))
        }
        val accountName = "Example Bank \u00b7 Everyday \u00b7 EUR"
        val cardName = "Example Bank \u00b7 Travel \u00b7 ends in 0042"

        openFinance()
        tap("Currencies")
        tapIcon("Delete EUR")
        awaitText("EUR cannot be deleted")
        awaitText(accountName)
        tapInDialog("OK")
        tapIcon("Back")

        tap("Example Bank")
        tap("Delete")
        awaitText("Cannot delete yet")
        awaitText(accountName)
        awaitText(cardName)
        tapInDialog("OK")

        tap("Everyday")
        tap("Delete")
        awaitText("Cannot delete yet")
        awaitText(cardName)
        tapInDialog("OK")
        tapIcon("Back")

        tap("Travel")
        tap("Delete")
        awaitText("Delete this card?")
        tapInDialog("Cancel")
        assertEquals(1, catalog.cards.size)
        tap("Delete")
        tapInDialog("Delete")
        awaitThat { catalog.cards.isEmpty() }

        tap("Everyday")
        tap("Delete")
        awaitText("Delete this account?")
        tapInDialog("Delete")
        awaitThat { catalog.accounts.isEmpty() }
        // The account form also has a Delete, and may still be leaving.
        awaitGone(field("Name"))
        awaitText("Add account")

        tap("Delete")
        awaitText("Delete this institution?")
        assertEquals(1, catalog.institutions.size)
        tapInDialog("Delete")
        awaitText("Add institution")
        assertTrue(catalog.institutions.isEmpty())
    }

    @Test
    fun namesakesDifferByTheirCountsAndSameNamedAccountsByCurrency() {
        val namesake = InstitutionId.random()
        val dollars = AccountId.random()
        seed {
            it.addInstitution(institution, "Example Bank", null)
                .account(everyday, institution, "Everyday", "EUR")
                .account(dollars, institution, "Everyday", "USD")
                .addInstitution(namesake, "Example Bank", null)
        }

        openFinance()
        awaitText("2 accounts, 0 cards")
        awaitText("0 accounts, 0 cards")

        tap(hasText("2 accounts, 0 cards") and hasClickAction())
        tap("Add card")
        await(hasText("Everyday \u00b7 EUR") and isToggleable())
        await(hasText("Everyday \u00b7 USD") and isToggleable())
        tapIcon("Back")

        tap("Delete")
        await(hasText("Example Bank \u00b7 Everyday \u00b7 EUR") and hasAnyAncestor(isDialog()))
        await(hasText("Example Bank \u00b7 Everyday \u00b7 USD") and hasAnyAncestor(isDialog()))
    }
}
