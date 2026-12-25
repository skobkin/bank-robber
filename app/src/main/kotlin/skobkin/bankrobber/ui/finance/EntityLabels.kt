package skobkin.bankrobber.ui.finance

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.showsNothing
import skobkin.bankrobber.ui.finance.institutions.firstLine

private const val SEPARATOR = " \u00b7 "
private const val DETAIL_CODE_POINTS = 40
private const val ID_DIGITS = 4
private val SPACES = Regex("[\\s\\p{Z}]+")

/** What tells an account or a card apart from others that look the same. */
internal sealed interface Distinction {
    /** An alias or the first line of the notes. */
    data class Detail(val text: String) : Distinction

    /** The beginning of the ID, for an entity without a detail of its own. */
    data class IdPart(val digits: String) : Distinction
}

/**
 * Null unless another account, archived ones included, has the same institution name, name and
 * currency. It does not depend on the list shown, so that an account reads the same everywhere.
 */
internal fun distinction(account: Account, catalog: FinanceCatalog): Distinction? {
    fun looks(it: Account) = Triple(
        catalog.institutions[it.institutionId]?.name,
        it.name,
        catalog.currencies[it.currencyId]?.code,
    )
    val own = looks(account)
    val twins = catalog.accounts.values.filter { it.id != account.id && looks(it) == own }
    return distinction(
        account.id.value,
        account.aliases,
        account.notes,
        twins.map { Candidate(it.id.value, it.aliases, it.notes) },
    )
}

/** Like the one for accounts, for cards of the same institution name, name and last four digits. */
internal fun distinction(card: Card, catalog: FinanceCatalog): Distinction? {
    fun looks(it: Card) = Triple(catalog.institutions[it.institutionId]?.name, it.name, it.lastFour)
    val own = looks(card)
    val twins = catalog.cards.values.filter { it.id != card.id && looks(it) == own }
    return distinction(
        card.id.value,
        card.aliases,
        card.notes,
        twins.map { Candidate(it.id.value, it.aliases, it.notes) },
    )
}

private class Candidate(val id: String, val aliases: List<String>, val notes: String?)

private fun distinction(id: String, aliases: List<String>, notes: String?, twins: List<Candidate>): Distinction? {
    if (twins.isEmpty()) return null
    val taken = twins.flatMapTo(HashSet()) { texts(it.aliases, it.notes) }
    texts(aliases, notes).firstOrNull { it !in taken }?.let { return Distinction.Detail(it) }
    val digits = id.replace("-", "")
    val shared = twins.maxOf { digits.commonPrefixWith(it.id.replace("-", "")).length }
    return Distinction.IdPart(digits.take(maxOf(ID_DIGITS, shared + 1)))
}

/** The aliases and the first line of the notes as they are compared and shown. */
private fun texts(aliases: List<String>, notes: String?): List<String> =
    (aliases + listOfNotNull(firstLine(notes))).mapNotNull(::shortened)

private fun shortened(text: String): String? {
    val spaced = text.split(SPACES).filter { it.isNotEmpty() }.joinToString(" ")
    val whole = spaced.codePointCount(0, spaced.length) <= DETAIL_CODE_POINTS
    val shown = if (whole) spaced else spaced.substring(0, spaced.offsetByCodePoints(0, DETAIL_CODE_POINTS))
    return when {
        showsNothing(shown) -> null
        whole -> shown
        else -> shown + "\u2026"
    }
}

@Composable
internal fun distinctionText(distinction: Distinction?): String? = when (distinction) {
    null -> null
    is Distinction.Detail -> distinction.text
    is Distinction.IdPart -> stringResource(R.string.finance_id_part, distinction.digits)
}

/** Institution, name and currency code, followed by [extra] for what [distinction] found. */
internal fun accountLabel(account: Account, catalog: FinanceCatalog, extra: String? = null): String = listOfNotNull(
    catalog.institutions[account.institutionId]?.name,
    account.name,
    catalog.currencies[account.currencyId]?.code,
    extra,
).joinToString(SEPARATOR)

/** [lastFour] is the card's digits already worded, null for a card without them. */
internal fun cardLabel(card: Card, catalog: FinanceCatalog, lastFour: String?, extra: String? = null): String =
    listOfNotNull(catalog.institutions[card.institutionId]?.name, card.name, lastFour, extra).joinToString(SEPARATOR)

@Composable
fun describeAccount(account: Account, catalog: FinanceCatalog): String {
    val extra = distinctionText(distinction(account, catalog))
    return markArchived(accountLabel(account, catalog, extra), catalog.isArchived(account))
}

@Composable
fun describeCard(card: Card, catalog: FinanceCatalog): String {
    val lastFour = card.lastFour?.let { stringResource(R.string.finance_card_ending, it) }
    val extra = distinctionText(distinction(card, catalog))
    return markArchived(cardLabel(card, catalog, lastFour, extra), catalog.isArchived(card))
}

@Composable
fun describeInstitution(institution: Institution): String = markArchived(institution.name, institution.archived)

@Composable
private fun markArchived(label: String, archived: Boolean): String =
    if (archived) stringResource(R.string.finance_archived_mark, label) else label
