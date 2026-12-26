package io.keepalive.android

import android.app.usage.UsageEvents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.core.content.edit

/**
 * All side-effecting operations [doAlertCheck] needs.
 *
 * Production code passes [ProductionAlertCheckDeps]; tests pass a fake that
 * records calls and returns canned responses. This lets the decision engine
 * be tested without a real device — set up the fake's state, call
 * [doAlertCheck], and assert on which methods were invoked and what prefs
 * were written.
 *
 * Pure helpers ([isWithinRestPeriod], [calculateOffsetDateTimeExcludingRestPeriod],
 * [getDateTimeStrFromTimestamp], [loadJSONSharedPreference]) are deliberately
 * NOT on this interface — they're deterministic and tests can call them directly.
 */
interface AlertCheckDeps {

    // --- Clock & device state ---

    /** Current wall-clock time in ms since epoch. Overridable for deterministic tests. */
    fun now(): Long

    /** Whether the user has unlocked the device since boot (Direct Boot transition). */
    fun isUserUnlocked(): Boolean

    /**
     * Resolve an Android string resource with format args. Used by the
     * decision engine when building DebugLogger messages. Tests can return
     * any canned string — the engine never branches on the content.
     */
    fun getString(resId: Int, vararg args: Any): String

    // --- Storage ---

    /** Credential-encrypted preferences (user settings: check period, contacts, etc.). */
    fun credentialPrefs(): SharedPreferences

    /**
     * Device-protected preferences (runtime state for Direct Boot recovery).
     * Returns null on API < N where device-protected storage doesn't exist.
     */
    fun devicePrefs(): SharedPreferences?

    // --- Queries ---

    /** Latest lock/unlock or app-foreground event since [startTimestamp], or null. */
    fun getLastDeviceActivity(startTimestamp: Long, monitoredApps: List<String>): UsageEvents.Event?

    /**
     * Whether another user of a multi-user device is in the foreground with the screen on
     * and the keyguard hidden, i.e. someone is using the device in a profile this user's
     * usage events cannot show (issue #215).
     */
    fun isOtherUserActive(): Boolean

    // --- Actions ---

    /** Schedule the next [io.keepalive.android.receivers.AlarmReceiver] firing via AlarmManager. */
    fun scheduleAlarm(baseTimestamp: Long, periodMinutes: Int, stage: String, restPeriods: MutableList<RestPeriod>?)

    /** Post the "Are you there?" user notification. */
    fun showAreYouThereNotification(followupPeriodMinutes: Int)

    /**
     * Show the over-other-apps full-screen "Are you there?" overlay.
     * Takes the raw follow-up minutes so the deps impl can own the string
     * resource formatting and tests can assert on the integer arg directly.
     */
    fun showAreYouThereOverlay(followupPeriodMinutes: Int)

    /** Cancel the "Are you there?" prompt and reset monitoring to periodic. */
    fun acknowledgeAreYouThere()

    /** Take down the "Are you there?" prompt without touching the alarm. */
    fun dismissAreYouThere()

    /**
     * Dispatch the real alert via AlertService, persist the post-alert stage, and optionally restart
     * periodic. If the service can't be started, schedules another final alarm instead.
     */
    fun dispatchFinalAlert(prefs: SharedPreferences, nowTimestamp: Long, checkPeriodHours: Float, restPeriods: MutableList<RestPeriod>)
}


/**
 * Production implementation. Thin wrappers around the existing top-level
 * functions — should be byte-for-byte equivalent to the pre-refactor
 * [doAlertCheck] behavior.
 */
class ProductionAlertCheckDeps(private val context: Context) : AlertCheckDeps {

    override fun now(): Long = System.currentTimeMillis()

    override fun isUserUnlocked(): Boolean = isUserUnlocked(context)

    override fun getString(resId: Int, vararg args: Any): String = context.getString(resId, *args)

    override fun credentialPrefs(): SharedPreferences = getAppSharedPreferences(context)

    override fun devicePrefs(): SharedPreferences? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) getDeviceProtectedPreferences(context) else null

    override fun getLastDeviceActivity(startTimestamp: Long, monitoredApps: List<String>): UsageEvents.Event? =
        getLastDeviceActivity(context, startTimestamp, monitoredApps)

    override fun isOtherUserActive(): Boolean = isOtherUserActive(context)

    override fun scheduleAlarm(baseTimestamp: Long, periodMinutes: Int, stage: String, restPeriods: MutableList<RestPeriod>?) {
        setAlarm(context, baseTimestamp, periodMinutes, stage, restPeriods)
    }

    override fun showAreYouThereNotification(followupPeriodMinutes: Int) {

        // a new prompt starts out on screen, whatever was left over from the last one
        AreYouThereCallPause.forgetPause(context)

        AlertNotificationHelper(context).sendNotification(
            context.getString(R.string.initial_check_notification_title),
            String.format(
                context.getString(R.string.initial_check_notification_text),
                followupPeriodMinutes.toString()
            ),
            AppController.ARE_YOU_THERE_NOTIFICATION_ID
        )
    }

    override fun showAreYouThereOverlay(followupPeriodMinutes: Int) {
        // the final alarm doAlertCheck sets right after this is now + follow-up
        AreYouThereOverlay.show(
            context,
            String.format(
                context.getString(R.string.initial_check_notification_text),
                followupPeriodMinutes.toString()
            ),
            System.currentTimeMillis() + followupPeriodMinutes * 60_000L
        )
    }

    override fun acknowledgeAreYouThere() {
        AcknowledgeAreYouThere.acknowledge(context)
    }

    override fun dismissAreYouThere() {
        AcknowledgeAreYouThere.dismissPrompt(context)
    }

    override fun dispatchFinalAlert(
        prefs: SharedPreferences,
        nowTimestamp: Long,
        checkPeriodHours: Float,
        restPeriods: MutableList<RestPeriod>
    ) {
        // stamp each alert with the current time so that AlertService can detect
        // redelivered (duplicate) intents and avoid sending the alert twice
        val intent = Intent(context, AlertService::class.java)
            .putExtra(AlertService.EXTRA_ALERT_TRIGGER_TIMESTAMP, System.currentTimeMillis())

        // nobody was contacted if the service didn't start. "alert_sent" would give up on
        //  the alert for good, so stay in the final stage and try again instead
        if (!startAlertService(intent)) {
            DebugLogger.d("doAlertCheck",
                context.getString(R.string.debug_log_alert_retry, ALERT_RETRY_MINUTES))
            scheduleAlarm(nowTimestamp, ALERT_RETRY_MINUTES, "final", null)

            // doAlertCheck cleared this before the alert, but the prompt is still up, so
            //  unlocking the phone still has to count as the answer
            if (!isUserUnlocked()) {
                devicePrefs()?.edit(commit = true) {
                    putBoolean(PrefKeys.DIRECT_BOOT_NOTIFICATION_PENDING, true)
                }
            }
            return
        }

        // Set last_alarm_stage to "alert_sent" now that the alert has been dispatched.
        // This serves two purposes after a reboot:
        //  - a stale "final" stage can't replay the alert (BootBroadcastReceiver would
        //    call doAlertCheck("final") and immediately resend it)
        //  - with Auto-Restart Monitoring off, the BootBroadcastReceiver stays disarmed
        //    instead of restoring a periodic cycle — otherwise a reboot would silently
        //    re-arm monitoring and cause false alerts (issue #181)
        // Every path that re-arms monitoring goes through setAlarm(), which overwrites
        // this with the new stage — including the auto-restart scheduleAlarm() below.
        // NOT gated on API N — getDeviceProtectedPreferences() falls back to the
        // default prefs below N, and without this marker the watchdog and the boot
        // receiver would read the default "periodic" and re-arm after an alert.
        try {
            getDeviceProtectedPreferences(context).edit(commit = true) {
                putString(PrefKeys.LAST_ALARM_STAGE, "alert_sent")
            }
        } catch (e: Exception) {
            Log.e("doAlertCheck", "Error resetting alarm stage after sending alert", e)
        }

        if (prefs.getBoolean(PrefKeys.AUTO_RESTART_MONITORING, false)) {
            DebugLogger.d("doAlertCheck", context.getString(R.string.debug_log_auto_restart_monitoring))
            scheduleAlarm(nowTimestamp, (checkPeriodHours * 60).toInt(), "periodic", restPeriods)
        }
    }

    // returns whether the service was started
    private fun startAlertService(intent: Intent): Boolean {
        DebugLogger.d("doAlertCheck", context.getString(R.string.debug_log_alert_service_start))

        // API 31+ throws ForegroundServiceStartNotAllowedException when the app is in the
        //  background without a foreground-service exemption. An exact alarm brings one, but
        //  the final alarm is inexact when the user hasn't allowed exact alarms.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && tryStart { context.startForegroundService(intent) }) {
            return true
        }

        // Any alarm that can go off while the device is idle does let the app start a
        //  background service for a few seconds. That is enough to send the SMS, place the call
        //  and send the webhook, but the location is usually missed.
        return tryStart { context.startService(intent) }
    }

    private fun tryStart(start: () -> ComponentName?): Boolean {
        return try {
            // null means Android ignored the request, as it does for restricted apps
            start() != null
        } catch (t: Throwable) {
            DebugLogger.d("doAlertCheck",
                context.getString(R.string.debug_log_failed_to_start_alert_service, t.localizedMessage),
                t as? Exception)
            false
        }
    }

    private companion object {
        const val ALERT_RETRY_MINUTES = 5
    }
}
