package skobkin.bankrobber.processing

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.rules.SkipReason
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType

/** An event the walk could not read. */
@Serializable
internal data class Gap(val position: EventPosition, val eventId: String? = null) {
    override fun toString(): String = "Gap"
}

/** Some notifications up to [until] may not have been processed. [search] is where looking for them is. */
@Serializable
internal data class Missed(val until: EventPosition, val search: EventPosition? = null) {
    override fun toString(): String = "Missed"
}

/** The one stored record of background processing. No record means Off. */
@Serializable
internal data class ProcessingRecord(
    val eligibility: Eligibility = Eligibility(),
    val updates: Updates = Updates(),
    val cursor: EventPosition? = null,
    val gaps: List<Gap> = emptyList(),
    val missed: Missed? = null,
) {
    override fun toString(): String = "ProcessingRecord"
}

/** A stored event as the walk saw it; [event] is null if it cannot be read. */
internal class Seen(val position: EventPosition, val eventId: String?, val event: CapturedEvent?)

/** The row an event has already: none, one that only stands for an unreadable event, or a decision. */
internal enum class Existing { NONE, UNREAD, DECIDED }

internal data class Judged(val state: DecisionState, val decision: Decision)

/** What to store together. A null row is removed. */
internal class Step(val record: ProcessingRecord, val rows: Map<String, Judged?> = emptyMap())

/** The apps linked to the institutions that are not archived. */
internal fun linkedSources(institutions: Collection<Institution>): Set<Source> =
    ProcessingSettings(default = ProcessingMode.PREPARE).sources(institutions)

/**
 * The record after a change of settings or links. Sources that turn on or off get an open boundary at
 * [before], or else at the cursor or the first start. With none of those there is nothing to name, so
 * only the settings are kept and the switch stays pending.
 */
internal fun ProcessingRecord.switched(
    settings: ProcessingSettings,
    institutions: Collection<Institution>,
    before: EventPosition?,
): ProcessingRecord {
    if (settings.sources(institutions) != eligibility.openSources) {
        val at = before ?: cursor ?: eligibility.readFrom(null)
        if (at != null) return copy(eligibility = eligibility.begin(settings, institutions, at))
    }
    return if (settings == eligibility.settings) this else copy(eligibility = eligibility.copy(settings = settings))
}

/** A switch is not completed, or the spans are not those of what is on. */
internal fun ProcessingRecord.switchPending(institutions: Collection<Institution>): Boolean =
    eligibility.open || eligibility.settings.sources(institutions) != eligibility.openSources

/** One batch of events in insertion order; [end] is where the next one starts. */
internal fun ProcessingRecord.walked(seen: List<Seen>, end: EventPosition, existing: (String) -> Existing): Step {
    var keys = updates
    val unread = gaps.toMutableList()
    val rows = mutableMapOf<String, Judged?>()
    for (one in seen) {
        val event = one.event
        if (event == null) {
            val row = one.eventId?.let(existing)
            if (!eligibility.covers(one.position) || row == Existing.DECIDED) continue
            unread += Gap(one.position, one.eventId)
            if (row == Existing.NONE) rows[one.eventId] = unreadable(one.position, byWalk = true)
            continue
        }
        val at = eligibility.atRecording(event.packageName, one.position)
        if (at.eligible.isEmpty() && at.uncertain.isEmpty()) continue
        val recorded = keys.record(event)
        keys = recorded.updates
        if (existing(event.id) == Existing.DECIDED) continue
        val decision = Decision(
            at.eligible,
            at.uncertain,
            byWalk = true,
            position = one.position,
            earlier = recorded.earlier,
            marked = recorded.marked,
        )
        rows[event.id] = judged(event, decision)
    }
    val next = copy(eligibility = eligibility.noted(end.lifetime), updates = keys, cursor = end, gaps = unread)
    return Step(next.pruned(), rows)
}

/** The event database was made anew. Its events are gone, but a notification may be posted again. */
internal fun ProcessingRecord.enteredLifetime(lifetime: String): ProcessingRecord = copy(
    eligibility = eligibility.noted(lifetime),
    cursor = EventPosition(lifetime, 0),
    gaps = gaps.filter { it.position.lifetime == lifetime },
).pruned()

/** One batch of the search for missed events: those of [linked] apps without a row, up to the reset. */
internal fun ProcessingRecord.searched(
    seen: List<Seen>,
    end: EventPosition,
    more: Boolean,
    linked: Set<Source>,
    existing: (String) -> Existing,
): Step {
    val search = missed ?: return Step(this)
    val rows = mutableMapOf<String, Judged?>()
    for (one in seen.filter { it.position.seq <= search.until.seq }) {
        val id = one.eventId ?: continue
        val row = existing(id)
        if (row == Existing.DECIDED) continue
        if (one.event == null) {
            if (row == Existing.NONE) rows[id] = unreadable(one.position, byWalk = false)
            continue
        }
        val banks = linked.banksOf(one.event)
        if (banks.isEmpty()) continue
        rows[id] = judged(one.event, Decision(uncertain = banks, position = one.position))
    }
    val done = !more || end.seq >= search.until.seq
    return Step(copy(missed = if (done) null else search.copy(search = end)), rows)
}

/**
 * Another attempt at the unreadable event at [position]; [seen] is null if it was deleted. A readable
 * one is judged by its own position and counts as marked, because its place among the open keys is not
 * known. Without a gap its eligibility was lost with the settings, so it is uncertain.
 */
internal fun ProcessingRecord.repaired(
    position: EventPosition,
    seen: Seen?,
    linked: Set<Source>,
    existing: (String) -> Existing,
): Step {
    val gap = gaps.any { it.position == position }
    fun closed(rows: Map<String, Judged?> = emptyMap()) =
        Step(copy(gaps = gaps.filterNot { it.position == position }).pruned(), rows)

    if (seen == null) return closed()
    val id = seen.eventId
    val row = id?.let(existing)
    if (row == Existing.DECIDED) return closed()
    val event = seen.event
    if (event == null || id == null) {
        val named = gaps.map { if (it.position == position) Gap(position, id) else it }
        val rows = if (row == Existing.NONE) mapOf(id to unreadable(position, byWalk = gap)) else emptyMap()
        return Step(copy(gaps = named), rows)
    }
    val recorded = eligibility.atRecording(event.packageName, position)
    val at = if (gap) {
        recorded
    } else {
        AtRecording(emptySet(), recorded.eligible + recorded.uncertain + linked.banksOf(event))
    }
    if (gap && at.eligible.isEmpty() && at.uncertain.isEmpty()) {
        return closed(if (row == Existing.UNREAD) mapOf(id to null) else emptyMap())
    }
    val decision = Decision(at.eligible, at.uncertain, byWalk = gap, position = position, marked = true)
    return closed(mapOf(id to judged(event, decision)))
}

/**
 * The record that replaces a damaged one: Off. With a proven [boundary] what follows it up to [until]
 * is uncertain for every linked app; without one it is only noted as possibly missed. The open keys are
 * lost, so a post up to [time] may update an earlier one.
 */
internal fun resetRecord(
    institutions: Collection<Institution>,
    boundary: EventPosition?,
    until: EventPosition,
    time: Long,
): ProcessingRecord {
    val updates = Updates.reset(institutions.flatMapTo(mutableSetOf()) { it.packages }, time)
    if (boundary == null) {
        return ProcessingRecord(Eligibility().noted(until.lifetime), updates, missed = Missed(until))
    }
    val eligibility = Eligibility()
        .begin(ProcessingSettings(default = ProcessingMode.PREPARE), institutions, boundary)
        .complete(boundary)
        .begin(ProcessingSettings(), institutions, boundary)
        .complete(until)
    return ProcessingRecord(eligibility, updates, cursor = boundary)
}

private fun ProcessingRecord.pruned() =
    copy(eligibility = eligibility.pruned(cursor, gaps.map { it.position }))

private fun Set<Source>.banksOf(event: CapturedEvent) =
    filter { it.packageName == event.packageName }.mapTo(mutableSetOf()) { it.institutionId }

private fun unreadable(position: EventPosition, byWalk: Boolean) = Judged(
    DecisionState.PROBLEM,
    Decision(byWalk = byWalk, position = position, reasons = listOf(Decision.UNREADABLE_EVENT)),
)

/** A removal or a group summary can never be a purchase, whatever the rules say. */
private fun judged(event: CapturedEvent, decision: Decision): Judged {
    val skip = when {
        event.type == EventType.REMOVED -> SkipReason.REMOVAL
        event.isGroupSummary -> SkipReason.GROUP_SUMMARY
        else -> null
    }
    return when {
        skip != null -> Judged(DecisionState.DONE, decision.copy(reasons = listOf(skip.name)))
        decision.eligible.isNotEmpty() -> Judged(DecisionState.WAITING, decision)
        else -> Judged(DecisionState.UNCERTAIN, decision)
    }
}
