package skobkin.bankrobber.processing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** The platform's side of the one job. Both calls may throw. */
interface JobPlatform {
    /** Whether the job is scheduled, also while it runs or is being started. */
    fun pending(): Boolean

    /** False if the platform refused it. Stops a running job of the app. */
    fun schedule(): Boolean
}

/** What the job does. */
interface JobWork {
    fun jobStarted()

    /** Whether work is left, or that is unknown. */
    fun jobStopped(): Boolean
}

/** After this many runs of the job without progress it asks for no more. */
private const val FRUITLESS_RUNS = 8

/**
 * Every decision about the one job that starts the process again if it died with work left. [runs] holds
 * how many runs in a row got nowhere; it is a file of its own, as the database may be what fails.
 */
class JobGate(private val platform: JobPlatform, private val runs: File) {
    /** Set once, before the first call. */
    lateinit var work: JobWork

    private val unavailable = MutableStateFlow(false)

    /** The last attempt to schedule the job failed, so only the running process goes on with the work. */
    val retryUnavailable: StateFlow<Boolean> = unavailable.asStateFlow()

    /** How the running job is finished; null if none runs. */
    private var running: ((Boolean) -> Unit)? = null

    /** The start of the process is not 10 seconds back, so that a job may be about to start. */
    private var held = true
    private var deferred = false

    /** Work began while the job was running. */
    private var noted = false

    /** The job was finished, though the platform may list it for a while yet. */
    private var stale = false

    /**
     * Work begins: sees to it that the job is there. [recovery] is the look for left work at the start of
     * the process, which does not schedule while a job may be starting.
     */
    @Synchronized
    fun ensure(recovery: Boolean = false) {
        when {
            // The running job sees to what recovery finds.
            running != null -> if (!recovery) noted = true
            recovery && held -> deferred = true
            else -> schedule()
        }
    }

    /** The first 10 seconds of the process are over. */
    @Synchronized
    fun release() {
        held = false
        if (deferred && running == null) schedule()
        deferred = false
    }

    fun onStartJob(finish: (reschedule: Boolean) -> Unit): Boolean {
        synchronized(this) {
            running = finish
            held = false
            deferred = false
            noted = false
        }
        // Outside the lock: the work calls back into this class from its own thread.
        work.jobStarted()
        return true
    }

    /** The platform stops the job; it is not finished after this. Returns whether it should run again. */
    fun onStopJob(): Boolean {
        synchronized(this) { running = null }
        val again = work.jobStopped()
        synchronized(this) { stale = !again }
        return again
    }

    /** The job that runs now, to be told apart from a later one in [finished]. */
    @Synchronized
    fun job(): Any? = running

    /**
     * The work came to rest, whether a job is running or not. Only the job that it knew of is finished: one
     * that started since has a run of its own coming.
     */
    @Synchronized
    fun finished(failed: Boolean, progressed: Boolean, known: Any? = running) {
        val finish = running?.takeIf { it === known }
        if (progressed || (!failed && finish != null)) count = 0
        if (finish == null) return
        running = null
        if (failed && !progressed) count += 1
        val again = failed && count < FRUITLESS_RUNS
        stale = !again
        try {
            finish(again)
        } catch (_: Exception) {
        }
        if (!failed && noted) schedule()
        noted = false
    }

    /** The owner opened the app or asked for the work. */
    @Synchronized
    fun reset() {
        count = 0
    }

    private fun schedule() {
        unavailable.value = try {
            val there = !stale && platform.pending()
            val scheduled = there || platform.schedule()
            if (scheduled) stale = false
            !scheduled
        } catch (_: Exception) {
            true
        }
    }

    private var count: Int
        get() = try {
            runs.readText().trim().toInt()
        } catch (_: Exception) {
            0
        }
        set(value) {
            try {
                if (value != count) runs.writeText(value.toString())
            } catch (_: Exception) {
            }
        }
}
