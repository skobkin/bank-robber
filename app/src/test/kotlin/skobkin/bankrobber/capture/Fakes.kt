package skobkin.bankrobber.capture

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import skobkin.bankrobber.diagnostics.Issue
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRead
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.StorageStatus

internal class MapExtras(private val values: Map<String?, Any?>) : Extras {
    override fun names(): Set<String?> = values.keys

    override fun get(name: String): Any? {
        val value = values[name]
        if (value is Throwing) throw value.error
        return value
    }

    @Suppress("UNCHECKED_CAST")
    override fun nested(value: Any?): Extras? =
        (value as? Map<String?, Any?>)?.let(::MapExtras)

    override fun personName(value: Any?): CharSequence? = (value as? FakePerson)?.name
}

internal class Throwing(val error: Throwable = ClassCastException())

internal class FakePerson(val name: CharSequence?)

internal fun raw(
    extras: Extras? = MapExtras(emptyMap()),
    packageName: String = "com.example.bank",
    key: String = "0|com.example.bank|1|null|10001",
    tickerText: CharSequence? = null,
    flags: Int = 0,
) = RawNotification(
    packageName = packageName,
    key = key,
    notificationId = 1,
    tag = null,
    groupKey = null,
    group = null,
    channelId = null,
    flags = flags,
    category = null,
    postTime = 1,
    notificationWhen = 2,
    tickerText = tickerText,
    extras = extras,
)

internal fun event(
    extras: Map<String?, Any?> = emptyMap(),
    tickerText: CharSequence? = null,
    stamp: CaptureStamp = CaptureStamp(1000, "UTC", 0),
) = assembleEvent(
    raw(MapExtras(extras), tickerText = tickerText), EventType.POSTED, stamp, appLabel = null,
)

internal class FakeEvents : EventRepository {
    val appended = mutableListOf<CapturedEvent>()

    /** Runs before an event is stored; may throw. */
    var beforeAppend: suspend (CapturedEvent) -> Unit = {}

    override val status: StateFlow<StorageStatus> = MutableStateFlow(StorageStatus())
    override val history: Flow<HistorySnapshot> = emptyFlow()

    override suspend fun append(event: CapturedEvent) {
        beforeAppend(event)
        appended += event
    }

    override suspend fun find(eventId: String): EventLookup = EventLookup.Missing
    override suspend fun position(): EventPosition? = null
    override fun lastKnown(): EventPosition? = null
    override suspend fun after(position: EventPosition?, limit: Int): EventRead = EventRead.Unavailable
    override suspend fun exists(eventId: String): Boolean? = null
    override suspend fun existing(eventIds: Set<String>): Set<String>? = null
    override suspend fun setComment(eventId: String, comment: String?) = Unit
    override suspend fun delete(eventId: String) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun retry() = Unit
}

internal class FakeIssues : IssueLog {
    val reported = mutableListOf<IssueKind>()
    override val issues: StateFlow<List<Issue>> = MutableStateFlow(emptyList())

    override fun report(kind: IssueKind, error: Throwable?) {
        reported += kind
    }

    override fun dismiss(kind: IssueKind) = Unit
}
