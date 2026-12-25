package skobkin.bankrobber.ui.finance.institutions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.finance.refusal

/**
 * Calls [onOutcome] when the screen is done, and again whenever its lifecycle state changes. Navigation
 * ignores the call while another screen is on top: this one also shows during a back gesture from there
 * and while it fades out.
 */
@Composable
internal fun LeaveEffect(model: EntityViewModel, onOutcome: (Outcome) -> Unit) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(model.outcome, state) { model.outcome?.let(onOutcome) }
}

/** A row that opens something: a title and, below it, what tells it apart. */
@Composable
internal fun EntityRow(
    title: String,
    details: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    Column(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (details != null) Text(details, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (note != null) {
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The aliases and notes of a form, hidden until asked for. */
@Composable
internal fun OptionalDetails(expanded: Boolean, onExpand: (Boolean) -> Unit, content: @Composable () -> Unit) {
    val state = stringResource(if (expanded) R.string.institutions_expanded else R.string.institutions_collapsed)
    TextButton(onClick = { onExpand(!expanded) }, modifier = Modifier.semantics { stateDescription = state }) {
        Text(
            stringResource(
                if (expanded) R.string.institutions_details_hide else R.string.institutions_details_show,
            ),
        )
    }
    if (expanded) content()
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

/** Archive or restore, and delete, of an existing entity. Both ignore taps while the screen fades out. */
@Composable
internal fun EntityActions(
    archived: Boolean,
    canArchive: Boolean,
    canDelete: Boolean,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = dropUnlessStarted(block = onArchive), enabled = canArchive) {
            Text(stringResource(if (archived) R.string.institutions_restore else R.string.institutions_archive))
        }
        TextButton(onClick = dropUnlessStarted(block = onDelete), enabled = canDelete) {
            Text(stringResource(R.string.institutions_delete))
        }
    }
}

/** A refusal that belongs to no field. */
@Composable
internal fun FormMessage(message: String?) {
    if (message != null) Text(message, Modifier.refusal(message), color = MaterialTheme.colorScheme.error)
}
