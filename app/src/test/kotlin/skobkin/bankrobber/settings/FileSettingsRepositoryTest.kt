package skobkin.bankrobber.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import skobkin.bankrobber.diagnostics.Issue
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.diagnostics.IssueLog
import java.io.File

class FileSettingsRepositoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class RecordingIssues : IssueLog {
        val reported = mutableListOf<IssueKind>()
        override val issues = MutableStateFlow(emptyList<Issue>())
        override fun report(kind: IssueKind, error: Throwable?) {
            synchronized(reported) { reported.add(kind) }
        }

        override fun dismiss(kind: IssueKind) = Unit
    }

    private val issues = RecordingIssues()
    private val file get() = File(folder.root, "settings.json")

    private fun test(block: suspend (() -> FileSettingsRepository) -> Unit) = runBlocking {
        block { FileSettingsRepository(file, issues, this, Dispatchers.IO) }
    }

    private suspend fun FileSettingsRepository.loaded() = settings.first { it != null }!!

    @Test
    fun startsEmptyAndPersists() = test { open ->
        val first = open()
        assertEquals(AppSettings(), first.loaded())
        assertTrue(first.update { it.copy(collectionEnabled = true, selectedPackages = setOf("a.b")) })
        assertEquals(AppSettings(true, setOf("a.b")), open().loaded())
        assertTrue(issues.reported.isEmpty())
    }

    @Test
    fun updateRightAfterConstructionKeepsWhatWasSaved() = test { open ->
        open().update { it.copy(selectedPackages = setOf("old")) }
        val second = open()
        second.update { it.copy(selectedPackages = it.selectedPackages + "new") }
        assertEquals(setOf("old", "new"), second.settings.value?.selectedPackages)
    }

    @Test
    fun concurrentUpdatesAreAllApplied() = test { open ->
        val repository = open()
        kotlinx.coroutines.coroutineScope {
            (1..30).map { n ->
                async(Dispatchers.Default) { repository.update { it.copy(selectedPackages = it.selectedPackages + "p$n") } }
            }.awaitAll()
        }
        assertEquals(30, open().loaded().selectedPackages.size)
    }

    @Test
    fun corruptFileIsKeptAsideAndReported() = test { open ->
        file.writeText("{\"collectionEnabled\":tr")
        val repository = open()
        assertEquals(AppSettings(), repository.loaded())
        assertEquals(listOf(IssueKind.SETTINGS_UNREADABLE), issues.reported)
        repository.update { it.copy(collectionEnabled = true) }
        assertEquals("{\"collectionEnabled\":tr", File(file.path + ".corrupt").readText())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun passingReadErrorDoesNotResetTheSettings() = runTest {
        // A directory in the place of the file makes reading fail.
        file.mkdir()
        val repository = FileSettingsRepository(file, issues, backgroundScope, StandardTestDispatcher(testScheduler))
        runCurrent()
        file.delete()
        file.writeText("{\"collectionEnabled\":true,\"selectedPackages\":[\"a.b\"]}")
        assertEquals(AppSettings(true, setOf("a.b")), repository.loaded())
        assertTrue(issues.reported.isEmpty())
    }

    @Test
    fun failedSaveKeepsPreviousSettings() = test { open ->
        val repository = open()
        repository.loaded()
        // A directory where the temporary file should go makes the write fail.
        assertTrue(File(file.path + ".tmp").mkdir())
        assertFalse(repository.update { it.copy(collectionEnabled = true) })
        assertEquals(AppSettings(), repository.settings.value)
        assertEquals(listOf(IssueKind.SETTINGS_NOT_SAVED), issues.reported)
    }
}
