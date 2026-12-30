package skobkin.bankrobber.ui.finance.processing

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText

import androidx.compose.ui.test.isSelected
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.EventsUnavailableException
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.dashboard.DashboardScreen
import skobkin.bankrobber.ui.dashboard.DashboardViewModel
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProcessingScreenTest : ProcessingUiTestBase() {
    /** How often a new dashboard with [file] as the financial data had opened processing once it said Off. */
    private fun opensByDashboard(file: File): Int {
        var opens = 0
        val recording = object : ProcessingRepository by container.processing {
            override suspend fun open() {
                opens++
                container.processing.open()
            }
        }
        val watched = with(container) {
            AppContainer(
                settings, events, finance, transactions, rules, listener, issues, lookups, recording, processor,
            )
        }
        // A new screen, which says Off only after it has looked for the file.
        rule.runOnUiThread {
            val model = DashboardViewModel(watched, file)
            rule.activity.setContent { BankRobberTheme { DashboardScreen(model, {}, {}, {}, {}, {}, {}, {}, {}) } }
        }
        await(hasText(TITLE) and hasText("Off"))
        rule.waitForIdle()
        return opens
    }

    @Test
    fun lookingAtTheDashboardWithoutFinancialDataDoesNotOpenIt() {
        val missing = File(app.noBackupFilesDir, "no-finance.db")

        assertEquals(0, opensByDashboard(missing))
        assertFalse(missing.exists())
    }

    @Test
    fun theDashboardOpensTheFinancialDataThatIsThere() {
        assertTrue(opensByDashboard(FinanceStore.databaseFile(app)) > 0)
    }

    @Test
    fun theDefaultAnOverrideAndPauseChangeWhatIsInEffect() {
        seedBank()
        openProcessing()
        await(hasText("Now: Off"))
        await(hasText("com.example.bank: not collected"))

        choose("Default", "Prepare for review")
        await(hasText("Now: Prepares for review"))
        await(hasContentDescription("$BANK: Inherit the default") and isSelected())

        choose(BANK, "Off")
        await(hasText("Now: Off"))
        choose(BANK, "Prepare for review")
        choose("Default", "Off")
        await(hasText("Now: Prepares for review"))

        tap("Pause all")
        await(hasText("Now: Paused. Prepares for review once Pause all is off."))
        assertEquals(
            ProcessingSettings(
                institutions = mapOf(institution to ProcessingMode.PREPARE),
                paused = true,
            ),
            ready.settings,
        )
        // Nothing of the collector was touched.
        assertEquals(AppSettings(), container.settings.settings.value)
        systemBack()
        await(hasText(TITLE) and hasText("Paused"))
    }

    @Test
    fun turningOnCanBeRefusedWhileTurningOffStillWorks() {
        seedBank()
        turnOn()
        // As the storage refuses it while the notification history cannot be read.
        val refusing = object : ProcessingRepository by container.processing {
            override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) {
                val now = (state.value as ProcessingState.Ready).settings
                val next = transform(now)
                val turnsOn = next.default == ProcessingMode.PREPARE && now.default == ProcessingMode.OFF
                if (turnsOn) throw EventsUnavailableException()
                container.processing.change { next }
            }
        }
        rule.runOnUiThread {
            val model = ProcessingViewModel(container.finance, refusing, container.settings, container.processor.state)
            val links = ProcessingLinks({}, {}, {}, {}, {})
            rule.activity.setContent { BankRobberTheme { ProcessingScreen(model, {}, links) } }
        }

        choose("Default", "Off")
        await(hasContentDescription("Default: Off") and isSelected())
        choose("Default", "Prepare for review")

        await(hasText("nothing can be turned on", substring = true))
        tapInDialog("OK")
        await(hasContentDescription("Default: Off") and isSelected())
        assertEquals(ProcessingMode.OFF, ready.settings.default)
        tap("Pause all")
        awaitThat { ready.settings.paused }
    }

    @Test
    fun damagedSettingsAreResetAfterAConfirmationAndWhatWasMissedCanBeIgnored() {
        seedBank()
        turnOn()
        damageRow("processing", "id", "1")
        await(hasText(TITLE) and hasText("Stopped: the settings are damaged"))
        tap(TITLE)
        await(hasText("Processing is stopped"))

        tap("Reset to Off")
        await(hasText("Transactions, rules and recorded notifications stay.", substring = true))
        tapInDialog("Reset to Off")
        await(hasText("Some notifications may not have been processed"))
        assertEquals(ProcessingMode.OFF, ready.settings.default)

        tap("Ignore")
        tapInDialog("Ignore")
        awaitGone(hasText("Some notifications may not have been processed"))
        assertFalse(ready.missed)
    }

    @Test
    fun whatWasMissedIsListedAsRecordedAroundASwitch() {
        seedBank()
        turnOn()
        record("Something else")
        damageRow("processing", "id", "1")
        tap(TITLE)
        tap("Reset to Off")
        tapInDialog("Reset to Off")

        tap("Look for them")

        awaitCount(DecisionState.UNCERTAIN, 1)
        await(hasText("Recorded around a switch: 1"))
        awaitGone(hasText("Some notifications may not have been processed"))
    }

    @Test
    fun whatWaitsBecauseOfPauseWaitsForTheButtonAndCanBeLeft() {
        seedBank()
        val event = waiting()
        await(hasText(TITLE) and hasText("Paused"))
        openProcessing()
        await(hasText("1 notification is waiting."))
        await(hasText("They wait because processing is paused.", substring = true))

        tap("Waiting: 1")
        await(hasText("Waits because processing is paused.", substring = true))
        tap("Leave for manual use")

        await(hasText("Nothing is waiting."))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun processPendingNowContinuesWhatWaited() {
        seedBank()
        val event = waiting()
        openProcessing()
        tap("Pause all")
        await(hasText("continues only when you press Process pending now", substring = true))
        assertEquals(DecisionState.WAITING, state(event))

        tap("Process pending now")
        tap("Process pending now")

        awaitCount(DecisionState.UNMATCHED, 1)
        await(hasText("Nothing is waiting."))
        await(hasText("Not recognized: 1"))
    }
}
