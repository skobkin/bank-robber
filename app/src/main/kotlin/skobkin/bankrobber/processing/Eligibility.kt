package skobkin.bankrobber.processing

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.EventPosition

@Serializable
enum class ProcessingMode { OFF, PREPARE }

/** An institution that is not in [institutions] inherits [default]. */
@Serializable
data class ProcessingSettings(
    val default: ProcessingMode = ProcessingMode.OFF,
    val institutions: Map<InstitutionId, ProcessingMode> = emptyMap(),
    val paused: Boolean = false,
) {
    /** Whether [id] is on, whatever is linked to it. */
    fun prepares(id: InstitutionId): Boolean = !paused && (institutions[id] ?: default) == ProcessingMode.PREPARE

    /** What is on: the linked apps of the active institutions that prepare. */
    fun sources(catalog: Collection<Institution>): Set<Source> = if (paused) {
        emptySet()
    } else {
        catalog.filter { !it.archived && (institutions[it.id] ?: default) == ProcessingMode.PREPARE }
            .flatMapTo(mutableSetOf()) { institution -> institution.packages.map { Source(institution.id, it) } }
    }

    override fun toString(): String = "ProcessingSettings"
}

/** An institution together with one of its apps. */
@Serializable
data class Source(val institutionId: InstitutionId, val packageName: String) {
    override fun toString(): String = "Source(${institutionId.value})"
}

/** A switch happened between [before] and [after]; [after] is null until it is completed. */
@Serializable
data class Boundary(val before: EventPosition, val after: EventPosition? = null) {
    override fun toString(): String = "Boundary"
}

/** One time during which [source] was on. [continued]: "Process pending now" was used in it. */
@Serializable
data class Span(
    val source: Source,
    val start: Boundary,
    val end: Boundary? = null,
    val continued: Boolean = false,
) {
    override fun toString(): String = "Span(${source.institutionId.value})"
}

/** The institutions of an event's app that were on, or may have been, when the event was recorded. */
data class AtRecording(val eligible: Set<InstitutionId>, val uncertain: Set<InstitutionId>) {
    override fun toString(): String = "AtRecording"
}

/**
 * Which event was recorded while which bank was on, judged by positions alone. Positions are ordered
 * by the place of their lifetime in [lifetimes], then by number; a lifetime never noted is newer than
 * all noted ones. So a lifetime has to be noted before a later one is.
 */
@Serializable
data class Eligibility(
    val settings: ProcessingSettings = ProcessingSettings(),
    val lifetimes: List<String> = emptyList(),
    val spans: List<Span> = emptyList(),
) {
    /** A switch is not completed, so the walk may not start. */
    val open: Boolean get() = spans.any { it.start.after == null || (it.end != null && it.end.after == null) }

    /** The sources whose span did not end. */
    val openSources: Set<Source> get() = spans.filter { it.end == null }.mapTo(mutableSetOf()) { it.source }

    /**
     * Where to read events on from: [cursor] while a span that began before it goes on behind it, else the
     * start of the next span. Null if no span has anything behind [cursor].
     */
    fun readFrom(cursor: EventPosition?): EventPosition? {
        val ahead = spans.filter { span ->
            val end = span.end
            end == null || cursor == null || later(end.after ?: end.before, cursor)
        }
        if (cursor != null && ahead.any { !later(it.start.before, cursor) }) return cursor
        return ahead.map { it.start.before }.minWithOrNull { a, b -> order(a, b) }
    }

    /** Whether some bank was or may have been on at [position]. */
    fun covers(position: EventPosition): Boolean = spans.any { part(it, position) != Part.OUT }

    fun noted(lifetime: String): Eligibility =
        if (lifetime in lifetimes) this else copy(lifetimes = lifetimes + lifetime)

    /**
     * Applies new settings or links: every source that turns on or off gets an open boundary. Over an
     * open one of the same source, the earlier [before] is kept. [unread] are sources that stay on
     * although their institution is not among [institutions].
     */
    fun begin(
        settings: ProcessingSettings,
        institutions: Collection<Institution>,
        before: EventPosition,
        unread: Set<Source> = emptySet(),
    ): Eligibility {
        val state = noted(before.lifetime)
        val on = settings.sources(institutions) + unread
        val current = spans.filter { it.end == null }.mapTo(mutableSetOf()) { it.source }
        val ended = spans.map {
            if (it.end != null || it.source in on) {
                it
            } else {
                it.copy(end = Boundary(state.earliest(it.source, before)), continued = false)
            }
        }
        val started = (on - current).map { Span(it, Boundary(state.earliest(it, before))) }
        return state.copy(settings = settings, spans = ended + started)
    }

    /** Completes every open boundary. */
    fun complete(after: EventPosition): Eligibility {
        val state = noted(after.lifetime)
        fun Boundary.completed() =
            if (this.after != null) this else copy(after = if (state.later(before, after)) before else after)
        return state.copy(spans = spans.map { it.copy(start = it.start.completed(), end = it.end?.completed()) })
    }

    /** "Process pending now": what was recorded before the current spans may go on in them. */
    fun continued(): Eligibility = copy(spans = spans.map { if (it.end == null) it.copy(continued = true) else it })

    fun atRecording(packageName: String, position: EventPosition): AtRecording {
        val found = spans.filter { it.source.packageName == packageName }
            .groupBy({ it.source.institutionId }) { part(it, position) }
            .mapValues { it.value.min() }
        return AtRecording(
            found.filterValues { it == Part.IN }.keys,
            found.filterValues { it == Part.UNCERTAIN }.keys,
        )
    }

    /** Whether [source] is on now and [position] lies in its current span, or that span was continued. */
    fun inCurrentSpanOrContinued(source: Source, position: EventPosition): Boolean =
        spans.any { it.end == null && it.source == source && (it.continued || part(it, position) == Part.IN) }

    /**
     * Drops the ended spans that the [cursor] has passed and that hold none of the [gaps], the unread
     * events that are still to be judged. Nothing is dropped while the lifetime of the cursor is not
     * noted: it would count as newer than lifetimes that came after it.
     */
    fun pruned(cursor: EventPosition?, gaps: Collection<EventPosition>): Eligibility {
        if (cursor == null || cursor.lifetime !in lifetimes) return this
        return copy(
            spans = spans.filterNot { span ->
                val end = span.end?.after
                end != null && !later(end, cursor) && gaps.all { part(span, it) == Part.OUT }
            },
        )
    }

    /** In the order in which one wins over the other: of several spans the best counts. */
    private enum class Part { IN, UNCERTAIN, OUT }

    private fun part(span: Span, position: EventPosition): Part {
        val start = when {
            !later(position, span.start.before) -> Part.OUT
            span.start.after == null || !later(position, span.start.after) -> Part.UNCERTAIN
            else -> Part.IN
        }
        val end = span.end?.let {
            when {
                !later(position, it.before) -> Part.IN
                it.after == null || !later(position, it.after) -> Part.UNCERTAIN
                else -> Part.OUT
            }
        } ?: Part.IN
        return maxOf(start, end)
    }

    /** By lifetime, then by number. */
    fun later(a: EventPosition, b: EventPosition): Boolean = order(a, b) > 0

    private fun order(a: EventPosition, b: EventPosition): Int = compareValuesBy(
        a,
        b,
        { lifetimes.indexOf(it.lifetime).takeIf { place -> place >= 0 } ?: lifetimes.size },
        { it.lifetime },
        { it.seq },
    )

    private fun earliest(source: Source, before: EventPosition): EventPosition = spans
        .filter { it.source == source }
        .flatMap { listOfNotNull(it.start, it.end) }
        .filter { it.after == null }
        .fold(before) { earliest, open -> if (later(earliest, open.before)) open.before else earliest }

    override fun toString(): String = "Eligibility"
}
