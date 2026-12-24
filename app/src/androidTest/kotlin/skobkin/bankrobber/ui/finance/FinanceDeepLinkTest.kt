package skobkin.bankrobber.ui.finance

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.BankRobberApp
import skobkin.bankrobber.MainActivity
import skobkin.bankrobber.finance.InstitutionId

/**
 * Another app can start the activity with a link to any route. Navigation 2.10.2 follows only declared
 * links, of which there are none; this notices if a later version decides otherwise.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FinanceDeepLinkTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BankRobberApp

    init {
        // Never erase the data of a collecting install.
        check(app.packageName.endsWith(".devicetest")) { "Not the device test build" }
    }

    @After
    fun removeData() = runBlocking { app.container.finance.reset() }

    @Test
    fun linkToAnInstitutionOpensTheDashboard() {
        // It has to exist: the screen of an unknown one would close again by itself.
        val institution = InstitutionId.random()
        runBlocking { app.container.finance.update { it.addInstitution(institution, "Example Bank", null) } }
        val route = "finance/institution/${institution.value}"
        val link = Intent(app, MainActivity::class.java)
            // Cleared, or navigation would follow the link in another activity than the one watched here.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .setData(Uri.parse("android-app://androidx.navigation/$route"))

        // Not ActivityScenario: it knows its activity by the intent, whose extras the activity drops.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val started = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        var activity: Activity? = null
        try {
            app.startActivity(link)
            activity = checkNotNull(instrumentation.waitForMonitorWithTimeout(started, 15_000))
            rule.waitUntilAtLeastOneExists(hasText("Institutions and accounts"), 15_000)
            rule.waitForIdle()
            rule.onNode(hasText("Example Bank")).assertDoesNotExist()
        } finally {
            activity?.finish()
            instrumentation.removeMonitor(started)
        }
    }
}
