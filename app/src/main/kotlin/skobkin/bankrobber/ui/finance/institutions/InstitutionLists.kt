package skobkin.bankrobber.ui.finance.institutions

import androidx.annotation.StringRes
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import java.text.Collator

/**
 * An institution with the numbers of its accounts and cards that are not archived themselves, and the
 * first line of its notes.
 */
data class InstitutionRow(val institution: Institution, val accounts: Int, val cards: Int, val note: String?)

fun firstLine(text: String?): String? = text?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

/** In the alphabetical order of the user's language, ignoring case. */
internal fun <T> List<T>.sortedByName(name: (T) -> String, id: (T) -> String): List<T> {
    val alphabet = Collator.getInstance().apply { strength = Collator.SECONDARY }
    return sortedWith(compareBy<T, String>(alphabet) { name(it) }.thenBy { id(it) })
}

fun institutionRows(catalog: FinanceCatalog, query: String, archived: Boolean): List<InstitutionRow> {
    val needle = query.trim()
    return catalog.institutions.values
        .filter { it.archived == archived }
        .filter { it.name.contains(needle, ignoreCase = true) || it.notes?.contains(needle, ignoreCase = true) == true }
        .sortedByName({ it.name }, { it.id.value })
        .map { institution ->
            InstitutionRow(
                institution,
                catalog.accountsOf(institution.id).count { !it.archived },
                catalog.cardsOf(institution.id).count { !it.archived },
                firstLine(institution.notes),
            )
        }
}

fun accountsShown(catalog: FinanceCatalog, id: InstitutionId, archivedToo: Boolean): List<Account> =
    catalog.accountsOf(id).filter { archivedToo || !it.archived }.sortedByName({ it.name }, { it.id.value })

fun cardsShown(catalog: FinanceCatalog, id: InstitutionId, archivedToo: Boolean): List<Card> =
    catalog.cardsOf(id).filter { archivedToo || !it.archived }.sortedByName({ it.name }, { it.id.value })

/**
 * The accounts a card form offers: those that can be newly linked, and those in [linked] or
 * [selected], so that they can be unchecked.
 */
fun accountsOffered(
    catalog: FinanceCatalog,
    institutionId: InstitutionId,
    linked: Set<AccountId>,
    selected: Set<AccountId>,
): List<Account> = catalog.accountsOf(institutionId)
    .filter { !catalog.isArchived(it) || it.id in linked || it.id in selected }
    .sortedByName({ it.name }, { it.id.value })

/**
 * Whether [input] may be in the field for the last four digits. A longer text is refused and never
 * cut, so that no part of a full card number is taken over.
 */
fun isLastFourInput(input: String): Boolean = input.length <= 4 && input.all { it in '0'..'9' }

/**
 * What tells [account] apart from the other [offered] ones, null unless one of them has the same name
 * and currency.
 */
fun accountChoiceHint(account: Account, offered: List<Account>): String? {
    val twin = offered.any {
        it.id != account.id && it.name == account.name && it.currencyId == account.currencyId
    }
    return if (twin) account.aliases.firstOrNull() ?: firstLine(account.notes) else null
}

/** Why the list shows no institution. A [readOnly] catalog may lack some that cannot be read. */
@StringRes
fun emptyInstitutionsText(none: Boolean, searching: Boolean, archived: Boolean, readOnly: Boolean): Int = when {
    none -> if (readOnly) R.string.institutions_none_readable else R.string.institutions_empty
    searching -> if (readOnly) R.string.institutions_no_readable_match else R.string.institutions_no_match
    archived -> if (readOnly) R.string.institutions_none_readable_archived else R.string.institutions_none_archived
    readOnly -> R.string.institutions_readable_archived
    else -> R.string.institutions_all_archived
}

/** Why the detail screen lists no accounts. A [readOnly] catalog may lack some that cannot be read. */
@StringRes
fun emptyAccountsText(catalog: FinanceCatalog, id: InstitutionId, readOnly: Boolean): Int {
    val none = catalog.accountsOf(id).isEmpty()
    return when {
        readOnly && none -> R.string.institutions_accounts_none_readable
        readOnly -> R.string.institutions_accounts_readable_archived
        none -> R.string.institutions_accounts_empty
        else -> R.string.institutions_accounts_all_archived
    }
}

@StringRes
fun emptyCardsText(catalog: FinanceCatalog, id: InstitutionId, readOnly: Boolean): Int {
    val none = catalog.cardsOf(id).isEmpty()
    return when {
        readOnly && none -> R.string.institutions_cards_none_readable
        readOnly -> R.string.institutions_cards_readable_archived
        none -> R.string.institutions_cards_empty
        else -> R.string.institutions_cards_all_archived
    }
}

/** Why a card form offers no account. */
@StringRes
fun noAccountToLinkText(catalog: FinanceCatalog, id: InstitutionId, readOnly: Boolean): Int {
    val none = catalog.accountsOf(id).isEmpty()
    return when {
        readOnly && none -> R.string.institutions_no_readable_account_to_link
        readOnly -> R.string.institutions_no_readable_active_account_to_link
        none -> R.string.institutions_no_accounts_to_link
        else -> R.string.institutions_no_active_account_to_link
    }
}
