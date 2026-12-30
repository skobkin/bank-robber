package skobkin.bankrobber.ui.about

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.ui.finance.FinanceUiTest

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AboutScreenTest : FinanceUiTest() {
    @Test
    fun aboutShowsTheVersionAndTheLicenceTextsAndBackReturns() {
        val version = checkNotNull(app.packageManager.getPackageInfo(app.packageName, 0).versionName)
        tap("About")
        awaitText("Version $version")

        tap("RE2/J")
        await(RE2J_TEXT)
        systemBack()
        awaitText(HEADING)

        tap("Material Icons")
        await(hasText("TERMS AND CONDITIONS FOR USE, REPRODUCTION", substring = true))
        tapIcon("Back")
        awaitText(HEADING)

        systemBack()
        awaitText(FINANCE)
    }

    @Test
    fun theLicenceTextSurvivesRecreation() {
        tap("About")
        tap("RE2/J")
        await(RE2J_TEXT)

        rule.activityRule.scenario.recreate()

        await(RE2J_TEXT)
        systemBack()
        awaitText(HEADING)
        systemBack()
        awaitText(FINANCE)
    }

    private companion object {
        const val HEADING = "Open-source libraries"
        val RE2J_TEXT = hasText("Copyright (c) 2009 The Go Authors", substring = true)
    }
}
