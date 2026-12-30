package skobkin.bankrobber.ui.dashboard

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import kotlinx.coroutines.delay
import skobkin.bankrobber.R
import skobkin.bankrobber.diagnostics.Issue
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.AttentionCard
import skobkin.bankrobber.ui.ClearAllDialog
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.processing.TransactionsLabel
import skobkin.bankrobber.ui.StorageProblemCard
import skobkin.bankrobber.ui.finance.processing.DashboardStatus
import skobkin.bankrobber.ui.finance.processing.dashboardStatus
import skobkin.bankrobber.ui.finance.processing.dashboardText
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.rememberLinkedEvents

private const val LISTENER_GRACE_MILLIS = 3_000L

@Composable
fun DashboardScreen(
    model: DashboardViewModel,
    onApps: () -> Unit,
    onHistory: () -> Unit,
    onExport: () -> Unit,
    onFinance: () -> Unit,
    onTransactions: () -> Unit,
    onRules: () -> Unit,
    onProcessing: () -> Unit,
    onAbout: () -> Unit,
) {
    val container = model.container
    val context = LocalContext.current
    val granted by container.listener.accessGranted.collectAsStateWithLifecycle()
    val connected by container.listener.connected.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val storage by container.events.status.collectAsStateWithLifecycle()
    val issues by container.issues.issues.collectAsStateWithLifecycle()
    val processing by container.processing.state.collectAsStateWithLifecycle()
    val finance by container.finance.state.collectAsStateWithLifecycle()
    var settingsFailed by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        container.listener.refreshAccess()
        model.recheckStorage()
        model.checkProcessing()
        onPauseOrDispose {}
    }

    // The system binds the listener a moment after the process starts; only a lasting gap is a problem.
    val unbound = granted && !connected
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(unbound) {
        waited = false
        if (unbound) {
            delay(LISTENER_GRACE_MILLIS)
            waited = true
        }
    }
    val listenerStuck = unbound && waited

    Screen(title = stringResource(R.string.app_name)) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            storage.problem?.let { problem ->
                StorageProblemCard(problem, onRetry = model::retryStorage, onClearAll = { confirmClear = true })
            }
            issues.forEach { issue -> IssueCard(issue) { container.issues.dismiss(issue.kind) } }

            val current = settings
            val incomplete = current != null && (current.selectedPackages.isEmpty() || !current.collectionEnabled)
            if (!granted || listenerStuck || incomplete) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.hint_title), style = MaterialTheme.typography.titleSmall)
                        if (!granted) Text(stringResource(R.string.hint_no_access))
                        if (current?.selectedPackages?.isEmpty() == true) Text(stringResource(R.string.hint_no_apps))
                        if (current?.collectionEnabled == false) Text(stringResource(R.string.hint_off))
                        if (listenerStuck) Text(stringResource(R.string.hint_listener))
                    }
                }
            }

            StatusRow(
                label = R.string.status_access,
                ok = granted,
                value = stringResource(if (granted) R.string.access_granted else R.string.access_missing),
            )
            OutlinedButton(onClick = { if (!openListenerSettings(context)) settingsFailed = true }) {
                Text(stringResource(R.string.access_open))
            }
            if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Text(stringResource(R.string.access_restricted_hint), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { if (!openAppInfo(context)) settingsFailed = true }) {
                    Text(stringResource(R.string.access_app_info))
                }
            }
            HorizontalDivider()
            StatusRow(
                label = R.string.status_listener,
                ok = connected,
                value = stringResource(if (connected) R.string.listener_connected else R.string.listener_disconnected),
            )
            if (listenerStuck) Text(stringResource(R.string.listener_stuck))
            HorizontalDivider()
            val enabled = current?.collectionEnabled == true
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = enabled,
                        enabled = current != null,
                        role = Role.Switch,
                        onValueChange = model::setCollectionEnabled,
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.status_collection), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            when {
                                current == null -> R.string.loading
                                enabled -> R.string.collection_on
                                else -> R.string.collection_off
                            },
                        ),
                    )
                }
                Switch(checked = enabled, onCheckedChange = null, enabled = current != null)
            }
            HorizontalDivider()
            val status = when (model.financeData) {
                null -> DashboardStatus.Loading
                false -> DashboardStatus.Off
                true -> dashboardStatus(processing, finance)
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = dropUnlessStarted(block = onProcessing))
                    .heightIn(min = 48.dp)
                    .padding(vertical = 4.dp),
            ) {
                Text(stringResource(R.string.processing_title), style = MaterialTheme.typography.titleMedium)
                Text(dashboardText(status))
            }
            HorizontalDivider()
            val loading = stringResource(R.string.loading)
            Stat(R.string.stat_apps, current?.selectedPackages?.size?.toString() ?: loading)
            Stat(
                R.string.stat_events,
                when {
                    !storage.initialized -> loading
                    // A count from storage that cannot be read would look like real data loss.
                    storage.problem == StorageProblem.DATABASE_UNAVAILABLE -> "—"
                    else -> storage.eventCount.toString()
                },
            )
            Stat(
                R.string.stat_last_event,
                when {
                    !storage.initialized -> loading
                    storage.problem == StorageProblem.DATABASE_UNAVAILABLE -> "—"
                    // The time is encrypted, so it can be unknown although there are records.
                    else -> storage.lastEventAt?.let(::formatTime)
                        ?: if (storage.eventCount > 0) "—" else stringResource(R.string.stat_none_yet)
                },
            )

            Button(onClick = onApps, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nav_apps)) }
            Button(onClick = onHistory, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nav_history)) }
            Button(onClick = onExport, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nav_export)) }
            Button(onClick = onFinance, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.nav_finance))
            }
            Button(onClick = onTransactions, modifier = Modifier.fillMaxWidth()) {
                TransactionsLabel(container, model.financeFile)
            }
            Button(onClick = onRules, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.nav_rules)) }
            TextButton(onClick = onAbout, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.about_title)) }
        }
    }

    if (confirmClear) {
        ClearAllDialog(
            problem = storage.problem,
            linkedEvents = rememberLinkedEvents(container.transactions::linkedEvents),
            onConfirm = {
                confirmClear = false
                model.deleteAll()
            },
            onDismiss = { confirmClear = false },
        )
    }
    MessageDialog(if (settingsFailed) R.string.settings_unavailable else null) { settingsFailed = false }
    MessageDialog(model.error, model::clearError)
}

@Composable
private fun StatusRow(@StringRes label: Int, ok: Boolean, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // Decorative: the adjacent text carries the same state.
        Icon(
            painterResource(if (ok) R.drawable.ic_ok else R.drawable.ic_warning),
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
            Text(value)
        }
    }
}

@Composable
private fun Stat(@StringRes label: Int, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun IssueCard(issue: Issue, onDismiss: () -> Unit) {
    val (title, body) = issueText(issue.kind)
    var extra = pluralStringResource(R.plurals.issue_count, issue.count, issue.count, formatTime(issue.lastOccurredAt))
    issue.detail?.let { extra += "\n" + stringResource(R.string.issue_detail, it) }
    AttentionCard(title, body, extra = extra) {
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
    }
}

private fun issueText(kind: IssueKind): Pair<Int, Int> = when (kind) {
    IssueKind.EVENT_NOT_SAVED -> R.string.issue_event_not_saved_title to R.string.issue_event_not_saved_body
    IssueKind.CAPTURE_FAILED -> R.string.issue_capture_failed_title to R.string.issue_capture_failed_body
    IssueKind.SETTINGS_UNREADABLE -> R.string.issue_settings_unreadable_title to R.string.issue_settings_unreadable_body
    IssueKind.SETTINGS_NOT_SAVED -> R.string.issue_settings_not_saved_title to R.string.issue_settings_not_saved_body
}
