package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.apps.InstalledApps
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.EventSummary
import skobkin.bankrobber.ui.history.appName

/**
 * One of the lists: not recognized, problems or waiting, by [NotificationListViewModel.shown]. [onCheck] is
 * for the first, [onRule] and [onRules] are for the problems.
 */
@Composable
fun NotificationListScreen(
    model: NotificationListViewModel,
    onBack: () -> Unit,
    onCheck: (eventId: String) -> Unit,
    onRule: (RuleId) -> Unit,
    onRules: () -> Unit,
) {
    val state by model.processingState.collectAsStateWithLifecycle()
    val settings = (state as? ProcessingState.Ready)?.settings
    val withoutId = (state as? ProcessingState.Ready)?.unreadableWithoutId ?: 0
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    var askedWithoutId by rememberSaveable { mutableStateOf(false) }
    val problems = model.shown == DecisionState.PROBLEM

    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }

    val title = when (model.shown) {
        DecisionState.UNMATCHED -> R.string.processing_list_unrecognized
        DecisionState.PROBLEM -> R.string.processing_list_problems
        else -> R.string.processing_list_waiting
    }
    Screen(title = stringResource(title), onBack = onBack) { padding ->
        FinanceContent(model, padding, R.string.processing_read_only_body) { finance ->
            val rows = model.rows
            val inset = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "head") {
                    Column {
                        if (model.shown == DecisionState.UNMATCHED) {
                            Text(stringResource(R.string.processing_unrecognized_body), inset)
                        }
                        if (problems && (!rows.isNullOrEmpty() || withoutId > 0)) {
                            Text(stringResource(R.string.processing_problems_body), inset)
                            if (settings != null) {
                                val off = finance.catalog.institutions.values.any {
                                    it.packages.isNotEmpty() && effective(settings, it) == Effective.OFF
                                }
                                if (settings.paused || !settings.isOn(finance)) {
                                    Text(stringResource(R.string.processing_problems_held), inset)
                                } else if (off) {
                                    Text(stringResource(R.string.processing_problems_held_some), inset)
                                }
                            }
                            TextButton(onClick = model::tryAgain, enabled = !model.busy) {
                                Text(stringResource(R.string.processing_try_again))
                            }
                        }
                        if (model.failed) {
                            Text(stringResource(R.string.processing_list_failed), inset)
                            TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                        } else if (rows == null) {
                            Text(stringResource(R.string.loading), inset)
                        } else if (rows.any { it.event == EventLookup.Unavailable }) {
                            TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                        } else if (rows.isEmpty() && !(problems && withoutId > 0)) {
                            val empty = when (model.shown) {
                                DecisionState.UNMATCHED -> R.string.processing_unrecognized_empty
                                DecisionState.PROBLEM -> R.string.processing_problems_empty
                                else -> R.string.processing_waiting_empty
                            }
                            Text(stringResource(empty), inset)
                        }
                    }
                }
                if (problems && withoutId > 0) {
                    item(key = "without id") {
                        Text(pluralStringResource(R.plurals.processing_without_id, withoutId, withoutId), inset)
                        TextButton(onClick = { askedWithoutId = true }, enabled = !model.busy) {
                            Text(stringResource(R.string.processing_handle))
                        }
                        HorizontalDivider()
                    }
                }
                items(rows.orEmpty(), key = { it.eventId }) { row ->
                    val stored = (row.event as? EventLookup.Found)?.event
                    val name = stored?.let { "${it.event.appName()}, ${formatTime(it.event.capturedAt)}" }
                        ?: stringResource(R.string.processing_row_name)
                    val opens = model.shown == DecisionState.UNMATCHED && stored != null
                    val open = dropUnlessStarted { onCheck(row.eventId) }
                    Column(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth()
                                .then(if (opens) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Notification(row)
                        }
                        when (model.shown) {
                            DecisionState.PROBLEM -> Problem(row, onRule, onRules)
                            DecisionState.WAITING -> Waiting(row, state, finance.catalog, !finance.readOnly)
                            else -> Unit
                        }
                        FlowRow(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp)) {
                            // What has no other way out: a notification that cannot be opened or decided.
                            val stuck = problems || row.decision == DecisionLookup.Unreadable ||
                                model.shown == DecisionState.UNMATCHED && stored == null
                            if (stuck) {
                                // One that cannot be read just now may be readable later.
                                if (row.event != EventLookup.Unavailable) {
                                    RowAction(R.string.processing_handle, R.string.processing_handle_named, name, model) {
                                        asked = row.eventId
                                    }
                                }
                            } else if (model.shown == DecisionState.WAITING) {
                                RowAction(R.string.processing_leave, R.string.processing_leave_named, name, model) {
                                    model.leave(row.eventId)
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
                if (model.more) {
                    item(key = "more") {
                        TextButton(onClick = model::showMore) { Text(stringResource(R.string.processing_more)) }
                    }
                }
            }
        }
    }

    // A question goes away with its subject, and does not come back with it.
    LaunchedEffect(state, model.rows) {
        if (model.rows?.none { it.eventId == asked } == true) asked = null
        if ((state as? ProcessingState.Ready)?.unreadableWithoutId == 0) askedWithoutId = false
    }
    model.rows?.find { it.eventId == asked }?.let { row ->
        ConfirmDialog(
            title = stringResource(R.string.processing_handle_title),
            text = stringResource(R.string.processing_handle_body),
            confirm = stringResource(R.string.processing_handle),
            onConfirm = {
                asked = null
                model.markHandled(row)
            },
            onDismiss = { asked = null },
            enabled = !model.busy,
        )
    }
    if (askedWithoutId && withoutId > 0) {
        ConfirmDialog(
            title = stringResource(R.string.processing_handle_title),
            text = stringResource(R.string.processing_handle_without_id_body),
            confirm = stringResource(R.string.processing_handle),
            onConfirm = {
                askedWithoutId = false
                model.markHandledWithoutId()
            },
            onDismiss = { askedWithoutId = false },
            enabled = !model.busy,
        )
    }
}

@Composable
private fun RowAction(label: Int, named: Int, name: String, model: NotificationListViewModel, onClick: () -> Unit) {
    val description = stringResource(named, name)
    TextButton(
        onClick = onClick,
        enabled = !model.busy,
        modifier = Modifier.semantics { contentDescription = description },
    ) {
        Text(stringResource(label))
    }
}

/** The notification as the history shows it, or what became of it. */
@Composable
private fun Notification(row: NotificationRow) {
    val event = row.event
    if (event is EventLookup.Found) {
        EventSummary(event.event)
        return
    }
    val app = (row.decision as? DecisionLookup.Found)?.decision?.app
    if (app != null) {
        val context = LocalContext.current
        val apps = remember { InstalledApps(context.packageManager, context.packageName) }
        val label by produceState<String?>(null, app) { value = apps.label(app) }
        Text(label ?: app, style = MaterialTheme.typography.labelLarge)
    }
    Text(
        stringResource(
            when (event) {
                EventLookup.Missing -> R.string.processing_row_deleted
                EventLookup.Unreadable -> R.string.processing_row_unreadable
                else -> R.string.processing_row_unavailable
            },
        ),
    )
}

@Composable
private fun Problem(row: NotificationRow, onRule: (RuleId) -> Unit, onRules: () -> Unit) {
    val cause = problemCause(row.decision)
    Text(causeText(cause), Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
    val error = cause as? ProblemCause.Error ?: return
    val inset = Modifier.padding(horizontal = 4.dp)
    val rule = error.rule
    if (rule != null && error.reason == ErrorReason.INVALID_RULE) {
        TextButton(onClick = dropUnlessStarted { onRule(rule) }, modifier = inset) {
            Text(stringResource(R.string.processing_open_rule))
        }
    } else if (error.reason == ErrorReason.UNREADABLE_RULE || error.reason == ErrorReason.TOO_MANY_RULES) {
        TextButton(onClick = dropUnlessStarted(block = onRules), modifier = inset) {
            Text(stringResource(R.string.processing_open_rules))
        }
    }
}

@Composable
private fun Waiting(
    row: NotificationRow,
    state: ProcessingState,
    catalog: FinanceCatalog,
    complete: Boolean,
) {
    val decision = (row.decision as? DecisionLookup.Found)?.decision
    val settings = (state as? ProcessingState.Ready)?.settings
    val text = notReadyText(state) ?: if (decision == null || settings == null) {
        stringResource(R.string.processing_cause_decision)
    } else {
        waitingText(waitingFor(decision, settings, catalog.institutions, complete), catalog)
    }
    Text(text, Modifier.padding(horizontal = 16.dp))
}
