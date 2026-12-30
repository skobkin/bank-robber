package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import skobkin.bankrobber.R
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName
import skobkin.bankrobber.ui.history.preview

internal const val UNCERTAIN_PAGE = 50

/** One of the list; [event] says why there is nothing to show of it where that is so. */
data class UncertainRow(val eventId: String, val row: DecisionLookup, val event: EventLookup) {
    override fun toString(): String = "UncertainRow"
}

/** The notifications recorded around a switch. */
class UncertainViewModel(
    finance: FinanceRepository,
    private val processing: ProcessingRepository,
    private val events: EventRepository,
    changes: StateFlow<Long>,
) : FinanceViewModel(finance) {
    /** Null until the first page was read. */
    var rows: List<UncertainRow>? by mutableStateOf(null)
        private set

    var more: Boolean by mutableStateOf(false)
        private set

    var failed: Boolean by mutableStateOf(false)
        private set

    val processingState: StateFlow<ProcessingState> = processing.state

    private var wanted = UNCERTAIN_PAGE

    private val loads = Mutex()

    init {
        viewModelScope.launch { changes.collect { load() } }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    fun showMore() {
        wanted += UNCERTAIN_PAGE
        refresh()
    }

    fun leaveAll() = exclusive(R.string.review_failed) {
        processing.leaveAllUncertain()
        load()
    }

    private suspend fun load() = loads.withLock {
        try {
            processing.open()
            val found = mutableListOf<UncertainRow>()
            var after: Long? = null
            do {
                val page = processing.page(DecisionState.UNCERTAIN, after, UNCERTAIN_PAGE)
                for (entry in page.entries) {
                    found += UncertainRow(entry.eventId, entry.decision, events.find(entry.eventId))
                }
                after = page.next
            } while (after != null && found.size < wanted)
            rows = found
            more = after != null
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
}

@Composable
internal fun UncertainScreen(model: UncertainViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val state by model.processingState.collectAsStateWithLifecycle()
    val count = (state as? ProcessingState.Ready)?.counts?.get(DecisionState.UNCERTAIN) ?: 0
    var confirm by rememberSaveable { mutableStateOf(false) }
    // A deleted notification changes nothing here by itself.
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    Screen(title = stringResource(R.string.review_title_uncertain), onBack = onBack) { padding ->
        FinanceContent(model, padding) { _ ->
            val rows = model.rows
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "intro") {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.review_uncertain_intro))
                        if (count > 0) {
                            OutlinedButton(
                                onClick = dropUnlessStarted { confirm = true },
                                enabled = !model.busy,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.review_uncertain_leave)) }
                        }
                    }
                    HorizontalDivider()
                }
                if (model.failed) {
                    item(key = "failed") {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            Text(stringResource(R.string.review_uncertain_failed))
                            TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                        }
                    }
                }
                when {
                    rows == null -> if (!model.failed) {
                        item(key = "loading") {
                            val loading = stringResource(R.string.loading)
                            CircularProgressIndicator(
                                Modifier.padding(16.dp).semantics { contentDescription = loading },
                            )
                        }
                    }
                    rows.isEmpty() -> item(key = "empty") {
                        Text(stringResource(R.string.review_uncertain_empty), Modifier.padding(16.dp))
                    }
                    else -> {
                        items(rows, key = { it.eventId }) { row ->
                            Row(row, onOpen)
                            HorizontalDivider()
                        }
                        if (model.more) {
                            item(key = "more") {
                                TextButton(onClick = model::showMore, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.review_uncertain_more))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirm && count > 0) {
        ConfirmDialog(
            title = stringResource(R.string.review_uncertain_leave_title),
            text = pluralStringResource(R.plurals.review_uncertain_leave_body, count, count),
            confirm = stringResource(R.string.review_uncertain_leave),
            onConfirm = {
                confirm = false
                model.leaveAll()
            },
            onDismiss = { confirm = false },
        )
    }
}

@Composable
private fun Row(row: UncertainRow, onOpen: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = dropUnlessStarted { onOpen(row.eventId) })
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        val event = (row.event as? EventLookup.Found)?.event?.event
        if (row.row == DecisionLookup.Unreadable) Text(stringResource(R.string.review_item_unreadable))
        if (event == null) {
            Text(stringResource(eventProblemText(row.event)))
        } else {
            Text(event.appName(), style = MaterialTheme.typography.titleSmall)
            Text(formatTime(event.capturedAt), style = MaterialTheme.typography.bodySmall)
            event.text.preview()?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}
