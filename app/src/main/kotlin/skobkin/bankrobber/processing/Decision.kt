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
    val result: String? = null,
    val reasons: List<String> = emptyList(),
    val rules: List<String> = emptyList(),
    val defaults: List<String> = emptyList(),
    val attempts: Int = 0,
    /** Events that this one may update, oldest first. */
    val earlier: List<String> = emptyList(),
    /** It may update an earlier one that is not known any more. */
    val marked: Boolean = false,
    val transactionId: String? = null,
) {
    override fun toString(): String = "Decision"

    companion object {
        /** The reason of a row that stands for an event which could not be read. */
        const val UNREADABLE_EVENT = "UNREADABLE_EVENT"
    }
}
