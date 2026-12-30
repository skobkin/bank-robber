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
internal enum class Existing { NONE, UNREAD, DECIDED, DONE }

private val Existing.decided get() = this == Existing.DECIDED || this == Existing.DONE

internal data class Judged(val state: DecisionState, val decision: Decision)

/**
 * This row with [done] among its related, or null if that changes nothing. A row that may still become a
 * transaction, by itself or by the owner's decision, has to learn of an event that is done, which may be the
 * same notification. Only done events are told and nothing waits for those, so no circle can come of it.
 */
internal fun Judged.knowing(done: String): Judged? {
    val open = when (state) {
        DecisionState.WAITING, DecisionState.TASK, DecisionState.UNCERTAIN -> true
        DecisionState.PROBLEM -> Decision.UNREADABLE_EVENT !in decision.reasons
        DecisionState.UNMATCHED, DecisionState.DONE -> false
    }
    if (!open || done in decision.related) return null
    return copy(decision = decision.copy(related = decision.related + done))
}

/** What to store together. A null row is removed; [related] are done events that other rows have to know. */
internal class Step(
    val record: ProcessingRecord,
    val rows: Map<String, Judged?> = emptyMap(),
    val related: Map<String, Set<String>> = emptyMap(),
)

/** The apps linked to the institutions that are not archived. */
internal fun linkedSources(institutions: Collection<Institution>): Set<Source> =
    ProcessingSettings(default = ProcessingMode.PREPARE).sources(institutions)

/*
 * [complete] is false if the catalog has records that cannot be read. An institution that is not among the
 * [institutions] may then only be unreadable, so its open spans stay while the settings have it on.
 */

private fun ProcessingRecord.unread(
    settings: ProcessingSettings,
    institutions: Collection<Institution>,
    complete: Boolean,
): Set<Source> {
    if (complete) return emptySet()
    val read = institutions.mapTo(mutableSetOf()) { it.id }
    return eligibility.openSources.filterTo(mutableSetOf()) {
        it.institutionId !in read && settings.prepares(it.institutionId)
    }
}

/** Whether the open spans are not those of what is on under [settings]. */
private fun ProcessingRecord.differs(
    settings: ProcessingSettings,
    institutions: Collection<Institution>,
    complete: Boolean,
): Boolean = settings.sources(institutions) + unread(settings, institutions, complete) != eligibility.openSources

/**
 * The record after a change of settings or links. Sources that turn on or off get an open boundary at
 * [before], or else at the cursor or the first start. With none of those there is nothing to name, so
 * only the settings are kept and the switch stays pending.
 */
internal fun ProcessingRecord.switched(
    settings: ProcessingSettings,
    institutions: Collection<Institution>,
    complete: Boolean,
    before: EventPosition?,
): ProcessingRecord {
    if (differs(settings, institutions, complete)) {
        val at = before ?: cursor ?: eligibility.readFrom(null)
        if (at != null) {
            val unread = unread(settings, institutions, complete)
            return copy(eligibility = eligibility.begin(settings, institutions, at, unread))
        }
    }
    return if (settings == eligibility.settings) this else copy(eligibility = eligibility.copy(settings = settings))
}

/** A switch is not completed, or the spans are not those of what is on. */
internal fun ProcessingRecord.switchPending(institutions: Collection<Institution>, complete: Boolean): Boolean =
    eligibility.open || differs(eligibility.settings, institutions, complete)

/**
 * Makes up for what is not as a switch leaves it, with [now] read under the lock, or null if it cannot
 * be. What is open ends at [now]. Spans that still differ from what is on changed at a time nobody knows,
 * so they are switched from the cursor, or else the first start, up to [now]. With neither, they start at
 * [now] and what came before may have been missed.
 *
 * With [unmade] a change of the catalog was stored without its switch, and the spans may look right all the
 * same: every one that is on ends where the cursor or else the first start is, and begins anew at [now].
 */
internal fun ProcessingRecord.reconciled(
    institutions: Collection<Institution>,
    complete: Boolean,
    now: EventPosition?,
    unmade: Boolean = false,
): ProcessingRecord {
    val begunAnew = if (unmade) restarted(institutions, complete) else this
    val record = if (now != null && begunAnew.eligibility.open) {
        begunAnew.copy(eligibility = begunAnew.eligibility.complete(now))
    } else {
        begunAnew
    }
    val settings = record.eligibility.settings
    if (!record.differs(settings, institutions, complete)) return record
    val known = record.cursor ?: record.eligibility.readFrom(null)
    val before = known ?: now ?: return record
    val unread = record.unread(settings, institutions, complete)
    val begun = record.eligibility.begin(settings, institutions, before, unread)
    return record.copy(
        eligibility = if (now != null) begun.complete(now) else begun,
        missed = if (known == null) record.missed.upTo(before) else record.missed,
    )
}

/**
 * Every source that is on gets an open boundary that ends its span and one that begins the next, both at
 * the cursor or else the first start.
 */
private fun ProcessingRecord.restarted(institutions: Collection<Institution>, complete: Boolean): ProcessingRecord {
    val at = cursor ?: eligibility.readFrom(null)
    if (at == null || eligibility.openSources.isEmpty()) return this
    val settings = eligibility.settings
    val unread = unread(settings, institutions, complete)
    val ended = eligibility.begin(ProcessingSettings(), institutions, at)
    return copy(eligibility = ended.begin(settings, institutions, at, unread))
}

/**
 * [reconciled] with the links as they were [from], then the change to [settings] and the links [to].
 * [last] stands for [now] if that cannot be read.
 */
internal fun ProcessingRecord.changedTo(
    settings: ProcessingSettings,
    from: Collection<Institution>,
    complete: Boolean,
    to: Collection<Institution>,
    now: EventPosition?,
    last: EventPosition?,
    unmade: Boolean = false,
): ProcessingRecord {
    val repaired = reconciled(from, complete, now, unmade)
    // What could not be repaired for want of any position must not pass as switched at the last one.
    val nameless = repaired.cursor == null && repaired.eligibility.readFrom(null) == null &&
        repaired.switchPending(from, complete)
    return repaired.switched(settings, to, complete, if (nameless) null else now ?: last)
}

private fun Missed?.upTo(position: EventPosition): Missed = when {
    this == null -> Missed(position)
    // A search of the lifetime before has nothing left to find there.
    until.lifetime != position.lifetime -> Missed(position, search?.let { EventPosition(position.lifetime, 0) })
    else -> copy(until = if (position.seq > until.seq) position else until)
}

/** One batch of events in insertion order; [end] is where the next one starts. */
internal fun ProcessingRecord.walked(seen: List<Seen>, end: EventPosition, existing: (String) -> Existing): Step {
    var keys = updates
    val unread = gaps.toMutableList()
    val rows = mutableMapOf<String, Judged?>()
    val told = mutableMapOf<String, MutableSet<String>>()
    for (one in seen) {
        val event = one.event
        if (event == null) {
            val row = one.eventId?.let(existing)
            if (!eligibility.covers(one.position) || row?.decided == true) continue
            unread += Gap(one.position, one.eventId)
            if (row == Existing.NONE) rows[one.eventId] = unreadable(one.position, byWalk = missed == null)
            continue
        }
        val at = eligibility.atRecording(event.packageName, one.position)
        if (at.eligible.isEmpty() && at.uncertain.isEmpty()) continue
        val recorded = keys.record(event, keepClosed = unread.isNotEmpty())
        keys = recorded.updates
        val row = existing(event.id)
        // Saved or linked by the owner before the walk came here.
        if (row == Existing.DONE) recorded.related.forEach { told.getOrPut(it) { mutableSetOf() } += event.id }
        if (row.decided) continue
        val decision = Decision(
            at.eligible,
            at.uncertain,
            byWalk = missed == null,
            position = one.position,
            related = recorded.related,
            marked = recorded.marked,
        )
        rows[event.id] = judged(event, decision)
    }
    // Those of this batch are told at once, the rest are for who has their rows.
    for ((older, done) in told.entries.toList()) {
        val row = rows[older] ?: continue
        rows[older] = done.fold(row) { known, id -> known.knowing(id) ?: known }
        told -= older
    }
    val next = copy(eligibility = eligibility.noted(end.lifetime), updates = keys, cursor = end, gaps = unread)
    return Step(next.pruned(), rows, told)
}

/** The event database was made anew. Its events are gone, but a notification may be posted again. */
internal fun ProcessingRecord.enteredLifetime(lifetime: String): ProcessingRecord = copy(
    eligibility = eligibility.noted(lifetime),
    cursor = EventPosition(lifetime, 0),
    gaps = gaps.filter { it.position.lifetime == lifetime },
).pruned()

/**
 * One batch of the search for missed events: those of [linked] apps without a row, up to the reset. Without
 * [complete] not every app is known, so what was missed stays noted when the search is through.
 */
internal fun ProcessingRecord.searched(
    seen: List<Seen>,
    end: EventPosition,
    more: Boolean,
    linked: Set<Source>,
    existing: (String) -> Existing,
    complete: Boolean = true,
): Step {
    val search = missed ?: return Step(this)
    val rows = mutableMapOf<String, Judged?>()
    for (one in seen.filter { it.position.seq <= search.until.seq }) {
        val id = one.eventId ?: continue
        val row = existing(id)
        if (row.decided) continue
        if (one.event == null) {
            if (row == Existing.NONE) rows[id] = unreadable(one.position, byWalk = false)
            continue
        }
        val banks = linked.banksOf(one.event)
        if (banks.isEmpty()) continue
        rows[id] = judged(one.event, Decision(uncertain = banks, position = one.position))
    }
    val done = !more || end.seq >= search.until.seq
    val left = when {
        !done -> search.copy(search = end)
        complete -> null
        else -> search.copy(search = null)
    }
    return Step(copy(missed = left), rows)
}

/**
 * Another attempt at the unreadable event at [position], known as [eventId] if it has a row; [seen] is null
 * if it was deleted. A readable one is judged by its own position and compared with all that is known of
 * its key. Without a gap its eligibility was lost with the settings, so it is uncertain and counts as
 * marked.
 */
internal fun ProcessingRecord.repaired(
    position: EventPosition,
    eventId: String?,
    seen: Seen?,
    linked: Set<Source>,
    existing: (String) -> Existing,
): Step {
    val gap = gaps.any { it.position == position }
    fun closed(
        rows: Map<String, Judged?> = emptyMap(),
        updates: Updates = this.updates,
        related: Map<String, Set<String>> = emptyMap(),
    ) = Step(copy(updates = updates, gaps = gaps.filterNot { it.position == position }).pruned(), rows, related)

    val id = seen?.eventId ?: eventId
    val row = id?.let(existing)
    if (seen == null) return closed(if (row == Existing.UNREAD) mapOf(id to null) else emptyMap())
    if (row?.decided == true) {
        val known = seen.event ?: return closed()
        val at = eligibility.atRecording(known.packageName, position)
        if (!gap || at.eligible.isEmpty() && at.uncertain.isEmpty()) return closed()
        val recorded = updates.recall(known)
        val told = if (row == Existing.DONE) recorded.related.associateWith { setOf(checkNotNull(id)) } else emptyMap()
        return closed(updates = recorded.updates, related = told)
    }
    val proves = gap && missed == null
    val event = seen.event
    if (event == null || id == null) {
        val named = gaps.map { if (it.position == position) Gap(position, id) else it }
        val rows = if (row == Existing.NONE) mapOf(id to unreadable(position, byWalk = proves)) else emptyMap()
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
    val keys = if (gap) updates.recall(event) else Recorded(updates, marked = true)
    val decision = Decision(
        at.eligible,
        at.uncertain,
        byWalk = proves,
        position = position,
        related = keys.related,
        marked = keys.marked,
    )
    return closed(mapOf(id to judged(event, decision)), keys.updates)
}

/**
 * The record that replaces a damaged one: Off. With a proven [boundary] what follows it up to [until]
 * is uncertain for every linked app; without one it is only noted as possibly missed, as it also is when
 * the apps of some institution cannot be read. The open keys are lost, so a post up to [time] may update
 * an earlier one.
 */
internal fun resetRecord(
    institutions: Collection<Institution>,
    complete: Boolean,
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
    return ProcessingRecord(eligibility, updates, cursor = boundary, missed = if (complete) null else Missed(until))
}

/** The record with only the gaps that [keep] is true for: those marked as handled go. */
internal fun ProcessingRecord.withGaps(keep: (Gap) -> Boolean): ProcessingRecord =
    copy(gaps = gaps.filter(keep)).pruned()

private fun ProcessingRecord.pruned() = copy(
    eligibility = eligibility.pruned(cursor, gaps.map { it.position }),
    updates = if (gaps.isEmpty()) updates.forgetClosed() else updates,
)

private fun Set<Source>.banksOf(event: CapturedEvent) =
    filter { it.packageName == event.packageName }.mapTo(mutableSetOf()) { it.institutionId }

private fun unreadable(position: EventPosition, byWalk: Boolean) = Judged(
    DecisionState.PROBLEM,
    Decision(byWalk = byWalk, position = position, reasons = listOf(Decision.UNREADABLE_EVENT)),
)

/** A removal or a group summary can never be a purchase, whatever the rules say. */
private fun judged(event: CapturedEvent, found: Decision): Judged {
    val decision = found.copy(app = event.packageName)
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
