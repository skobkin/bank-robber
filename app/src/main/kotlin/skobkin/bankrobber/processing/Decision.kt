package skobkin.bankrobber.processing

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.EventPosition

/** The names are stored in the clear, so they must never change. */
enum class DecisionState { WAITING, UNCERTAIN, TASK, UNMATCHED, PROBLEM, DONE }

/**
 * What is known about one handled event: codes and IDs only, never a text, amount or pattern. Codes are
 * plain strings and unknown fields are passed over, so that a row of a later version stays readable.
 */
@Serializable
data class Decision(
    /** The institutions that were on when the event was recorded. Never changes. */
    val eligible: Set<InstitutionId> = emptySet(),
    /** Those of which that is not certain. */
    val uncertain: Set<InstitutionId> = emptySet(),
    /**
     * Made by the walk, not by the owner or a search, while nothing was noted as missed: then everything
     * up to [position] was looked at, which is what a reset goes by.
     */
    val byWalk: Boolean = false,
    val position: EventPosition? = null,
    /**
     * The outcome of the evaluation, or [OWNER] or [HANDLED]. A DONE row without it and without one of the
     * reasons REMOVAL, GROUP_SUMMARY and SOURCE_REMOVED was left for manual use.
     */
    val result: String? = null,
    val reasons: List<String> = emptyList(),
    val rules: List<String> = emptyList(),
    val defaults: List<String> = emptyList(),
    val attempts: Int = 0,
    /**
     * Events of the same notification key that share a timestamp, so that one may update the other. An open
     * row waits for a related open one, so these must not form a circle: a row names only events whose posts
     * were known when it was made (those before it, or for a repaired event also those after it), and later
     * only ones that are done.
     */
    val related: List<String> = emptyList(),
    /** It may update an earlier one that is not known any more. */
    val marked: Boolean = false,
    val transactionId: String? = null,
    /** The app of the event, which with a bank names the source. */
    val app: String? = null,
    /** The matched banks that the row waits for; none of them was free to go. */
    val waitsFor: Set<InstitutionId> = emptySet(),
    /** Stands for the settings, rules and catalog it was found to wait under. */
    val waitStamp: String? = null,
) {
    override fun toString(): String = "Decision"

    companion object {
        /** The reason of a row that stands for an event which could not be read. */
        const val UNREADABLE_EVENT = "UNREADABLE_EVENT"

        /** The [result] of a row that the owner saved or linked. */
        const val OWNER = "OWNER"

        /** The [result] of a row that could not be read and was marked as handled. */
        const val HANDLED = "HANDLED"

        // Reasons.
        const val BANK_OFF = "BANK_OFF"
        const val POSSIBLE_UPDATE = "POSSIBLE_UPDATE"
        const val POSSIBLE_COUNTERPART = "POSSIBLE_COUNTERPART"
        const val REFUSED = "REFUSED"
        const val TEMPORARY = "TEMPORARY"
        const val DISMISSED = "DISMISSED"
        const val LEFT_FOR_MANUAL_USE = "LEFT_FOR_MANUAL_USE"
        const val SOURCE_REMOVED = "SOURCE_REMOVED"
    }
}
