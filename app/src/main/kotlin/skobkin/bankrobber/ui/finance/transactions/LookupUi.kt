package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.LookupItem
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.LookupRef
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Resolution
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.choices
import skobkin.bankrobber.finance.transactions.resolve
import skobkin.bankrobber.finance.transactions.searchFold
import skobkin.bankrobber.finance.transactions.snapshot

/** What is said next to a name that cannot be taken as it is. */
internal enum class ReferenceMark { ARCHIVED, MISSING, UNCHECKED, OTHER_SOURCE }

/** A stored reference as it is shown. [owner] is set only to tell namesakes apart. */
internal data class ShownReference(val name: String, val owner: String?, val mark: ReferenceMark?) {
    override fun toString(): String = "ShownReference"
}

/** An item as the picker offers it. */
internal data class PickerRow(val ref: LookupRef, val owner: String?, val chosen: Boolean) {
    override fun toString(): String = "PickerRow"
}

internal fun pickerRows(
    state: LookupState,
    kind: LookupKind,
    type: TransactionType?,
    chosen: List<LookupRef>,
    query: String,
): List<PickerRow> {
    val snapshot = state.snapshot ?: return emptyList()
    val needle = searchFold(query.trim())
    return choices(kind, type, state)
        .filter { needle in searchFold(it.name) }
        .map { item ->
            val ref = snapshot.ref(item)
            PickerRow(ref, snapshot.ownerToShow(kind, item.name, item.owner), chosen.any { it.isSameItem(ref) })
        }
        // A label that is there already cannot be added again.
        .filterNot { kind == LookupKind.LABEL && it.chosen }
}

/** What an empty picker says about a list that could be read. */
@StringRes
internal fun emptyPickerText(
    state: LookupState,
    kind: LookupKind,
    type: TransactionType?,
    chosen: List<LookupRef>,
    query: String,
): Int {
    val offered = choices(kind, type, state)
    fun isOn(item: LookupItem) = state.snapshot?.ref(item)?.let { ref -> chosen.any { it.isSameItem(ref) } } == true
    val needle = searchFold(query.trim())
    val matching = offered.filter { needle in searchFold(it.name) }
    return when {
        offered.isEmpty() -> R.string.lookup_empty
        // Only labels are left out of the rows for being chosen.
        kind != LookupKind.LABEL || matching.isEmpty() -> R.string.lookup_no_match
        offered.all(::isOn) -> R.string.lookup_all_labels_on
        else -> R.string.lookup_matching_labels_on
    }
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
        Resolution.Unknown -> when (state.snapshot?.source) {
            // Without a list it is not known which source is the active one.
            null -> ReferenceMark.UNCHECKED.takeIf { state != LookupState.NotConfigured }
            ref.source -> ReferenceMark.UNCHECKED
            else -> ReferenceMark.OTHER_SOURCE
        }
    }
    val name = item?.name ?: ref.name
    val snapshot = state.snapshot?.takeIf { it.source == ref.source }
    return ShownReference(name, snapshot?.ownerToShow(ref.kind, name, ref.owner), mark)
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
        ReferenceMark.OTHER_SOURCE -> R.string.lookup_other_source
    }
    return stringResource(mark, name)
}
