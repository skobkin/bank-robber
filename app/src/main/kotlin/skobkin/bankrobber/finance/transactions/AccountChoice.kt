package skobkin.bankrobber.finance.transactions

import skobkin.bankrobber.finance.Account
import java.math.BigDecimal

/** What to do with an amount or currency that does not fit the chosen account. Cancel is always open. */
enum class AccountOption {
    USE_ACCOUNT_CURRENCY,
    MOVE_TO_ORIGINAL,
    CLEAR_AMOUNT,
    REPLACE_ORIGINAL,
    KEEP_ORIGINAL_DROP_AMOUNT,
}

sealed interface AccountChange {
    data class Applied(val result: Transaction) : AccountChange
    data class NeedsChoice(val options: List<AccountOption>) : AccountChange
}

private fun Transaction.side(role: SideRole) = if (role == SideRole.PRIMARY) primary else destination

private fun Transaction.withSide(role: SideRole, side: Side) =
    if (role == SideRole.PRIMARY) copy(primary = side) else copy(destination = side)

/** Selects [account], keeping the card: whether the two may go together is for [checkSelections]. */
fun chooseAccount(transaction: Transaction, role: SideRole, account: Account): AccountChange {
    val money = transaction.side(role).money
    if (money.currencyId == null || money.currencyId == account.currencyId) {
        return AccountChange.Applied(transaction.withAccount(role, account, money.amount))
    }
    val original = transaction.original
    return AccountChange.NeedsChoice(
        when {
            money.amount == null -> listOf(AccountOption.USE_ACCOUNT_CURRENCY)
            original.isEmpty || original == money -> listOf(AccountOption.MOVE_TO_ORIGINAL, AccountOption.CLEAR_AMOUNT)
            else -> listOf(AccountOption.REPLACE_ORIGINAL, AccountOption.KEEP_ORIGINAL_DROP_AMOUNT)
        },
    )
}

/** [chooseAccount] after the user picked one of the offered options. */
fun chooseAccount(transaction: Transaction, role: SideRole, account: Account, option: AccountOption): Transaction {
    val change = chooseAccount(transaction, role, account)
    require(change is AccountChange.NeedsChoice && option in change.options) { "Not an offered choice" }
    val result = transaction.withAccount(role, account, amount = null)
    return when (option) {
        AccountOption.MOVE_TO_ORIGINAL, AccountOption.REPLACE_ORIGINAL ->
            result.copy(original = transaction.side(role).money)
        AccountOption.USE_ACCOUNT_CURRENCY, AccountOption.CLEAR_AMOUNT, AccountOption.KEEP_ORIGINAL_DROP_AMOUNT -> result
    }
}

private fun Transaction.withAccount(role: SideRole, account: Account, amount: BigDecimal?) =
    withSide(role, side(role).copy(accountId = account.id, money = PartialMoney(amount, account.currencyId)))
