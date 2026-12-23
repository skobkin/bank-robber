package skobkin.bankrobber.ui.export

import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.StoredEvent

enum class ExportScope { ALL, APPS, FILTER }

/**
 * The records that were listed when a review began, by sequence number: all from [first] to [last]
 * except [missing]. Storage reads the newest records first, so what an interrupted load did not reach
 * lies below [first], and this stays small enough for saved state.
 */
data class ListedRecords(val first: Long, val last: Long, val missing: Set<Long>) {
    operator fun contains(stored: StoredEvent): Boolean = stored.seq in first..last && stored.seq !in missing

    fun toLongArray(): LongArray = longArrayOf(first, last) + missing

    companion object {
        fun of(events: List<StoredEvent>): ListedRecords {
            val seqs = events.map { it.seq }.toSet()
            val range = if (seqs.isEmpty()) LongRange.EMPTY else seqs.min()..seqs.max()
            return ListedRecords(range.first, range.last, range.filterNot { it in seqs }.toSet())
        }

        fun of(saved: LongArray) = ListedRecords(saved[0], saved[1], saved.drop(2).toSet())
    }
}

/**
 * What the user is reviewing. Only records in [listed] take part, so events that arrive or become
 * readable during the review cannot get into the file unseen. This relies on storage not reusing
 * sequence numbers, not even after "clear all".
 */
data class ExportReview(
    val scope: ExportScope,
    val apps: Set<String>,
    val historyFilter: EventFilter,
    val listed: ListedRecords,
    val excludedIds: Set<String>,
) {
    private fun inScope(stored: StoredEvent): Boolean = when (scope) {
        ExportScope.ALL -> true
        // Unlike in EventFilter, no chosen app means nothing.
        ExportScope.APPS -> stored.event.packageName in apps
        ExportScope.FILTER -> historyFilter.matches(stored.event)
    }

    /** The review list, in the order of [events]. */
    fun candidates(events: List<StoredEvent>): List<StoredEvent> =
        events.filter { it in listed && inScope(it) }

    fun included(events: List<StoredEvent>): List<StoredEvent> =
        candidates(events).filter { it.event.id !in excludedIds }

    fun notListed(events: List<StoredEvent>): Int = events.count { it !in listed && inScope(it) }
}
