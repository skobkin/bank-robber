package skobkin.bankrobber.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.ui.ClearAllDialog
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.StorageProblemCard
import skobkin.bankrobber.ui.rememberLinkedEvents
import skobkin.bankrobber.ui.selectedMark

/** With [linked] it picks a notification to attach to a transaction; those have it already. */
@Composable
fun HistoryScreen(
    model: HistoryViewModel,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onExport: () -> Unit,
    linked: Set<String>? = null,
) {
    val history by model.history.collectAsStateWithLifecycle()
    val filter by model.filter.collectAsStateWithLifecycle()
    val storage by model.status.collectAsStateWithLifecycle()
    var choosingApps by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val visible = remember(history.events, filter) { history.events.filter { filter.matches(it.event) } }
    val apps = remember(history.events, filter.packages) {
        val present = sourceApps(history.events)
        // Filtered apps without records left must stay listed so they can be unchecked.
        present + (filter.packages - present.map { it.first }.toSet()).map { it to it }
    }

    Screen(
        title = stringResource(if (linked == null) R.string.nav_history else R.string.transaction_attach),
        onBack = onBack,
        actions = {
            if (linked == null) {
                TextButton(onClick = onExport) { Text(stringResource(R.string.history_export)) }
                TextButton(onClick = { confirmClear = true }) { Text(stringResource(R.string.history_clear)) }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = filter.packages.isNotEmpty(),
                    leadingIcon = selectedMark(filter.packages.isNotEmpty()),
                    onClick = { choosingApps = true },
                    label = {
                        Text(
                            if (filter.packages.isEmpty()) {
                                stringResource(R.string.filter_apps)
                            } else {
                                stringResource(R.string.filter_apps_count, filter.packages.size)
                            },
                        )
                    },
                )
                (listOf(null) + EventType.entries).forEach { type ->
                    FilterChip(
                        selected = filter.type == type,
                        leadingIcon = selectedMark(filter.type == type),
                        onClick = { model.setType(type) },
                        label = { Text(stringResource(type?.let(::typeLabel) ?: R.string.filter_all_types)) },
                    )
                }
            }
            val problem = storage.problem
            if (problem != null) {
                StorageProblemCard(
                    problem,
                    onRetry = model::retry,
                    // In landscape or with a large font the card can be taller than the screen.
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                )
            }
            // A load stopped by a database error stays "loading"; the problem card explains it.
            if (history.loading && !history.stopped) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(R.string.history_loading), Modifier.padding(horizontal = 16.dp))
            }
            if (history.unreadableCount > 0) {
                Text(
                    pluralStringResource(R.plurals.unreadable, history.unreadableCount, history.unreadableCount),
                    Modifier.padding(16.dp),
                )
            }
            if (!history.loading && problem == null && visible.isEmpty()) {
                val message = when {
                    history.events.isNotEmpty() -> R.string.history_empty_filtered
                    history.unreadableCount == 0 -> R.string.history_empty
                    // The count of unreadable records above says it all.
                    else -> null
                }
                if (message != null) Text(stringResource(message), Modifier.padding(16.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(visible, key = { it.event.id }) { stored ->
                    val taken = linked != null && stored.event.id in linked
                    Column(Modifier.fillMaxWidth().clickable(enabled = !taken) { onOpen(stored.event.id) }) {
                        EventSummary(stored, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                        if (taken) {
                            Text(
                                stringResource(R.string.transaction_already_linked),
                                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            )
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    if (choosingApps) {
        AlertDialog(
            onDismissRequest = { choosingApps = false },
            title = { Text(stringResource(R.string.filter_apps_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    apps.forEach { (packageName, name) ->
                        val checked = packageName in filter.packages
                        AppCheckRow(name, packageName, checked) {
                            model.setPackages(if (it) filter.packages + packageName else filter.packages - packageName)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingApps = false }) { Text(stringResource(R.string.ok)) } },
            dismissButton = {
                TextButton(onClick = { model.setPackages(emptySet()) }) {
                    Text(stringResource(R.string.filter_apps_reset))
                }
            },
        )
    }
    if (confirmClear) {
        ClearAllDialog(
            problem = storage.problem,
            linkedEvents = rememberLinkedEvents(model::linkedEvents),
            onConfirm = {
                confirmClear = false
                model.deleteAll()
            },
            onDismiss = { confirmClear = false },
        )
    }
    MessageDialog(model.error, model::clearError)
}

@Composable
fun AppCheckRow(name: String, packageName: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(name)
            if (name != packageName) Text(packageName)
        }
    }
}
