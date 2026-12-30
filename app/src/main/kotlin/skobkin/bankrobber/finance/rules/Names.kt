package skobkin.bankrobber.finance.rules

import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.transactions.searchFold

/** `*0007` and the like. */
private val MASK = Regex("[*\u2022]+ *([0-9]{4})")

/** "MIR *0007" and "MIR (*0007)". */
private val NAME_AND_MASK = Regex("(.*[^ (*\u2022]) *[(]?[*\u2022]+ *([0-9]{4})[)]?")

internal fun isMask(name: String): Boolean = MASK.matches(name)

/** Whether a mask says where [name] ends. */
internal fun endsInMask(name: String): Boolean = isMask(name) || NAME_AND_MASK.matches(name)

/** Whether the four digits before [end] are those of a mask. */
internal fun maskEndsAt(text: String, end: Int): Boolean {
    var at = end - 4
    if (at < 0 || !(at until end).all { text[it] in '0'..'9' }) return false
    while (at > 0 && text[at - 1] == ' ') at--
    return at > 0 && text[at - 1] in "*\u2022"
}

/** How names are compared: like texts in a search, and a run of spaces counts as one. */
internal fun foldedName(name: String): String = spaced(searchFold(name))

/**
 * The accounts of [institutionId] that are called [name] by their name or an alias, archived ones
 * included: a name that fits an active and an archived one does not say which is meant.
 */
internal fun accountsNamed(name: String, institutionId: InstitutionId, catalog: FinanceCatalog): List<Account> {
    fun called(wanted: String) = catalog.accountsOf(institutionId)
        .filter { account -> (account.aliases + account.name).any { foldedName(it) == wanted } }
        .sortedBy { it.id.value }
    val wanted = foldedName(name)
    return called(wanted).ifEmpty {
        // With the mask of one of its cards.
        val (bare, lastFour) = NAME_AND_MASK.matchEntire(wanted)?.destructured ?: return emptyList()
        val withCard = catalog.cardsOf(institutionId).filter { it.lastFour == lastFour }.flatMap { it.accountIds }
        called(bare).filter { it.id in withCard }
    }
}

/** Like [accountsNamed]; a mask also finds the cards with those last four digits. */
internal fun cardsNamed(name: String, institutionId: InstitutionId, catalog: FinanceCatalog): List<Card> {
    fun called(wanted: String) = catalog.cardsOf(institutionId)
        .filter { card -> (card.aliases + card.name).any { foldedName(it) == wanted } }
    val wanted = foldedName(name)
    val lastFour = MASK.matchEntire(wanted)?.groupValues?.get(1)
    val found = called(wanted) + catalog.cardsOf(institutionId).filter { lastFour != null && it.lastFour == lastFour }
    return found.ifEmpty {
        val (bare, digits) = NAME_AND_MASK.matchEntire(wanted)?.destructured ?: return emptyList()
        called(bare).filter { it.lastFour == digits }
    }.distinct().sortedBy { it.id.value }
}
