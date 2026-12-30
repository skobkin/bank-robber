package skobkin.bankrobber.ui.finance.transactions

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.AmountField
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Associations
import skobkin.bankrobber.finance.transactions.LookupKind
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.RebaseField
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.withoutAmounts

// Kept as text in saved state, so that it survives the process. Nothing here has a text form that
// carries user data.

/** What the form holds. The amounts of [values] are always empty: they are in the three fields. */
@Serializable
data class EditorForm(
    val values: Transaction,
    val primary: AmountField,
    val destination: AmountField,
    val original: AmountField,
) {
    fun amount(slot: AmountSlot): AmountField = when (slot) {
        AmountSlot.PRIMARY -> primary
        AmountSlot.DESTINATION -> destination
        AmountSlot.ORIGINAL -> original
    }

    fun withAmount(slot: AmountSlot, field: AmountField): EditorForm = when (slot) {
        AmountSlot.PRIMARY -> copy(primary = field)
        AmountSlot.DESTINATION -> copy(destination = field)
        AmountSlot.ORIGINAL -> copy(original = field)
    }

    override fun toString(): String = "EditorForm"

    companion object {
        fun of(transaction: Transaction, separator: Char) = EditorForm(
            transaction.withoutAmounts(),
            AmountField.of(transaction.primary.money.amount, separator),
            AmountField.of(transaction.destination.money.amount, separator),
            AmountField.of(transaction.original.amount, separator),
        )
    }
}

/** The dialog or picker that is open. */
@Serializable
sealed interface Ask {
    @Serializable
    data class PickAccount(val role: SideRole) : Ask

    /** The chosen account is in another currency than the side. */
    @Serializable
    data class AccountCurrency(val role: SideRole, val account: AccountId) : Ask

    @Serializable
    data class PickCard(val role: SideRole) : Ask

    @Serializable
    data class LinkCard(val role: SideRole) : Ask

    @Serializable
    data class PickCurrency(val slot: AmountSlot) : Ask

    @Serializable
    data class WhichSide(val to: TransactionType) : Ask

    @Serializable
    data class Clear(
        val to: TransactionType,
        val filled: SideRole?,
        /** The editor was opened for this change, so declining it closes the editor. */
        val closes: Boolean = false,
    ) : Ask

    /** The picker of a classification. */
    @Serializable
    data class PickReference(val kind: LookupKind) : Ask

    @Serializable
    data object PickDate : Ask

    /** [day] is the epoch day just picked for an entry without a time. */
    @Serializable
    data class PickTime(val day: Long?) : Ask

    /** What is missing for approval. */
    @Serializable
    data object Missing : Ask

    /** Saving as [saveAs] would leave the open points behind. */
    @Serializable
    data class Unstored(val saveAs: SaveAs) : Ask

    /**
     * The notification has a transaction already. The links are only in memory, see
     * [TransactionEditorViewModel.taken].
     */
    @Serializable
    data class Taken(val saveAs: SaveAs) : Ask

    @Serializable
    data object Stale : Ask

    /** The stored version to move the input onto, and what was decided about it so far. */
    @Serializable
    data class Conflicts(
        val theirs: Transaction,
        val revision: Long,
        val choices: Map<RebaseField, Pick> = emptyMap(),
    ) : Ask

    @Serializable
    data object Gone : Ask
}

/** Everything about an edit that must not be lost. */
@Serializable
data class Editing(
    val form: EditorForm,
    /** The form before the user touched it. */
    val start: EditorForm,
    /** The record the edit started from, null for a new entry. */
    val base: Transaction?,
    val revision: Long?,
    /** Notifications to link with the next save. */
    val events: Set<String> = emptySet(),
    /** Notifications linked to the stored record. */
    val linked: Set<String> = emptySet(),
    val ask: Ask? = null,
    val expanded: Boolean = false,
    val sourceExpanded: Boolean = false,
    /** Whether the classifications are shown. */
    val classified: Boolean = false,
    /** What the last save tried to store, to tell it from a change by somebody else. */
    val sent: Transaction? = null,
    /** The slot waiting for a currency that is made on another screen. */
    val newCurrencyFor: AmountSlot? = null,
    /** The form as the rules proposed it. Unlike [start] it stays when the input moves onto a newer version. */
    val proposed: EditorForm? = null,
    /** What the rules left open in [proposed]. See [openPoints]. */
    val points: List<PointToCheck> = emptyList(),
    /** Those of [points] that the user has ticked off. */
    val ticked: Set<PointToCheck> = emptySet(),
    /** A change of type has moved the sides since: what [points] and [proposed] say of one is about the other. */
    val moved: Boolean = false,
) {
    /** What the stored record has already. That may be chosen again, archived or not. */
    val known: Associations get() = base?.let { Associations.of(it) } ?: Associations.of()

    override fun toString(): String = "Editing"
}
