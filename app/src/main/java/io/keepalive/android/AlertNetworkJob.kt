package io.keepalive.android

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Gives an alert that is sent without [AlertService] a network. While the phone is in Doze, Android
 * blocks the network for the alarm that sends the alert, but not for an expedited job.
 */
@SuppressLint("SpecifyJobSchedulerIdRange") // see JOB_ID
class AlertNetworkJob : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        // null if the process was restarted, so the alert that needed this is over
        val task = pending ?: return false

        thread {
            // also if the alert is sending on its own thread by now, that still needs the network
            runOrWait(task)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val TAG = "AlertNetworkJob"

        // WorkManager counts up from 0 for its jobs, so it never gets here
        private const val JOB_ID = 1_000_000_000

        // an expedited job starts right away unless there is no network at all
        @VisibleForTesting
        internal var startTimeoutMs = 10_000L

        @Volatile
        private var pending: FutureTask<Unit>? = null

        /** Runs [send] in the job, or on this thread if the job doesn't start. Returns when it's done. */
        fun run(context: Context, send: () -> Unit) {
            val task = FutureTask(send)
            pending = task

            if (schedule(context)) {
                try {
                    task.get(startTimeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    Log.d(TAG, "Not done yet")
                } catch (_: ExecutionException) {
                    // logged below
                }
            }

            runOrWait(task)
        }

        // a task only runs once, so this waits if the other thread has started it
        private fun runOrWait(task: FutureTask<Unit>) {
            task.run()
            try {
                task.get()
            } catch (e: ExecutionException) {
                Log.e(TAG, "Sending failed", e)
            }
        }

        private fun schedule(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return false
            }

            return try {
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, AlertNetworkJob::class.java))
                    .setExpedited(true)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .build()

                (context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler)
                    .schedule(job) == JobScheduler.RESULT_SUCCESS
            } catch (e: Exception) {
                Log.e(TAG, "Unable to schedule the job", e)
                false
            }
        }
    }
}
