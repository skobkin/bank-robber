package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.StateFlow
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
}
