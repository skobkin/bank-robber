package skobkin.bankrobber.ui.finance

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.InstitutionId
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class FinanceFormTest : FinanceUiTest() {
    private val institution = InstitutionId.random()
    private val everyday = AccountId.random()
    private val savings = AccountId.random()

    @Test
    fun cardKeepsDigitsAliasesAndLinksToTwoCurrencies() {
        seed {
            it.addInstitution(institution, "Example Bank", null)
                .account(everyday, institution, "Everyday", "EUR")
                .account(savings, institution, "Savings", "USD")
        }
        openInstitution("Example Bank")
        tap("Add card")
        type("Name", "Travel")
        type("Last four digits (optional)", "0042")
        val everydayBox = hasText("Everyday \u00b7 EUR") and isToggleable()
        val savingsBox = hasText("Savings \u00b7 USD") and isToggleable()
        tap(everydayBox)
        tap(savingsBox)
        tap("Optional details")
        tap("Add alias")

        tap("Save")
        await(field("Alias 1") and hasError("An alias cannot be empty. Fill it in or remove it."))

        type("Alias 1", "*0042")
        tap("Add alias")
        type("Alias 2", "*0042")
        tap("Save")
        await(field("Alias 2") and hasError("\u201c*0042\u201d is entered twice"))

        type("Alias 2", "Travel card")
        awaitGone(anyError)
        tap("Save")
        awaitText("ends in 0042")
        val card = catalog.cards.values.single()
        assertEquals("0042", card.lastFour)
        assertEquals(setOf(everyday, savings), card.accountIds)
        assertEquals(listOf("*0042", "Travel card"), card.aliases)

        tap("Travel")
        await(everydayBox and isOn())
        tap(savingsBox)
        await(savingsBox and isOff())
        tapIcon("Remove alias 1")
        tap("Add alias")
        type("Alias 2", "Virtual")
        tap("Save")
        awaitText("Accounts")

        val edited = catalog.cards.values.single()
        assertEquals(setOf(everyday), edited.accountIds)
        assertEquals(listOf("Travel card", "Virtual"), edited.aliases)
        assertEquals("0042", edited.lastFour)
        assertEquals(2, catalog.accounts.size)
    }

    @Test
    fun refusedSaveScrollsToTheFieldAtFault() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add card")
        tap("Optional details")
        repeat(6) { tap("Add alias") }
        repeat(6) { type("Alias ${it + 1}", "*000$it") }
        type("Notes (optional)", "Synthetic notes")
        rule.onNode(field("Name")).assertIsNotDisplayed()

        // The save action is in the top bar, so tapping it scrolls nothing by itself.
        tap("Save")

        await(field("Name") and hasError("Enter a name"))
        awaitThat { rule.onNode(field("Name")).isDisplayed() }
        await(field("Name") and isFocused())
        rule.waitForIdle()
        rule.onNode(field("Name")).assertIsDisplayed()
    }

    @Test
    fun refusedSaveWithoutAFieldAtFaultLeavesTheTextFields() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add account")
        type("Name", "Everyday")
        tap("Optional details")
        repeat(6) { tap("Add alias") }
        repeat(6) { type("Alias ${it + 1}", "*000$it") }
        type("Notes (optional)", "Synthetic notes")
        val currency = hasText("Choose currency") and hasError("Choose a currency")

        tap("Save")

        await(currency)
        // Waited for, because waitForIdle may return while the closing keyboard still resizes the form.
        awaitThat { isWhole(currency) && isWhole(hasText("Choose a currency")) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction() and isFocused()).assertDoesNotExist()
    }

    /** Displayed, and not cut off where the form scrolls. */
    private fun isWhole(matcher: SemanticsMatcher): Boolean = rule.onNode(matcher).run {
        isDisplayed() && fetchSemanticsNode().run { boundsInRoot.height.roundToInt() >= size.height }
    }

    @Test
    fun refusedDigitsStayReportedButDoNotTakeTheFocus() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add card")
        type("Name", "Travel")
        tap("Optional details")
        tap("Add alias")
        val digits = "Last four digits (optional)"
        val refused = field(digits) and
            hasError("Not taken over. Enter only the last four digits, never the full card number.")
        type(digits, "4111111111111111")
        await(refused)

        tap("Save")

        await(field("Alias 1") and isFocused())
        rule.waitForIdle()
        rule.onNode(refused).assertExists()

        type("Alias 1", "*0042")
        type(digits, "4111111111111111")
        seed { it.setInstitutionArchived(institution, true) }
        tap("Save")

        awaitText("The institution is archived. Restore it first.")
        awaitGone(hasSetTextAction() and isFocused())
        rule.onNode(refused).assertExists()
        assertTrue(catalog.cards.isEmpty())
    }

    @Test
    fun removingAnAliasLeavesTheTextFields() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add account")
        tap("Optional details")
        repeat(3) { tap("Add alias") }
        type("Alias 1", "*1234")
        type("Alias 3", "Main")
        type("Alias 2", "Salary")
        await(field("Alias 2") and isFocused())

        tapIcon("Remove alias 1")

        // What is typed next must not end up in the alias that moved up.
        await(field("Alias 2") and hasText("Main"))
        rule.onNode(hasSetTextAction() and isFocused()).assertDoesNotExist()
    }

    @Test
    fun aFieldOfOneLineShowsAllOfAPastedText() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add card")
        type("Name", "Travel\ncard\n")
        await(field("Name") and hasText("Travel card"))
        tap("Optional details")
        tap("Add alias")
        type("Alias 1", "*0042\n")
        await(field("Alias 1") and hasText("*0042"))
        type("Notes (optional)", "One\nTwo")
        tap("Save")
        awaitText("Accounts")

        val card = catalog.cards.values.single()
        assertEquals("Travel card", card.name)
        assertEquals(listOf("*0042"), card.aliases)
        assertEquals("One\nTwo", card.notes)
    }

    @Test
    fun shortenedNotesAreNoLongerOfferedToCollapse() {
        seed { it.addInstitution(institution, "Example Bank", List(8) { line -> "Line $line" }.joinToString("\n")) }
        openInstitution("Example Bank")
        tap("Show more")
        awaitText("Show less")

        tap("Edit")
        type("Notes (optional)", "Short")
        tap("Save")

        awaitGone(field("Notes (optional)"))
        awaitText("Short")
        awaitGone(hasText("Show less") or hasText("Show more"))
    }

    @Test
    fun hugeTextsInTheSearchFieldsAreCut() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Choose apps")
        assertCut("Search by name or package")
        tapIcon("Add package name")
        assertCut("Package name")
        tapInDialog("Cancel")
        tapIcon("Back")

        tap("Add account")
        tap("Choose currency")
        assertCut("Search currency")
    }

    /** A text as long as this one would not fit into saved state many times over. */
    private fun assertCut(label: String) {
        type(label, "x".repeat(20_000))
        val kept = rule.onNode(field(label)).fetchSemanticsNode().config[SemanticsProperties.EditableText].length
        assertTrue("$label keeps $kept characters", kept in 1..1_000)
    }

    @Test
    fun customCurrencyIsMadeFromTheAccountFormAndSelectedThere() {
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add account")
        type("Name", "Tokens")
        tap("Choose currency")
        tapInDialog("Add custom currency")
        type("Code", "eur")
        type("Name", "Test coin")
        type("Decimal places", "8")
        tap("Save")
        await(field("Code") and hasError("EUR is on the ISO list. Choose it as the currency of an account instead."))

        type("Code", "tst")
        rule.activityRule.scenario.recreate()
        await(field("Name") and hasText("Test coin"))
        tap("Save")

        awaitText("Currency: TST \u00b7 Test coin")
        node(field("Name") and hasText("Tokens")).assertIsDisplayed()
        tap("Save")
        awaitText("Accounts")

        val currency = catalog.currencies.values.single()
        assertEquals("TST", currency.code)
        val account = catalog.accounts.values.single()
        assertEquals("Tokens", account.name)
        assertEquals(currency.id, account.currencyId)
    }

    @Test
    fun currencyMadeFromTheListReturnsThere() {
        openFinance()
        tap("Currencies")
        tapIcon("Add custom currency")
        type("Code", "tst")
        type("Name", "Test coin")
        type("Decimal places", "2")
        tap("Save")

        await(hasContentDescription("Delete TST"))
        tapIcon("Back")
        awaitText("Add institution")
    }

    @Test
    fun invalidInputIsReportedAtItsField() {
        openFinance()
        tap("Add institution")
        tap("Save")
        await(field("Name") and hasError("Enter a name"))
        type("Name", "Example Bank")
        awaitGone(anyError)
        tap("Save")

        tap("Add account")
        type("Name", "Everyday")
        tap("Save")
        await(hasText("Choose currency") and hasError("Choose a currency"))
        tap("Choose currency")
        type("Search currency", "EUR")
        tap(hasText("EUR") and isSelectable())
        awaitGone(anyError)
        tapIcon("Back")
        tapInDialog("Discard")

        tap("Add card")
        type("Name", "Travel")
        type("Last four digits (optional)", "123")
        tap("Save")
        await(
            field("Last four digits (optional)") and
                hasError("Enter exactly four digits, or leave the field empty"),
        )
        assertTrue(catalog.accounts.isEmpty())
        assertTrue(catalog.cards.isEmpty())
    }

    @Test
    fun leavingWithUnsavedChangesAsksFirst() {
        openFinance()
        tap("Add institution")
        type("Name", "Draft Bank")

        rule.activityRule.scenario.recreate()
        await(field("Name") and hasText("Draft Bank"))

        systemBack()
        awaitText("Discard changes?")
        tapInDialog("Cancel")
        await(field("Name") and hasText("Draft Bank"))

        tapIcon("Back")
        tapInDialog("Discard")
        awaitText("Add institution")
        assertTrue(catalog.institutions.isEmpty())
    }

    @Test
    fun aDiscardedFormIsNotSavedWhileItFadesOut() {
        openFinance()
        tap("Add institution")
        type("Name", "Draft Bank")
        tapIcon("Back")
        awaitText("Discard changes?")

        rule.mainClock.autoAdvance = false
        rule.onNode(hasText("Discard") and hasClickAction()).performClick()
        rule.mainClock.advanceTimeBy(200)
        // The form is still there and lies above the list.
        rule.onNode(hasText("Save") and hasClickAction()).performClick()
        // The arrow of the list is at the same place.
        rule.onAllNodes(hasContentDescription("Back")).onFirst().performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNode(hasText("Discard changes?")).assertDoesNotExist()
        rule.mainClock.autoAdvance = true

        awaitGone(field("Name"))
        // Waits for a change that may still be on its way.
        seed { it }
        assertEquals(emptyList<String>(), catalog.institutions.values.map { it.name })
    }
}
