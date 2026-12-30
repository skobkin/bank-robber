package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.StoredEvent

enum class StorageProblem {
    /**
     * Encrypted records exist but their key is gone. Only an explicit "clear all" starts over.
     * Android 11 and older report a failing Keystore the same way, so there it may pass.
     */
    KEY_LOST,

    /** The Android Keystore could not be used right now; records are intact and may work later. */
    KEYSTORE_UNAVAILABLE,

    /** The database file cannot be opened or read. It is left untouched. */
    DATABASE_UNAVAILABLE,

    /** Records can be read, but nothing can be saved, for example because no space is left. */
    NOT_WRITABLE,
}

data class StorageStatus(
    /** False until the storage was opened, successfully or not, for the first time. */
    val initialized: Boolean = false,
    val eventCount: Long = 0,
    /** Capture time of the event saved last. Null if there is none or it cannot be read. */
    val lastEventAt: Long? = null,
    /** A condition that currently prevents recording or reading, null when healthy. */
    val problem: StorageProblem? = null,
)

data class HistorySnapshot(
    /** Newest first: by capture time, then by insertion order. */
    val events: List<StoredEvent> = emptyList(),
    /** Records that exist but could not be decrypted or parsed. They are kept in storage. */
    val unreadableCount: Int = 0,
    /** True until every record was visited; [events] may be partial. */
    val loading: Boolean = true,
    /**
     * An outage kept the load from reading every record; it starts over once the storage works
     * again. After a database error [loading] stays true, because the records not reached are
     * neither listed nor counted. After a failure of the key they are counted as unreadable.
     */
    val stopped: Boolean = false,
)

/** What became of the notification that something refers to. */
sealed interface EventLookup {
    data class Found(val event: StoredEvent) : EventLookup {
        override fun toString(): String = "Found"
    }

    /** No record with this ID is stored. */
    data object Missing : EventLookup

    /** The record is stored but cannot be read. */
    data object Unreadable : EventLookup

    /** The database or the key cannot be used now, so nothing is known about the record. */
    data object Unavailable : EventLookup
}

/** A stored row, seen in insertion order. */
sealed interface EventRow {
    val seq: Long

    data class Readable(val stored: StoredEvent) : EventRow {
        override val seq: Long get() = stored.seq

        override fun toString(): String = "Readable(${stored.event.id})"
    }

    /** A record that stays unreadable while the key works. [id] is null if it is not a UUID. */
    data class Unreadable(override val seq: Long, val id: String?) : EventRow
}

/** What [EventRepository.after] found. */
sealed interface EventRead {
    /** [end] is the place of the last row looked at, or of the start if there was none. */
    data class Batch(val rows: List<EventRow>, val end: EventPosition, val more: Boolean) : EventRead

    /** The database is not the one of the position that was asked for. */
    data class OtherLifetime(val lifetime: String) : EventRead

    /** The database or the key cannot be used now. */
    data object Unavailable : EventRead
}

/** All functions are main-safe. */
interface EventRepository {
    val status: StateFlow<StorageStatus>

    /** Decrypted history. Records are only decrypted while somebody collects this. */
    val history: Flow<HistorySnapshot>

    /** Returns once the event is durably stored. Throws when it could not be stored. */
    suspend fun append(event: CapturedEvent)

    /** Reads one record, also one that the history does not hold. Never throws and changes nothing. */
    suspend fun find(eventId: String): EventLookup

    /** The newest number ever given out, also to a record since deleted. Null if unavailable. */
    suspend fun position(): EventPosition?

    /**
     * The position of the last append or read, from memory alone and without waiting. Null while the
     * lifetime of the database has not been read.
     */
    fun lastKnown(): EventPosition?

    /**
     * Up to [limit] rows after [position], oldest first; null reads from the start. Never throws and
     * changes nothing.
     */
    suspend fun after(position: EventPosition?, limit: Int): EventRead

    /** Whether a record with this ID is stored, readable or not. Null if unavailable. Needs no key. */
    suspend fun exists(eventId: String): Boolean?

    /** Which of [eventIds] are stored, as [exists] tells it for one. For a few hundred at most. */
    suspend fun existing(eventIds: Set<String>): Set<String>?

    /** A null comment removes it. An empty string is stored as is. */
    suspend fun setComment(eventId: String, comment: String?)

    suspend fun delete(eventId: String)

    /** Deletes every record, readable or not. The only way out of [StorageProblem.KEY_LOST]. */
    suspend fun deleteAll()

    /** Tries to open the storage again after a [StorageProblem]. */
    suspend fun retry()
}
