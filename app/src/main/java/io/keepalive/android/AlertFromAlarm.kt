package io.keepalive.android

import android.content.BroadcastReceiver
import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Sends the alert straight from the final alarm, for when Android doesn't let that alarm start
 * [AlertService]: from API 31 on an app that hasn't been used for a minute can't start a service
 * from an inexact alarm, and the final alarm is inexact when exact alarms aren't allowed.
 */
object AlertFromAlarm {

    // Android gives the receiver of an inexact alarm 60 seconds and then kills the app
    private const val TIME_LIMIT_SECONDS = 50L

    // the alert that is being sent, until it is done
    @Volatile
    internal var running: CountDownLatch? = null

    /** Starts sending the alert. [onNotSent] is called if that fails before anyone was contacted. */
    fun send(context: Context, alertAt: Long, onNotSent: () -> Unit) {
        DebugLogger.d("AlertFromAlarm", context.getString(R.string.debug_log_alert_without_service))

        val done = CountDownLatch(1)
        running = done

        // only for this one attempt, there is no service that could be restarted to resume it
        val steps = object : AlertStepOps {
            @Volatile
            private var completed = 0

            override fun isComplete(step: Int): Boolean = completed and step != 0

            @Synchronized
            override fun markComplete(step: Int) {
                completed = completed or step
            }
        }

        // the webhook can't be sent from the main thread
        thread {
            try {
                // a receiver's own context can't register or bind anything
                sendAlert(context.applicationContext, alertAt, steps, inBackground = true) { done.countDown() }
            } catch (e: Exception) {
                DebugLogger.d("AlertFromAlarm", context.getString(R.string.debug_log_alert_service_error, e.localizedMessage), e)

                if (!steps.isComplete(STEP_SMS_SENT)) {
                    onNotSent()
                }
                done.countDown()
            }
        }
    }

    /**
     * Call from [receiver] before it returns. Without a service, only a receiver that isn't
     * finished keeps the phone awake and the app running until the alert is sent.
     */
    fun keepAlive(receiver: BroadcastReceiver) {
        val alert = running ?: return
        running = null

        val broadcast = receiver.goAsync()
        thread {
            alert.await(TIME_LIMIT_SECONDS, TimeUnit.SECONDS)
            broadcast?.finish()
        }
    }
}
