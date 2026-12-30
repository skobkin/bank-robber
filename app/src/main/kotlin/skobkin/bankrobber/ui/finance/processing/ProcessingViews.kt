package skobkin.bankrobber.ui.finance.processing

import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingState

/** What the dashboard says of background processing, the most pressing first. */
internal sealed interface DashboardStatus {
    data object Loading : DashboardStatus
    data object Stopped : DashboardStatus
    data object Unavailable : DashboardStatus
    data class Problems(val count: Int) : DashboardStatus
    data object Paused : DashboardStatus
    data object Starting : DashboardStatus
    data class Waiting(val count: Int) : DashboardStatus
    data object Prepares : DashboardStatus
    data object Off : DashboardStatus
}

internal fun dashboardStatus(state: ProcessingState, finance: FinanceState): DashboardStatus = when (state) {
    ProcessingState.Loading -> DashboardStatus.Loading
    ProcessingState.Damaged -> DashboardStatus.Stopped
    is ProcessingState.Unavailable -> DashboardStatus.Unavailable
    is ProcessingState.Ready -> {
        val waiting = state.counts[DecisionState.WAITING] ?: 0
        val on = state.settings.isOn(finance)
        when {
            state.problems > 0 -> DashboardStatus.Problems(state.problems)
            state.settings.paused -> DashboardStatus.Paused
            state.switching && on -> DashboardStatus.Starting
            waiting > 0 -> DashboardStatus.Waiting(waiting)
            on -> DashboardStatus.Prepares
            else -> DashboardStatus.Off
        }
    }
}

/** With the unreadable events that have no decision row. */
internal val ProcessingState.Ready.problems: Int
    get() = (counts[DecisionState.PROBLEM] ?: 0) + unreadableWithoutId

/**
 * Whether some linked app is prepared for, pause aside. Where the catalog is not wholly known, what the
 * settings ask for is all there is to go by.
 */
internal fun ProcessingSettings.isOn(finance: FinanceState): Boolean {
    val ready = finance as? FinanceState.Ready
    if (ready == null || ready.readOnly) {
        return default == ProcessingMode.PREPARE || ProcessingMode.PREPARE in institutions.values
    }
    return copy(paused = false).sources(ready.catalog.institutions.values).isNotEmpty()
}

/**
 * Whether preparing is asked for, but none of what it is asked for has a linked app: unlinked, archived,
 * deleted or not added yet. With a linked institution, that one is turned off, and turning it on helps.
 */
internal fun ProcessingSettings.lacksApps(finance: FinanceState): Boolean {
    if (isOn(finance)) return false
    // Not on although an override or the default asks to prepare, so the catalog is wholly known.
    val catalog = (finance as? FinanceState.Ready)?.takeUnless { it.readOnly }?.catalog ?: return false
    if (catalog.institutions.values.any { !it.archived && it.packages.isNotEmpty() }) return false
    val inherited = default == ProcessingMode.PREPARE &&
        (catalog.institutions.isEmpty() || catalog.institutions.keys.any { it !in institutions })
    return inherited || ProcessingMode.PREPARE in institutions.values
}

/** What the settings of one bank come to. */
internal enum class Effective { OFF, PREPARES, PAUSED, ARCHIVED }

internal fun effective(settings: ProcessingSettings, institution: Institution): Effective = when {
    institution.archived -> Effective.ARCHIVED
    (settings.institutions[institution.id] ?: settings.default) == ProcessingMode.OFF -> Effective.OFF
    settings.paused -> Effective.PAUSED
    else -> Effective.PREPARES
}

/** Why a waiting notification was not decided yet. */
internal sealed interface WaitingFor {
    data object SourceRemoved : WaitingFor
    data object Paused : WaitingFor
    data class MatchedBank(val banks: Set<InstitutionId>) : WaitingFor
    data class BankOff(val banks: Set<InstitutionId>) : WaitingFor
    data class Retry(val attempts: Int) : WaitingFor
    data object Turn : WaitingFor
}

/** [complete]: the catalog has no records that cannot be read, so a bank that is not there is gone. */
internal fun waitingFor(
    decision: Decision,
    settings: ProcessingSettings,
    institutions: Map<InstitutionId, Institution>,
    complete: Boolean,
): WaitingFor {
    // As "Process pending now" judges it.
    fun lost(bank: InstitutionId): Boolean {
        val found = institutions[bank] ?: return complete
        return found.archived || decision.app !in found.packages
    }
    return when {
        decision.app != null && decision.eligible.isNotEmpty() && decision.eligible.all(::lost) ->
            WaitingFor.SourceRemoved
        settings.paused -> WaitingFor.Paused
        decision.waitsFor.isNotEmpty() -> WaitingFor.MatchedBank(decision.waitsFor)
        decision.eligible.isNotEmpty() && decision.eligible.none(settings::prepares) ->
            WaitingFor.BankOff(decision.eligible)
        decision.attempts > 0 -> WaitingFor.Retry(decision.attempts)
        else -> WaitingFor.Turn
    }
}

internal sealed interface ProblemCause {
    data object UnreadableDecision : ProblemCause
    data object UnreadableEvent : ProblemCause
    data object Temporary : ProblemCause

    /** [rule] is the broken one, if it is known. */
    data class Error(val reason: ErrorReason, val rule: RuleId? = null) : ProblemCause

    /** No reason was noted, or one that this version does not know. */
    data object Unknown : ProblemCause
}

internal fun problemCause(lookup: DecisionLookup): ProblemCause {
    val decision = (lookup as? DecisionLookup.Found)?.decision ?: return ProblemCause.UnreadableDecision
    if (Decision.UNREADABLE_EVENT in decision.reasons) return ProblemCause.UnreadableEvent
    if (Decision.TEMPORARY in decision.reasons) return ProblemCause.Temporary
    val reason = ErrorReason.entries.firstOrNull { it.name in decision.reasons } ?: return ProblemCause.Unknown
    return ProblemCause.Error(reason, ruleId(decision.rules))
}

private fun ruleId(stored: List<String>): RuleId? = stored.firstOrNull()?.takeIf(::isUuid)?.let(::RuleId)

/** What processing made of one notification. */
internal sealed interface DecisionLine {
    data object Unreadable : DecisionLine
    data object Created : DecisionLine
    data class Excluded(val rule: RuleId?) : DecisionLine
    data object Unrecognized : DecisionLine
    data object BankOff : DecisionLine
    data object Removal : DecisionLine
    data object GroupSummary : DecisionLine
    data object SourceRemoved : DecisionLine
    data class Waiting(val decision: Decision) : DecisionLine
    data object Uncertain : DecisionLine
    data object Task : DecisionLine
    data object LeftForManualUse : DecisionLine
    data object Dismissed : DecisionLine
    data object SavedByOwner : DecisionLine
    data object MarkedHandled : DecisionLine
    data class Problem(val cause: ProblemCause) : DecisionLine
    data object Nothing : DecisionLine
}

/** Null if there is no decision. */
internal fun decisionLine(lookup: DecisionLookup): DecisionLine? = when (lookup) {
    DecisionLookup.Missing -> null
    DecisionLookup.Unreadable -> DecisionLine.Unreadable
    is DecisionLookup.Found -> when (lookup.state) {
        DecisionState.WAITING -> DecisionLine.Waiting(lookup.decision)
        DecisionState.UNCERTAIN -> DecisionLine.Uncertain
        DecisionState.TASK -> DecisionLine.Task
        DecisionState.UNMATCHED -> DecisionLine.Unrecognized
        DecisionState.PROBLEM -> DecisionLine.Problem(problemCause(lookup))
        DecisionState.DONE -> doneLine(lookup.decision)
    }
}

private fun doneLine(decision: Decision): DecisionLine = with(decision) {
    when {
        // First: what the owner saved by hand keeps the reasons that were noted before.
        transactionId != null -> DecisionLine.Created
        result == Decision.OWNER -> DecisionLine.SavedByOwner
        // Marking a problem as handled dismisses its row.
        Decision.DISMISSED in reasons ->
            if (result == Outcome.ERROR.name) DecisionLine.MarkedHandled else DecisionLine.Dismissed
        Decision.LEFT_FOR_MANUAL_USE in reasons -> DecisionLine.LeftForManualUse
        Decision.SOURCE_REMOVED in reasons -> DecisionLine.SourceRemoved
        result == Decision.HANDLED -> DecisionLine.MarkedHandled
        SkipReason.REMOVAL.name in reasons -> DecisionLine.Removal
        SkipReason.GROUP_SUMMARY.name in reasons -> DecisionLine.GroupSummary
        Decision.BANK_OFF in reasons -> DecisionLine.BankOff
        result == Outcome.EXCLUDED.name -> DecisionLine.Excluded(ruleId(rules))
        result == null -> DecisionLine.LeftForManualUse
        else -> DecisionLine.Nothing
    }
}
