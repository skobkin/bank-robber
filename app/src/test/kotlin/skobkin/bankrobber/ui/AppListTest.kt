package skobkin.bankrobber.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.ui.apps.AppEntry
import skobkin.bankrobber.ui.apps.arrangeApps
import skobkin.bankrobber.ui.apps.dedupeApps
import skobkin.bankrobber.ui.apps.isValidPackageName
import skobkin.bankrobber.ui.apps.packageToAdd
import skobkin.bankrobber.ui.apps.searchApps

class AppListTest {
    private val alpha = AppEntry("org.example.alpha", "Alpha")
    private val beta = AppEntry("org.example.beta", "beta")
    private val zulu = AppEntry("org.example.zulu", "Zulu")

    @Test
    fun dedupesByPackageAndDropsOwnApp() {
        val result = dedupeApps(listOf(alpha, alpha.copy(label = "Second"), beta, AppEntry("own.app", "Me")), "own.app")
        assertEquals(listOf(alpha, beta), result)
    }

    @Test
    fun selectedFirstThenByLabelAndTogglingKeepsOrder() {
        val installed = listOf(zulu, beta, alpha)
        val initial = setOf(zulu.packageName, "gone.app")
        val expected = listOf("gone.app", zulu.packageName, alpha.packageName, beta.packageName)
        assertEquals(expected, arrangeApps(installed, initial, initial).map { it.packageName })
        // Selecting beta, or unchecking the others, changes nothing in the order.
        assertEquals(expected, arrangeApps(installed, initial, initial + beta.packageName).map { it.packageName })
    }

    @Test
    fun manuallyAddedUnresolvedAppAppearsOnTop() {
        val rows = arrangeApps(listOf(alpha), emptySet(), setOf("com.manual.app"))
        assertEquals(listOf(AppEntry("com.manual.app", null), alpha), rows)
    }

    @Test
    fun searchMatchesLabelOrPackageIgnoringCase() {
        val apps = listOf(alpha, beta, AppEntry("com.gone", null))
        assertEquals(listOf(beta), searchApps(apps, "BETA"))
        assertEquals(listOf(alpha), searchApps(apps, " Example.Al "))
        assertEquals(listOf(apps[2]), searchApps(apps, "gone"))
        assertEquals(apps, searchApps(apps, "  "))
    }

    @Test
    fun validatesPackageNames() {
        listOf("com.example.app", "a.b", "in.skobk.bankrobber", "com.Example.my_app2").forEach {
            assertTrue(it, isValidPackageName(it))
        }
        listOf("", "app", "com.", ".com.app", "com..app", "com.1app", "com.my app", "com.my-app", "com.app\n", "a.b".repeat(100))
            .forEach { assertFalse(it, isValidPackageName(it)) }
    }

    @Test
    fun typedPackageIsTrimmedAndOwnAppRefused() {
        assertEquals("com.example.bank", packageToAdd(" com.example.bank\n", "own.app"))
        assertNull(packageToAdd("own.app", "own.app"))
        assertNull(packageToAdd("com.example bank", "own.app"))
    }
}
