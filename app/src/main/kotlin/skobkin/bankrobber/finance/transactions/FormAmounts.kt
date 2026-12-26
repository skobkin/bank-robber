package skobkin.bankrobber.finance.transactions

import java.math.BigDecimal

/**
 * The gate between the amount fields of a form and a [Transaction]: every action that uses the
 * amounts goes through [confirm], so none of them can run over an open question.
 */
sealed interface FormAmounts {
    /** Only [confirm] makes one. */
    class Confirmed private constructor(
        val primary: BigDecimal?,
        val destination: BigDecimal?,
        val original: BigDecimal?,
    ) : FormAmounts {
        override fun toString(): String = "Confirmed"

        companion object {
            internal fun of(fields: List<AmountField>): FormAmounts {
                val readings = fields.map { it.read() }
                val blocked = AmountSlot.entries.filter {
                    val reading = readings[it.ordinal]
                    reading is AmountReading.Unresolved || reading is AmountReading.Invalid
                }
                if (blocked.isNotEmpty()) return Blocked(blocked)
                val (paid, received, merchants) = readings.map { it.exact() }
                return Confirmed(paid, received, merchants)
            }
        }
    }

    /** The fields that are unresolved or invalid. */
    data class Blocked(val slots: List<AmountSlot>) : FormAmounts
}

/** A form without a destination field passes an empty one. */
fun confirm(primary: AmountField, destination: AmountField, original: AmountField): FormAmounts =
    FormAmounts.Confirmed.of(listOf(primary, destination, original))

/** The transaction with the amounts of the form, in the currencies it has. */
fun Transaction.with(amounts: FormAmounts.Confirmed): Transaction =
    withAmounts(amounts.primary, amounts.destination, amounts.original)

/**
 * For showing a form, never for storing it: an open question or an invalid input counts as no amount.
 */
fun Transaction.withReadableAmounts(primary: AmountField, destination: AmountField, original: AmountField) =
    withAmounts(primary.read().exact(), destination.read().exact(), original.read().exact())

fun Transaction.withoutAmounts(): Transaction = withAmounts(null, null, null)

private fun AmountReading.exact() = (this as? AmountReading.Exact)?.amount

private fun Transaction.withAmounts(paid: BigDecimal?, received: BigDecimal?, merchants: BigDecimal?) = copy(
    primary = primary.copy(money = primary.money.copy(amount = paid)),
    destination = destination.copy(money = destination.money.copy(amount = received)),
    original = original.copy(amount = merchants),
)

/**
 * A transfer with the paid amount as the received one, replacing what was there. Null unless both
 * sides have the same currency and something was paid.
 */
fun copyAmount(transaction: Transaction): Transaction? {
    val paid = transaction.primary.money
    val received = transaction.destination.money
    if (transaction.type != TransactionType.TRANSFER || paid.amount == null || paid.currencyId == null ||
        paid.currencyId != received.currencyId
    ) {
        return null
    }
    return transaction.copy(destination = transaction.destination.copy(money = paid))
}
