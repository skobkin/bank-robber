package skobkin.bankrobber.ui.finance.processing

/** Background processing: its settings and what it is doing. */
internal const val PROCESSING_ROUTE = "finance/processing"

/** Notifications that no rule recognizes. */
internal const val UNRECOGNIZED_ROUTE = "finance/processing/unrecognized"

internal const val PROBLEMS_ROUTE = "finance/processing/problems"
internal const val WAITING_ROUTE = "finance/processing/waiting"

/** Notifications recorded around a switch, for which it is unclear whether their bank was on. */
internal const val UNCERTAIN_ROUTE = "finance/processing/uncertain"
