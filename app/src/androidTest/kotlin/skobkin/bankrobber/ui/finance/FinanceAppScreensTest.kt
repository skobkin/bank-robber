package skobkin.bankrobber.ui.finance

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.StorageProblem
import java.io.File
import java.util.UUID

/** The finance screens next to the collector's own: app selection, history and export. */
@RunWith(AndroidJUnit4::class)
class FinanceAppScreensTest : FinanceUiTest() {
    @Test
    fun linkedAppSaysWhetherItIsCollectedAndLinkingLeavesTheSelectionAlone() {
        val institution = InstitutionId.random()
        seed { it.addInstitution(institution, "Example Bank", null).linkPackage(institution, SETTINGS_APP) }
        val row = hasText(SETTINGS_APP) and isToggleable()

        openInstitution("Example Bank")
        awaitText("Not selected for collection, so its notifications are not recorded.")
        tapIcon("Back")
        tapIcon("Back")

        tap("Select apps")
        type("Search by name or package", SETTINGS_APP)
        await(row and isOff())
        tap(row)
        await(row and isOn())
        tapIcon("Back")

        openInstitution("Example Bank")
        awaitText("Collection is turned off, so its notifications are not recorded.")
        tap("Choose apps")
        awaitText(EXPLANATION)
        type("Search by name or package", SETTINGS_APP)
        await(row and isOn())
        // It would leave no room for the matches next to the keyboard.
        rule.onNode(hasText(EXPLANATION)).assertDoesNotExist()
        tap(row)
        await(row and isOff())
        tapIcon("Back")

        awaitText("No apps. Choose the apps that notify you about this institution.")
        assertEquals(emptySet<String>(), catalog.institutions.getValue(institution).packages)
        assertEquals(setOf(SETTINGS_APP), container.settings.settings.value?.selectedPackages)
    }

    @Test
    fun tapsOnAScreenThatFadesOutChangeNothing() {
        val institution = InstitutionId.random()
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Choose apps")
        type("Search by name or package", SETTINGS_APP)
        tapWhileLeaving(hasText(SETTINGS_APP) and isToggleable())
        assertEquals(emptySet<String>(), catalog.institutions.getValue(institution).packages)

        seed { it.setInstitutionArchived(institution, true) }
        tapWhileLeaving(hasText("Restore") and hasClickAction())
        assertTrue(catalog.institutions.getValue(institution).archived)
    }

    /** Goes back and taps what is still there, above the next screen, before the fade has ended. */
    private fun tapWhileLeaving(matcher: SemanticsMatcher) {
        node(matcher)
        rule.mainClock.autoAdvance = false
        rule.onNode(hasContentDescription("Back")).performClick()
        rule.mainClock.advanceTimeBy(200)
        rule.onNode(matcher).performClick()
        rule.mainClock.autoAdvance = true
        awaitGone(matcher)
        // Waits for a change that may still be on its way.
        seed { it }
    }

    @Test
    fun aSearchStartsAtItsFirstMatch() {
        seed {
            (10..60).fold(it) { next, number -> next.addInstitution(InstitutionId.random(), "Bank $number", null) }
        }
        openFinance()
        awaitText("Bank 10")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Bank 60"))
        rule.onNode(hasText("Bank 10")).assertDoesNotExist()

        type("Search names and notes", "Bank")

        rule.onNode(hasText("Bank 10")).assertIsDisplayed()
    }

    @Test
    fun existingScreensOpenFromTheDashboardAndReturn() {
        tap("Select apps")
        await(hasText("Search by name or package") and hasSetTextAction())
        tapIcon("Back")
        tap("History")
        awaitText("Clear all")
        tapIcon("Back")
        tap("Export")
        awaitText("All events")
        tapIcon("Back")
        awaitText(FINANCE)
    }

    @Test
    fun brokenStorageCanBeErasedWithoutTouchingTheHistory() {
        runBlocking {
            container.events.deleteAll()
            container.events.append(event())
        }
        breakStorage()
        try {
            openFinance()
            awaitText("Financial data cannot be read")
            awaitText("Retry")
            erase()
            awaitText("Add institution")
            tapIcon("Back")
            tap("History")
            awaitText(TITLE)
        } finally {
            runBlocking { container.events.deleteAll() }
        }
    }

    @Test
    fun screensOfAnErasedInstitutionLeaveForTheList() {
        for (openForm in listOf(false, true)) {
            val institution = InstitutionId.random()
            seed { it.addInstitution(institution, "Example Bank", null) }
            openInstitution("Example Bank")
            if (openForm) {
                tap("Edit")
                await(field("Name"))
            }

            breakStorage()
            erase()

            awaitText("Add institution")
            awaitText("Institutions")
            tapIcon("Back")
        }
    }

    @Test
    fun coveredScreensOfAnErasedInstitutionLeaveAfterABackGesture() {
        val institution = InstitutionId.random()
        seed { it.addInstitution(institution, "Example Bank", null) }
        openInstitution("Example Bank")
        tap("Add account")
        tap("Choose currency")
        tapInDialog("Add custom currency")
        await(field("Code"))

        breakStorage()
        erase()
        // A new currency depends on nothing that was erased, so its form stays.
        await(field("Code"))

        systemBackGesture()

        awaitText("Add institution")
        awaitText("Institutions")
    }

    /** Makes the open storage unreadable, as far as the screens can tell. */
    private fun breakStorage() {
        runBlocking {
            (container.finance as SqliteFinanceRepository).close()
            File(app.noBackupFilesDir, "finance.db-journal").delete()
            File(app.noBackupFilesDir, "finance.db").writeText("This is not a database. ".repeat(100))
            container.finance.retry()
        }
        assertEquals(
            FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE),
            container.finance.state.value,
        )
    }

    private fun erase() {
        tap("Erase financial data")
        await(hasText("Erase") and isNotEnabled())
        tap(hasText("I understand that the financial data will be destroyed") and isToggleable())
        tapInDialog("Erase")
    }

    private fun event() = CapturedEvent(
        id = UUID.randomUUID().toString(),
        type = EventType.POSTED,
        capturedAt = System.currentTimeMillis(),
        timezoneId = "UTC",
        utcOffsetSeconds = 0,
        packageName = "com.example.bank",
        appLabel = "Example Bank",
        key = "key",
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = null,
        flags = 0,
        category = null,
        postTime = 0,
        notificationWhen = 0,
        removalReason = null,
        template = null,
        text = NotificationText(title = TITLE, text = "Synthetic text"),
        extras = emptyList(),
    )

    private companion object {
        const val SETTINGS_APP = "com.android.settings"
        const val EXPLANATION = "Linking an app to this institution does not start collecting its notifications."
        const val TITLE = "Synthetic payment"
    }
}
