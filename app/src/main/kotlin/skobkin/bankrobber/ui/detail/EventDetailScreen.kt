package skobkin.bankrobber.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.MessageDialog
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.StorageProblemCard
import skobkin.bankrobber.ui.history.HistoryViewModel
import skobkin.bankrobber.ui.history.appName
import skobkin.bankrobber.ui.linkWarning

@Composable
fun EventDetailScreen(
    model: EventDetailViewModel,
    drafts: CommentDraftsViewModel,
    history: HistoryViewModel,
    transactions: TransactionActions,
    /** What background processing made of the notification. */
    processing: @Composable () -> Unit,
    /** Another screen of this notification is below, which keeps the draft when this one is left. */
    overAnother: Boolean,
    onBack: () -> Unit,
) {
    val snapshot by history.history.collectAsStateWithLifecycle()
    val stored = remember(snapshot.events) { snapshot.events.firstOrNull { it.event.id == model.eventId } }
    val storage by history.status.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }

    val id = model.eventId
    val draft = drafts.text(id)
    // While the record is not available (still loading, or gone) any typed text counts as unsaved.
    val dirty = draft != null && (stored == null || draft != stored.comment.orEmpty())
    // Once storage shows the typed text there is nothing left to keep or to ask about. Compares the
    // current draft: typing may have gone on since this composition.
    LaunchedEffect(stored?.comment, draft) {
        if (stored != null && drafts.text(id) == stored.comment.orEmpty()) {
            drafts.edit(id, null)
            confirmDiscard = false
        }
    }
    LaunchedEffect(model.deleted) { if (model.deleted) onBack() }
    // During a save it is too late to discard the text and too early to know that it is safe.
    val askToDiscard = { confirmDiscard = !drafts.isSaving(id) }
    val guarded = dirty && !overAnother
    BackHandler(enabled = guarded, onBack = askToDiscard)

    Screen(
        title = stored?.event?.appName() ?: stringResource(R.string.detail_title),
        onBack = if (guarded) askToDiscard else onBack,
        actions = {
            if (stored != null) {
                IconButton(onClick = { confirmDelete = true }) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.detail_delete))
                }
            }
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
        val problem = storage.problem
        if (stored != null) {
            EventContent(model, drafts, stored, dirty, transactions, processing, modifier)
        } else {
            Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                if (problem != null) StorageProblemCard(problem, onRetry = history::retry)
                if (snapshot.loading && !snapshot.stopped) {
                    CircularProgressIndicator()
                } else if (!snapshot.loading && !snapshot.stopped && problem == null) {
                    // Which records are unreadable is not known, only how many.
                    val gone = snapshot.unreadableCount == 0
                    Text(stringResource(if (gone) R.string.detail_missing else R.string.detail_unavailable))
                }
                // Typed text stays visible and copyable even without its record.
                if (draft != null) SelectionContainer { Text(draft, Modifier.padding(top = 16.dp)) }
            }
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.detail_delete_title),
            text = listOfNotNull(
                stringResource(R.string.detail_delete_body),
                linkWarning(model.linkedTransactions, R.plurals.delete_event_links),
            ).joinToString("\n\n"),
            confirm = stringResource(R.string.detail_delete_confirm),
            onConfirm = {
                confirmDelete = false
                model.delete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (confirmDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.detail_discard_title),
            text = stringResource(R.string.detail_comment_unsaved),
            confirm = stringResource(R.string.detail_discard_confirm),
            onConfirm = {
                confirmDiscard = false
                drafts.edit(id, null)
                onBack()
            },
            onDismiss = { confirmDiscard = false },
        )
    }
    MessageDialog(model.error, model::clearError)
    MessageDialog(R.string.failed_comment.takeIf { drafts.failed(id) }) { drafts.clearFailure(id) }
    MessageDialog(history.error, history::clearError)
}

@Composable
private fun EventContent(
    model: EventDetailViewModel,
    drafts: CommentDraftsViewModel,
    stored: StoredEvent,
    dirty: Boolean,
    transactions: TransactionActions,
    processing: @Composable () -> Unit,
    modifier: Modifier,
) {
    val fields = remember(stored.event) { detailFields(stored.event) }
    LazyColumn(modifier) {
        item(key = "transactions") {
            EventTransactions(model, transactions)
            HorizontalDivider()
        }
        item(key = "processing") { processing() }
        item(key = "comment") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = drafts.text(model.eventId) ?: stored.comment.orEmpty(),
                    onValueChange = { drafts.edit(model.eventId, it) },
                    label = { Text(stringResource(R.string.detail_comment)) },
                    minLines = 2,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { drafts.save(model.eventId) }, enabled = dirty && !drafts.isSaving(model.eventId)) {
                        Text(stringResource(R.string.detail_comment_save))
                    }
                    if (drafts.isSaving(model.eventId)) {
                        Text(stringResource(R.string.detail_comment_saving))
                    } else if (dirty) {
                        Text(stringResource(R.string.detail_comment_unsaved))
                    } else if (stored.comment != null) {
                        Text(stringResource(R.string.detail_comment_saved))
                    }
                }
            }
            HorizontalDivider()
        }
        items(fields, key = { it.name }) { FieldView(it) }
    }
}

@Composable
private fun FieldView(field: DetailField) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            field.name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        val value = field.value
        if (value is DetailValue.Text && value.value.isNotEmpty()) {
            // The filled box makes leading and trailing whitespace visible.
            Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                SelectionContainer {
                    Text(value.value, fontFamily = FontFamily.Monospace)
                }
            }
            Text(
                pluralStringResource(R.plurals.value_length, value.value.length, value.value.length),
                style = MaterialTheme.typography.labelSmall,
            )
        } else {
            Text(
                stringResource(
                    when (value) {
                        DetailValue.Null -> R.string.value_null
                        DetailValue.EmptyList -> R.string.value_empty_list
                        is DetailValue.Text -> R.string.value_empty
                    },
                ),
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}
