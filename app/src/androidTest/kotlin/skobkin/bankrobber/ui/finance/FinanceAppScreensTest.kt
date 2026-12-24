package skobkin.bankrobber.ui.finance

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        type("Search by name or package", SETTINGS_APP)
        await(row and isOn())
        tap(row)
        await(row and isOff())
        tapIcon("Back")

        awaitText("No apps. Choose the apps that notify you about this institution.")
        assertEquals(emptySet<String>(), catalog.institutions.getValue(institution).packages)
        assertEquals(setOf(SETTINGS_APP), container.settings.settings.value?.selectedPackages)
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
        const val TITLE = "Synthetic payment"
    }
}
