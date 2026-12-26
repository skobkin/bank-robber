package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType

/** The two ways from an expense or income to a transfer. An ignored entry has to be restored first. */
@Composable
internal fun ChangeToTransfer(transaction: Transaction, enabled: Boolean, onByHand: () -> Unit, onCombine: () -> Unit) {
    val type = transaction.type
    if (type != TransactionType.EXPENSE && type != TransactionType.INCOME) return
    if (transaction.review == Review.IGNORED) return
    var open by rememberSaveable { mutableStateOf(false) }

    OutlinedButton(onClick = dropUnlessStarted { open = true }, enabled = enabled) {
        Text(stringResource(R.string.transaction_to_transfer))
    }
    if (!open) return
    @Composable
    fun way(label: Int, onClick: () -> Unit) {
        OutlinedButton(
            onClick = dropUnlessStarted {
                open = false
                onClick()
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
            // Not a pill, which cuts off the corners of a text that wraps.
            shape = MaterialTheme.shapes.small,
        ) { Text(stringResource(label)) }
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(R.string.transaction_to_transfer)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.transaction_to_transfer_body))
                way(R.string.transaction_to_transfer_by_hand, onByHand)
                way(R.string.transaction_to_transfer_combine, onCombine)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
