package skobkin.bankrobber.finance.transactions

import java.util.Locale

/** A text as the search compares it, the needle and the searched one alike. */
fun searchFold(text: String): String =
    // The Armenian ligature is a letter of its own, but its capitals are two: both are read as those two.
    text.lowercase(Locale.ROOT).replace("\u0587", ECH_VEW).replace("\u0565\u0582", ECH_VEW)

private const val ECH_VEW = "\u0565\u057e"
