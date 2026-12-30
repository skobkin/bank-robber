package skobkin.bankrobber.ui.finance.transactions

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.rules.Candidate
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.AmountField
import skobkin.bankrobber.finance.transactions.AmountReading
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.withNormalTexts
import java.math.BigDecimal
import java.util.UUID

// What a check of a notification hands to the editor of a new transaction.

/** Something the rules could not settle, as the editor keeps it: nothing of the notification is in it. */
@Serializable
data class PointToCheck(val value: Value?, val reason: Reason)

/**
 * [values] are those of the form, whatever their ID and times. [ambiguous] are amounts that could mean two
 * things, each as its grouped reading.
 */
data class Proposal(
    val eventId: String,
    val values: Transaction,
    val ambiguous: Map<AmountSlot, BigDecimal>,
    val points: List<PointToCheck>,
) {
    override fun toString(): String = "Proposal"
}

/** Holds one proposal in memory until it is taken, under a token that says nothing about it. */
class Proposals {
    private var held: Pair<String, Proposal>? = null

    private class Shown(val token: String, val eventId: String, val links: Set<String>)

    private var shown: Shown? = null

    /**
     * The transactions of [eventId] that were on the screen which asks for the editor of another one. The
     * token is for [clear].
     */
    fun show(eventId: String, links: Set<String>): String {
        val token = UUID.randomUUID().toString()
        shown = Shown(token, eventId, links)
        return token
    }

    fun takeShown(eventId: String): Set<String> {
        val held = shown?.takeIf { it.eventId == eventId } ?: return emptySet()
        shown = null
        return held.links
    }

    fun offer(proposal: Proposal): String {
        val token = UUID.randomUUID().toString()
        held = token to proposal
        return token
    }

    fun take(token: String, eventId: String): Proposal? {
        val (of, proposal) = held ?: return null
        if (of != token || proposal.eventId != eventId) return null
        held = null
        return proposal
    }

    /** Only what was offered under [token]: another screen may have offered something since. */
    fun clear(token: String) {
        if (held?.first == token) held = null
        if (shown?.token == token) shown = null
    }
}

private val AMOUNTS = listOf(
    Value.BOOKED to AmountSlot.PRIMARY,
    Value.RECEIVED to AmountSlot.DESTINATION,
    Value.ORIGINAL to AmountSlot.ORIGINAL,
)

/** Null if [evaluation] proposes nothing. */
internal fun proposalOf(eventId: String, evaluation: Evaluation): Proposal? {
    var values = evaluation.proposal ?: return null
    val ambiguous = HashMap<AmountSlot, BigDecimal>()
    // Of two institutions only what both say is kept, so nothing of one reading is taken over.
    val oneInstitution = evaluation.openPoints.none { it.reason == Reason.TWO_INSTITUTIONS }
    for ((value, slot) in AMOUNTS.filter { oneInstitution }) {
        val (grouped, currencyId) = evaluation.openPoints.filter { it.value == value }.twoReadings() ?: continue
        ambiguous[slot] = grouped
        // The currency was read all the same; a side with an account has that one already.
        fun side(money: PartialMoney) =
            money.copy(currencyId = money.currencyId ?: currencyId)
        values = when (slot) {
            AmountSlot.PRIMARY -> values.copy(primary = values.primary.copy(money = side(values.primary.money)))
            AmountSlot.DESTINATION ->
                values.copy(destination = values.destination.copy(money = side(values.destination.money)))
            AmountSlot.ORIGINAL -> values.copy(original = side(values.original))
        }
    }
    // Missing values are what the editor asks for anyway.
    val points = evaluation.openPoints.filter { it.reason != Reason.ISSUE }
        .map { PointToCheck(it.value, it.reason) }
        .distinct()
    return Proposal(eventId, values.copy(createdAt = 0, editedAt = 0), ambiguous, points)
}

/** The grouped reading and the currency, if all that is open about an amount is how to read its number. */
private fun List<OpenPoint>.twoReadings() = singleOrNull()
    ?.takeIf { it.reason == Reason.AMBIGUOUS_NUMBER && it.candidates.size == 2 }
    ?.let { point ->
        val (small, large) = point.candidates.filterIsInstance<Candidate.Amount>()
            .sortedBy { it.amount }
            .takeIf { list -> list.size == 2 && list.all { it.amount != null } } ?: return@let null
        val grouped = small.amount!!.movePointRight(3).compareTo(large.amount) == 0
        (large.amount!! to large.currencyId).takeIf { grouped && small.currencyId == large.currencyId }
    }

/** The points to show, ticked or not: one goes away when its value is no longer the proposed one, or with its side. */
internal fun Editing.listedPoints(): List<PointToCheck> =
    points.filterNot { it.value != null && (changed(it.value) || dropped(it.value)) }

/** Those still to be dealt with. */
internal fun Editing.openPoints(): List<PointToCheck> = listedPoints().filterNot { it in ticked }

private fun Editing.changed(value: Value): Boolean {
    val place = placed(value)
    return form.held(place) != (proposed ?: start).held(if (moved) place.ofOtherSide() else place)
}

/** Whether a change of type has dropped the side of [value]. A second side without a transfer is a point itself. */
private fun Editing.dropped(value: Value): Boolean = form.values.type != TransactionType.TRANSFER &&
    (moved || (proposed ?: start).values.type == TransactionType.TRANSFER) && placed(value) in SECOND_SIDE

/** What an input that says nothing holds is null, as it would be stored. */
private fun EditorForm.held(value: Value): Any? = when (value) {
    Value.TYPE -> values.type
    Value.SETTLEMENT -> values.settlement
    Value.BOOKED -> primary.told()
    Value.RECEIVED -> destination.told()
    Value.ORIGINAL -> original.told()
    Value.ACCOUNT -> values.primary.accountId
    Value.CARD -> values.primary.cardId
    Value.TO_ACCOUNT -> values.destination.accountId
    Value.TO_CARD -> values.destination.cardId
    Value.MERCHANT -> values.withNormalTexts().merchant
    Value.DESCRIPTION -> values.withNormalTexts().description
    Value.PAYEE -> values.payee
    Value.CATEGORY -> values.category
    Value.BUDGET_TAG -> values.budgetTag
    Value.LABELS -> values.labels
}

private fun AmountField.told(): AmountField? = takeUnless { it.read() == AmountReading.Empty }

private val SECOND_SIDE = setOf(Value.RECEIVED, Value.TO_ACCOUNT, Value.TO_CARD)

/**
 * As what the form has the value now that a point calls [value]: if the sides have changed places, that of the
 * other one. What a text says of a second side is about the second one of a transfer, though, also if the entry
 * was none at first.
 */
internal fun Editing.placed(value: Value): Value {
    val stays = value in SECOND_SIDE && (proposed ?: start).values.type != TransactionType.TRANSFER
    return if (moved && !stays) value.ofOtherSide() else value
}

private fun Value.ofOtherSide(): Value = when (this) {
    Value.BOOKED -> Value.RECEIVED
    Value.RECEIVED -> Value.BOOKED
    Value.ACCOUNT -> Value.TO_ACCOUNT
    Value.TO_ACCOUNT -> Value.ACCOUNT
    Value.CARD -> Value.TO_CARD
    Value.TO_CARD -> Value.CARD
    else -> this
}
