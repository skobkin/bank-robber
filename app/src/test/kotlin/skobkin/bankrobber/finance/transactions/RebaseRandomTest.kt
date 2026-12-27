package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Random edits of one transaction by two sides, with every combination of choices. */
class RebaseRandomTest {
    private val catalog = catalog()
    private val random = Random(20_261_226)

    private fun <T> any(vararg values: T): T = values[random.nextInt(values.size)]

    private fun randomSide(): Side {
        val account = any(null, rubles, moreRubles, drams, tenge)
        val currency = account?.let { catalog.accounts.getValue(it).currencyId } ?: any(null, amd, kzt)
        return Side(account, any(null, null, card), money(any(null, "10", "11"), currency))
    }

    private fun randomOriginal() = any(
        PartialMoney.NONE, money("10", kzt), money("11", kzt), money("10", amd), money("10", null),
    )

    private fun labels() = listOf(travel, foreign).filter { random.nextBoolean() }

    private fun Transaction.changed(): Transaction = when (random.nextInt(9)) {
        0 -> copy(type = any(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.TRANSFER))
        1 -> copy(primary = randomSide())
        2 -> copy(destination = randomSide())
        3 -> copy(original = randomOriginal())
        4 -> copy(primary = primary.copy(money = money(any(null, "10", "11"), primary.money.currencyId)))
        5 -> copy(category = any(null, groceries, rewards), payee = any(null, market), labels = labels())
        6 -> copy(merchant = any(null, "a", "b"), settlement = any(Settlement.UNKNOWN, Settlement.SETTLED))
        else -> moved()
    }

    /** As the editor does it when another account is chosen and the amount moves to the original. */
    private fun Transaction.moved(): Transaction {
        val account = catalog.accounts.getValue(any(rubles, drams, tenge))
        val change = chooseAccount(this, SideRole.PRIMARY, account)
        if (change !is AccountChange.NeedsChoice) return this
        val option = change.options.first()
        return chooseAccount(this, SideRole.PRIMARY, account, option)
    }

    /** What the type rules demand, so that every version could be stored. */
    private fun Transaction.shaped(): Transaction = if (type == TransactionType.TRANSFER) {
        copy(category = null, payee = null, budgetTag = null, labels = emptyList())
    } else {
        copy(destination = Side.EMPTY)
    }

    private fun Transaction.valid(): Boolean = runCatching { checked(this) }.isSuccess &&
        listOf(primary, destination).all { side ->
            side.accountId == null || catalog.accounts.getValue(side.accountId).currencyId == side.money.currencyId
        }

    private fun version(of: Transaction): Transaction {
        while (true) {
            var next = of
            repeat(1 + random.nextInt(3)) { next = next.changed().shaped() }
            if (next.valid()) return next
        }
    }

    private val operation: List<(Transaction) -> Any?> = listOf(
        { it.type }, { it.primary.accountId }, { it.primary.cardId }, { it.primary.money },
        { it.destination.accountId }, { it.destination.cardId }, { it.destination.money },
        { it.payee }, { it.category },
    )
    private val original: (Transaction) -> Any? = { it.original }
    private val fields = operation + original + listOf<(Transaction) -> Any?>({ it.merchant }, { it.settlement })

    /** [mover] put the booked amount into the original, and [other] corrected that same amount. */
    private fun leftBehind(base: Transaction, mover: Transaction, other: Transaction, result: Transaction): Boolean {
        val booked = base.primary.money
        val moved = booked.amount != null && mover.original == booked && mover.original != base.original &&
            mover.primary.money != booked
        val corrected = other.primary.money
        return moved && corrected.amount != null && corrected.amount != booked.amount &&
            corrected.currencyId == booked.currencyId && corrected != mover.primary.money &&
            other.original == base.original &&
            result.original == mover.original && result.primary.money == corrected
    }

    private fun check(base: Transaction, mine: Transaction, theirs: Transaction) {
        val rebase = rebase(base, mine, theirs)
        var choices = listOf(emptyMap<RebaseField, Pick>())
        for (field in rebase.conflicts) {
            choices = choices.flatMap { chosen -> Pick.entries.map { chosen + (field to it) } }
        }
        for (chosen in choices) {
            val result = rebase.result(chosen)!!
            val case = "$chosen base=${base.facts()} mine=${mine.facts()} theirs=${theirs.facts()}"
            assertTrue("Cannot be stored: $case", result.valid())
            for ((index, field) in fields.withIndex()) {
                val value = field(result)
                assertTrue("Field $index from neither: $case", value == field(mine) || value == field(theirs))
                // A whole operation is taken from one side; everything else keeps each single change.
                val whole = RebaseField.OPERATION in rebase.conflicts &&
                    (field in operation || field == original && rebase.operationIncludesOriginal)
                if (!whole) {
                    if (field(mine) == field(base)) assertTrue("Field $index lost: $case", value == field(theirs))
                    if (field(theirs) == field(base)) assertTrue("Field $index lost: $case", value == field(mine))
                }
            }
            assertTrue("Unknown label: $case", result.labels.all { it in mine.labels || it in theirs.labels })
            assertTrue("Moved amount left: $case", !leftBehind(base, mine, theirs, result))
            assertTrue("Moved amount left: $case", !leftBehind(base, theirs, mine, result))
        }
    }

    private fun Transaction.facts() = "$type ${primary.facts()} > ${destination.facts()} orig ${original.facts()}"

    private fun Side.facts() = "${accountId?.value?.takeLast(1)}:${money.facts()}"

    private fun PartialMoney.facts() = "$amount/${currencyId?.value?.takeLast(1)}"

    @Test
    fun noChoiceLosesOrInventsAValue() {
        val start = transaction(primary = side(tenge, "10", kzt))
        repeat(5_000) {
            val base = version(if (random.nextBoolean()) start else start.copy(primary = side(null, "10", kzt)))
            check(base, version(base), version(base))
        }
    }
}
