package skobkin.bankrobber.finance.transactions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * An item of an external list: what a [LookupRef] needs, and whether it can still be chosen. The source
 * has to keep its texts within [TransactionLimits.REFERENCE].
 */
data class LookupItem(
    val kind: LookupKind,
    val owner: String?,
    val externalId: String,
    val name: String,
    val archived: Boolean = false,
    val direction: CategoryDirection? = null,
) {
    override fun toString(): String = "LookupItem($kind)"
}

/** The lists of one source as they were read completely. */
data class LookupSnapshot(val source: String, val items: List<LookupItem>) {
    /** What a selection of [item] stores. */
    fun ref(item: LookupItem) =
        LookupRef(source, item.kind, item.owner, item.externalId, item.name, item.direction)

    /** [owner] where the list has [name] under another one too, so that it is needed to tell them apart. */
    fun ownerToShow(kind: LookupKind, name: String, owner: String?): String? =
        owner.takeIf { items.any { it.kind == kind && it.name == name && it.owner != owner } }

    override fun toString(): String = "LookupSnapshot"
}

sealed interface LookupState {
    data object NotConfigured : LookupState

    /** [last] is what was read before, if anything was. */
    data class Unavailable(val last: LookupSnapshot?) : LookupState

    data class Available(val snapshot: LookupSnapshot) : LookupState
}

/** The lists there are to choose from, up to date or not. */
val LookupState.snapshot: LookupSnapshot?
    get() = when (this) {
        LookupState.NotConfigured -> null
        is LookupState.Unavailable -> last
        is LookupState.Available -> snapshot
    }

/** Where classifications come from. It is read only. */
interface LookupSource {
    val state: StateFlow<LookupState>
}

/** Without a source there is nothing to choose from. */
object NoLookupSource : LookupSource {
    override val state: StateFlow<LookupState> =
        MutableStateFlow<LookupState>(LookupState.NotConfigured).asStateFlow()
}

/** What can be said about a stored reference now. */
sealed interface Resolution {
    data class Current(val item: LookupItem) : Resolution

    data class Archived(val item: LookupItem) : Resolution

    data object Missing : Resolution

    data object Unknown : Resolution
}

/**
 * By identity only, never by name. An item is missing only if a current list of the same source lacks
 * it; everything else that is not found is unknown.
 */
fun resolve(ref: LookupRef, state: LookupState): Resolution {
    val snapshot = state.snapshot?.takeIf { it.source == ref.source } ?: return Resolution.Unknown
    val item = snapshot.items.firstOrNull { snapshot.ref(it).isSameItem(ref) }
    return when {
        item == null -> if (state is LookupState.Available) Resolution.Missing else Resolution.Unknown
        item.archived -> Resolution.Archived(item)
        else -> Resolution.Current(item)
    }
}

/** What can be chosen for an entry of [type]. */
fun choices(kind: LookupKind, type: TransactionType?, state: LookupState): List<LookupItem> =
    state.snapshot?.items.orEmpty()
        .filter { it.kind == kind && !it.archived && it.direction.suits(type) }
        .sortedWith(
            compareBy<LookupItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                .thenBy { it.owner.orEmpty() }
                .thenBy { it.externalId },
        )

/** Only a category has a direction; without one, or without a type, everything suits. */
internal fun CategoryDirection?.suits(type: TransactionType?): Boolean =
    this == null || type == null || name == type.name
