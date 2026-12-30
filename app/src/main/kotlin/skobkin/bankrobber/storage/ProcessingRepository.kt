package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingSettings

sealed interface ProcessingState {
    /** Not opened yet. */
    data object Loading : ProcessingState

    data class Unavailable(val problem: StorageProblem) : ProcessingState

    /** The settings cannot be read. Nothing is processed until [ProcessingRepository.resetToOff]. */
    data object Damaged : ProcessingState

    data class Ready(
        val settings: ProcessingSettings = ProcessingSettings(),
        /** A switch is not completed yet. */
        val switching: Boolean = false,
        /** Some notifications may not have been processed. */
        val missed: Boolean = false,
        /** Unreadable events that have no ID, so no decision row and no count stands for them. */
        val unreadableWithoutId: Int = 0,
        val counts: Map<DecisionState, Int> = emptyMap(),
    ) : ProcessingState
}

/** What one [ProcessingRepository.walk] left. */
enum class Walk {
    MORE,
    NOTHING,

    /** [ProcessingRepository.completeSwitch] comes first. */
    SWITCH_OPEN,
    UNAVAILABLE,
}

sealed interface DecisionLookup {
    data object Missing : DecisionLookup

    /** There is a row, but it cannot be read. */
    data object Unreadable : DecisionLookup

    data class Found(val state: DecisionState, val revision: Long, val decision: Decision) : DecisionLookup {
        override fun toString(): String = "Found($state)"
    }
}

/** Whether background processing was ever set up. */
enum class OptIn { YES, NO, UNKNOWN }

/** The event history cannot be read, so no position can be named. */
class EventsUnavailableException : IllegalStateException("The event history cannot be read")

/** The settings cannot be read; only a reset to Off replaces them. */
class DamagedProcessingException : IllegalStateException("The processing settings cannot be read")

/** What an evaluation was made from. A commit refuses it when this is not current any more. */
class EvaluationInputs(val catalog: FinanceState.Ready, val rules: RulesState.Ready, val lookups: LookupState)

/** What a [ProcessingRepository.commit] did. */
sealed interface Committed {
    data class Created(val transactionId: TransactionId) : Committed

    /** A decision in [state] was stored, without a transaction. */
    data class Decided(val state: DecisionState) : Committed

    /** The event has a link already, so it is done. */
    data object TakenByOwner : Committed

    /** The inputs are not current: evaluate again. */
    data object EvaluateAgain : Committed

    /** The row stays waiting. */
    data object Waits : Committed

    /** The event is deleted, and its row with it. */
    data object Dropped : Committed

    /** Decided before, or there is no row. */
    data object Handled : Committed

    /** The row cannot be read; it is listed under the problems. */
    data object Blocked : Committed

    /** A failure that may pass, counted in the row. */
    data object Failed : Committed

    /** A store cannot be used; nothing was counted. */
    data object Unavailable : Committed
}

data class DecisionEntry(val eventId: String, val decision: DecisionLookup) {
    override fun toString(): String = "DecisionEntry($eventId)"
}

/** Newest row first; a null [next] says that there is nothing more. */
data class DecisionPage(val entries: List<DecisionEntry>, val next: Long?) {
    override fun toString(): String = "DecisionPage"
}

/** One notification of an item with what became of it and what it is linked to. */
data class Alert(val eventId: String, val decision: DecisionLookup, val links: List<TransactionEntry>) {
    override fun toString(): String = "Alert($eventId)"
}

/**
 * The notifications that belong together as updates of one another, oldest first. Those that are still
 * open are all acted on together.
 */
data class Item(val alerts: List<Alert>) {
    override fun toString(): String = "Item"
}

/** Transactions that may be the other side of a proposed transfer. [more]: too many to look at. */
data class Counterparts(val entries: List<TransactionEntry> = emptyList(), val more: Boolean = false) {
    override fun toString(): String = "Counterparts"
}

/** The item has an open notification that was not among those given: show it again. */
class ItemChangedException : IllegalStateException("The item was changed")

/** The transaction that evidence was to be added to is not there any more in the form that was shown. */
class TargetChangedException : IllegalStateException("The transaction was changed")

/** Background processing: its settings and what became of each event. All functions are main-safe. */
interface ProcessingRepository {
    val state: StateFlow<ProcessingState>

    /** Opens the storage unless that was done before. The outcome is in [state]. */
    suspend fun open()

    /**
     * Replaces the settings by the result of [transform] and marks in the event history what is on from
     * when. Turning anything on is refused with [EventsUnavailableException] while that cannot be done.
     * Off and pause are never refused for it.
     */
    suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings)

    /** Completes a switch that was left open. False if it is still open. */
    suspend fun completeSwitch(): Boolean

    /** Looks at one batch of events that were not looked at yet. Never throws. */
    suspend fun walk(limit: Int = 16): Walk

    suspend fun decision(eventId: String): DecisionLookup

    /** Tries the unreadable events once more. False if the storage did not allow it. */
    suspend fun retryUnreadable(): Boolean

    /** Replaces settings that cannot be read by Off. Does nothing to readable ones. */
    suspend fun resetToOff()

    /** Lets [walk] search the history for events that may not have been processed. */
    suspend fun lookForMissed()

    suspend fun ignoreMissed()

    /** Up to [limit] events that can be decided now, oldest first. */
    suspend fun next(limit: Int = 16): List<String>

    /** The one decision about a waiting event, checked and written under one lock. Never throws. */
    suspend fun commit(eventId: String, evaluation: Evaluation, inputs: EvaluationInputs): Committed

    /**
     * Links the events to the transaction [target] at [revision] without changing a value of it, all of
     * them or none. [TargetChangedException], [ItemChangedException]. [asItem] as for [dismiss].
     */
    suspend fun linkEvidence(eventIds: Set<String>, target: TransactionId, revision: Long, asItem: Boolean = false)

    /**
     * [ItemChangedException] if an item of these has grown or shrunk since. [asItem] says that they are the
     * open notifications of an item as it was shown, so that also a settled one is refused.
     */
    suspend fun dismiss(eventIds: Set<String>, asItem: Boolean = false)

    suspend fun leaveAllUncertain()

    suspend fun leaveWaiting(eventIds: Set<String>)

    /** Marks what cannot be read as handled; null stands for the unreadable events without an ID. */
    suspend fun markHandled(eventId: String?)

    /** "Process pending now". Safe to repeat. */
    suspend fun processPending()

    /** Drops the rows of deleted events that no transaction links. False if the history did not allow it. Never throws. */
    suspend fun sweep(): Boolean

    suspend fun page(state: DecisionState, after: Long? = null, limit: Int = 50): DecisionPage

    suspend fun item(eventId: String): Item

    suspend fun counterparts(proposal: Transaction): Counterparts
}
