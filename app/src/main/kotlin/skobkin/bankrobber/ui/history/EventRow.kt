package skobkin.bankrobber.ui.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.ui.formatTime

fun typeLabel(type: EventType): Int = when (type) {
    EventType.POSTED -> R.string.type_posted
    EventType.REMOVED -> R.string.type_removed
}

/** Summary of an event, shared by history and the export review. */
@Composable
fun EventSummary(stored: StoredEvent, modifier: Modifier = Modifier) {
    val event = stored.event
    Column(modifier) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                event.appName(),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(typeLabel(event.type)), style = MaterialTheme.typography.labelLarge)
        }
        Text(formatTime(event.capturedAt), style = MaterialTheme.typography.labelSmall)
        Text(
            event.text.displayTitle() ?: stringResource(R.string.no_title),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        event.text.preview()?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (stored.comment != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_comment), contentDescription = null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.commented), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
