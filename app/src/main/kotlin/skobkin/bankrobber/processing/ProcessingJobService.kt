package skobkin.bankrobber.processing

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import skobkin.bankrobber.BankRobberApp

private const val JOB_ID = 1
private const val LATENCY_MILLIS = 60_000L
private const val BACKOFF_MILLIS = 30_000L

/** The safety net of background processing: it starts the process again if it died with work left. */
class ProcessingJobService : JobService() {
    private val gate get() = (application as BankRobberApp).jobGate

    override fun onStartJob(params: JobParameters): Boolean =
        gate.onStartJob { again -> jobFinished(params, again) }

    override fun onStopJob(params: JobParameters): Boolean = gate.onStopJob()

    companion object {
        fun platform(context: Context): JobPlatform = object : JobPlatform {
            private val scheduler get() = context.getSystemService(JobScheduler::class.java)

            override fun pending() = scheduler.allPendingJobs.any { it.id == JOB_ID }

            // No extras, constraints or persistence: a job says only that there may be work.
            override fun schedule(): Boolean {
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, ProcessingJobService::class.java))
                    .setMinimumLatency(LATENCY_MILLIS)
                    .setBackoffCriteria(BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build()
                return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
            }
        }
    }
}
