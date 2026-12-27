package io.keepalive.android.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.keepalive.android.AlertMessageSender
import io.keepalive.android.AlertSmsQueue

class AlertSmsRetryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val retries = AlertSmsQueue.takeRetries(context)

        if (retries.isNotEmpty()) {
            AlertMessageSender(context).send(retries)
        }
    }
}
