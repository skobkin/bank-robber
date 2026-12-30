package skobkin.bankrobber.ui.finance.processing

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.finance.rules.errorReasonText

@Composable
internal fun dashboardText(status: DashboardStatus): String = when (status) {
    DashboardStatus.Loading -> stringResource(R.string.loading)
    DashboardStatus.Stopped -> stringResource(R.string.processing_status_stopped)
    DashboardStatus.Unavailable -> stringResource(R.string.processing_status_unavailable)
    is DashboardStatus.Problems ->
        pluralStringResource(R.plurals.processing_status_problems, status.count, status.count)
    DashboardStatus.Paused -> stringResource(R.string.processing_status_paused)
    DashboardStatus.Starting -> stringResource(R.string.processing_status_starting)
    is DashboardStatus.Waiting ->
        pluralStringResource(R.plurals.processing_status_waiting, status.count, status.count)
    DashboardStatus.Prepares -> stringResource(R.string.processing_status_prepares)
    DashboardStatus.Off -> stringResource(R.string.processing_status_off)
}

@Composable
internal fun effectiveText(effective: Effective): String = stringResource(
    when (effective) {
        Effective.OFF -> R.string.processing_mode_off
        Effective.PREPARES -> R.string.processing_status_prepares
        Effective.PAUSED -> R.string.processing_effective_paused
        Effective.ARCHIVED -> R.string.processing_effective_archived
    },
)

@Composable
private fun bankNames(ids: Set<InstitutionId>, catalog: FinanceCatalog): String {
    val unknown = stringResource(R.string.processing_unknown_bank)
    return ids.map { catalog.institutions[it]?.name ?: unknown }.sorted().joinToString(", ")
}

@Composable
internal fun waitingText(waiting: WaitingFor, catalog: FinanceCatalog): String = when (waiting) {
    WaitingFor.SourceRemoved -> stringResource(R.string.processing_waits_source)
    WaitingFor.Paused -> stringResource(R.string.processing_waits_for_paused)
    is WaitingFor.MatchedBank ->
        stringResource(R.string.processing_waits_for_matched, bankNames(waiting.banks, catalog))
    is WaitingFor.BankOff -> stringResource(R.string.processing_waits_for_bank, bankNames(waiting.banks, catalog))
    is WaitingFor.Retry ->
        pluralStringResource(R.plurals.processing_waits_retry, waiting.attempts, waiting.attempts)
    WaitingFor.Turn -> stringResource(R.string.processing_waits_turn)
}

@Composable
internal fun causeText(cause: ProblemCause): String = stringResource(
    when (cause) {
        ProblemCause.UnreadableDecision -> R.string.processing_cause_decision
        ProblemCause.UnreadableEvent -> R.string.processing_cause_event
        ProblemCause.Temporary -> R.string.processing_cause_temporary
        is ProblemCause.Error -> errorReasonText(cause.reason)
        ProblemCause.Unknown -> R.string.processing_cause_unknown
    },
)

/** Said in place of why something waits while processing is not ready; null if it is. */
@Composable
internal fun notReadyText(state: ProcessingState): String? = when (state) {
    ProcessingState.Loading -> stringResource(R.string.loading)
    ProcessingState.Damaged -> stringResource(R.string.processing_stopped_damaged)
    is ProcessingState.Unavailable -> stringResource(R.string.processing_stopped_unavailable)
    is ProcessingState.Ready -> null
}
