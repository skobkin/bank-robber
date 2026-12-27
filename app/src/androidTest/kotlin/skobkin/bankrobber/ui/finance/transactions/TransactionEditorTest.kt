package skobkin.bankrobber.ui.finance.transactions

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material3.R as MaterialR
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionQuery
import java.math.BigDecimal
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The editor and the links, on the real activity and storage. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TransactionEditorTest : TransactionUiTestBase() {
    private val travel = AccountId.random()
    private val rubles = AccountId.random()
    private val card = CardId.random()
    private val drams = AccountId.random()

    @Before
    fun moreAccounts() = seed {
        it.account(travel, institution, "Travel", "KZT")
            .account(rubles, institution, "Rubles", "RUB")
            .account(drams, institution, "Cash", "AMD")
            .addCard(card, institution, CardDetails("Spare card"))
    }

    // The acceptance examples of the specification.

    @Test
    fun aForeignPurchaseFromANotificationStaysOneEntry() {
        val event = record()
        openEvent()
        tap("Create transaction")
        awaitText("New transaction")
        chip("Expense")
        type("Amount", "10 072,38")
        chooseAccount("Paid from account: not chosen", "Travel")
        tap("Card, original amount and texts")
        type("Original amount", "7 620")
        tap("Currency of Original amount: not chosen")
        pickCurrency("AMD")
        tap("Save for review")

        awaitText("Add another")
        val id = entries().single().id
        assertEquals(setOf(event), found(id).events)
        tap(hasText("Expense") and hasClickAction())
        tap("Edit")
        chip("Pending")
        tap("Approve")
        awaitText("Return to review")
        assertEquals(Settlement.PENDING, found(id).stored.transaction.settlement)

        tap("Edit")
        type("Amount", "10080.01")
        chip("Settled")
        tap("Save and approve again")
        awaitText("Return to review")
        assertEquals(Settlement.SETTLED, found(id).stored.transaction.settlement)

        val result = found(id).stored.transaction
        assertEquals(1, entries().size)
        assertEquals(Review.APPROVED, result.review)
        assertEquals(Side(travel, null, money("10080.01", "KZT")), result.primary)
        assertEquals(money("7620", "AMD"), result.original)
        assertNull(result.merchant)
    }

    @Test
    fun anAmbiguousCreditShowsItsGapUntilTheAccountIsChosen() {
        openTransactions()
        tap("New")
        chip("Income")
        type("Amount", "2 103,10")
        tap("Currency of Amount: not chosen")
        pickCurrency("RUB")
        tap("Save for review")

        await(hasText("Missing: account") and hasClickAction())
        tap(hasText("Missing: account") and hasClickAction())
        tap("Edit")
        chooseAccount("Received on account: not chosen", "Rubles")
        tap("Approve")

        awaitText("Return to review")
        val result = found(entries().single().id).stored.transaction
        assertEquals(Review.APPROVED, result.review)
        assertEquals(Side(rubles, null, money("2103.1", "RUB")), result.primary)
    }

    // Pasted amounts.

    @Test
    fun aPasteOverASelectedAmountIsAskedAndBlocksEveryAction() {
        val transfer = transfer()
        val revision = store(transfer, SaveAs.DRAFT).revision
        openEditor()
        paste("From amount", "1,234")
        awaitText(QUESTION)

        val actions = listOf(
            hasText("Same amount"),
            hasText("From account:", substring = true),
            hasText("To account:", substring = true),
            hasText("Expense") and isSelectable(),
            hasText("Income") and isSelectable(),
            hasText("Save draft"),
            hasText("Save for review"),
            hasText("Approve"),
        )
        for (action in actions) {
            tap(action and hasClickAction())
            rule.onNode(isDialog()).assertDoesNotExist()
            assertInput("From amount", "1,234")
            node(hasText(QUESTION)).assertIsDisplayed()
            assertEquals(revision, found(transfer.id.value).stored.revision)
        }
        rule.activityRule.scenario.recreate()
        awaitText(QUESTION)

        // Where a comma separates decimals, the field reads the same as this answer.
        tap(hasText(plain("1.234")) and hasClickAction() and !hasSetTextAction())
        awaitGone(hasText(QUESTION))
        tap("Save draft")
        awaitThat { found(transfer.id.value).stored.revision > revision }
        val result = found(transfer.id.value).stored.transaction
        assertEquals(BigDecimal("1.234"), result.primary.money.amount)
    }

    @Test
    fun theGroupedAnswerIsTheOtherAmount() {
        openTransactions()
        tap("New")
        type("Amount", "5")
        paste("Amount", "1,234")
        tap("1234")

        tap("Save draft")

        awaitThat { entries().size == 1 }
        assertEquals(BigDecimal("1234"), found(entries().single().id).stored.transaction.primary.money.amount)
    }

    // Accounts, currencies and cards.

    @Test
    fun anotherCurrencyIsDecidedInADialogThatShowsBothAmounts() {
        store(purchase(), SaveAs.DRAFT)
        openEditor()

        chooseAccount("account:", "Cash")
        awaitText("The account has another currency")
        awaitText("Entered amount: ${shown("10072.38", "KZT")}")
        awaitText("Original amount: ${shown("7620", "AMD")}")
        rule.activityRule.scenario.recreate()
        awaitText("The account has another currency")
        tapInDialog("Cancel")
        assertInput("Amount", plain("10072.38"))

        chooseAccount("account:", "Cash")
        tapInDialog("Keep the original and drop this amount")
        assertInput("Amount", "")
        tap("Save draft")

        awaitThat { entries().single().let { found(it.id).stored.transaction.primary.accountId == drams } }
        assertEquals(money("7620", "AMD"), found(entries().single().id).stored.transaction.original)
    }

    @Test
    fun aCardIsLinkedToTheAccountOnlyOnItsOwnConfirmation() {
        openTransactions()
        tap("New")
        chooseAccount("Account: not chosen", "Everyday")
        tap("Card, original amount and texts")
        tap("Card: not chosen")
        rule.activityRule.scenario.recreate()
        tap(hasText("Spare card", substring = true) and isSelectable())
        awaitText("This card is not linked to the account.")

        tap("Link card to account")
        awaitText("Link card to account?")
        rule.activityRule.scenario.recreate()
        awaitText("Link card to account?")
        assertEquals(emptySet<AccountId>(), catalog.cards.getValue(card).accountIds)
        tapInDialog("Link card to account")

        awaitGone(hasText("This card is not linked to the account."))
        assertEquals(setOf(tenge), catalog.cards.getValue(card).accountIds)
    }

    // Recreation.

    @Test
    fun pickersAndDialogsSurviveRecreation() {
        openTransactions()
        tap("New")
        type("Amount", "100")

        survives({ tap("Account: not chosen") }, "Account")
        survives({ tap("Currency of Amount: not chosen") }, "Search currency", close = { tapIcon("Close") })
        survives({ chip("Transfer") }, "Was this money paid or received?")
        survives({ tap("Change date") }, "OK")
        survives({ tap("Change time") }, "Time of day")
        survives({ tap("Approve") }, "Needed for approval", close = { tapInDialog("Keep editing") })
        survives({ tapIcon("Back") }, "Discard changes?")
        assertInput("Amount", "100")

        chip("Transfer")
        tapInDialog("Received (To)")
        survives({ chip("Expense") }, "Change the type?", close = { tapInDialog("Cancel") })
    }

    @Test
    fun aNotificationSaysThatTheFinancialDataIsNotAvailable() {
        record()
        runBlocking {
            (container.finance as SqliteFinanceRepository).close()
            File(app.noBackupFilesDir, "finance.db-journal").delete()
            File(app.noBackupFilesDir, "finance.db").writeText("This is not a database. ".repeat(100))
            container.finance.retry()
        }
        openEvent()

        awaitText("Financial data cannot be read")
        node(hasText("Retry") and hasClickAction()).assertIsDisplayed()
        awaitGone(hasText("Create transaction"))
    }

    @Test
    fun aNotificationSaysWhyNothingCanBeCreatedInAReadOnlyCatalog() {
        record()
        damage("institutions", institution.value)
        openEvent()

        awaitText("Financial data is read-only")
        for (action in listOf("Create transaction", "Link to existing")) {
            node(hasText(action) and hasClickAction()).assertIsNotEnabled()
        }
    }

    // Saving.

    @Test
    fun discardingLeavesTheStoredEntryAlone() {
        val purchase = purchase()
        val revision = store(purchase, SaveAs.DRAFT).revision
        openEditor()
        type("Merchant text", "Changed")

        tapIcon("Back")
        tapInDialog("Discard")

        awaitText("Edit")
        assertEquals(revision, found(purchase.id.value).stored.revision)
    }

    @Test
    fun aDoubleTapStoresOneEntry() {
        openTransactions()
        tap("New")
        type("Amount", "5")
        val click = node(hasText("Save draft") and hasClickAction()).fetchSemanticsNode()
            .config[SemanticsActions.OnClick].action!!

        rule.runOnUiThread {
            click()
            click()
        }

        awaitText("Transactions")
        awaitThat { entries().size == 1 }
    }

    @Test
    fun aStaleSaveShowsBothValuesAndDecidesNothingByItself() {
        val purchase = purchase()
        val revision = store(purchase, SaveAs.DRAFT).revision
        openEditor()
        type("Merchant text", "Mine")
        store(purchase.copy(merchant = "Theirs"), SaveAs.KEEP, base = revision)

        tap("Save draft")
        awaitText("This transaction changed in the meantime")
        rule.activityRule.scenario.recreate()
        awaitText("This transaction changed in the meantime")
        tapInDialog("Keep my changes on the new version")

        awaitText("Both versions changed these fields")
        rule.activityRule.scenario.recreate()
        awaitText("Both versions changed these fields")
        await(hasText("Mine: Mine") and isSelectable())
        await(hasText("Stored: Theirs") and isSelectable())
        rule.onNode(hasText("Use these choices") and hasClickAction()).assertIsNotEnabled()
        tap(hasText("Mine: Mine") and isSelectable())
        tap(hasText("Use these choices") and hasClickAction())
        tapInDialog("OK")

        assertEquals("Theirs", stored(purchase).merchant)
        tap("Save draft")
        awaitThat { stored(purchase).merchant == "Mine" }
    }

    // Links.

    @Test
    fun oneNotificationSupportsTwoEntriesThatCanBeUnlinked() {
        val event = record()
        openEvent()
        tap("Create transaction")
        tap("Save draft")
        awaitText("Add another")
        tap("Add another")
        tap("Save draft")
        awaitThat { entries().size == 2 }
        for (entry in entries()) assertEquals(setOf(event), found(entry.id).events)

        rule.onAllNodes(hasText("Unlink") and hasClickAction())[0].performScrollTo().performClick()
        awaitText("Unlink this transaction?")
        rule.activityRule.scenario.recreate()
        tapInDialog("Unlink")

        awaitThat { entries().count { found(it.id).events.isEmpty() } == 1 }
        assertEquals(2, entries().size)
    }

    @Test
    fun anExistingEntryIsLinkedFromTheNotification() {
        val event = record()
        val purchase = purchase()
        store(purchase)
        openEvent()

        tap("Link to existing")
        awaitText("Link to existing")
        tap(row())

        await(hasText("Expense") and hasClickAction())
        assertEquals(setOf(event), found(purchase.id.value).events)
        tap("Link to existing")
        awaitText("Already linked")
    }

    @Test
    fun aNotificationIsAttachedFromTheTransaction() {
        val event = record()
        val purchase = purchase()
        store(purchase)
        openTransactions()
        tap(row())

        tap("Link notification")
        awaitText("Link notification")
        tap(hasText(TITLE) and hasClickAction())

        await(hasText(TEXT) and hasClickAction())
        assertEquals(setOf(event), found(purchase.id.value).events)
    }

    @Test
    fun theSourceTextIsShownButNeverFilledIn() {
        record()
        openEvent()
        tap("Create transaction")

        tap("Show source text")

        awaitText("$TITLE\n$TEXT")
        assertInput("Amount", "")
        tap("Card, original amount and texts")
        assertInput("Merchant text", "")
        assertInput("Notes", "")
    }

    // What happens behind the editor.

    @Test
    fun anEntryDeletedElsewhereBecomesANewOneOnlyOnRequest() {
        val purchase = purchase()
        val revision = store(purchase, SaveAs.DRAFT).revision
        openEditor()
        type("Merchant text", "Changed")
        runBlocking { container.transactions.delete(purchase.id, revision) }

        tap("Save draft")
        awaitText(GONE)
        rule.activityRule.scenario.recreate()
        awaitText(GONE)
        tapInDialog("Cancel")
        assertInput("Merchant text", "Changed")
        assertEquals(emptyList<TransactionEntry.Readable>(), entries())

        tap("Save draft")
        tapInDialog("Make it a new transaction")
        awaitGone(isDialog())
        assertInput("Merchant text", "Changed")
        assertEquals(emptyList<TransactionEntry.Readable>(), entries())
        tap("Save draft")

        awaitThat { entries().size == 1 }
        val result = found(entries().single().id).stored.transaction
        assertNotEquals(purchase.id, result.id)
        assertEquals("Changed", result.merchant)
        assertEquals(purchase.primary, result.primary)
        assertEquals(purchase.original, result.original)
        assertEquals(TransactionLookup.Missing, find(purchase))

        // The new entry is shown, and the screen of the deleted one is gone from below it.
        awaitText("Send to review")
        await(hasText("Merchant text") and hasText("Changed"))
        tapIcon("Back")
        await(row("Changed"))
    }

    @Test
    fun anEntryThatBecomesUnreadableKeepsTheInputAndIsNotOverwritten() {
        val purchase = purchase()
        store(purchase, SaveAs.DRAFT)
        openEditor()
        type("Merchant text", "Changed")
        damage("transactions", purchase.id.value)

        tap("Save draft")

        awaitText("The stored transaction cannot be read, so nothing was saved. Your input is still here.")
        tapInDialog("OK")
        assertInput("Merchant text", "Changed")
        assertEquals(TransactionLookup.Unreadable, find(purchase))
    }

    @Test
    fun aCurrencyMadeFromThePickerGoesToTheAmountThatAskedForIt() {
        openTransactions()
        tap("New")
        type("Amount", "5")
        tap("Currency of Amount: not chosen")
        tapInDialog("Add custom currency")
        awaitText("New currency")
        type("Code", "PTS")
        type("Name", "Points")
        type("Decimal places", "0")
        tap("Save")

        awaitText("Currency of Amount: PTS")
        assertInput("Amount", "5")
        tap("Save draft")

        awaitThat { entries().size == 1 }
        assertEquals(money("5", "PTS"), found(entries().single().id).stored.transaction.primary.money)
    }

    @Test
    fun theDateAndTheTimeAreChosenInTheZoneOfTheEntry() {
        val purchase = purchase()
        store(purchase, SaveAs.DRAFT)
        openEditor()

        tap("Change date")
        pickDay(LocalDate.of(2026, 5, 15))
        tap("Change time")
        enterTime("11", "45")
        tap("Save draft")

        awaitThat { stored(purchase).occurrence != purchase.occurrence }
        assertEquals(yerevan(15, 11, 45), stored(purchase).occurrence)
    }

    @Test
    fun anImpossibleTimeCannotBeConfirmed() {
        store(purchase(), SaveAs.DRAFT)
        openEditor()
        tap("Change time")
        awaitText("Time of day")
        val ok = hasText("OK") and hasClickAction() and hasAnyAncestor(isDialog())

        typeTime(MaterialR.string.m3c_time_picker_hour_text_field, "25")
        rule.onNode(ok).assertIsNotEnabled()

        // An hour of a 12-hour and of a 24-hour clock.
        typeTime(MaterialR.string.m3c_time_picker_hour_text_field, "11")
        rule.onNode(ok).assertIsEnabled()
    }

    @Test
    fun aClearedTimeIsSetByChoosingDateAndTime() {
        openTransactions()
        tap("New")
        tap("Clear time")
        awaitText("Time: Not set")

        tap("Set date and time")
        // Without a time there is no chosen month, so the picker shows the current one.
        val day = LocalDate.now().withDayOfMonth(1)
        pickDay(day)
        enterTime("9", "05")
        tap("Save draft")

        awaitThat { entries().size == 1 }
        val result = checkNotNull(found(entries().single().id).stored.transaction.occurrence)
        val local = day.atTime(9, 5).atZone(ZoneId.of(result.zone))
        assertEquals(local.toInstant().toEpochMilli(), result.at)
    }

    // Large font and keyboard.

    @Test
    fun theSaveButtonsStayReachableWithALargeFontAndTheKeyboardOpen() {
        useLargeFont()
        openTransactions()
        tap("New")

        tap(field("Amount"))
        awaitThat { keyboardShown() }

        for (action in listOf("Save draft", "Save for review", "Approve")) {
            node(hasText(action) and hasClickAction()).assertIsDisplayed()
        }
    }

    @Test
    fun afterAPickerTheKeyboardStaysClosedAndTheSaveButtonsStayWhereTheyWere() {
        openTransactions()
        tap("New")
        val save = hasText("Save draft") and hasClickAction()
        awaitText("Save draft")
        fun place() = rule.onNode(save).fetchSemanticsNode().boundsInWindow
        val before = place()

        tap(field("Amount"))
        awaitThat { keyboardShown() }
        awaitThat { place() != before }
        chooseAccount("Account: not chosen", "Travel")
        awaitGone(isDialog())
        // The keyboard used to come back within half a second.
        Thread.sleep(1_000)
        rule.waitForIdle()

        assertFalse(keyboardShown())
        assertEquals(before, place())
    }

    private fun keyboardShown() = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun pickDay(day: LocalDate) {
        tap(hasText(pickerDay(day), substring = true) and hasClickAction())
        tapInDialog("OK")
    }

    /** The picker takes the hour and then the minute, in the half of the day it opened with. */
    private fun enterTime(hour: String, minute: String) {
        awaitText("Time of day")
        typeTime(MaterialR.string.m3c_time_picker_hour_text_field, hour)
        typeTime(MaterialR.string.m3c_time_picker_minute_text_field, minute)
        tapInDialog("OK")
    }

    /** Types into the field of the time picker that Material names by [field]. */
    private fun typeTime(field: Int, value: String) {
        rule.onNode(hasContentDescription(rule.activity.getString(field)) and hasSetTextAction())
            .performTextReplacement(value)
        rule.waitForIdle()
    }

    private fun yerevan(day: Int, hour: Int, minute: Int) = Occurrence(
        LocalDateTime.of(2026, 5, day, hour, minute).toInstant(ZoneOffset.ofHours(4)).toEpochMilli(),
        14_400,
        "Asia/Yerevan",
    )

    private fun assertInput(label: String, text: String) = assertEquals(
        text,
        node(field(label)).fetchSemanticsNode().config[SemanticsProperties.EditableText].text,
    )

    private fun entries(): List<TransactionEntry.Readable> = runBlocking {
        container.transactions.page(TransactionQuery(), null, 10).entries.map { it as TransactionEntry.Readable }
    }

    private val TransactionEntry.Readable.id get() = stored.transaction.id.value

    private fun found(id: String) = runBlocking {
        container.transactions.find(skobkin.bankrobber.finance.transactions.TransactionId(id))
    } as TransactionLookup.Found

    private fun transfer(): Transaction = purchase().copy(
        type = TransactionType.TRANSFER,
        primary = Side(drams, null, money("100", "AMD")),
        destination = Side(travel, null, money("20", "KZT")),
        original = PartialMoney.NONE,
    )

    private fun openEvent() {
        tap("History")
        tap(hasText(TITLE) and hasClickAction())
    }

    private fun openEditor() {
        openTransactions()
        tap(hasText("All") and isSelectable())
        tap(row())
        tap("Edit")
        awaitText("Edit transaction")
    }

    private fun chip(text: String) = tap(hasText(text) and isSelectable())

    private fun chooseAccount(button: String, name: String) {
        tap(hasText(button, substring = true) and hasClickAction())
        tap(hasText(name, substring = true) and isSelectable())
    }

    private fun pickCurrency(code: String) = tap(hasText(code, substring = true) and isSelectable())

    /** Opens something, recreates the activity, finds it still open and closes it. */
    private fun survives(open: () -> Unit, shown: String, close: () -> Unit = { tapInDialog("Cancel") }) {
        open()
        awaitText(shown)
        rule.activityRule.scenario.recreate()
        awaitText(shown)
        close()
        awaitGone(isDialog())
    }

    /** Selects all of the field and pastes over it, with the keys that do so. */
    private fun paste(label: String, text: String) {
        rule.runOnUiThread {
            rule.activity.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("amount", text))
        }
        tap(field(label))
        node(field(label)).performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.A) }
            withKeyDown(Key.CtrlLeft) { pressKey(Key.V) }
        }
        rule.waitForIdle()
    }

    private companion object {
        const val QUESTION = "The pasted text can mean two amounts. Which one is it?"
        const val GONE = "This transaction was deleted elsewhere. Your input is still here. It is stored only if " +
            "you make it a new transaction and save that."
    }
}
