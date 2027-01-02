package io.keepalive.android

import android.Manifest
import android.app.AlarmManager
import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.text.format.DateFormat
import android.util.Log
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import io.keepalive.android.receivers.AlarmReceiver
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import androidx.core.content.edit
import androidx.core.location.LocationManagerCompat


// the classes below are saved as JSON, so every field needs a fixed name. without one a
//  release build saves it under whatever short name R8 picks, and an update that picks
//  another name loads it blank. the alternates are the names used by releases up to 1.5.3
//  and must stay. a new field only needs its own name, not an alternate

// data class used to represent an SMS emergency contact setting
data class SMSEmergencyContactSetting(
    @SerializedName(value = "phoneNumber", alternate = ["a"])
    var phoneNumber: String,
    @SerializedName(value = "alertMessage", alternate = ["b"])
    var alertMessage: String,
    @SerializedName(value = "isEnabled", alternate = ["c"])
    var isEnabled: Boolean,
    @SerializedName(value = "includeLocation", alternate = ["d"])
    var includeLocation: Boolean,

    // optional display-only name or relationship (issue #188). nullable because gson
    //  builds stored contacts without calling this constructor, so contacts saved
    //  before the field existed come back with null here whatever default is declared
    @SerializedName(value = "label", alternate = ["e"])
    var label: String? = null
)

// how a contact is shown to the user: the optional label together with the number, so
//  the label helps recognise the person while the number itself can still be checked
fun smsContactDisplayText(contact: SMSEmergencyContactSetting, formattedNumber: String): String {
    val label = contact.label?.trim()

    return if (label.isNullOrEmpty()) formattedNumber else "$label: $formattedNumber"
}

// the message a contact is sent. Settings used to save contacts without one, and those were
//  silently left out of every alert, so they get the default message instead
fun smsContactAlertMessage(context: Context, contact: SMSEmergencyContactSetting): String {
    return contact.alertMessage.ifBlank { context.getString(R.string.default_alert_message) }
}

// csv of the enabled contacts, as shown on the main screen and in the test alert dialog
fun smsContactsDisplayString(
    contacts: List<SMSEmergencyContactSetting>,
    formatNumber: (String) -> String
): String {
    return contacts
        .filter { it.isEnabled && it.phoneNumber != "" }
        .joinToString(", ") { smsContactDisplayText(it, formatNumber(it.phoneNumber)) }
}

// data class used to represent a rest period
data class RestPeriod(
    @SerializedName(value = "startHour", alternate = ["a"])
    var startHour: Int,
    @SerializedName(value = "startMinute", alternate = ["b"])
    var startMinute: Int,
    @SerializedName(value = "endHour", alternate = ["c"])
    var endHour: Int,
    @SerializedName(value = "endMinute", alternate = ["d"])
    var endMinute: Int
)

// data class used to track data about a monitored app
data class MonitoredAppDetails(
    @SerializedName(value = "packageName", alternate = ["a"])
    val packageName: String,
    @SerializedName(value = "appName", alternate = ["b"])
    val appName: String,
    @SerializedName(value = "lastUsed", alternate = ["c"])
    val lastUsed: Long,
    @SerializedName(value = "className", alternate = ["d"])
    val className: String
)

// whether any alert delivery channel is currently usable: an enabled SMS
//  contact with a phone number, a call contact, or (in webhook builds) an
//  enabled and configured webhook. used by the main screen so monitoring is
//  not presented as healthy when no alert could actually be delivered (issue #187)
fun hasActiveAlertChannel(sharedPrefs: SharedPreferences): Boolean {
    val smsContacts: MutableList<SMSEmergencyContactSetting> =
        loadJSONSharedPreference(sharedPrefs, PrefKeys.PHONE_NUMBER_SETTINGS)

    if (smsContacts.any { it.isEnabled && it.phoneNumber.isNotEmpty() }) {
        return true
    }

    if (!sharedPrefs.getString(PrefKeys.CONTACT_PHONE, "").isNullOrEmpty()) {
        return true
    }

    if (BuildConfig.INCLUDE_WEBHOOK &&
        sharedPrefs.getBoolean(PrefKeys.WEBHOOK_ENABLED, false) &&
        !sharedPrefs.getString(PrefKeys.WEBHOOK_URL, "").isNullOrEmpty()
    ) {
        return true
    }

    return false
}

// an enabled SMS contact is configured but the app isn't allowed to send SMS, so no SMS
//  alert could go out. used to ask for the permission as soon as it is needed and to
//  say so on the main screen
fun smsPermissionMissing(context: Context, sharedPrefs: SharedPreferences): Boolean {
    val smsContacts: MutableList<SMSEmergencyContactSetting> =
        loadJSONSharedPreference(sharedPrefs, PrefKeys.PHONE_NUMBER_SETTINGS)

    return smsContacts.any { it.isEnabled && it.phoneNumber.isNotEmpty() } &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) !=
            PackageManager.PERMISSION_GRANTED
}

fun hasEnabledSmsContact(sharedPrefs: SharedPreferences): Boolean {
    val smsContacts: MutableList<SMSEmergencyContactSetting> =
        loadJSONSharedPreference(sharedPrefs, PrefKeys.PHONE_NUMBER_SETTINGS)

    return smsContacts.any { it.isEnabled && it.phoneNumber.isNotEmpty() }
}

// how long after a start the phone may still be looking for its SIM
private const val SIM_START_TIME_MS = 5 * 60_000L

// whether there is a SIM that can send SMS, or null when that isn't certain. only for telling
//  the user beforehand (issue #260): an alert is attempted whatever this says
fun canSimSendSms(context: Context): Boolean? {
    return try {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) {
            return false
        }

        val sims = getSmsSimStates(context).map { isSimUsable(context, it) }
        when {
            sims.any { it == true } -> true
            sims.isEmpty() || sims.any { it == null } -> null
            else -> false
        }
    } catch (e: Exception) {
        Log.e("canSimSendSms", "Failed checking the SIM", e)
        null
    }
}

// remove the notification about the SIM once there is no reason for it anymore: the SIM works
//  again, or nothing needs it. the next time it doesn't work is then said right away
fun takeBackSimWarning(context: Context) {
    val statePrefs = getDeviceProtectedPreferences(context)
    if (statePrefs.getLong(PrefKeys.NO_USABLE_SIM_NOTIFIED_AT, 0L) == 0L) return

    val prefs = getAppSharedPreferences(context)
    if (prefs.getBoolean(PrefKeys.ENABLED, false) && hasEnabledSmsContact(prefs) &&
        canSimSendSms(context) != true
    ) {
        return
    }

    statePrefs.edit { putLong(PrefKeys.NO_USABLE_SIM_NOTIFIED_AT, 0L) }
    AlertNotificationHelper(context).cancelNotification(AppController.NO_USABLE_SIM_NOTIFICATION_ID)
}

// the state of the SIM that an alert is sent with, or of every slot if that one isn't known
private fun getSmsSimStates(context: Context): List<Int> {
    val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        ?: return emptyList()

    val subscriptionId = getDefaultSmsSubscriptionId(context)
    // before Android 8 this gives the state of the default SIM, whichever one is asked about
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID
    ) {
        val state = telephonyManager.createForSubscriptionId(subscriptionId).simState
        if (state != TelephonyManager.SIM_STATE_UNKNOWN) return listOf(state)
    }

    // the state of the phone as a whole is unknown unless every slot is empty, which an
    //  eSIM without a profile isn't, and a SIM that is locked may not be known yet
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        return (0 until telephonyManager.phoneCount).map { telephonyManager.getSimState(it) }
    }

    // an older Android can't be asked about a slot, and with two it may mean the other one
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && telephonyManager.phoneCount == 1) {
        return listOf(telephonyManager.simState)
    }
    return emptyList()
}

private fun isSimUsable(context: Context, simState: Int): Boolean? {
    val isStarting = SystemClock.elapsedRealtime() < SIM_START_TIME_MS

    return when (simState) {
        TelephonyManager.SIM_STATE_READY -> true

        TelephonyManager.SIM_STATE_PIN_REQUIRED,
        TelephonyManager.SIM_STATE_PUK_REQUIRED,
        TelephonyManager.SIM_STATE_NETWORK_LOCKED,
        TelephonyManager.SIM_STATE_PERM_DISABLED,
        TelephonyManager.SIM_STATE_CARD_RESTRICTED -> false

        TelephonyManager.SIM_STATE_ABSENT,
        TelephonyManager.SIM_STATE_CARD_IO_ERROR -> if (isStarting) null else false

        // switched off, or an eSIM without a profile. but airplane mode can cause this too, and
        //  then there is nothing wrong with the SIM
        TelephonyManager.SIM_STATE_NOT_READY -> {
            val isAirplaneMode = Settings.Global.getInt(
                context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
            if (isStarting || isAirplaneMode) null else false
        }

        else -> null
    }
}

// location was requested for an SMS contact or the webhook but the device's location
//  services are switched off, so no app could obtain one. surfaced on the main screen
//  so the user finds out before an alert does (issue #213)
fun locationNeededButDisabled(context: Context, sharedPrefs: SharedPreferences): Boolean {
    val locationNeeded = sharedPrefs.getBoolean(PrefKeys.LOCATION_ENABLED, false) ||
            sharedPrefs.getBoolean(PrefKeys.WEBHOOK_LOCATION_ENABLED, false)

    if (!locationNeeded) {
        return false
    }

    val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        ?: return false

    // LocationManagerCompat falls back to the Settings.Secure lookup below API 28
    return !LocationManagerCompat.isLocationEnabled(locationManager)
}

// Android's per-app "Restricted" battery setting (API 28+) stops the app from running in
//  the background, which delays or drops the periodic checks. below API 28 the setting
//  does not exist so there is nothing to report (issue #194)
fun isBackgroundRestricted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        return false
    }

    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        ?: return false

    return activityManager.isBackgroundRestricted
}

// on a multi-user device android only starts the owner (system) user at boot, so an
//  install in any other user can't run at all after a reboot until someone switches to
//  that user - there is no direct boot phase for it (issue #215)
fun isSecondaryUser(context: Context): Boolean {

    // isSystemUser was added in API 23
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
        return false
    }

    val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        ?: return false

    // nobody switches to a work profile, android starts it along with its owner, so
    //  the warning would be wrong there. it can only be told apart from API 30
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && userManager.isManagedProfile) {
        return false
    }

    return !userManager.isSystemUser
}

// the text under the "may be impaired" status. a background restriction replaces the usual
//  status lines with instructions because the user can act on it (issue #194). the
//  secondary-user note is a standing limitation, so it goes beneath whichever message is
//  showing and is never hidden by another warning (issue #215). the main screen builds this
//  more than once per refresh, so a note that is already there is not added again
fun impairedStatusMessage(
    currentMessage: String,
    backgroundRestrictedMessage: String?,
    secondaryUserNote: String?
): String {
    val message = backgroundRestrictedMessage ?: currentMessage

    return if (secondaryUserNote == null || message.contains(secondaryUserNote)) {
        message
    } else {
        "$message\n\n$secondaryUserNote"
    }
}

// format the last-activity timestamp for the main screen: time only (no
//  seconds) when it is today, date and time otherwise. the platform
//  formatters handle the locale and the device's 12/24 hour setting (issue #189)
fun formatLastActivityTimestamp(context: Context, timestamp: Long): String {
    val date = Date(timestamp)
    val timeStr = DateFormat.getTimeFormat(context).format(date)

    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = timestamp }
    val isToday = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)

    return if (isToday) {
        timeStr
    } else {
        "${DateFormat.getDateFormat(context).format(date)} $timeStr"
    }
}

// format the time until the next activity check without a leading zero-hours
//  unit: "57 min" rather than "0 hours and 57 minutes" (issue #189)
fun formatCountdown(context: Context, totalMinutes: Long): String {
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        context.getString(R.string.countdown_format_hours_minutes, hours.toString(), minutes.toString())
    } else {
        context.getString(R.string.countdown_format_minutes, minutes.toString())
    }
}

// load a JSON string from shared preferences and convert it to a list of objects
// used with the SMSEmergencyContactSetting and RestPeriods
inline fun <reified T> loadJSONSharedPreference(
    sharedPrefs: SharedPreferences,
    preferenceKey: String
): MutableList<T> {
    val jsonString = sharedPrefs.getString(preferenceKey, null) ?: return mutableListOf()

    // don't log the JSON itself — it can contain phone numbers and alert messages
    Log.d("loadJSONSharedPref", "Loading $preferenceKey")

    val gson = Gson()
    return gson.fromJson(
        jsonString,
        object : TypeToken<List<T>>() {}.type
    )
}

// save the SMS emergency contact settings to shared preferences
fun saveSMSEmergencyContactSettings(
    sharedPrefs: SharedPreferences?,
    phoneNumberList: MutableList<SMSEmergencyContactSetting>,
    gson: Gson
) {

    try {
        // turn the phone number list into a string
        // don't log the JSON itself — it contains phone numbers and alert messages
        val jsonString = gson.toJson(phoneNumberList)
        Log.d("PhoneNumberAdapter", "Saving ${phoneNumberList.size} contact setting(s)")

        // if any of the phone numbers have location enabled then we need to set the
        //  location_enabled preference to true
        var includeLocation = false

        for (phoneNumberSetting in phoneNumberList) {
            if (phoneNumberSetting.isEnabled && phoneNumberSetting.includeLocation) {
                includeLocation = true
            }
        }

        sharedPrefs!!.edit {
            putString(PrefKeys.PHONE_NUMBER_SETTINGS, jsonString)

            // this is stored as a single setting so that it can be more easily checked elsewhere
            putBoolean(PrefKeys.LOCATION_ENABLED, includeLocation)
        }
    } catch (e: Exception) {
        Log.e("PhoneNumberAdapter", "Error saving settings: ${e.message}")
    }
}

// the app's main settings store. settings are intentionally kept in plain
//  (unencrypted) default SharedPreferences — EncryptedSharedPreferences was removed
//  to reduce complexity and the chances of failing to read settings when an alert
//  needs to go out.
// if the user hasn't unlocked the device yet (Direct Boot mode), credential-encrypted
//  storage is not available so we fall back to device-protected storage which was synced
//  from the main prefs whenever settings were changed.
fun getAppSharedPreferences(context: Context): SharedPreferences {
    return try {

        // check if we're in Direct Boot mode (user hasn't unlocked the device yet)
        // Direct Boot only exists on API 24+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager

            // if UserManager is null or user is locked, use device-protected storage.
            // defaulting to device-protected when we can't determine lock state is safer
            // than crashing on inaccessible credential-encrypted storage.
            if (userManager == null || !userManager.isUserUnlocked) {
                Log.d("getAppSharedPrefs", "User not unlocked or UserManager unavailable, using device-protected storage")
                return getDeviceProtectedPreferences(context)
            }
        }

        PreferenceManager.getDefaultSharedPreferences(context)

    } catch (e: Exception) {

        // credential-encrypted storage failed. on API 24+ always fall back to device-protected
        // storage because if we got here, credential storage is clearly not working regardless
        // of what UserManager.isUserUnlocked reports (there can be brief race conditions where
        // isUserUnlocked returns true but CE storage is not yet ready).
        // NOTE: do NOT call DebugLogger.d() here — it may also fail during Direct Boot,
        //  creating a cascading error chain. use Log.e() for logcat-only logging instead.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Log.e("getAppSharedPrefs", "Fallback to device-protected storage after exception", e)
            return getDeviceProtectedPreferences(context)
        }

        // pre-API 24: no device-protected storage, try default prefs as last resort
        Log.e("getAppSharedPrefs", "Falling back to default shared preferences", e)
        try {
            PreferenceManager.getDefaultSharedPreferences(context)
        } catch (e2: Exception) {
            Log.e("getAppSharedPrefs", "Default shared preferences also failed!", e2)
            throw e2
        }
    }
}

// device-protected storage is available before the user unlocks the device (Direct Boot mode).
// this is needed for the BootBroadcastReceiver to run doAlertCheck when it receives
// LOCKED_BOOT_COMPLETED, since credential-encrypted storage is not yet accessible.
// Note: Direct Boot and device-protected storage require API 24+.
private const val DEVICE_PROTECTED_PREFS_NAME = "device_protected_prefs"

fun getDeviceProtectedPreferences(context: Context): SharedPreferences {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val deviceProtectedContext = context.createDeviceProtectedStorageContext()
        deviceProtectedContext.getSharedPreferences(DEVICE_PROTECTED_PREFS_NAME, Context.MODE_PRIVATE)
    } else {
        // Direct Boot doesn't exist before API 24, so just use regular prefs
        PreferenceManager.getDefaultSharedPreferences(context)
    }
}

// top-level helper to check if the user has unlocked the device.
// during Direct Boot (LOCKED_BOOT_COMPLETED), credential-encrypted storage and some
// system services (UsageStatsManager, etc.) are not available.
// defaults to false (locked) when UserManager is null so callers err on the safe side.
fun isUserUnlocked(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
        userManager?.isUserUnlocked ?: false
    } else {
        true
    }
}

// whether the app was stopped until it was started just now, by a force stop for example. from
//  API 35 on Android can send the boot intents then too, and only there is it possible to tell
fun startedFromStopped(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false

    return try {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        activityManager.getHistoricalProcessStartReasons(1).firstOrNull()?.wasForceStopped() == true
    } catch (e: Exception) {
        Log.e("startedFromStopped", "Unable to tell how the app was started", e)
        false
    }
}

// copy all preferences into device-protected storage so that
// the app can fully function during Direct Boot (before user unlock).
// this should be called whenever settings are changed.
// note: we use PreferenceManager directly here to always read from
//  credential-encrypted storage, since this is only called when the user is unlocked.
fun syncPrefsToDeviceProtectedStorage(context: Context) {
    try {
        val credentialPrefs = PreferenceManager.getDefaultSharedPreferences(context)
        val devicePrefs = getDeviceProtectedPreferences(context)

        // Bulk-copy every credential-encrypted preference into device-protected storage.
        // This is safe because runtime-only keys that live exclusively in device-protected
        // storage (last_activity_timestamp, last_check_timestamp, last_alarm_stage,
        // direct_boot_notification_pending) don't exist in credential prefs, so they
        // won't be overwritten.
        devicePrefs.edit(commit = true) {
            for ((key, value) in credentialPrefs.all) {
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Float -> putFloat(key, value)
                    is String -> putString(key, value)
                    is Set<*> -> putStringSet(key, value as Set<String>)
                    else -> Log.w("DeviceProtectedStorage", "Skipping unsupported type for key: $key")
                }
            }
        }

        Log.d("DeviceProtectedStorage", "Successfully synced ${credentialPrefs.all.size} prefs to device-protected storage")
    } catch (e: Exception) {
        Log.e("DeviceProtectedStorage", "Error syncing prefs to device-protected storage", e)
    }
}


fun getDateTimeStrFromTimestamp(timestamp: Long, timeZoneId: String = "UTC"): String {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    formatter.timeZone = TimeZone.getTimeZone(timeZoneId)
    return formatter.format(Date(timestamp))
}


// set an alarm so that we can check up on the user in the future.
// every writer of the saved alarm state goes through AlarmRecovery.stateLock so a
//  recovery can't read the stage between somebody else's read and write. the
//  watchdog follows the alarm: an armed alarm always has one, a cancelled alarm
//  never does.
fun setAlarm(
    context: Context,
    lastActivityTimestamp: Long,
    desiredAlarmInMinutes: Int,
    alarmStage: String,
    restPeriods: MutableList<RestPeriod>? = null
) {
    synchronized(AlarmRecovery.stateLock) {
        setAlarmLocked(context, lastActivityTimestamp, desiredAlarmInMinutes, alarmStage, restPeriods)
        MonitoringWatchdogWorker.enqueue(context)
    }
}

private fun setAlarmLocked(
    context: Context,
    lastActivityTimestamp: Long,
    desiredAlarmInMinutes: Int,
    alarmStage: String,
    restPeriods: MutableList<RestPeriod>?
) {

    // calendar object set to the last activity time
    val baseCalendar = Calendar.getInstance().apply {
        timeInMillis = lastActivityTimestamp
    }

    // if there are any rest periods then calculate the new alarm time based on the
    //  last activity time and the rest periods
    // this will be null for final stage alarms so that it ignores rest periods
    val newAlarmCalendar = if (!restPeriods.isNullOrEmpty()) {
        calculateOffsetDateTimeExcludingRestPeriod(baseCalendar, desiredAlarmInMinutes,
            restPeriods[0], "forward")
    } else {

        // if there are no rest periods then just add the alarm minutes to the last activity
        baseCalendar.apply {
            add(Calendar.MINUTE, desiredAlarmInMinutes)
        }
    }

    var alarmTimestamp = newAlarmCalendar.timeInMillis

    // check to make sure our alarm isn't in the past; this shouldn't happen though?
    if (alarmTimestamp < System.currentTimeMillis()) {
        Log.d("setAlarm", "Alarm is in the past?! $alarmTimestamp Forcing to 1 minute from now")
        alarmTimestamp = System.currentTimeMillis() + 60000
    }

    // the milliseconds until our alarm would fire
    val newAlarmInMs = alarmTimestamp - System.currentTimeMillis()

    // convert the timestamp to a string for use in logging
    val alarmDtStr = getDateTimeStrFromTimestamp(alarmTimestamp)

    // more info https://developer.android.com/training/scheduling/alarms
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    if (alarmManager == null) {
        DebugLogger.d("setAlarm", context.getString(R.string.debug_log_failed_getting_alarm_manager))
        return
    }

    // when an alarm goes off it will call the AlarmReceiver
    val intent = Intent(context, AlarmReceiver::class.java).also {

        // let the AlarmReceiver know what alarm stage this is
        it.putExtra("AlarmStage", alarmStage)

        // also add what time the alarm was supposed to go off so we can track it
        it.putExtra("AlarmTimestamp", alarmTimestamp)
    }

    // the FLAG_IMMUTABLE part only refers to OTHER APPS being able to modify the intent??
    // need FLAG_UPDATE_CURRENT in order to be able to update the extras on the intent
    //  yes but does that allow us to actually update the alarm itself?
    val pendingIntent = PendingIntent.getBroadcast(
        context, AppController.ACTIVITY_ALARM_REQUEST_CODE, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    // Check if user has enabled the "Use Exact Alarm Timing" setting
    val useExactAlarms = getAppSharedPreferences(context).getBoolean(PrefKeys.USE_EXACT_ALARMS, false)

    // API 31+ added new permissions for setting exact alarms so we need to make sure we have them
    var canScheduleExactAlarms = true
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        canScheduleExactAlarms = alarmManager.canScheduleExactAlarms()
    }

    // User preference for exact alarms is only effective if the system allows it
    val shouldUseExactAlarms = useExactAlarms && canScheduleExactAlarms

    // these alarms are not super time sensitive so as long as they happen eventually it's fine?
    if (alarmStage == "periodic") {

        // if the user has enabled exact alarms or if the API level is below M (API 23)
        // on API 22 we have to use setAlarmClock because there isn't a setAndAllowWhileIdle()
        //  and .set() wouldn't be guaranteed to fire? no we can use setExact()...
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {

            DebugLogger.d("setAlarm", context.getString(R.string.debug_log_setting_periodic_exact_alarm, alarmDtStr))

            alarmManager.setExact(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + newAlarmInMs,
                pendingIntent
            )

            // if we should use an exact alarm and are on API 23+ then use setExactAndAllowWhileIdle
        } else if (shouldUseExactAlarms) {

            DebugLogger.d("setAlarm", context.getString(R.string.debug_log_setting_periodic_exact_alarm, alarmDtStr))

            // Use exact alarm scheduling so the alarm will not be delayed by the OS
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + newAlarmInMs,
                pendingIntent
            )
        } else {
            DebugLogger.d("setAlarm", context.getString(R.string.debug_log_setting_periodic_alarm, alarmDtStr))

            // we are not using setExactAndAllowWhileIdle() because it could lead to more
            //  battery usage but can ultimately still get delayed or ignored by the OS?
            // the alternative is to use setAlarmClock() for every alarm but that would definitely
            //  lead to more battery usage...
            // from the docs: To perform work while the device is in Doze, create an inexact alarm
            //                 using setAndAllowWhileIdle(), and start a job from the alarm.
            // will never go off before, but may be delayed up to an hour??
            // also, if viewing the alarms in the Background Task Inspector, the 'Trigger time'
            //  that is displayed is based on SystemClock.elapsedRealtime() so can be misleading...
            // furthermore, emulators can exhibit weird behavior when using ELAPSED_REALTIME_WAKEUP
            //  alarms because their internal time is off, potentially causing an alarm to go off
            //  and be re-set continuously because the emulator's time is in the future...
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,

                // this uses system time instead of RTC time
                SystemClock.elapsedRealtime() + newAlarmInMs,
                pendingIntent
            )
        }
    } else {

        // final alarms should always be exact, if possible
        if (canScheduleExactAlarms) {
            DebugLogger.d("setAlarm", context.getString(R.string.debug_log_setting_final_exact_alarm, alarmDtStr))

            // according to the docs, this is the only thing that won't get delayed by the OS?
            // random note, this shows up on the lock screen as a pending alarm
            alarmManager.setAlarmClock(
                AlarmManager.AlarmClockInfo(
                    alarmTimestamp,
                    pendingIntent
                ), pendingIntent
            )

            // if for some reason we can't use exact alarms, try setting a normal one
        } else {

            DebugLogger.d(
                "setAlarm", context.getString(R.string.debug_log_unable_to_set_exact_alarm, alarmDtStr)
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + newAlarmInMs,
                    pendingIntent
                )
            } else {
                DebugLogger.d(
                    "setAlarm", context.getString(R.string.debug_log_api_22_unable_to_set_exact_alarm)
                )
                // this should really never happen right? but if it does this is what we would
                //  have to use...
                alarmManager.set(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + newAlarmInMs,
                    pendingIntent
                )
            }
        }
    }

    val prefs = getAppSharedPreferences(context)

    // previous alarm may not actually be active anymore but no way to know for sure
    val previousAlarmTimestamp = prefs.getLong(PrefKeys.NEXT_ALARM_TIMESTAMP, 0)

    Log.d(
        "setAlarm", "Previous alarm was set to" +
                " ${getDateTimeStrFromTimestamp(previousAlarmTimestamp)}"
    )

    // track when the next alarm is set to go off in our preferences
    prefs.edit {
        putLong(PrefKeys.NEXT_ALARM_TIMESTAMP, alarmTimestamp)
    }

    // also save the alarm stage to device-protected storage so it can be
    // restored after a reboot during Direct Boot.
    // use commit=true because this often runs inside a BroadcastReceiver where the
    // process can be killed after onReceive() returns — apply() is async and may not
    // flush to disk in time.
    // NOT gated on API N: getDeviceProtectedPreferences() falls back to the default
    // prefs below N, and AlarmRecovery needs last_alarm_stage on every API level.
    try {
        val devicePrefs = getDeviceProtectedPreferences(context)
        devicePrefs.edit(commit = true) {
            putString(PrefKeys.LAST_ALARM_STAGE, alarmStage)
            putLong(PrefKeys.NEXT_ALARM_TIMESTAMP, alarmTimestamp)
        }
    } catch (e: Exception) {
        Log.e("setAlarm", "Error saving alarm stage to device-protected storage", e)
    }
}

// cancelling alarm usually not necessary as setting a new one will overwrite any existing ones
fun cancelAlarm(context: Context) {
    synchronized(AlarmRecovery.stateLock) {
        cancelAlarmLocked(context)
        MonitoringWatchdogWorker.cancel(context)
    }
}

private fun cancelAlarmLocked(context: Context) {

    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val intent = Intent(context, AlarmReceiver::class.java)
    val pendingIntent = PendingIntent.getBroadcast(
        context, AppController.ACTIVITY_ALARM_REQUEST_CODE, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    alarmManager.cancel(pendingIntent)

    // the alarm is gone but NextAlarmTimestamp still holds its scheduled time, which
    //  the main screen reads to decide whether monitoring is active. clear it so a
    //  cancelled cycle can't keep showing a countdown for an alarm that won't fire.
    //  both copies, mirroring setAlarm(); see there for why this isn't gated on N.
    getAppSharedPreferences(context).edit {
        remove(PrefKeys.NEXT_ALARM_TIMESTAMP)
    }
    try {
        getDeviceProtectedPreferences(context).edit(commit = true) {
            remove(PrefKeys.NEXT_ALARM_TIMESTAMP)
        }
    } catch (e: Exception) {
        Log.e("cancelAlarm", "Error clearing alarm timestamp from device-protected storage", e)
    }
}

// adjust a timestamp to the end of a rest period if it is within the rest period
fun adjustTimestampIfInRestPeriod(
    utcTimestampMillis: Long,
    restPeriod: RestPeriod,
    timeZoneId: String = TimeZone.getDefault().id
): Long {
    val localZone = TimeZone.getTimeZone(timeZoneId)
    val calendar = Calendar.getInstance(localZone).apply {
        timeInMillis = utcTimestampMillis
    }

    val hourOfDay = calendar.get(Calendar.HOUR_OF_DAY)
    val minute = calendar.get(Calendar.MINUTE)

    if (isWithinRestPeriod(hourOfDay, minute, restPeriod)) {
        val startTimeMinutes = restPeriod.startHour * 60 + restPeriod.startMinute
        val endTimeMinutes = restPeriod.endHour * 60 + restPeriod.endMinute
        val currentTimeMinutes = hourOfDay * 60 + minute

        // Calculate the adjustment in minutes
        val adjustmentMinutes = if (endTimeMinutes > startTimeMinutes) {
            endTimeMinutes - currentTimeMinutes
        } else {
            if (currentTimeMinutes >= startTimeMinutes) {
                24 * 60 - currentTimeMinutes + endTimeMinutes // Crosses midnight to the next day
            } else {
                endTimeMinutes - currentTimeMinutes // Before midnight, same day
            }
        }

        // Adjust the calendar object
        calendar.add(Calendar.MINUTE, adjustmentMinutes)
        return calendar.timeInMillis
    }

    return utcTimestampMillis
}

// calculate a datetime in the past or future while skipping over any rest periods
fun calculateOffsetDateTimeExcludingRestPeriod(
    targetDtCalendar: Calendar, offsetMinutes: Int, restPeriod: RestPeriod, direction: String
): Calendar {

    // make a copy of the target date time so we don't modify the original
    val thisTargetDtCalendar = targetDtCalendar.clone() as Calendar

    // at a minimum, the amount of time that needs to be offset based on the check period
    var minutesToOffset = offsetMinutes

    // track how many minutes were skipped for informational purposes, should either be 0 or
    //  equal to the # of minutes in the rest period?
    var skippedMinutes = 0

    val minuteStep = if (direction == "forward") 1 else -1

    // special case to check if the rest period start and end times are the same to prevent
    //  an infinite loop in the code below; assume we have no rest period in this case
    // the user shouldn't be allowed to save a rest period with the same start and end times but
    //  leave this check here just in case...
    if (restPeriod.startHour == restPeriod.endHour && restPeriod.startMinute == restPeriod.endMinute) {
        Log.d("calcPastDtExcRestPeriod", "Invalid rest period? $restPeriod")
        thisTargetDtCalendar.add(Calendar.MINUTE, minuteStep * minutesToOffset)
    } else {
        // Each iteration traverses one wall-clock minute. We classify that minute
        // as rest/active by checking isWithinRestPeriod at the START of the
        // wall-clock minute traversed (the lower bound of [t, t+1)).
        //
        // For forward (step=+1) the start is the cal value BEFORE advancing.
        // For backward (step=-1) the start is the cal value AFTER advancing
        // (advance-then-check makes the new cal equal to the lower bound).
        while (minutesToOffset > 0) {

            if (minuteStep > 0) {
                // Forward: classify by START of the upcoming minute, then advance.
                val inRest = isWithinRestPeriod(
                    thisTargetDtCalendar.get(Calendar.HOUR_OF_DAY),
                    thisTargetDtCalendar.get(Calendar.MINUTE),
                    restPeriod
                )
                thisTargetDtCalendar.add(Calendar.MINUTE, minuteStep)
                if (inRest) skippedMinutes++ else minutesToOffset--
            } else {
                // Backward: advance first; new cal is the start of the traversed minute.
                thisTargetDtCalendar.add(Calendar.MINUTE, minuteStep)
                if (!isWithinRestPeriod(
                        thisTargetDtCalendar.get(Calendar.HOUR_OF_DAY),
                        thisTargetDtCalendar.get(Calendar.MINUTE),
                        restPeriod
                )) {
                    minutesToOffset--
                } else {
                    skippedMinutes++
                }
            }
        }
    }

    // Convert the local datetime to UTC
    val utcCalendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    utcCalendar.timeInMillis = thisTargetDtCalendar.timeInMillis

    Log.d(
        "calcPastDtExcRestPeriod",
        "Returning local DT ${getDateTimeStrFromTimestamp(thisTargetDtCalendar.timeInMillis, thisTargetDtCalendar.timeZone.id)}, " +
                "${getDateTimeStrFromTimestamp(utcCalendar.timeInMillis, utcCalendar.timeZone.id)} UTC, " +
                "skipped $skippedMinutes minutes, offset minutes was $offsetMinutes"
    )

    return utcCalendar
}

// function that returns whether the given time is within the given rest period
fun isWithinRestPeriod(
    hourOfDay: Int,
    minute: Int,
    restPeriod: RestPeriod
): Boolean {
    val startHour = restPeriod.startHour
    val startMinute = restPeriod.startMinute
    val endHour = restPeriod.endHour
    val endMinute = restPeriod.endMinute

    val startTimeMinutes = startHour * 60 + startMinute
    val endTimeMinutes = endHour * 60 + endMinute
    val currentTimeMinutes = hourOfDay * 60 + minute

    return if (startTimeMinutes < endTimeMinutes) {
        currentTimeMinutes in startTimeMinutes until endTimeMinutes
    } else {
        currentTimeMinutes >= startTimeMinutes || currentTimeMinutes < endTimeMinutes
    }
}


fun getColorCompat(context: Context, @ColorRes colorResId: Int): Int {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        context.resources.getColor(colorResId, context.theme)
    } else {
        @Suppress("DEPRECATION")
        context.resources.getColor(colorResId)
    }
}

fun maskPhoneNumber(phoneNumber: String): String {
    if (phoneNumber.length <= 2) {
        return phoneNumber
    }

    val maskedPart = "*".repeat(phoneNumber.length - 2)
    return maskedPart + phoneNumber.takeLast(2)
}