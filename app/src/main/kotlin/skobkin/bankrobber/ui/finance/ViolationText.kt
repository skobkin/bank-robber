package skobkin.bankrobber.ui.finance

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation

/** The resource behind a violation. It may hold user data, so it is for the screen only. */
internal sealed interface ViolationMessage {
    data class Plain(@StringRes val id: Int, val argument: String? = null) : ViolationMessage
    data class Counted(@PluralsRes val id: Int, val count: Int) : ViolationMessage
}

internal fun violationMessage(violation: Violation): ViolationMessage = when (violation) {
    Violation.NameBlank -> plain(R.string.finance_name_blank)
    is Violation.TooLong -> ViolationMessage.Counted(
        when (violation.field) {
            TextField.NAME -> R.plurals.finance_name_too_long
            TextField.NOTES -> R.plurals.finance_notes_too_long
            TextField.ALIAS -> R.plurals.finance_alias_too_long
            TextField.SYMBOL -> R.plurals.finance_symbol_too_long
        },
        violation.limit,
    )
    is Violation.TooManyAliases -> ViolationMessage.Counted(R.plurals.finance_too_many_aliases, violation.limit)
    Violation.AliasBlank -> plain(R.string.finance_alias_blank)
    is Violation.AliasRepeated -> ViolationMessage.Plain(R.string.finance_alias_repeated, violation.alias)
    Violation.LastFourInvalid -> plain(R.string.finance_last_four_invalid)
    Violation.CodeInvalid -> plain(R.string.finance_code_invalid)
    is Violation.CodeTaken -> plain(R.string.finance_code_taken)
    is Violation.CodeReserved -> ViolationMessage.Plain(R.string.finance_code_reserved, violation.template.code)
    Violation.CodeFixed -> plain(R.string.finance_code_fixed)
    Violation.PrecisionInvalid -> plain(R.string.finance_precision_invalid)
    Violation.PackageInvalid -> plain(R.string.finance_package_invalid)
    is Violation.TooManyPackages -> ViolationMessage.Counted(R.plurals.finance_too_many_packages, violation.limit)
    is Violation.NotFound -> plain(
        when (violation.kind) {
            EntityKind.INSTITUTION -> R.string.finance_institution_gone
            EntityKind.ACCOUNT -> R.string.finance_account_gone
            EntityKind.CARD -> R.string.finance_card_gone
            EntityKind.CURRENCY -> R.string.finance_currency_gone
        },
    )
    Violation.InstitutionArchived -> plain(R.string.finance_institution_archived)
    is Violation.AccountArchived -> plain(R.string.finance_account_archived)
    is Violation.AccountElsewhere -> plain(R.string.finance_account_elsewhere)
    is Violation.HasDependents -> plain(R.string.finance_has_dependents)
    is Violation.HasCards -> plain(R.string.finance_has_cards)
    is Violation.CurrencyInUse -> plain(R.string.finance_currency_in_use)
}

private fun plain(@StringRes id: Int) = ViolationMessage.Plain(id)

@Composable
fun violationText(violation: Violation): String = when (val message = violationMessage(violation)) {
    is ViolationMessage.Plain ->
        if (message.argument == null) stringResource(message.id) else stringResource(message.id, message.argument)
    is ViolationMessage.Counted -> pluralStringResource(message.id, message.count, message.count)
}

private const val SEPARATOR = " \u00b7 "

/** Institution, name and currency code, to tell apart accounts of the same name. */
internal fun accountLabel(account: Account, catalog: FinanceCatalog): String = listOfNotNull(
    catalog.institutions[account.institutionId]?.name,
    account.name,
    catalog.currencies[account.currencyId]?.code,
).joinToString(SEPARATOR)

/** [lastFour] is the card's digits already worded, null for a card without them. */
internal fun cardLabel(card: Card, catalog: FinanceCatalog, lastFour: String?): String =
    listOfNotNull(catalog.institutions[card.institutionId]?.name, card.name, lastFour).joinToString(SEPARATOR)

@Composable
fun describeAccount(account: Account, catalog: FinanceCatalog): String =
    markArchived(accountLabel(account, catalog), catalog.isArchived(account))

@Composable
fun describeCard(card: Card, catalog: FinanceCatalog): String {
    val lastFour = card.lastFour?.let { stringResource(R.string.finance_card_ending, it) }
    return markArchived(cardLabel(card, catalog, lastFour), catalog.isArchived(card))
}

@Composable
fun describeInstitution(institution: Institution): String = markArchived(institution.name, institution.archived)

@Composable
private fun markArchived(label: String, archived: Boolean): String =
    if (archived) stringResource(R.string.finance_archived_mark, label) else label
