package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import skobkin.bankrobber.R

private const val COUNT_TIMEOUT_MILLIS = 1_000L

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

/** Null if [query] does not know, fails or takes too long: a confirmation cannot wait for it. */
internal suspend fun knownCount(query: suspend () -> Int?): Int? = try {
    withTimeoutOrNull(COUNT_TIMEOUT_MILLIS) { query() }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
