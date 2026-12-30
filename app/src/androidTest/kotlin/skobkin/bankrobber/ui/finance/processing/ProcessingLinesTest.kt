package skobkin.bankrobber.ui.finance.processing

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.StorageProblem

/** The rows of the institution and of the notification. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProcessingLinesTest : ProcessingUiTestBase() {
    private fun openNotification(text: String) {
        tap("History")
        tap(hasText(text))
    }

    @Test
    fun theInstitutionNamesItsSettingAndLeadsToTheScreen() {
        seedBank()
        turnOn()
        openInstitution(BANK)

        tap("$TITLE: Prepares for review")

        await(hasText("Default"))
    }

    @Test
    fun aNotificationSaysThatATransactionWasCreatedFromIt() {
        seedBank()
        save(cardPurchase())
        turnOn()
        val event = arrive(PURCHASE)
        awaitCount(DecisionState.DONE, 1)

        openNotification(PURCHASE)

        node(hasText("A transaction was created from it."))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun anExcludedNotificationNamesTheRuleAndLeadsToIt() {
        seedBank()
        save(exclusion())
        turnOn()
        arrive("Purchase declined")
        awaitCount(DecisionState.DONE, 1)

        openNotification("Purchase declined")
        node(hasText("Ignored by the rule \u201cDeclined payments\u201d."))
        tap("Open the rule")

        await(hasText("Declined payments"))
    }

    @Test
    fun aNotificationWithoutADecisionSaysNothingOfProcessing() {
        seedBank()
        record("Something else")
        var reads = 0
        val reading = object : ProcessingRepository by container.processing {
            override suspend fun decision(eventId: String): DecisionLookup =
                container.processing.decision(eventId).also { reads++ }
        }
        showApp(watched(reading))

        openNotification("Something else")

        await(hasText("Create transaction"))
        awaitThat { reads > 0 }
        rule.waitForIdle()
        rule.onNode(hasText(TITLE)).assertDoesNotExist()
    }

    @Test
    fun whileProcessingIsStoppedANotificationIsNotSaidToWaitForABankThatIsOff() {
        seedBank()
        val event = waiting()
        val processing = FixedProcessing(ProcessingState.Damaged)
        val watched = watched(processing)

        show { EventProcessing(event, watched) {} }

        await(hasText("Processing is stopped: the settings are damaged."))
        rule.onNode(hasText("Waits", substring = true)).assertDoesNotExist()
        processing.state.value = ProcessingState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        await(hasText("Background processing cannot be read now."))
    }

    @Test
    fun anInstitutionWithoutAnAppSaysThatNoneIsLinked() {
        seed { it.addInstitution(institution, BANK, null) }
        turnOn()

        openInstitution(BANK)

        node(hasText("$TITLE: No app is linked, so nothing is prepared."))
    }
}
