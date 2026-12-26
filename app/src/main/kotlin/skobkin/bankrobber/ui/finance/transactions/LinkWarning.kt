package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R

/**
 * What a confirmation of deleting notifications says about transactions, null if nothing is linked.
 * A null [count] is not known. [counted] words a positive one.
 */
@Composable
internal fun linkWarning(count: Int?, @PluralsRes counted: Int): String? = when (count) {
    null -> stringResource(R.string.delete_links_unknown)
    0 -> null
    else -> pluralStringResource(counted, count, count)
}
