package skobkin.bankrobber.export

import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.StoredEvent
import java.io.OutputStream

object JsonlExporter {
    const val SCHEMA_VERSION = 1

    /** Picks matching events minus [excludedIds], oldest first, ties broken by insertion order. */
    fun select(
        events: Collection<StoredEvent>,
        filter: EventFilter = EventFilter(),
        excludedIds: Set<String> = emptySet(),
    ): List<StoredEvent> = events
        .filter { filter.matches(it.event) && it.event.id !in excludedIds }
        .sortedWith(compareBy<StoredEvent> { it.event.capturedAt }.thenBy { it.seq })

    /** Writes one UTF-8 JSON object per line, in the given order. Does not close [output]. */
    fun write(events: List<StoredEvent>, output: OutputStream) {
        val buffered = output.buffered()
        for (stored in events) {
            buffered.write(encodeLine(stored).toByteArray(Charsets.UTF_8))
            buffered.write('\n'.code)
        }
        buffered.flush()
    }

    // JSON permits these raw inside strings, but line splitters such as Python's str.splitlines()
    // break on them. All other such characters are C0 controls, which the encoder already escapes.
    // They can only occur inside strings, so escaping them does not change the decoded value.
    private fun encodeLine(stored: StoredEvent): String =
        LosslessJson.encode(ExportRecord.serializer(), stored.toExportRecord())
            .replace("\u0085", "\\u0085")
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
}
