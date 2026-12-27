package io.keepalive.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.keepalive.android.receivers.AlertSmsRetryReceiver

/** An alert text that is on its way to Android. [index] and [attempt] tell its result apart from others. */
data class AlertSmsAttempt(
    val alertAt: Long,
    val index: Int,
    val attempt: Int,
    val phoneNumber: String,
    val message: String
)

/**
 * The texts of the last alert and whether they were sent, so that the ones that failed can
 * be sent again (issue #211).
 *
 * Android doesn't hold on to a text that it can't send: with the radio off or without
 * service it reports the failure right away and forgets about it. So each text is saved
 * here before it is handed over, and an alarm keeps sending the ones that failed until they
 * go through, someone is there, or a day has passed. The alarm sends them from its receiver:
 * [AlertService] is long gone by then, and couldn't be started from the background.
 *
 * All of it is in device-protected storage. The process doesn't have to survive between the
 * attempts, and neither do retries have to wait for the first unlock after a restart.
 *
 * This only keeps the books, [AlertMessageSender] does the sending.
 */
object AlertSmsQueue {

    private const val TAG = "AlertSmsQueue"

    // how long to wait before each retry. the last one repeats. every failed attempt also
    //  leaves a failed text in the phone's messages app, so don't try too often
    private val RETRY_GAPS_MINUTES = longArrayOf(1, 5, 15, 30, 60)

    // when an alert is too old to still be sent
    private const val MAX_AGE_MS = 24 * 60 * 60_000L

    // how often a text is sent again when it may have arrived in spite of the error
    private const val MAX_UNCLEAR_FAILURES = 3

    // when to stop waiting for a result, a restart while sending loses it
    private const val RESULT_TIMEOUT_MS = 30 * 60_000L

    // how long after the alert the apps in front can still change because of the alert
    private const val ALERT_SCREENS_WINDOW_MS = 60_000L

    // errors that mean that the text never left the phone, so sending it again can't send
    //  it twice. any other error could have come after the network took the text.
    // an older Android just never reports the newer ones
    @SuppressLint("InlinedApi")
    private val NOT_SENT_ERRORS = setOf(
        SmsManager.RESULT_ERROR_RADIO_OFF,
        SmsManager.RESULT_ERROR_NO_SERVICE,
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED,
        SmsManager.RESULT_RADIO_NOT_AVAILABLE,
        SmsManager.RESULT_SMS_BLOCKED_DURING_EMERGENCY,
        SmsManager.RESULT_RIL_RADIO_NOT_AVAILABLE,
        SmsManager.RESULT_RIL_NETWORK_NOT_READY,
        SmsManager.RESULT_RIL_SIM_ABSENT,
        SmsManager.RESULT_RIL_SIMULTANEOUS_SMS_AND_CALL_NOT_ALLOWED,
        SmsManager.RESULT_RIL_BLOCKED_DUE_TO_CALL,
        SmsManager.RESULT_RIL_NO_NETWORK_FOUND
    )

    // the names are what is saved, so they have to survive the renaming in release builds
    private class QueuedSms(
        @SerializedName("phoneNumber") val phoneNumber: String,
        @SerializedName("isLocation") val isLocation: Boolean,
        @SerializedName("message") var message: String,
        @SerializedName("isSent") var isSent: Boolean = false,
        @SerializedName("attempt") var attempt: Int = 0,

        // when it was handed to Android, or 0 when no result is expected
        @SerializedName("waitingSince") var waitingSince: Long = 0L,

        // the results of this attempt, there is one for each part of the text
        @SerializedName("partsReported") var partsReported: Int = 0,
        @SerializedName("hasFailed") var hasFailed: Boolean = false,
        @SerializedName("isUnclear") var isUnclear: Boolean = false,

        // attempts that failed but may have arrived
        @SerializedName("unclearFailures") var unclearFailures: Int = 0
    ) {
        val isPending get() = !isSent && unclearFailures <= MAX_UNCLEAR_FAILURES

        fun finishAttempt() {
            waitingSince = 0L
            if (!hasFailed) {
                isSent = true
                message = ""
            } else if (isUnclear) {
                unclearFailures++
            }
        }
    }

    private class Queue(
        // when the alert was triggered, which also identifies it
        @SerializedName("alertAt") val alertAt: Long,
        @SerializedName("retries") var retries: Int = 0,
        @SerializedName("nextRetryAt") var nextRetryAt: Long = 0L,

        // someone is there. this is kept because the location can still come in after that
        @SerializedName("isStopped") var isStopped: Boolean = false,
        @SerializedName("messages") val messages: MutableList<QueuedSms> = mutableListOf()
    ) {
        val hasPending get() = !isStopped && messages.any { it.isPending }

        // the entries have to stay so that a redelivered alert doesn't send them again, but
        //  where someone was doesn't
        fun forgetMessages() = messages.forEach { it.message = "" }
    }

    // for the tests, which replace it to let a day pass
    internal fun now(): Long = System.currentTimeMillis()

    /**
     * Save the texts of an alert, as pairs of a phone number and a message. Returns the ones
     * to send now: not those that an earlier delivery of the same alert already sent.
     */
    fun add(
        context: Context, alertAt: Long, texts: List<Pair<String, String>>, isLocation: Boolean = false
    ): List<AlertSmsAttempt> {
        synchronized(AlarmRecovery.stateLock) {
            val saved = load(context)

            // the location can take so long that a newer alert took over
            if (isLocation && saved != null && saved.alertAt > alertAt) return emptyList()

            // whatever is left of an older alert is replaced, the new one texts everyone
            val queue = saved?.takeIf { it.alertAt == alertAt } ?: Queue(alertAt)

            queue.messages += texts
                .filter { (phoneNumber, _) ->
                    queue.messages.none { it.phoneNumber == phoneNumber && it.isLocation == isLocation }
                }
                .map { (phoneNumber, message) -> QueuedSms(phoneNumber, isLocation, message) }

            val unsent = queue.messages.filter { it.attempt == 0 }
            if (unsent.isEmpty()) {
                if (queue !== saved) clear(context)
                return emptyList()
            }
            return handOver(context, queue, unsent)
        }
    }

    /** The texts to send again now, if any. For the retry alarm. */
    fun takeRetries(context: Context): List<AlertSmsAttempt> {
        synchronized(AlarmRecovery.stateLock) {
            val queue = load(context)?.takeIf { !it.isStopped } ?: return emptyList()
            val now = now()

            if (!getAppSharedPreferences(context).getBoolean(PrefKeys.ENABLED, false) ||
                isSomeoneThere(context, queue.alertAt)
            ) {
                stop(context)
                return emptyList()
            }

            if (now - queue.alertAt >= MAX_AGE_MS) {
                DebugLogger.d(TAG, context.getString(R.string.debug_log_sms_retry_gave_up))
                clear(context)
                return emptyList()
            }

            // saved before it is sent, so there is no telling whether it was
            queue.messages
                .filter { it.waitingSince > 0L && now - it.waitingSince !in 0 until RESULT_TIMEOUT_MS }
                .forEach {
                    it.hasFailed = true
                    it.isUnclear = true
                    it.finishAttempt()
                }

            if (!stopIfDone(context, queue)) {
                queue.retries++
                val due = queue.messages.filter { it.isPending && it.waitingSince == 0L }
                if (due.isNotEmpty()) {
                    DebugLogger.d(TAG, context.getString(
                        R.string.debug_log_sms_retrying, queue.retries, due.size))
                }
                return handOver(context, queue, due)
            }

            save(context, queue)
            return emptyList()
        }
    }

    /**
     * Record how sending one part of a text went. Returns whether the whole text has been
     * sent now, or null if the result came too late to mean anything.
     */
    fun onResult(
        context: Context, alertAt: Long, index: Int, attempt: Int, parts: Int, resultCode: Int
    ): Boolean? {
        synchronized(AlarmRecovery.stateLock) {
            val queue = load(context)
            val sms = queue?.messages?.getOrNull(index)

            // a newer attempt or alert took over, or this one is too old
            if (queue == null || sms == null || queue.alertAt != alertAt ||
                sms.attempt != attempt || sms.waitingSince == 0L
            ) {
                return null
            }

            if (resultCode != Activity.RESULT_OK) {
                sms.hasFailed = true
                if (resultCode !in NOT_SENT_ERRORS) sms.isUnclear = true
            }
            sms.partsReported++
            if (sms.partsReported >= parts) sms.finishAttempt()

            stopIfDone(context, queue)
            save(context, queue)
            return sms.isSent
        }
    }

    /** Whether a text of the last alert has not been sent, at least not yet. */
    fun hasUnsent(context: Context): Boolean =
        synchronized(AlarmRecovery.stateLock) {
            load(context)?.messages?.any { !it.isSent } == true
        }

    /** Stop the retries: someone is there, or monitoring was turned off. */
    fun stop(context: Context) {
        synchronized(AlarmRecovery.stateLock) {
            val queue = load(context)?.takeIf { !it.isStopped } ?: return
            if (queue.hasPending) {
                DebugLogger.d(TAG, context.getString(R.string.debug_log_sms_retry_stopped))
            }
            queue.isStopped = true
            queue.forgetMessages()
            save(context, queue)
            cancelAlarm(context)
        }
    }

    /** Set the retry alarm again, for when Android may have dropped it. */
    fun restoreAlarm(context: Context) {
        synchronized(AlarmRecovery.stateLock) {
            val queue = load(context) ?: return
            if (!queue.hasPending) return

            // for the same time if that is still to come: then this changes nothing in case
            //  the alarm is still there
            val now = now()
            queue.nextRetryAt = queue.nextRetryAt.coerceIn(
                now + RETRY_GAPS_MINUTES.first() * 60_000L, now + RETRY_GAPS_MINUTES.last() * 60_000L)
            save(context, queue)
            setAlarmFor(context, queue)
        }
    }

    // the alarm for the next retry is set before anything is sent, so that it is there
    //  whatever happens to the process or the results. it is cancelled if it isn't needed
    private fun handOver(context: Context, queue: Queue, due: List<QueuedSms>): List<AlertSmsAttempt> {
        val now = now()
        due.forEach {
            it.attempt++
            it.waitingSince = now
            it.partsReported = 0
            it.hasFailed = false
            it.isUnclear = false
        }

        val gap = RETRY_GAPS_MINUTES[queue.retries.coerceAtMost(RETRY_GAPS_MINUTES.lastIndex)]
        queue.nextRetryAt = now + gap * 60_000L
        val attempts = due.map {
            AlertSmsAttempt(queue.alertAt, queue.messages.indexOf(it), it.attempt, it.phoneNumber, it.message)
        }

        // this is the only time these are sent
        if (queue.isStopped) queue.forgetMessages()

        save(context, queue)
        if (!queue.isStopped) setAlarmFor(context, queue)

        return attempts
    }

    // returns whether there is nothing left to retry
    private fun stopIfDone(context: Context, queue: Queue): Boolean {
        if (queue.hasPending) return false

        if (!queue.isStopped && queue.messages.any { !it.isSent }) {
            DebugLogger.d(TAG, context.getString(R.string.debug_log_sms_retry_gave_up))
        }
        queue.forgetMessages()
        cancelAlarm(context)
        return true
    }

    // the same signs of life that monitoring goes by, since the alert. but only an unlock,
    //  not a phone that locks by itself, which it can do after the alert's own call
    private fun isSomeoneThere(context: Context, alertAt: Long): Boolean {

        // usage events can't be read before the first unlock, and nobody has been in the phone
        //  since it started. answering a prompt stops the retries by itself
        if (!isUserUnlocked(context)) return false

        if (isOtherUserActive(context)) return true

        val monitoredApps: MutableList<MonitoredAppDetails> =
            loadJSONSharedPreference(getAppSharedPreferences(context), PrefKeys.APPS_TO_MONITOR)
        if (monitoredApps.isEmpty()) return wasUnlockedSince(context, alertAt)

        return wasAppUsedSince(context, alertAt, monitoredApps.map { it.packageName })
    }

    // on a phone without a lock screen apps also come to the front because of the alert, with
    //  nobody there: the one that was open does when the prompt closes, then the call, and
    //  when that ends the one that was open again
    private fun wasAppUsedSince(context: Context, alertAt: Long, apps: List<String>): Boolean {
        return try {
            val usageStatsManager =
                context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val events = usageStatsManager.queryEvents(alertAt, System.currentTimeMillis())
                ?: return false

            // the call isn't always in the phone app, Samsung has a separate app for it. so this is
            //  any app that covers the monitored ones right after the alert, but not the home
            //  screen, which means that the call has ended
            val hasCall = !getAppSharedPreferences(context)
                .getString(PrefKeys.CONTACT_PHONE, "").isNullOrEmpty()
            val phoneApp = getPhoneApp(context)
            val homeApp = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .resolveActivity(context.packageManager)?.packageName
            var callApp: String? = null

            var frontApp: String? = null
            var isUnlocked = false
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)

                // from here on someone is there. an app can come to the front just before this
                if (Build.VERSION.SDK_INT >= AppController.MIN_API_LEVEL_FOR_DEVICE_LOCK_UNLOCK &&
                    event.packageName == "android" && event.eventType == UsageEvents.Event.KEYGUARD_HIDDEN
                ) {
                    if (frontApp in apps && frontApp != callApp) return true
                    isUnlocked = true
                }
                if (event.eventType != UsageEvents.Event.MOVE_TO_FOREGROUND) continue

                val app = event.packageName
                val isRightAfterAlert = event.timeStamp <= alertAt + ALERT_SCREENS_WINDOW_MS
                val isFromAlert = !isUnlocked && (isRightAfterAlert || callApp != null)
                if (!isFromAlert && app in apps) return true

                frontApp = app
                if (isRightAfterAlert) {
                    callApp = app.takeIf { hasCall && it != homeApp && (it !in apps || it == phoneApp) }
                } else if (app != callApp) {
                    callApp = null
                }
            }
            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed checking for a monitored app", e)
            false
        }
    }

    private fun getPhoneApp(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return Intent(Intent.ACTION_DIAL).resolveActivity(context.packageManager)?.packageName
        }
        return (context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager)?.defaultDialerPackage
    }

    private fun load(context: Context): Queue? {
        val json = getDeviceProtectedPreferences(context).getString(PrefKeys.ALERT_SMS_QUEUE, null)
            ?: return null
        return try {
            Gson().fromJson(json, Queue::class.java)
        } catch (e: Exception) {
            Log.e(TAG, "Failed loading the queue", e)
            null
        }
    }

    // commit, the process can be stopped as soon as a receiver returns
    private fun save(context: Context, queue: Queue) {
        getDeviceProtectedPreferences(context).edit(commit = true) {
            putString(PrefKeys.ALERT_SMS_QUEUE, Gson().toJson(queue))
        }
    }

    private fun clear(context: Context) {
        cancelAlarm(context)
        getDeviceProtectedPreferences(context).edit(commit = true) {
            remove(PrefKeys.ALERT_SMS_QUEUE)
        }
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            AppController.ALERT_SMS_RETRY_ALARM_REQUEST_CODE,
            Intent(context, AlertSmsRetryReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    @SuppressLint("MissingPermission")
    private fun setAlarmFor(context: Context, queue: Queue) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = SystemClock.elapsedRealtime() + queue.nextRetryAt - now()

        // not setAlarmClock(), which shows an alarm to the user. these are few enough to not
        //  run into the limit for alarms while the device is idle
        try {
            when {
                Build.VERSION.SDK_INT < Build.VERSION_CODES.M ->
                    alarmManager.setExact(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent(context))

                AreYouThereRepost.runsOnTime(context) ->
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent(context))

                else ->
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pendingIntent(context))
            }
        } catch (e: Exception) {
            // the text itself still has to go out
            Log.e(TAG, "Failed setting the retry alarm", e)
        }
    }

    private fun cancelAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarmManager.cancel(pendingIntent(context))
    }
}
