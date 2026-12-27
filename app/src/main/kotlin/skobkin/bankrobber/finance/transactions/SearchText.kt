package skobkin.bankrobber.finance.transactions

import java.text.Normalizer
import java.util.Locale

/** A text as the search compares it, the needle and the searched one alike. Accents count, outer space does not. */
fun searchFold(text: String): String {
    // Through the capitals, as a sharp s has two of them. NFC joins a separate accent to its letter.
    val capitals = Normalizer.normalize(text.lowercase(Locale.ROOT).uppercase(Locale.ROOT), Normalizer.Form.NFC)
    val small = buildString(capitals.length) {
        for (char in capitals) {
            when {
                char.isWhitespace() -> append(' ')
                // Soft hyphens and marks without width, which come along with a copied text.
                char.category == CharCategory.FORMAT -> Unit
                // One by one: within a text the last sigma of a word and the dotted I come out differently.
                else -> append(char.lowercaseChar())
            }
        }
    }
    // The Armenian ligature is a letter of its own, but its capitals are two: both are read as those two.
    // Trimmed last: dropping a mark can bare a space that a caller could not trim.
    return small.replace("\u0587", ECH_VEW).replace("\u0565\u0582", ECH_VEW).trim()
}

private const val ECH_VEW = "\u0565\u057e"
