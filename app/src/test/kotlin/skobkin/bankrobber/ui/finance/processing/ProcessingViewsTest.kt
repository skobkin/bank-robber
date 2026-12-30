package skobkin.bankrobber.ui.finance.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.StorageProblem

class ProcessingViewsTest {
    private val bank = InstitutionId.random()
    private val other = InstitutionId.random()
    private val rule = RuleId.random()
    private val on = ProcessingSettings(default = ProcessingMode.PREPARE)
    private fun institution(id: InstitutionId = bank, archived: Boolean = false, app: String? = APP) =
        Institution(id, "Demo Bank", packages = setOfNotNull(app), archived = archived)

    private fun ready(
        settings: ProcessingSettings = ProcessingSettings(),
        switching: Boolean = false,
        withoutId: Int = 0,
        vararg counts: Pair<DecisionState, Int>,
    ) = ProcessingState.Ready(settings, switching, unreadableWithoutId = withoutId, counts = counts.toMap())

    private fun found(state: DecisionState, decision: Decision) = DecisionLookup.Found(state, 1, decision)

    private fun done(
        result: String? = null,
        reasons: List<String> = emptyList(),
        rules: List<String> = emptyList(),
        transaction: String? = null,
    ) = found(
        DecisionState.DONE,
        Decision(result = result, reasons = reasons, rules = rules, transactionId = transaction),
    )

    private fun catalog(vararg institutions: Institution, unreadable: Int = 0) =
        FinanceState.Ready(FinanceCatalog(institutions = institutions.associateBy { it.id }), unreadable = unreadable)

    private fun status(state: ProcessingState, finance: FinanceState = catalog(institution())) =
        dashboardStatus(state, finance)

    @Test
    fun theDashboardNamesTheMostPressingState() {
        assertEquals(DashboardStatus.Loading, status(ProcessingState.Loading))
        assertEquals(DashboardStatus.Stopped, status(ProcessingState.Damaged))
        assertEquals(DashboardStatus.Unavailable, status(ProcessingState.Unavailable(StorageProblem.KEY_LOST)))
        assertEquals(DashboardStatus.Off, status(ready()))
        assertEquals(DashboardStatus.Prepares, status(ready(on)))
        assertEquals(
            DashboardStatus.Prepares,
            status(ready(ProcessingSettings(institutions = mapOf(bank to ProcessingMode.PREPARE)))),
        )
        assertEquals(DashboardStatus.Paused, status(ready(on.copy(paused = true))))
        assertEquals(DashboardStatus.Starting, status(ready(on, switching = true)))
        assertEquals(DashboardStatus.Off, status(ready(switching = true)))
        assertEquals(DashboardStatus.Waiting(2), status(ready(counts = arrayOf(DecisionState.WAITING to 2))))
        assertEquals(
            DashboardStatus.Problems(3),
            status(
                ready(
                    on.copy(paused = true),
                    withoutId = 1,
                    counts = arrayOf(DecisionState.PROBLEM to 2, DecisionState.WAITING to 4),
                ),
            ),
        )
    }

    @Test
    fun itIsOnOnlyIfSomeLinkedAppIsPreparedFor() {
        val overridden = ProcessingSettings(institutions = mapOf(other to ProcessingMode.PREPARE))
        // The override of an institution that was deleted, or is archived.
        assertEquals(DashboardStatus.Off, status(ready(overridden)))
        assertEquals(
            DashboardStatus.Off,
            status(ready(overridden), catalog(institution(), institution(other, archived = true))),
        )
        val allOff = on.copy(institutions = mapOf(bank to ProcessingMode.OFF))
        assertEquals(DashboardStatus.Off, status(ready(allOff, switching = true)))
        assertEquals(DashboardStatus.Off, status(ready(on), catalog(institution(app = null))))
        assertEquals(DashboardStatus.Off, status(ready(on), catalog()))
        // What cannot be read may be what is on.
        assertEquals(DashboardStatus.Prepares, status(ready(overridden), catalog(unreadable = 1)))
        assertEquals(DashboardStatus.Prepares, status(ready(on), FinanceState.Loading))
    }

    @Test
    fun whatIsSetToPrepareMayHaveNoLinkedApp() {
        val overridden = ProcessingSettings(institutions = mapOf(other to ProcessingMode.PREPARE))
        // Unlinked, archived, deleted, and nothing added yet.
        assertTrue(overridden.lacksApps(catalog(institution(app = null))))
        assertTrue(on.lacksApps(catalog(institution(app = null))))
        assertTrue(on.lacksApps(catalog(institution(archived = true))))
        assertTrue(on.lacksApps(catalog()))
        assertTrue(on.copy(paused = true).lacksApps(catalog(institution(app = null))))
        // What is linked but turned off is off, and what is on lacks nothing.
        val allOff = on.copy(institutions = mapOf(bank to ProcessingMode.OFF))
        assertFalse(allOff.lacksApps(catalog(institution())))
        // Also beside an archived one that inherits the default, or a forgotten override of a deleted one.
        assertFalse(allOff.lacksApps(catalog(institution(), institution(other, archived = true))))
        assertFalse(overridden.lacksApps(catalog(institution())))
        assertFalse(ProcessingSettings().lacksApps(catalog(institution(app = null))))
        assertFalse(on.lacksApps(catalog(institution())))
        // What cannot be read may have the app.
        assertFalse(on.lacksApps(catalog(unreadable = 1)))
        assertFalse(on.lacksApps(FinanceState.Loading))
    }

    @Test
    fun theEffectiveSettingFollowsOverrideDefaultAndPause() {
        val off = ProcessingSettings()
        assertEquals(Effective.OFF, effective(off, institution()))
        assertEquals(Effective.PREPARES, effective(on, institution()))
        assertEquals(Effective.OFF, effective(on.copy(institutions = mapOf(bank to ProcessingMode.OFF)), institution()))
        assertEquals(
            Effective.PREPARES,
            effective(off.copy(institutions = mapOf(bank to ProcessingMode.PREPARE)), institution()),
        )
        assertEquals(Effective.PAUSED, effective(on.copy(paused = true), institution()))
        assertEquals(Effective.OFF, effective(off.copy(paused = true), institution()))
        assertEquals(Effective.ARCHIVED, effective(on, institution(archived = true)))
    }

    @Test
    fun aWaitingNotificationSaysWhatItWaitsFor() {
        val decision = Decision(eligible = setOf(bank), app = APP)
        val banks = mapOf(bank to institution())
        fun of(
            row: Decision = decision,
            settings: ProcessingSettings = on,
            institutions: Map<InstitutionId, Institution> = banks,
            complete: Boolean = true,
        ) = waitingFor(row, settings, institutions, complete)

        assertEquals(WaitingFor.Turn, of())
        assertEquals(WaitingFor.Paused, of(settings = on.copy(paused = true)))
        assertEquals(WaitingFor.BankOff(setOf(bank)), of(settings = ProcessingSettings()))
        assertEquals(WaitingFor.MatchedBank(setOf(other)), of(decision.copy(waitsFor = setOf(other))))
        assertEquals(WaitingFor.Retry(2), of(decision.copy(attempts = 2)))
        assertEquals(WaitingFor.SourceRemoved, of(institutions = mapOf(bank to institution(app = null))))
        assertEquals(WaitingFor.SourceRemoved, of(institutions = mapOf(bank to institution(archived = true))))
        assertEquals(WaitingFor.SourceRemoved, of(institutions = emptyMap()))
        // A bank that cannot be read is not known to have lost the app.
        assertEquals(WaitingFor.Turn, of(institutions = emptyMap(), complete = false))
    }

    @Test
    fun aProblemHasItsCause() {
        fun of(vararg reasons: String, rules: List<String> = emptyList()) =
            problemCause(found(DecisionState.PROBLEM, Decision(reasons = reasons.toList(), rules = rules)))

        assertEquals(ProblemCause.UnreadableDecision, problemCause(DecisionLookup.Unreadable))
        assertEquals(ProblemCause.UnreadableEvent, of(Decision.UNREADABLE_EVENT))
        assertEquals(ProblemCause.Temporary, of(Decision.TEMPORARY))
        assertEquals(
            ProblemCause.Error(ErrorReason.INVALID_RULE, rule),
            of("INVALID_RULE", rules = listOf(rule.value)),
        )
        assertEquals(ProblemCause.Error(ErrorReason.TOO_MUCH_WORK), of("TOO_MUCH_WORK"))
        assertEquals(ProblemCause.Unknown, of())
        assertEquals(ProblemCause.Unknown, of("A_LATER_REASON"))
    }

    @Test
    fun theNotificationSaysWhatBecameOfIt() {
        assertNull(decisionLine(DecisionLookup.Missing))
        assertEquals(DecisionLine.Unreadable, decisionLine(DecisionLookup.Unreadable))
        assertEquals(DecisionLine.Created, decisionLine(done("COMPLETE", transaction = "id")))
        // Another transaction saved by hand does not undo the one that was created.
        assertEquals(DecisionLine.Created, decisionLine(done(Decision.OWNER, transaction = "id")))
        assertEquals(DecisionLine.SavedByOwner, decisionLine(done(Decision.OWNER)))
        // Saved by hand afterwards: the reasons of before are still noted.
        for (reason in listOf(Decision.LEFT_FOR_MANUAL_USE, Decision.DISMISSED, Decision.SOURCE_REMOVED)) {
            assertEquals(DecisionLine.SavedByOwner, decisionLine(done(Decision.OWNER, listOf(reason))))
        }
        assertEquals(DecisionLine.MarkedHandled, decisionLine(done(Decision.HANDLED)))
        assertEquals(
            DecisionLine.MarkedHandled,
            decisionLine(done("ERROR", listOf("INVALID_RULE", Decision.DISMISSED))),
        )
        assertEquals(DecisionLine.Dismissed, decisionLine(done("REVIEW", listOf(Decision.DISMISSED))))
        assertEquals(
            DecisionLine.LeftForManualUse,
            decisionLine(done(reasons = listOf(Decision.LEFT_FOR_MANUAL_USE))),
        )
        // An uncertain one that was left has neither a result nor a reason.
        assertEquals(DecisionLine.LeftForManualUse, decisionLine(done()))
        assertEquals(DecisionLine.SourceRemoved, decisionLine(done(reasons = listOf(Decision.SOURCE_REMOVED))))
        assertEquals(DecisionLine.Removal, decisionLine(done(reasons = listOf("REMOVAL"))))
        assertEquals(DecisionLine.GroupSummary, decisionLine(done("SKIPPED", listOf("GROUP_SUMMARY"))))
        assertEquals(DecisionLine.BankOff, decisionLine(done("COMPLETE", listOf(Decision.BANK_OFF))))
        assertEquals(
            DecisionLine.Excluded(rule),
            decisionLine(done("EXCLUDED", rules = listOf(rule.value))),
        )
        // A later version may name a rule in another way.
        assertEquals(DecisionLine.Excluded(null), decisionLine(done("EXCLUDED", rules = listOf("rule"))))
        assertEquals(DecisionLine.Unrecognized, decisionLine(found(DecisionState.UNMATCHED, Decision())))
        assertEquals(DecisionLine.Uncertain, decisionLine(found(DecisionState.UNCERTAIN, Decision())))
        assertEquals(DecisionLine.Task, decisionLine(found(DecisionState.TASK, Decision())))
        assertEquals(DecisionLine.Waiting(Decision()), decisionLine(found(DecisionState.WAITING, Decision())))
        assertEquals(
            DecisionLine.Problem(ProblemCause.Temporary),
            decisionLine(found(DecisionState.PROBLEM, Decision(reasons = listOf(Decision.TEMPORARY)))),
        )
    }

    private companion object {
        const val APP = "com.example.bank"
    }
}
