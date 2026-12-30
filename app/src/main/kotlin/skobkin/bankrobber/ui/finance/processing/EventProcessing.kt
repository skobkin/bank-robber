package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.finance.institutions.SectionTitle

/**
 * One line on a notification: what background processing made of it. Nothing without a decision; null
 * [lookup] is one that is not read yet.
 */
@Composable
internal fun EventProcessing(eventId: String, container: AppContainer, onRule: (RuleId) -> Unit) {
    val model: EventProcessingViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                EventProcessingViewModel(eventId, container.finance, container.processing, container.transactions.changes)
            }
        },
    )
    val finance by container.finance.state.collectAsStateWithLifecycle()
    val processing by model.processingState.collectAsStateWithLifecycle()
    val rules by container.rules.state.collectAsStateWithLifecycle()
    val settings = (processing as? ProcessingState.Ready)?.settings ?: ProcessingSettings()
    val lookup = model.decision
    val failed = model.failed
    val line = lookup?.let(::decisionLine)
    if (!failed && line == null) return
    val ready = finance as? FinanceState.Ready
    var rule: RuleId? = null
    val text = when {
        failed -> stringResource(R.string.processing_line_failed)
        else -> when (line) {
            null -> return
            DecisionLine.Unreadable -> stringResource(R.string.processing_line_unreadable)
            DecisionLine.Created -> stringResource(R.string.processing_line_created)
            is DecisionLine.Excluded -> {
                val found = (rules as? RulesState.Ready)?.rules?.find { it.rule.id == line.rule }?.rule
                rule = found?.id
                if (found == null) {
                    stringResource(R.string.processing_line_excluded_gone)
                } else {
                    stringResource(R.string.processing_line_excluded, found.name)
                }
            }
            DecisionLine.Unrecognized -> stringResource(R.string.processing_line_unrecognized)
            DecisionLine.BankOff -> stringResource(R.string.processing_line_bank_off)
            DecisionLine.Removal -> stringResource(R.string.processing_line_removal)
            DecisionLine.GroupSummary -> stringResource(R.string.processing_line_summary)
            DecisionLine.SourceRemoved -> stringResource(R.string.processing_line_source_removed)
            is DecisionLine.Waiting -> {
                if (ready == null) return
                val waiting = waitingFor(line.decision, settings, ready.catalog.institutions, !ready.readOnly)
                waitingText(waiting, ready.catalog)
            }
            DecisionLine.Uncertain -> stringResource(R.string.processing_line_uncertain)
            DecisionLine.Task -> stringResource(R.string.processing_line_task)
            DecisionLine.LeftForManualUse -> stringResource(R.string.processing_line_left)
            DecisionLine.Dismissed -> stringResource(R.string.processing_line_dismissed)
            DecisionLine.SavedByOwner -> stringResource(R.string.processing_line_saved)
            DecisionLine.MarkedHandled -> stringResource(R.string.processing_line_handled)
            is DecisionLine.Problem -> stringResource(R.string.processing_line_problem, causeText(line.cause))
            DecisionLine.Nothing -> stringResource(R.string.processing_line_nothing)
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        SectionTitle(stringResource(R.string.processing_line_heading))
        Text(text)
        rule?.let { id ->
            TextButton(onClick = dropUnlessStarted { onRule(id) }) {
                Text(stringResource(R.string.processing_open_rule))
            }
        }
    }
    HorizontalDivider()
}
