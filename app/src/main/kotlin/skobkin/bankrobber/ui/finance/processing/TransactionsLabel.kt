package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.storage.FinanceStore

/**
 * What the dashboard's button to the transactions says, with the number to review. Two texts, so that the
 * button is still found by its name.
 */
@Composable
internal fun TransactionsLabel(container: AppContainer) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val count by produceState<Int?>(null, container, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            toReview(
                { FinanceStore.databaseFile(context).exists() },
                container.finance,
                container.transactions,
                container.processing,
            ).collect { value = it }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.nav_transactions))
        count?.takeIf { it > 0 }?.let { Text(stringResource(R.string.review_dashboard_count, it)) }
    }
}
