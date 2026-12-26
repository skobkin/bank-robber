package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Resolution
import skobkin.bankrobber.finance.transactions.resolve
import skobkin.bankrobber.finance.transactions.snapshot

/** What is said next to a name that cannot be taken as it is. */
enum class ReferenceMark { ARCHIVED, MISSING, UNCHECKED }

/** A stored reference as it is shown. [owner] is set only to tell namesakes apart. */
data class ShownReference(val name: String, val owner: String?, val mark: ReferenceMark?) {
    override fun toString(): String = "ShownReference"
}

/** The current name if the list has the item, else the stored one. Without a source nothing is marked. */
internal fun shownReference(ref: LookupRef, state: LookupState): ShownReference {
    val resolution = resolve(ref, state)
    val item = when (resolution) {
        is Resolution.Current -> resolution.item
        is Resolution.Archived -> resolution.item
        Resolution.Missing, Resolution.Unknown -> null
    }
    val mark = when (resolution) {
        is Resolution.Current -> null
        is Resolution.Archived -> ReferenceMark.ARCHIVED
        Resolution.Missing -> ReferenceMark.MISSING
        Resolution.Unknown -> ReferenceMark.UNCHECKED.takeIf { state != LookupState.NotConfigured }
    }
    val name = item?.name ?: ref.name
    val namesake = state.snapshot?.takeIf { it.source == ref.source }?.items.orEmpty()
        .any { it.kind == ref.kind && it.name == name && it.owner != ref.owner }
    return ShownReference(name, ref.owner.takeIf { namesake }, mark)
}

/** The lists as they are now, for every screen that names a reference. */
val LocalLookups = staticCompositionLocalOf<LookupState> { LookupState.NotConfigured }

@Composable
fun ProvideLookups(source: LookupSource, content: @Composable () -> Unit) {
    val state by source.state.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalLookups provides state, content = content)
}

/** How a reference reads on every screen. */
@Composable
internal fun referenceText(ref: LookupRef): String {
    val shown = shownReference(ref, LocalLookups.current)
    val name = shown.owner?.let { stringResource(R.string.lookup_owned, shown.name, it) } ?: shown.name
    val mark = when (shown.mark) {
        null -> return name
        ReferenceMark.ARCHIVED -> R.string.lookup_archived
        ReferenceMark.MISSING -> R.string.lookup_missing
        ReferenceMark.UNCHECKED -> R.string.lookup_unchecked
    }
    return stringResource(mark, name)
}
