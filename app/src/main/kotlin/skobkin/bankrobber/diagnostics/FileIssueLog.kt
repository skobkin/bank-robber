package skobkin.bankrobber.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.storage.writeAtomically
import java.io.File

class FileIssueLog(
    private val file: File,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) : IssueLog {
    private val lock = Any()
    private val mutableIssues = MutableStateFlow<List<Issue>>(emptyList())
    override val issues: StateFlow<List<Issue>> = mutableIssues.asStateFlow()

    /** Kinds dismissed while the file was still being read; null once it was. */
    private var dismissedEarly: MutableSet<IssueKind>? = mutableSetOf()
    private val changes = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(io) {
            merge(read())
            for (change in changes) {
                try {
                    writeAtomically(file, LosslessJson.encode(serializer, mutableIssues.value))
                } catch (e: Exception) {
                    // Best effort: the issue stays visible in memory and the next change writes again.
                }
            }
        }
    }

    override fun report(kind: IssueKind, error: Throwable?) {
        val detail = error?.let { first ->
            generateSequence(first) { it.cause }.take(MAX_CAUSES).joinToString(" < ") { it.javaClass.name }
        }
        synchronized(lock) {
            val count = mutableIssues.value.find { it.kind == kind }?.count ?: 0
            replace(Issue(kind, count + 1, clock(), detail))
        }
        changes.trySend(Unit)
    }

    override fun dismiss(kind: IssueKind) {
        synchronized(lock) {
            dismissedEarly?.add(kind)
            mutableIssues.value = mutableIssues.value.filterNot { it.kind == kind }
        }
        changes.trySend(Unit)
    }

    private fun replace(issue: Issue) {
        mutableIssues.value = mutableIssues.value.filterNot { it.kind == issue.kind } + issue
    }

    private fun merge(saved: List<Issue>) = synchronized(lock) {
        for (old in saved) {
            if (old.kind in dismissedEarly.orEmpty()) continue
            val new = mutableIssues.value.find { it.kind == old.kind }
            replace(if (new == null) old else new.copy(count = new.count + old.count))
        }
        dismissedEarly = null
    }

    private fun read(): List<Issue> = runCatching {
        LosslessJson.decode(serializer, file.readText())
    }.getOrDefault(emptyList())

    private companion object {
        const val MAX_CAUSES = 8
        val serializer = ListSerializer(Issue.serializer())
    }
}
