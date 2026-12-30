package skobkin.bankrobber.ui.finance.processing

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.ProcessorState
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.EventsUnavailableException
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.dashboard.DashboardScreen
import skobkin.bankrobber.ui.dashboard.DashboardViewModel

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProcessingScreenTest : ProcessingUiTestBase() {
    private companion object {
        const val NOTHING_LINKED = "Nothing that is set to prepare has a linked app. Link the app or restore the " +
            "institution before pressing Process pending now."
        const val BUTTON_ENDS = "“Process pending now” ends what belongs to an app that is no longer linked."
    }

    /**
     * How often a new dashboard with [file] as the financial data had opened the financial data or
     * processing once it said Off.
     */
    private fun opensByDashboard(file: File): Int {
        var opens = 0
        val processing = object : ProcessingRepository by container.processing {
            override suspend fun open() {
                opens++
                container.processing.open()
            }
        }
        val finance = object : FinanceRepository by container.finance {
            override suspend fun open() {
                opens++
                container.finance.open()
            }
        }
        val watched = watched(processing, finance)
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
        assertEquals(0, opensByDashboard(File(app.noBackupFilesDir, "no-finance.db")))
    }

    @Test
    fun theDashboardOpensTheFinancialDataThatIsThere() {
        assertTrue(opensByDashboard(FinanceStore.databaseFile(app)) > 0)
    }

    private fun showScreen(
        processing: ProcessingRepository,
        processor: StateFlow<ProcessorState> = container.processor.state,
    ) {
        rule.runOnUiThread {
            val model = ProcessingViewModel(container.finance, processing, container.settings, processor)
            val links = ProcessingLinks({}, {}, {}, {}, {})
            rule.activity.setContent { BankRobberTheme { ProcessingScreen(model, {}, links) } }
        }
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
        showScreen(refusing)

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

        tap("Recorded around a switch: 1")
        await(hasText("Leave all for manual use"))
    }

    @Test
    fun whatWaitsBecauseOfPauseWaitsForTheButtonAndCanBeLeft() {
        seedBank()
        val event = waiting()
        await(hasText(TITLE) and hasText("Paused"))
        openProcessing()
        await(hasText("1 notification is waiting."))
        await(hasText("It waits because processing is paused. Turn Pause all off, then press", substring = true))

        tap("Waiting: 1")
        await(hasText("Waits because processing is paused. Turn Pause all off, then press", substring = true))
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

    @Test
    fun aSwitchThatIsNotCompletedSaysWhichWayItGoes() {
        seedBank()
        val processing = FixedProcessing(
            ProcessingState.Ready(ProcessingSettings(default = ProcessingMode.PREPARE), switching = true),
        )
        showScreen(processing)
        await(hasText("Starting"))

        processing.state.value = ProcessingState.Ready(switching = true)

        await(hasText("Off, checking the last notifications"))
    }

    @Test
    fun whatWaitsWhileOffSaysBothSteps() {
        seedBank()
        showScreen(FixedProcessing(ProcessingState.Ready(counts = mapOf(DecisionState.WAITING to 1))))

        await(hasText("1 notification is waiting."))
        await(hasText("It waits because processing is off. Turn it on, then press Process pending now."))
        await(hasText("Only notifications recorded after it is turned on are prepared, and nothing is approved without you."))
    }

    @Test
    fun aMissingBackgroundRetryIsNamed() {
        seedBank()
        showScreen(container.processing, MutableStateFlow(ProcessorState(retryUnavailable = true)))

        await(hasText("Background retry is unavailable.", substring = true))
    }

    @Test
    fun aRetryThatDoesNotHelpSaysSo() {
        seedBank()
        val unavailable = ProcessingState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        showScreen(FixedProcessing(unavailable))
        await(hasText("Background processing cannot be read. Nothing was deleted.", substring = true))

        tap("Retry")

        await(hasText("The problem with the financial data is still there."))
    }

    @Test
    fun anInstitutionWithoutAnAppAndAnArchivedOneWithAnOverrideAreNamed() {
        val bare = InstitutionId.random()
        val old = InstitutionId.random()
        seed {
            val added = it.addInstitution(bare, "Bare Bank", null).addInstitution(old, "Old Bank", null)
                .linkPackage(old, "com.example.old")
            val archived = added.institutions.getValue(old).copy(archived = true)
            added.copy(institutions = added.institutions + (old to archived))
        }
        val settings = ProcessingSettings(institutions = mapOf(old to ProcessingMode.PREPARE))
        showScreen(FixedProcessing(ProcessingState.Ready(settings)))

        node(hasText("No app is linked, so nothing is prepared."))
        node(hasText("Old Bank"))
        node(hasText("Now: Off, because the institution is archived."))
    }

    @Test
    fun aQuestionAboutAResetGoesAwayWithTheDamage() {
        seedBank()
        val processing = FixedProcessing(ProcessingState.Damaged)
        showScreen(processing)
        tap("Reset to Off")
        await(isDialog())

        processing.state.value = ProcessingState.Ready()
        awaitGone(isDialog())
        processing.state.value = ProcessingState.Damaged

        await(hasText("Processing is stopped"))
        rule.waitForIdle()
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun aQuestionAboutWhatWasMissedGoesAwayWithIt() {
        seedBank()
        val processing = FixedProcessing(ProcessingState.Ready(missed = true))
        showScreen(processing)
        tap("Ignore")
        await(isDialog())

        processing.state.value = ProcessingState.Ready()
        awaitGone(isDialog())
        processing.state.value = ProcessingState.Ready(missed = true)

        await(hasText("Some notifications may not have been processed"))
        rule.waitForIdle()
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    /** One notification waits while the default asks to prepare. */
    private fun waitingWithDefaultPrepare(paused: Boolean = false) = showScreen(
        FixedProcessing(
            ProcessingState.Ready(
                ProcessingSettings(default = ProcessingMode.PREPARE, paused = paused),
                counts = mapOf(DecisionState.WAITING to 1),
            ),
        ),
    )

    private fun assertSaysToLinkFirst() {
        await(hasText(NOTHING_LINKED))
        await(hasText(BUTTON_ENDS))
        rule.onNode(hasText("processing is off", substring = true)).assertDoesNotExist()
        rule.onNode(hasText("Turn it on", substring = true)).assertDoesNotExist()
    }

    @Test
    fun whatWaitsWithNoAppLinkedSaysToLinkItBeforeTheButton() {
        seed { it.addInstitution(institution, BANK, null) }
        waitingWithDefaultPrepare()

        assertSaysToLinkFirst()
        rule.onNode(hasText("Turn Pause all off", substring = true)).assertDoesNotExist()
    }

    @Test
    fun whatWaitsForAnArchivedInstitutionSaysToRestoreItBeforeTheButton() {
        seedBank()
        seed {
            val archived = it.institutions.getValue(institution).copy(archived = true)
            it.copy(institutions = it.institutions + (institution to archived))
        }
        waitingWithDefaultPrepare()

        assertSaysToLinkFirst()
    }

    @Test
    fun whatWaitsWithNoAppLinkedSaysSoWhilePausedToo() {
        seed { it.addInstitution(institution, BANK, null) }
        waitingWithDefaultPrepare(paused = true)

        assertSaysToLinkFirst()
        await(hasText("Turn Pause all off before pressing it, too."))
        rule.onNode(hasText("It waits because", substring = true)).assertDoesNotExist()
    }

    @Test
    fun theButtonAlwaysSaysWhatItEnds() {
        seedBank()
        val processing = FixedProcessing(ProcessingState.Ready())
        showScreen(processing)
        await(hasText("Process pending now"))
        rule.onNode(hasText(BUTTON_ENDS)).assertDoesNotExist()

        // Another institution is on, all are off, or only problems are left.
        val on = ProcessingSettings(default = ProcessingMode.PREPARE)
        val waiting = mapOf(DecisionState.WAITING to 1)
        val states = listOf(
            ProcessingState.Ready(on, counts = waiting),
            ProcessingState.Ready(on.copy(paused = true), counts = waiting),
            ProcessingState.Ready(counts = waiting),
            ProcessingState.Ready(on, counts = mapOf(DecisionState.PROBLEM to 1)),
        )
        for (state in states) {
            processing.state.value = ProcessingState.Ready()
            awaitGone(hasText(BUTTON_ENDS))
            processing.state.value = state
            await(hasText(BUTTON_ENDS))
        }
    }
}
