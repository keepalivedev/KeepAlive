package io.keepalive.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val JOB_ID = 1_000_000_000

/**
 * [AlertNetworkJob.run] has to send exactly once: in the job, where the network works during Doze,
 * or on the calling thread if Android doesn't run the job.
 */
@RunWith(RobolectricTestRunner::class)
class AlertNetworkJobTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()
    private val scheduler = appCtx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler

    // the thread of every time the alert was sent
    private val sentOn = CopyOnWriteArrayList<Thread>()

    @After fun tearDown() {
        AlertNetworkJob.startTimeoutMs = 10_000
    }

    private fun run() = AlertNetworkJob.run(appCtx) { sentOn.add(Thread.currentThread()) }

    private fun startJob(): Boolean =
        Robolectric.buildService(AlertNetworkJob::class.java).create().get()
            .onStartJob(mockk<JobParameters>(relaxed = true))

    private fun waitForJob(): JobInfo {
        repeat(500) {
            scheduler.allPendingJobs.firstOrNull()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("No job was scheduled")
    }

    @Test @Config(sdk = [33, 35])
    fun `sends in an expedited job that needs a network`() {
        val alert = thread { run() }

        val job = waitForJob()
        assertTrue(job.isExpedited)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job.networkType)
        assertTrue("nothing may be sent before the job starts", sentOn.isEmpty())

        assertTrue(startJob())
        alert.join(5_000)

        assertFalse("the alert must go on once the job is done", alert.isAlive)
        assertEquals(1, sentOn.size)
        assertNotSame(alert, sentOn[0])
    }

    @Test fun `waits for a job that takes longer to send than it may take to start`() {
        AlertNetworkJob.startTimeoutMs = 100
        val finish = CountDownLatch(1)
        val alert = thread { AlertNetworkJob.run(appCtx) { finish.await() } }
        waitForJob()
        startJob()

        alert.join(500)
        assertTrue("the alert may not be over before this is sent", alert.isAlive)

        finish.countDown()
        alert.join(5_000)
        assertFalse(alert.isAlive)
    }

    @Test fun `sends without the job when it doesn't start, and not again when it starts late`() {
        AlertNetworkJob.startTimeoutMs = 100
        run()

        assertEquals(listOf(Thread.currentThread()), sentOn)

        startJob()
        Thread.sleep(200)
        assertEquals(1, sentOn.size)
    }

    @Test fun `a job that starts late isn't over until the alert is sent`() {
        shadowOf(scheduler).failOnJob(JOB_ID)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        thread { AlertNetworkJob.run(appCtx) { started.countDown(); finish.await() } }
        assertTrue(started.await(5, TimeUnit.SECONDS))

        val job = Robolectric.buildService(AlertNetworkJob::class.java).create().get()
        job.onStartJob(mockk<JobParameters>(relaxed = true))
        Thread.sleep(200)
        assertFalse("the network is still needed", shadowOf(job).isJobFinished)

        finish.countDown()
        repeat(500) { if (!shadowOf(job).isJobFinished) Thread.sleep(10) }
        assertTrue(shadowOf(job).isJobFinished)
    }

    @Test fun `sends without the job when Android refuses it`() {
        shadowOf(scheduler).failOnJob(JOB_ID)

        run()

        assertEquals(1, sentOn.size)
        assertSame(Thread.currentThread(), sentOn[0])
    }

    @Test @Config(sdk = [23, 28])
    fun `sends without a job where expedited jobs don't exist`() {
        run()

        assertEquals(1, sentOn.size)
        assertSame(Thread.currentThread(), sentOn[0])
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }
}
