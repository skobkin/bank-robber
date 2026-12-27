package skobkin.bankrobber.ui.finance.transactions

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Money
import skobkin.bankrobber.finance.formatMoney
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.finance.LocalReadOnly
import skobkin.bankrobber.ui.finance.describeAccount
import skobkin.bankrobber.ui.finance.describeCard
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.NumberFormat
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

/** Every digit of an amount that has no currency to say how many to show. */
internal fun plainAmount(amount: BigDecimal, locale: Locale): String {
    val format = NumberFormat.getNumberInstance(locale) as DecimalFormat
    format.maximumFractionDigits = amount.scale()
    format.minimumFractionDigits = amount.scale()
    return format.format(amount)
}

/** Null if there is neither an amount nor a currency. */
@Composable
internal fun moneyText(money: PartialMoney, catalog: FinanceCatalog): String? {
    val locale = currentLocale()
    val amount = money.amount
    val currency = money.currencyId?.let(catalog.currencies::get)
    return when {
        amount != null && currency != null -> formatMoney(Money.of(amount, currency.id), currency, locale)
        amount != null -> stringResource(
            when {
                money.currencyId == null -> R.string.transaction_amount_no_currency
                LocalReadOnly.current -> R.string.transaction_amount_unread_currency
                else -> R.string.transaction_amount_unknown_currency
            },
            plainAmount(amount, locale),
        )
        money.currencyId == null -> null
        else -> stringResource(
            R.string.transaction_currency_no_amount,
            currency?.code ?: unknownText(R.string.transaction_unknown_currency, R.string.transaction_unread_currency),
        )
    }
}

/** The booked amount, or both amounts of a transfer, those in [transfer] words. */
@Composable
internal fun amountsText(
    transaction: Transaction,
    catalog: FinanceCatalog,
    @StringRes transfer: Int = R.string.transaction_transfer_amounts,
): String {
    val none = stringResource(R.string.transaction_no_amount)
    val paid = moneyText(transaction.primary.money, catalog) ?: none
    if (transaction.type != TransactionType.TRANSFER) return paid
    val received = moneyText(transaction.destination.money, catalog) ?: none
    return stringResource(transfer, paid, received)
}

/** A catalog that is not read completely cannot tell that something no longer exists. */
@Composable
internal fun unknownText(@StringRes unknown: Int, @StringRes unread: Int): String =
    stringResource(if (LocalReadOnly.current) unread else unknown)

@Composable
internal fun accountText(id: AccountId, catalog: FinanceCatalog): String =
    catalog.accounts[id]?.let { describeAccount(it, catalog) }
        ?: unknownText(R.string.transaction_unknown_account, R.string.transaction_cannot_be_read)

@Composable
internal fun cardText(id: CardId, catalog: FinanceCatalog): String =
    catalog.cards[id]?.let { describeCard(it, catalog) }
        ?: unknownText(R.string.transaction_unknown_card, R.string.transaction_cannot_be_read)

/** Null if no account is chosen. */
@Composable
internal fun accountsLine(transaction: Transaction, catalog: FinanceCatalog): String? {
    val from = transaction.primary.accountId?.let { accountText(it, catalog) }
    val to = transaction.destination.accountId?.let { accountText(it, catalog) }
    if (transaction.type != TransactionType.TRANSFER) return from
    if (from == null && to == null) return null
    val none = stringResource(R.string.transaction_no_account)
    return stringResource(R.string.transaction_from_to, from ?: none, to ?: none)
}

@StringRes
internal fun typeText(type: TransactionType?): Int = when (type) {
    TransactionType.EXPENSE -> R.string.transaction_type_expense
    TransactionType.INCOME -> R.string.transaction_type_income
    TransactionType.TRANSFER -> R.string.transaction_type_transfer
    null -> R.string.transaction_type_none
}

@StringRes
internal fun reviewText(review: Review): Int = when (review) {
    Review.DRAFT -> R.string.transaction_review_draft
    Review.NEEDS_REVIEW -> R.string.transaction_review_needs_review
    Review.APPROVED -> R.string.transaction_review_approved
    Review.IGNORED -> R.string.transaction_review_ignored
}

@StringRes
internal fun settlementText(settlement: Settlement): Int = when (settlement) {
    Settlement.UNKNOWN -> R.string.transaction_settlement_unknown
    Settlement.PENDING -> R.string.transaction_settlement_pending
    Settlement.SETTLED -> R.string.transaction_settlement_settled
}

/** The short name of what [issue] misses. The two sides are told apart only for a transfer. */
@StringRes
internal fun issueText(issue: Issue, transfer: Boolean): Int {
    fun side(role: SideRole, plain: Int, source: Int, destination: Int) = when {
        role == SideRole.DESTINATION -> destination
        transfer -> source
        else -> plain
    }
    return when (issue) {
        Issue.MissingType -> R.string.transaction_issue_type
        Issue.MissingTime -> R.string.transaction_issue_time
        is Issue.MissingAccount -> side(
            issue.role,
            R.string.transaction_issue_account,
            R.string.transaction_issue_source_account,
            R.string.transaction_issue_destination_account,
        )
        is Issue.MissingAmount -> side(
            issue.role,
            R.string.transaction_issue_amount,
            R.string.transaction_issue_source_amount,
            R.string.transaction_issue_destination_amount,
        )
        is Issue.MissingCurrency -> side(
            issue.role,
            R.string.transaction_issue_currency,
            R.string.transaction_issue_source_currency,
            R.string.transaction_issue_destination_currency,
        )
        Issue.OriginalIncomplete -> R.string.transaction_issue_original
        Issue.UnequalAmounts -> R.string.transaction_issue_unequal
        Issue.CategoryDirectionMismatch -> R.string.transaction_issue_category
        is Issue.UnknownAccount -> R.string.transaction_issue_unknown_account
        is Issue.UnknownCard -> R.string.transaction_issue_unknown_card
        is Issue.UnknownCurrency -> R.string.transaction_issue_unknown_currency
        is Issue.CurrencyMismatch -> R.string.transaction_issue_mismatch
    }
}

/**
 * The recorded local day of a sort key, null for undated entries. The day of an unreadable row comes from
 * the database as it is, so it may be none that a calendar has: then [unknown].
 */
internal fun dayText(day: Long, locale: Locale, unknown: String): String? = if (day == SortKey.UNDATED_DAY) {
    null
} else {
    try {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.ofEpochDay(day))
    } catch (_: DateTimeException) {
        unknown
    }
}

/** The time as it was where it was recorded, with the zone and offset named. */
internal fun occurrenceText(occurrence: Occurrence, locale: Locale, millis: Boolean = false): String {
    val offset = ZoneOffset.ofTotalSeconds(occurrence.offsetSeconds)
    val formatter = if (millis) {
        DateTimeFormatterBuilder().append(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
            .appendPattern(", HH:mm:ss.SSS").toFormatter()
    } else {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
    }
    val time = formatter.withLocale(locale).format(Instant.ofEpochMilli(occurrence.at).atOffset(offset))
    val utc = if (occurrence.offsetSeconds == 0) "UTC" else "UTC${offset.id}"
    return time + "\n" + (occurrence.zone?.let { "$it ($utc)" } ?: utc)
}

/** The two times of a choice, which have to read differently. */
internal fun occurrenceChoices(first: Occurrence, second: Occurrence, locale: Locale): Pair<String, String> {
    val texts = occurrenceText(first, locale) to occurrenceText(second, locale)
    if (texts.first != texts.second) return texts
    return occurrenceText(first, locale, millis = true) to occurrenceText(second, locale, millis = true)
}

/** What stands in the way of approval: what is [missing], and what is there but does not fit. */
internal data class Gaps(
    val missing: List<Issue>,
    val other: List<Issue>,
    /** Something could not be checked because the catalog cannot be read completely. */
    val unchecked: Boolean,
) {
    val isEmpty: Boolean get() = missing.isEmpty() && other.isEmpty() && !unchecked
}

internal fun gaps(transaction: Transaction, catalog: FinanceCatalog, readOnly: Boolean): Gaps =
    gaps(issues(transaction, catalog), readOnly)

/** In a read-only catalog what is not found may only be unreadable, so it is not called gone. */
internal fun gaps(issues: List<Issue>, readOnly: Boolean): Gaps {
    val unchecked = issues.filter {
        readOnly && (it is Issue.UnknownAccount || it is Issue.UnknownCard || it is Issue.UnknownCurrency)
    }
    val (missing, other) = (issues - unchecked.toSet()).partition {
        it == Issue.MissingType || it == Issue.MissingTime || it is Issue.MissingAccount ||
            it is Issue.MissingAmount || it is Issue.MissingCurrency
    }
    return Gaps(missing, other, unchecked.isNotEmpty())
}

/** The lines that say what [gaps] are, each once. */
@Composable
internal fun gapTexts(gaps: Gaps, transfer: Boolean): List<String> {
    val names = (gaps.missing + gaps.other).map { stringResource(issueText(it, transfer)) }.distinct()
    return if (gaps.unchecked) names + stringResource(R.string.transaction_unchecked) else names
}
