package skobkin.bankrobber.ui.export

import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.StoredEvent

enum class ExportScope { ALL, APPS, FILTER }

/**
 * What the user is reviewing. Only records up to [cutoffSeq] take part, so events that arrive during
 * the review cannot get into the file unseen. This relies on sequence numbers not being reused, and
 * storage restarts them after "clear all": that action must stay unreachable from an open review.
 */
data class ExportReview(
    val scope: ExportScope,
    val apps: Set<String>,
    val historyFilter: EventFilter,
    val cutoffSeq: Long,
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
        events.filter { it.seq <= cutoffSeq && inScope(it) }

    fun included(events: List<StoredEvent>): List<StoredEvent> =
        candidates(events).filter { it.event.id !in excludedIds }

    fun arrivedAfter(events: List<StoredEvent>): Int = events.count { it.seq > cutoffSeq && inScope(it) }
}

fun maxSeq(events: List<StoredEvent>): Long = events.maxOfOrNull { it.seq } ?: 0L
