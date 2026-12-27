package io.keepalive.android

import android.content.Context
import androidx.core.content.edit

/**
 * Sends the alert: every step in [steps] that isn't complete yet. This may return before everything
 * is done because the location is async, [onDone] is called when it is.
 *
 * [inBackground] is true if there is no foreground service, see [AlertFromAlarm].
 */
internal fun sendAlert(
    context: Context,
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
        override fun sendSmsAlert() = alertSender.sendAlertMessage()
        override fun makeCall() = makeAlertCall(context, inBackground)
        override fun writeLastAlertAt(timestamp: Long) {
            prefs.edit(commit = true) { putLong(PrefKeys.LAST_ALERT_AT, timestamp) }
        }
        override fun requestLocationAsync(onResult: (LocationResult) -> Unit) {
            val helper = LocationHelper(context) { _, locationResult -> onResult(locationResult) }
            helper.getLocationAndExecute()
        }
        override fun sendLocationSms(locationText: String) =
            alertSender.sendLocationAlertMessage(locationText)
        override fun sendWebhook(locationResult: LocationResult?) {
            if (inBackground) {
                AlertNetworkJob.run(context) { sendWebhookRequest(context, locationResult) }
            } else {
                sendWebhookRequest(context, locationResult)
            }
        }
        override fun stopService() = onDone()
        override fun now(): Long = System.currentTimeMillis()
    }

    runAlertSteps(steps, dispatcher)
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
