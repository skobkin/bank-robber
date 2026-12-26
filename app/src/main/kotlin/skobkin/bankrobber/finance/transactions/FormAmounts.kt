package skobkin.bankrobber.finance.transactions

import java.math.BigDecimal

/**
 * The gate between the amount fields of a form and a [Transaction]: every action that uses the
 * amounts goes through [confirm], so none of them can run over an open question.
 */
sealed interface FormAmounts {
    data class Confirmed(val primary: BigDecimal?, val destination: BigDecimal?, val original: BigDecimal?) :
        FormAmounts {
        override fun toString(): String = "Confirmed"
    }

    /** The fields that are unresolved or invalid. */
    data class Blocked(val slots: List<AmountSlot>) : FormAmounts
}

/** A form without a destination field passes an empty one. */
fun confirm(primary: AmountField, destination: AmountField, original: AmountField): FormAmounts {
    val readings = listOf(primary, destination, original).map { it.read() }
    val blocked = AmountSlot.entries.filter {
        val reading = readings[it.ordinal]
        reading is AmountReading.Unresolved || reading is AmountReading.Invalid
    }
    if (blocked.isNotEmpty()) return FormAmounts.Blocked(blocked)
    val (paid, received, merchants) = readings.map { (it as? AmountReading.Exact)?.amount }
    return FormAmounts.Confirmed(paid, received, merchants)
}

/** The transaction with the amounts of the form, in the currencies it has. */
fun Transaction.with(amounts: FormAmounts.Confirmed): Transaction = copy(
    primary = primary.copy(money = primary.money.copy(amount = amounts.primary)),
    destination = destination.copy(money = destination.money.copy(amount = amounts.destination)),
    original = original.copy(amount = amounts.original),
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
