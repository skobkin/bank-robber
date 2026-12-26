package skobkin.bankrobber.ui

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.finance.transactions.knownCount
import skobkin.bankrobber.ui.finance.transactions.linkWarning

@Composable
fun AttentionCard(
    @StringRes title: Int,
    @StringRes body: Int,
    modifier: Modifier = Modifier,
    extra: String? = null,
    actions: @Composable () -> Unit,
) {
    Card(
        modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_warning), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            }
            Text(stringResource(body))
            if (extra != null) Text(extra, style = MaterialTheme.typography.bodySmall)
            Row { actions() }
        }
    }
}

/** [onClearAll] is offered only for problems that clearing can resolve. */
@Composable
fun StorageProblemCard(
    problem: StorageProblem,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onClearAll: (() -> Unit)? = null,
) {
    val (title, body) = when (problem) {
        StorageProblem.KEY_LOST -> R.string.problem_key_lost_title to R.string.problem_key_lost_body
        StorageProblem.KEYSTORE_UNAVAILABLE ->
            R.string.problem_keystore_title to R.string.problem_keystore_body
        StorageProblem.DATABASE_UNAVAILABLE ->
            R.string.problem_database_title to R.string.problem_database_body
        StorageProblem.NOT_WRITABLE ->
            R.string.problem_not_writable_title to R.string.problem_not_writable_body
    }
    AttentionCard(title, body, modifier) {
        TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
        val clearable = problem == StorageProblem.KEY_LOST || problem == StorageProblem.DATABASE_UNAVAILABLE
        if (onClearAll != null && clearable) {
            TextButton(onClick = onClearAll) { Text(stringResource(R.string.history_clear)) }
        }
    }
}

/** Unless the key is known to be gone, unreadable records may be intact, so clearing needs an extra step. */
internal fun clearingNeedsTick(problem: StorageProblem, sdk: Int): Boolean = when (problem) {
    StorageProblem.NOT_WRITABLE -> false
    // Android 11 and older also report a failing key store as a missing key.
    StorageProblem.KEY_LOST -> sdk < Build.VERSION_CODES.S
    StorageProblem.KEYSTORE_UNAVAILABLE, StorageProblem.DATABASE_UNAVAILABLE -> true
}

/** How many events transactions are linked to, null while or if that is not known. */
@Composable
internal fun rememberLinkedEvents(query: suspend () -> Int?): Int? =
    produceState<Int?>(null) { value = knownCount(query) }.value

@Composable
fun ClearAllDialog(problem: StorageProblem?, linkedEvents: Int?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val risky = problem != null && clearingNeedsTick(problem, Build.VERSION.SDK_INT)
    var acknowledged by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (risky) R.string.clear_unreadable_title else R.string.history_clear_title))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(if (risky) R.string.clear_unreadable_body else R.string.history_clear_body))
                linkWarning(linkedEvents, R.plurals.clear_links)?.let { Text(it, Modifier.padding(top = 8.dp)) }
                if (risky) {
                    AcknowledgementRow(stringResource(R.string.clear_unreadable_ack), acknowledged) {
                        acknowledged = it
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !risky || acknowledged) {
                Text(stringResource(R.string.history_clear_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The tick that a destructive dialog asks for first. */
@Composable
internal fun AcknowledgementRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Text(text)
    }
}
