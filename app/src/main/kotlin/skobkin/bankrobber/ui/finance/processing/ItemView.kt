package skobkin.bankrobber.ui.finance.processing

import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.Counterparts
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.finance.transactions.id

/** One notification of an item. */
data class AlertView(
    val eventId: String,
    val row: DecisionLookup,
    val event: EventLookup,
    val links: List<TransactionEntry>,
) {
    override fun toString(): String = "AlertView"
}

/** What waits for the owner about a notification, as [state] says, with all that belongs to it. */
data class ItemView(
    val state: DecisionState,
    val decision: Decision,
    /** Oldest first. */
    val alerts: List<AlertView>,
    /** The alerts that are still to be decided, which linking and dismissing act on together. */
    val open: Set<String>,
    val counterparts: Counterparts,
    /** What was picked from the list of all transactions, if it is still there. */
    val picked: TransactionEntry?,
    /** The alert that the check is of. */
    val shown: String,
) {
    /** What was noted about that one. */
    val shownDecision: Decision =
        (alerts.find { it.eventId == shown }?.row as? DecisionLookup.Found)?.decision ?: decision

    /** Whether there is something to see beside the one notification. */
    val listed: Boolean
        get() = alerts.size > 1 || decision.marked || Decision.POSSIBLE_UPDATE in decision.reasons

    /** What the alerts could be linked to. */
    val targets: List<TransactionEntry> =
        (alerts.flatMap { it.links } + counterparts.entries + listOfNotNull(picked)).distinctBy { it.id }

    /** Whether a new transaction would stand beside something that is, or may be, the same operation. */
    val separately: Boolean
        get() = targets.isNotEmpty() || alerts.size > 1 || shownDecision.marked ||
            shownDecision.reasons.any { it == Decision.POSSIBLE_UPDATE || it == Decision.POSSIBLE_COUNTERPART }

    override fun toString(): String = "ItemView"
}

private val OPEN = setOf(DecisionState.TASK, DecisionState.WAITING, DecisionState.PROBLEM)

/** Which of [alerts] are acted on with the item of [eventId]. One that stands for an unread event is not. */
internal fun openAlerts(eventId: String, state: DecisionState, alerts: List<AlertView>): Set<String> {
    if (state == DecisionState.UNCERTAIN) return setOf(eventId)
    return alerts.filter {
        val row = it.row as? DecisionLookup.Found
        row != null && row.state in OPEN && Decision.UNREADABLE_EVENT !in row.decision.reasons
    }.mapTo(LinkedHashSet()) { it.eventId }
}
