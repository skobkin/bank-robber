package skobkin.bankrobber.ui.finance.processing

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.FinanceStore
import java.io.File

/** The main states in light, dark and large font: no text is cut off. Screenshots stay on the device. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProcessingRenderTest : ProcessingUiTestBase() {
    /** The commands that put back what a test has changed of how the device displays. */
    private val displayBefore = mutableListOf<String>()

    @After
    fun restoreDisplay() = displayBefore.forEach { shell(it) }

    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString().trim() }
    }

    private fun useLargeFont() {
        val before = shell("settings get system font_scale")
        displayBefore +=
            if (before == "null") "settings delete system font_scale" else "settings put system font_scale $before"
        shell("settings put system font_scale 2.0")
        awaitThat { rule.activity.resources.configuration.fontScale == 2f }
    }

    private fun useDarkTheme() {
        displayBefore += "cmd uimode night " + shell("cmd uimode night").substringAfter(": ")
        shell("cmd uimode night yes")
        rule.waitForIdle()
    }

    private fun assertNothingCut(screen: String) {
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
        val cut = mutableListOf<String>()
        for (index in texts.fetchSemanticsNodes().indices) {
            val node = texts[index].fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            // The preview of a notification is shortened on purpose, as in the history.
            val text = node.config[SemanticsProperties.Text].joinToString()
            // Not hasVisualOverflow, which also holds for texts that are whole.
            val shortened = layouts.any { layout ->
                layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized)
            }
            if (shortened && text != LONG) cut += text
        }
        assertEquals(screen, emptyList<String>(), cut)
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        // What the theme and the window draw comes a moment later than the semantics.
        Thread.sleep(700)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = File(context.filesDir, "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun capture(name: String) {
        assertNothingCut(name)
        shot(name)
    }

    /** The screen, the dashboard and the lists with something in each. */
    private fun walkThrough(suffix: String) {
        seedBank()
        val broken = save(cardPurchase())
        damage(FinanceStore.databaseFile(app), "rules", broken.value)
        turnOn()
        arrive(PURCHASE)
        awaitCount(DecisionState.PROBLEM, 1)
        record(LONG)
        change { it.copy(paused = true) }
        awaitCount(DecisionState.WAITING, 1)

        node(hasText(TITLE))
        capture("dashboard-$suffix")
        openProcessing()
        capture("screen-top-$suffix")
        node(hasText("Process pending now"))
        capture("screen-status-$suffix")
        node(hasText("Recorded around a switch: 0"))
        capture("screen-lists-$suffix")
        tap("Problems: 1")
        await(hasText("A rule that may be for this app cannot be read.", substring = true))
        capture("problems-$suffix")
        systemBack()
        tap("Waiting: 1")
        await(hasText("Waits because processing is paused.", substring = true))
        capture("waiting-$suffix")
    }

    @Test
    fun light() = walkThrough("light")

    @Test
    fun dark() {
        useDarkTheme()
        walkThrough("dark")
    }

    @Test
    fun largeFont() {
        useLargeFont()
        walkThrough("large")
    }

    private companion object {
        const val LONG = "A long synthetic notification text that does not fit into two lines of the list, " +
            "so that the preview shortens it, as the history does for every notification of this length."
    }
}
