package skobkin.bankrobber.diagnostics

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FileIssueLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, "issues.json")
    private var now = 1000L

    private fun TestScope.open() =
        FileIssueLog(file, backgroundScope, UnconfinedTestDispatcher(testScheduler), { now })

    @Test
    fun persistsAndCounts() = runTest {
        val log = open()
        log.report(IssueKind.EVENT_NOT_SAVED)
        now = 2000
        log.report(IssueKind.EVENT_NOT_SAVED, IllegalStateException("secret text", IOException("more secret")))
        val expected = Issue(
            IssueKind.EVENT_NOT_SAVED, 2, 2000,
            "java.lang.IllegalStateException < java.io.IOException",
        )
        assertEquals(listOf(expected), log.issues.value)
        assertEquals(listOf(expected), open().issues.value)
        assertTrue("secret" !in file.readText())
    }

    @Test
    fun dismissIsPersisted() = runTest {
        val log = open()
        log.report(IssueKind.CAPTURE_FAILED)
        log.dismiss(IssueKind.CAPTURE_FAILED)
        assertTrue(open().issues.value.isEmpty())
    }

    @Test
    fun mergesReportsMadeBeforeLoading() = runTest {
        open().run {
            report(IssueKind.EVENT_NOT_SAVED)
            report(IssueKind.CAPTURE_FAILED)
        }
        // Not dispatched yet, so the file has not been read.
        val log = FileIssueLog(file, backgroundScope, StandardTestDispatcher(testScheduler), { now })
        now = 5000
        log.report(IssueKind.EVENT_NOT_SAVED)
        log.dismiss(IssueKind.CAPTURE_FAILED)
        runCurrent()
        assertEquals(listOf(Issue(IssueKind.EVENT_NOT_SAVED, 2, 5000, null)), log.issues.value)
        assertEquals(log.issues.value, open().issues.value)
        assertNull(log.issues.value.single().detail)
    }

    @Test
    fun failedSaveIsRepeated() = runTest {
        // A directory in the place of the temporary file makes writing fail, like a full disk.
        val obstacle = File(file.path + ".tmp").apply { mkdir() }
        val log = open()
        log.report(IssueKind.EVENT_NOT_SAVED)
        assertTrue(open().issues.value.isEmpty())

        obstacle.delete()
        advanceTimeBy(61_000)
        assertEquals(log.issues.value, open().issues.value)
    }

    @Test
    fun corruptFileStartsEmpty() = runTest {
        file.writeText("nonsense")
        val log = open()
        assertTrue(log.issues.value.isEmpty())
        log.report(IssueKind.SETTINGS_NOT_SAVED)
        assertEquals(1, open().issues.value.size)
    }
}
