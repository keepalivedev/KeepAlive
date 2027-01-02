package io.keepalive.android.receivers

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import io.keepalive.android.AlertNotificationHelper
import io.keepalive.android.AlertSmsQueue
import io.keepalive.android.AppController
import io.keepalive.android.DebugLogger
import io.keepalive.android.R
import io.keepalive.android.cancelSmsFailure
import io.keepalive.android.notifySmsFailure

/**
 * Receives how sending went for each SMS, or part of a multipart SMS, that
 * [io.keepalive.android.AlertMessageSender] sent. The ones that belong to an alert are
 * recorded in [AlertSmsQueue]. A test alert only has the first of the extras.
 */
class SMSSentReceiver : BroadcastReceiver() {

    companion object {
        const val EXTRA_ALERT_AT = "alert_at"
        const val EXTRA_INDEX = "index"
        const val EXTRA_ATTEMPT = "attempt"
        const val EXTRA_PARTS = "parts"
    }

    override fun onReceive(context: Context, intent: Intent) {

        val isAlert = intent.hasExtra(EXTRA_INDEX)
        val alertAt = intent.getLongExtra(EXTRA_ALERT_AT, 0L)

        // a multipart text has only been sent when all of its parts are
        val isSent = if (isAlert) {
            AlertSmsQueue.onResult(
                context,
                alertAt,
                intent.getIntExtra(EXTRA_INDEX, 0),
                intent.getIntExtra(EXTRA_ATTEMPT, 0),
                intent.getIntExtra(EXTRA_PARTS, 1),
                resultCode
            )
        } else {
            resultCode == Activity.RESULT_OK
        }

        val result = when (resultCode) {
            Activity.RESULT_OK -> "SMS Sent"
            SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "Generic failure"
            SmsManager.RESULT_ERROR_NO_SERVICE -> "No service"
            SmsManager.RESULT_ERROR_NULL_PDU -> "Null PDU"
            SmsManager.RESULT_ERROR_RADIO_OFF -> "Radio off"
            else -> "Unknown error"
        }

        // if it was sent successfully
        if (resultCode == Activity.RESULT_OK) {
            DebugLogger.d("SMSSentReceiver", context.getString(R.string.debug_log_sms_sent))

            if (isSent != true) return

            // an earlier failure doesn't matter anymore once everyone got their text
            if (isAlert && !AlertSmsQueue.hasUnsent(context)) {
                cancelSmsFailure(context, alertAt)
            }

            AlertNotificationHelper(context).sendNotification(
                context.getString(R.string.alert_notification_title),
                context.getString(R.string.sms_alert_notification_text),
                AppController.SMS_ALERT_SENT_NOTIFICATION_ID
            )

        } else {
            DebugLogger.d("SMSSentReceiver", context.getString(R.string.debug_log_sms_send_error, result))

            if (isSent == null) return

            // if it failed then let the user know why
            notifySmsFailure(
                context, alertAt,
                context.getString(R.string.sms_alert_failure_notification_title),
                String.format(
                    context.getString(R.string.sms_alert_failure_notification_text_with_error),
                    result
                ),
                // use a different notification ID in case there are multiple alert contacts
                //  but only one of them fails
                AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID
            )
        }
    }
}