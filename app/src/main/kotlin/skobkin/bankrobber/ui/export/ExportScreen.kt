package skobkin.bankrobber.ui.export

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import skobkin.bankrobber.R
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.StorageProblemCard
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.AppCheckRow
import skobkin.bankrobber.ui.history.EventSummary
import skobkin.bankrobber.ui.history.HistoryViewModel
import skobkin.bankrobber.ui.history.appName
import skobkin.bankrobber.ui.history.sourceApps
import skobkin.bankrobber.ui.history.typeLabel

private val fileStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

@Composable
fun ExportScreen(model: ExportViewModel, history: HistoryViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val snapshot by history.history.collectAsStateWithLifecycle()
    val historyFilter by history.filter.collectAsStateWithLifecycle()
    val storage by history.status.collectAsStateWithLifecycle()
    // A generic MIME type keeps document providers from appending another extension.
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        model.export(uri, history.history, history.filter.value)
    }

    val problem = storage.problem
    // An outage stopped the load. What was read may still be rescued by exporting it.
    val stopped = snapshot.stopped
    LaunchedEffect(snapshot) { model.beginReview(snapshot) }

    val review = model.review(historyFilter)
    val ready = (!snapshot.loading || stopped) && review != null
    val candidates = remember(snapshot.events, review) { review?.candidates(snapshot.events).orEmpty() }
    val included = remember(snapshot, review) { model.exportable(snapshot, historyFilter) }
    val notListed = remember(snapshot.events, review) { review?.notListed(snapshot.events) ?: 0 }
    val apps = remember(snapshot.events) { sourceApps(snapshot.events) }
    val writing = model.result == ExportResult.Writing

    // Leaving would discard the outcome of a running export.
    BackHandler(enabled = writing) {}

    Screen(
        title = stringResource(R.string.nav_export),
        onBack = { if (!writing) onBack() },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ResultMessage(model.result)
                    if (stopped) {
                        Text(stringResource(R.string.export_incomplete), color = MaterialTheme.colorScheme.error)
                    }
                    if (ready) Text(stringResource(R.string.export_count, included.size, candidates.size))
                    Button(
                        onClick = { model.freeze(snapshot, historyFilter) },
                        enabled = ready && included.isNotEmpty() && !writing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.export_button))
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            item(key = "scope") {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    ExportScope.entries.forEach { scope ->
                        ScopeRow(scope, model.scope == scope) { model.chooseScope(scope) }
                    }
                    if (model.scope == ExportScope.APPS) {
                        apps.forEach { (packageName, name) ->
                            AppCheckRow(name, packageName, packageName in model.apps) {
                                model.chooseApp(packageName, it)
                            }
                        }
                    }
                    if (model.scope == ExportScope.FILTER) FilterDescription(historyFilter, apps)
                    if (snapshot.unreadableCount > 0) {
                        Text(
                            pluralStringResource(
                                R.plurals.export_warning_unreadable,
                                snapshot.unreadableCount,
                                snapshot.unreadableCount,
                            ),
                        )
                    }
                    if (problem != null) StorageProblemCard(problem, onRetry = history::retry)
                    if (!ready && !stopped) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(stringResource(R.string.history_loading))
                    } else if (ready && notListed > 0) {
                        Text(pluralStringResource(R.plurals.export_new, notListed, notListed))
                        TextButton(onClick = { model.reviewAll(snapshot) }) {
                            Text(stringResource(R.string.export_new_review))
                        }
                    }
                }
                HorizontalDivider()
            }
            if (ready) {
                items(candidates, key = { it.event.id }) { stored ->
                    ReviewRow(
                        stored = stored,
                        included = stored.event.id !in model.excludedIds,
                        onInclude = { model.include(stored.event.id, it) },
                        onOpen = { onOpen(stored.event.id) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    model.pending?.let { pending ->
        val count = pending.records.size
        var text = pluralStringResource(R.plurals.export_warning_count, count, count) + "\n\n" +
            stringResource(R.string.export_warning_body)
        if (pending.unreadableCount > 0) {
            text += "\n\n" + pluralStringResource(
                R.plurals.export_warning_unreadable,
                pending.unreadableCount,
                pending.unreadableCount,
            )
        }
        // Said again here, because the start of the list may have been out of sight.
        if (pending.notListed > 0) {
            text += "\n\n" + pluralStringResource(R.plurals.export_new, pending.notListed, pending.notListed)
        }
        if (pending.incomplete) text += "\n\n" + stringResource(R.string.export_incomplete)
        ConfirmDialog(
            title = stringResource(R.string.export_warning_title),
            text = text,
            confirm = stringResource(R.string.export_warning_confirm),
            onConfirm = {
                if (model.confirm()) {
                    try {
                        createDocument.launch("bank-robber-${fileStamp.format(LocalDateTime.now())}.jsonl")
                    } catch (_: ActivityNotFoundException) {
                        model.pickerUnavailable()
                    }
                }
            },
            onDismiss = model::discard,
        )
    }
    MessageDialog(history.error, history::clearError)
}

@Composable
private fun ResultMessage(result: ExportResult?) {
    when (result) {
        null -> Unit
        ExportResult.Writing -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(stringResource(R.string.export_writing))
        }
        is ExportResult.Done -> {
            Text(pluralStringResource(R.plurals.export_done, result.count, result.count))
            if (result.incomplete) {
                Text(stringResource(R.string.export_done_incomplete), color = MaterialTheme.colorScheme.error)
            }
        }
        ExportResult.Failed -> Text(stringResource(R.string.export_failed), color = MaterialTheme.colorScheme.error)
        ExportResult.NoPicker ->
            Text(stringResource(R.string.export_no_picker), color = MaterialTheme.colorScheme.error)
        ExportResult.ReviewLost ->
            Text(stringResource(R.string.export_review_lost), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun ScopeRow(scope: ExportScope, selected: Boolean, onSelect: () -> Unit) {
    val label = when (scope) {
        ExportScope.ALL -> R.string.export_scope_all
        ExportScope.APPS -> R.string.export_scope_apps
        ExportScope.FILTER -> R.string.export_scope_filter
    }
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(stringResource(label), Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun FilterDescription(filter: EventFilter, apps: List<Pair<String, String>>) {
    val all = stringResource(R.string.export_filter_all)
    val names = apps.toMap()
    val chosen = filter.packages.joinToString { names[it] ?: it }.ifEmpty { all }
    val type = filter.type?.let { stringResource(typeLabel(it)) } ?: all
    Text(stringResource(R.string.export_filter_summary, chosen, type))
}

@Composable
private fun ReviewRow(stored: StoredEvent, included: Boolean, onInclude: (Boolean) -> Unit, onOpen: () -> Unit) {
    val description = stringResource(
        R.string.export_include,
        stored.event.appName(),
        formatTime(stored.event.capturedAt),
    )
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = included,
            onCheckedChange = onInclude,
            modifier = Modifier.semantics { contentDescription = description },
        )
        EventSummary(
            stored,
            Modifier
                .weight(1f)
                .clickable(onClickLabel = stringResource(R.string.export_open), onClick = onOpen)
                .padding(8.dp),
        )
    }
}
