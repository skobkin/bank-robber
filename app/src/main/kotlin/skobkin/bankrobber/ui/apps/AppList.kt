package skobkin.bankrobber.ui.apps

/** [label] is null for a package that cannot be resolved. */
data class AppEntry(val packageName: String, val label: String?)

/** One entry per package (the first wins), without our own app. */
fun dedupeApps(entries: List<AppEntry>, ownPackage: String): List<AppEntry> =
    entries.filter { it.packageName != ownPackage }.distinctBy { it.packageName }

/**
 * Rows of the selection screen. The order depends only on [initiallySelected], so toggling a
 * checkbox never moves a row. [seen] holds every package selected while the screen was open, which
 * keeps unresolvable ones listed after they are unchecked; new ones appear at the top.
 */
fun arrangeApps(installed: List<AppEntry>, initiallySelected: Set<String>, seen: Set<String>): List<AppEntry> {
    val known = installed.mapTo(HashSet()) { it.packageName }
    val all = installed + (initiallySelected + seen).filter { it !in known }.map { AppEntry(it, null) }
    return all.sortedWith(
        compareBy(
            { entry: AppEntry ->
                when {
                    entry.packageName in initiallySelected -> 1
                    entry.label == null -> 0
                    else -> 2
                }
            },
            { (it.label ?: it.packageName).lowercase() },
            { it.packageName },
        ),
    )
}

fun searchApps(apps: List<AppEntry>, query: String): List<AppEntry> {
    val needle = query.trim()
    if (needle.isEmpty()) return apps
    return apps.filter {
        it.packageName.contains(needle, ignoreCase = true) || it.label?.contains(needle, ignoreCase = true) == true
    }
}

private val packageNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

fun isValidPackageName(name: String): Boolean = name.length <= 255 && packageNamePattern.matches(name)

/** The package name to add for what was typed, or null if it cannot be added. */
fun packageToAdd(input: String, ownPackage: String): String? =
    input.trim().takeIf { isValidPackageName(it) && it != ownPackage }
