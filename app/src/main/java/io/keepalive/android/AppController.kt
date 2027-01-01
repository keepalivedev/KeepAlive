package io.keepalive.android

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.core.content.edit


class AppController : Application() {
    companion object {
        const val TAG = "AppController"

        // notification channel IDs
        const val ARE_YOU_THERE_NOTIFICATION_CHANNEL_ID = "AlertNotificationChannel"

        // the same prompt without a sound of its own, for when the app plays the alarm
        const val ARE_YOU_THERE_SILENT_NOTIFICATION_CHANNEL_ID = "AlertNotificationSilentChannel"
        const val CALL_SENT_NOTIFICATION_CHANNEL_ID = "CallSentNotificationChannel"
        const val SMS_SENT_NOTIFICATION_CHANNEL_ID = "SMSSentNotificationChannel"
        const val ALERT_SERVICE_NOTIFICATION_CHANNEL_ID = "AlertServiceNotificationChannel"
        const val WEBHOOK_SENT_NOTIFICATION_CHANNEL_ID = "WebhookSentNotificationChannel"

        // notification IDs
        const val ARE_YOU_THERE_NOTIFICATION_ID = 1
        const val SMS_ALERT_SENT_NOTIFICATION_ID = 2
        const val CALL_ALERT_SENT_NOTIFICATION_ID = 3
        const val SMS_ALERT_FAILURE_NOTIFICATION_ID = 4
        const val ALERT_SERVICE_NOTIFICATION_ID = 5
        const val WEBHOOK_ALERT_SENT_NOTIFICATION_ID = 6
        const val PERMISSION_REVOKED_NOTIFICATION_ID = 7
        const val BACKGROUND_RESTRICTED_NOTIFICATION_ID = 8
        const val ALARM_SERVICE_NOTIFICATION_ID = 9
        const val NO_USABLE_SIM_NOTIFICATION_ID = 10

        // when doing a sanity check to see if we can see ANY events, this is the # of hours
        //  to use with getLastDeviceActivity().  if the user has a higher value set it
        //  will use that instead
        const val LAST_ACTIVITY_MAX_PERIOD_CHECK_HOURS = 48F

        // according to the docs we shouldn't set alarms for less than 10 minutes?
        const val ALARM_MINIMUM_TIME_PERIOD_MINUTES = 10

        // upper bound for the check period / follow-up period inputs (7 days).
        // without a bound, huge values saturate the Int minute math used for
        // alarm scheduling and the alarm silently never fires
        const val ALARM_MAXIMUM_TIME_PERIOD_MINUTES = 10080

        // max SMS length as defined by the OS?
        const val SMS_MESSAGE_MAX_LENGTH = 160

        // request code used with AlarmReceiver intent
        const val ACTIVITY_ALARM_REQUEST_CODE = 99
        const val ARE_YOU_THERE_REPOST_ALARM_REQUEST_CODE = 98
        const val ALERT_SMS_RETRY_ALARM_REQUEST_CODE = 97

        // how long the prompt's sound can stay stopped when something interrupts it
        const val ARE_YOU_THERE_REPOST_INTERVAL_MS = 60_000L

        // how long the prompt can stay away after a phone call it stepped aside for
        const val ARE_YOU_THERE_PAUSED_CHECK_INTERVAL_MS = 15_000L

        // how soon the repost timer runs when the prompt went up without its alarm.
        //  Android takes no alarm that is less than 5 seconds out
        const val ARE_YOU_THERE_ALARM_RETRY_MS = 5_000L

        // request code used with AppHibernationActivity intent
        const val APP_HIBERNATION_ACTIVITY_RESULT_CODE = 98

        // we have to check this several times so use a variable so its more clear what its for
        const val MIN_API_LEVEL_FOR_DEVICE_LOCK_UNLOCK = Build.VERSION_CODES.P

        /**
         * One-time default: if the are-you-there overlay pref has never been set,
         * default it to true. Preserves the previous always-on overlay behavior
         * for upgraders and gives new installs the overlay by default.
         */
        fun migrateAreYouThereOverlayDefault(context: Context) {
            val prefs = getAppSharedPreferences(context)
            if (!prefs.contains(PrefKeys.ARE_YOU_THERE_OVERLAY_ENABLED)) {
                prefs.edit { putBoolean(PrefKeys.ARE_YOU_THERE_OVERLAY_ENABLED, true) }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        DebugLogger.initialize(this)

        DebugLogger.d(TAG, getString(R.string.debug_log_starting_up))

        migrateAreYouThereOverlayDefault(this)

        // the alert reads the webhook location flag before it loads the webhook config
        WebhookConfigManager.migrateIncludeLocation(this)

        // must precede any recovery path: it repairs state left by builds that had
        //  no "alert_sent" marker, which recovery would otherwise act on
        AlarmRecovery.migrateAlertSentMarker(this)

        // alternative is to check BuildConfig.DEBUG?
        if ((this.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            Log.d(TAG, "We're in debug mode?")
        }
    }
}