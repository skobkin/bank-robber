package skobkin.bankrobber.finance.transactions

import kotlinx.serialization.Serializable
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.AmountSerializer
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.Limits
import skobkin.bankrobber.finance.normalizeAmount
import skobkin.bankrobber.finance.requireUuid
import java.math.BigDecimal
import java.util.UUID

// Everything serializable here is the at-rest format: names never change, new fields need defaults.
// No text form carries an amount, a text, a name or a remote ID, so none can reach a log by accident.

@Serializable
@JvmInline
value class TransactionId(val value: String) {
    init {
        requireUuid(value)
    }

    companion object {
        fun random() = TransactionId(UUID.randomUUID().toString())
    }
}

@Serializable
enum class TransactionType { EXPENSE, INCOME, TRANSFER }

@Serializable
enum class Review { DRAFT, NEEDS_REVIEW, APPROVED, IGNORED }

@Serializable
enum class Settlement { UNKNOWN, PENDING, SETTLED }

/** The widest offset a zone can have, in seconds. */
internal const val MAX_OFFSET = 18 * 60 * 60

/** When the money moved: the instant with the offset and, if known, the zone it was recorded in. */
@Serializable
data class Occurrence(val at: Long, val offsetSeconds: Int, val zone: String?) {
    /** Epoch day by the recorded offset, whatever the zone of the phone is now. */
    val localDay: Long
        get() = Math.floorDiv(Math.floorDiv(at, 1000L) + offsetSeconds, 86_400L)

    override fun toString(): String = "Occurrence"
}

/** An amount and its currency, either of which may still be unknown. Normalized like Money. */
@Serializable
class PartialMoney private constructor(
    @Serializable(with = AmountSerializer::class) val amount: BigDecimal?,
    val currencyId: CurrencyId?,
) {
    val isEmpty: Boolean get() = amount == null && currencyId == null

    fun copy(amount: BigDecimal? = this.amount, currencyId: CurrencyId? = this.currencyId) =
        PartialMoney(amount?.let(::normalizeAmount), currencyId)

    // The normal form makes BigDecimal's scale-sensitive equality an equality of values.
    override fun equals(other: Any?): Boolean =
        other is PartialMoney && amount == other.amount && currencyId == other.currencyId

    override fun hashCode(): Int = 31 * amount.hashCode() + currencyId.hashCode()

    override fun toString(): String = "PartialMoney(currencyId=${currencyId?.value})"

    companion object {
        val NONE = PartialMoney(null, null)

        operator fun invoke(amount: BigDecimal? = null, currencyId: CurrencyId? = null) =
            PartialMoney(amount?.let(::normalizeAmount), currencyId)
    }
}

/** The account, card and money of one side of a transaction. */
@Serializable
data class Side(val accountId: AccountId?, val cardId: CardId?, val money: PartialMoney) {
    val isEmpty: Boolean get() = accountId == null && cardId == null && money.isEmpty

    companion object {
        val EMPTY = Side(null, null, PartialMoney.NONE)
    }
}

@Serializable
enum class LookupKind { CATEGORY, PAYEE, BUDGET_TAG, LABEL }

@Serializable
enum class CategoryDirection { EXPENSE, INCOME }

/** A reference to an item of an external list, with the name it had when it was chosen. */
@Serializable
data class LookupRef(
    val source: String,
    val kind: LookupKind,
    val owner: String?,
    val externalId: String,
    val name: String,
    val direction: CategoryDirection? = null,
) {
    /** Names may repeat and change, so they are no part of the identity. */
    fun isSameItem(other: LookupRef): Boolean =
        source == other.source && kind == other.kind && owner == other.owner && externalId == other.externalId

    override fun toString(): String = "LookupRef($kind)"
}

/**
 * The primary side pays an expense or a transfer and receives an income. Only a transfer has a
 * destination. [original] is what was paid in the merchant's terms, apart from the booked amount.
 */
@Serializable
data class Transaction(
    val id: TransactionId,
    val type: TransactionType? = null,
    val occurrence: Occurrence? = null,
    val createdAt: Long,
    val editedAt: Long,
    val review: Review,
    val settlement: Settlement = Settlement.UNKNOWN,
    val primary: Side = Side.EMPTY,
    val destination: Side = Side.EMPTY,
    val original: PartialMoney = PartialMoney.NONE,
    val merchant: String? = null,
    val description: String? = null,
    val notes: String? = null,
    val payee: LookupRef? = null,
    val category: LookupRef? = null,
    val budgetTag: LookupRef? = null,
    val labels: List<LookupRef> = emptyList(),
    /** Every transaction that was merged into this one, directly or before that. */
    val mergedFrom: Set<TransactionId> = emptySet(),
) {
    val sortKey: SortKey
        get() = occurrence?.let { SortKey(it.localDay, it.at) } ?: SortKey(SortKey.UNDATED_DAY, createdAt)

    override fun toString(): String = "Transaction(id=${id.value})"
}

/** Recorded local day, then instant. The ID breaks ties. */
data class SortKey(val day: Long, val at: Long) {
    companion object {
        /** Above every real day: undated transactions come first, by their creation time. */
        const val UNDATED_DAY = Long.MAX_VALUE
    }
}

/**
 * Lengths are in UTF-16 units. A stored transaction has to pass [checked] unchanged to be readable, so
 * without a migration its rules and these limits may only be loosened.
 */
object TransactionLimits {
    const val MERCHANT = 200
    const val DESCRIPTION = 500
    const val NOTES = Limits.NOTES
    const val LABELS = 50
    const val ZONE = 100

    /** Each text of a [LookupRef]. */
    const val REFERENCE = 200
}
