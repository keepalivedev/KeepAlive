package io.keepalive.android

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// has to leave enough of the time limit in AlertFromAlarm to send the location
@VisibleForTesting
internal var backgroundLocationLimitMs = 35_000L

/**
 * Sends the alert: every step in [steps] that isn't complete yet. This may return before everything
 * is done because the location is async, [onDone] is called when it is.
 *
 * [alertAt] is when the alert was triggered, [AlertSmsQueue] needs it to retry the texts that fail.
 * [inBackground] is true if there is no foreground service, see [AlertFromAlarm].
 */
internal fun sendAlert(
    context: Context,
    alertAt: Long,
    steps: AlertStepOps,
    inBackground: Boolean = false,
    onDone: () -> Unit
) {
    DebugLogger.d("sendAlert", context.getString(R.string.debug_log_sending_alert))

    val prefs = getAppSharedPreferences(context)
    val alertSender = AlertMessageSender(context)

    val dispatcher = object : AlertDispatcher {
        override val isUserUnlocked: Boolean get() = isUserUnlocked(context)
        override val locationNeeded: Boolean
            get() = prefs.getBoolean(PrefKeys.LOCATION_ENABLED, false) ||
                    prefs.getBoolean(PrefKeys.WEBHOOK_LOCATION_ENABLED, false)
        override val webhookEnabled: Boolean
            get() = prefs.getBoolean(PrefKeys.WEBHOOK_ENABLED, false)
        override val runningInBackground: Boolean = inBackground

        override fun cancelAreYouThereNotification() {
            AlertNotificationHelper(context).cancelNotification(
                AppController.ARE_YOU_THERE_NOTIFICATION_ID
            )

            // the prompt is over, also for a phone call it was paused for
            AreYouThereCallPause.stop(context)
            AreYouThereAlarm.stop(context)
        }
        override fun dismissAreYouThereOverlay() {
            AreYouThereOverlay.dismiss(context)

            // also close the full-screen prompt activity if it is showing —
            //  the alert is firing so the prompt is no longer actionable
            AreYouThereActivity.finishActive()
        }
        override fun sendSmsAlert() = alertSender.sendAlertMessage(alertAt = alertAt)
        override fun makeCall() = makeAlertCall(context, inBackground)
        override fun writeLastAlertAt(timestamp: Long) {
            prefs.edit(commit = true) { putLong(PrefKeys.LAST_ALERT_AT, timestamp) }
        }
        override fun requestLocationAsync(onResult: (LocationResult) -> Unit) {
            if (inBackground) {
                locateInBackground(context, onResult)
            } else {
                val helper = LocationHelper(context) { _, locationResult -> onResult(locationResult) }
                helper.getLocationAndExecute()
            }
        }
        override fun sendLocationSms(locationText: String) =
            alertSender.sendLocationAlertMessage(locationText, alertAt)
        override fun sendWebhook(locationResult: LocationResult?) {
            if (inBackground) {
                // a webhook that includes the location needs one to keep its format
                val location = locationResult ?: unknownLocation(context)
                AlertNetworkJob.run(context) { sendWebhookRequest(context, location) }
            } else {
                sendWebhookRequest(context, locationResult)
            }
        }
        override fun stopService() = onDone()
        override fun now(): Long = System.currentTimeMillis()
    }

    runAlertSteps(steps, dispatcher)
}

// the same values LocationHelper gives when it can't find the location
private fun unknownLocation(context: Context) =
    LocationResult(0.0, 0.0, 0.0f, "", context.getString(R.string.location_invalid_message))

// the timeouts in LocationHelper add up to a minute, which is too long here. when the time is up
//  this takes what was found so far, which has the coordinates if only the address is missing
private fun locateInBackground(context: Context, onResult: (LocationResult) -> Unit) {
    val done = CountDownLatch(1)
    val helper = LocationHelper(context) { _, _ -> done.countDown() }

    // on its own thread because looking up the address can block
    thread { helper.getLocationAndExecute() }

    thread {
        done.await(backgroundLocationLimitMs, TimeUnit.MILLISECONDS)

        // empty until there is a location
        val found = helper.locationResult.formattedLocationString.isNotEmpty()
        onResult(if (found) helper.locationResult else unknownLocation(context))
    }
}

private fun sendWebhookRequest(context: Context, locationResult: LocationResult?) {
    try {
        val webhookConfigManager = WebhookConfigManager(context, null)
        val webhookConfig = webhookConfigManager.getWebhookConfig()

        val webhookSender = WebhookSender(context, webhookConfig)
        webhookSender.sendRequest(locationResult, callback = webhookCallback(context))

    } catch (e: Exception) {
        DebugLogger.d("sendAlert", context.getString(R.string.debug_log_sending_webhook_failed, e.localizedMessage), e)
    }
}

private fun webhookCallback(context: Context) : WebhookCallback {
    val alertNotificationHelper = AlertNotificationHelper(context)

    return object : WebhookCallback {
        override fun onSuccess(responseCode: Int) {

            alertNotificationHelper.sendNotification(
                context.getString(R.string.webhook_request_success_notification_title),
                String.format(
                    context.getString(R.string.webhook_request_success_notification_text),
                    responseCode
                ),
                AppController.WEBHOOK_ALERT_SENT_NOTIFICATION_ID,
                true
            )
        }

        override fun onFailure(responseCode: Int) {

            alertNotificationHelper.sendNotification(
                context.getString(R.string.webhook_request_failure_notification_title),
                String.format(
                    context.getString(R.string.webhook_request_failure_code_notification_text),
                    responseCode
                ),
                AppController.WEBHOOK_ALERT_SENT_NOTIFICATION_ID,
                true
            )
        }

        override fun onError(errorMessage: String) {

            alertNotificationHelper.sendNotification(
                context.getString(R.string.webhook_request_failure_notification_title),
                String.format(
                    context.getString(R.string.webhook_request_failure_error_notification_text),
                    errorMessage
                ),
                AppController.WEBHOOK_ALERT_SENT_NOTIFICATION_ID,
                true
            )
        }
    }
}
