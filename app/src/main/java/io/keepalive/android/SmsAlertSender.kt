package io.keepalive.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import io.keepalive.android.receivers.SMSSentReceiver

fun getDefaultSmsSubscriptionId(context: Context): Int {
    var defaultSmsSubscriptionId = -1
    return try {

        defaultSmsSubscriptionId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        } else {
            // this isn't deprecated but docs say we should use SubscriptionManager?
            SmsManager.getDefaultSmsSubscriptionId()
        }

        // there is no reason to look at subscriptionManager.activeSubscriptionInfoList because
        //  we don't have a way to let the user choose which SIM to use and because checking it
        //  requires READ_PHONE_STATE permissions which we won't have if we are just sending SMS

        defaultSmsSubscriptionId

    } catch (e: Exception) {
        DebugLogger.d("getDefaultSmsSubId", context.getString(R.string.debug_log_failed_getting_sms_sub_id), e)
        defaultSmsSubscriptionId
    }
}

// with more than one SIM and none of them set for SMS ("Ask every time"), Android 10 and later
//  ask which one to use if the app is in the foreground and otherwise don't send the text at
//  all. nobody is there to be asked during an alert, so name a SIM instead.
// this doesn't need READ_PHONE_STATE, which we don't have if we are just sending SMS
private fun chooseSimIfNoneIsSet(context: Context, smsManager: SmsManager?): SmsManager? {
    if (smsManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return smsManager

    return try {
        // with a single SIM Android uses that one by itself
        if (smsManager.subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) return smsManager

        val telephonyManager = context.getSystemService(TelephonyManager::class.java)
        val subscriptionManager = context.getSystemService(SubscriptionManager::class.java)

        // the first SIM that is ready. if none is, as in airplane mode, still name one: then the
        //  error says that the radio is off and the text is retried for longer
        val subscriptionId = (0 until telephonyManager.phoneCount)
            .sortedByDescending { telephonyManager.getSimState(it) == TelephonyManager.SIM_STATE_READY }
            .firstNotNullOfOrNull { slot ->
                subscriptionManager.getSubscriptionIds(slot)
                    ?.firstOrNull { SubscriptionManager.isValidSubscriptionId(it) }
            } ?: return smsManager

        DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_getting_default_sms_manager_for_sub_id, subscriptionId))

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            smsManager.createForSubscriptionId(subscriptionId)
        } else {
            SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
        }
    } catch (e: Exception) {
        DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_exception_while_getting_sms_manager, e.localizedMessage), e)
        smsManager
    }
}

fun getSMSManager(context: Context): SmsManager? {
    return try {

        Log.d("sendAlertMessage", "Trying to get SMS manager using sub id")

        // the subscription id is unique to a SIM card and is basically
        //  the order in which SIMs were used in a given device (1,2,3,etc)
        // https://developer.android.com/identity/user-data-ids#accounts
        val subscriptionId = getDefaultSmsSubscriptionId(context)

        Log.d("sendAlertMessage", "Got default sub id: $subscriptionId")

        // it seems that non-standard android phones that are on SDK < 31
        //  cannot use context.getSystemService(SmsManager::class.java) at all?? seems to
        //  throw errors on Xiaomi and OnePlus devices...
        // https://issuetracker.google.com/issues/242889550
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {

                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_getting_sms_manager_with_context))
                chooseSimIfNoneIsSet(context, context.getSystemService(SmsManager::class.java))
            } else {

                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_getting_sms_manager_with_sub_id, subscriptionId))
                context.getSystemService(SmsManager::class.java).createForSubscriptionId(subscriptionId)
            }

        } else {
            if (subscriptionId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_getting_default_sms_manager))

                // the deprecation details here have good info on the single vs multi-sim situations
                chooseSimIfNoneIsSet(context, SmsManager.getDefault())

            } else {
                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_getting_default_sms_manager_for_sub_id, subscriptionId))

                // this actually still seemed to work when passing -1 as the subscription id...
                SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            }
        }
    } catch (e: Exception) {
        DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_exception_while_getting_sms_manager, e.localizedMessage), e)

        // if the above fails default to the normal method of getting the SMS manager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            SmsManager.getDefault()
        }
    }
}

// tell the user that a text failed. every alert that fails is shown again, also when an earlier
//  one is still there, but only once: not for each contact or each time it is sent again.
// [alertAt] tells the alerts apart. the last few are saved because the results of test alerts
//  can overlap, and where a retry before the first unlock can read them
@Synchronized
fun notifySmsFailure(context: Context, alertAt: Long, title: String, text: String, notificationId: Int) {
    val notified = getNotifiedSmsFailures(context)
    if (alertAt.toString() in notified) return

    // only counts when it was really shown, otherwise the next failure tries again
    val notificationHelper = AlertNotificationHelper(context)
    notificationHelper.sendNotification(title, text, notificationId, overwrite = true)
    if (notificationHelper.wasPosted) {
        saveNotifiedSmsFailures(context, (notified + alertAt.toString()).takeLast(10))
    }
}

// every text went through after all. if another one of the same alert fails then that is news
@Synchronized
fun cancelSmsFailure(context: Context, alertAt: Long) {
    saveNotifiedSmsFailures(context, getNotifiedSmsFailures(context) - alertAt.toString())
    AlertNotificationHelper(context).cancelNotification(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID)
}

// a restart removes every notification, so an alert that still fails has to be shown again. the
//  app is told about a restart before the first unlock and after it, and one that is there by
//  then was shown in between
@Synchronized
fun forgetNotifiedSmsFailures(context: Context) {
    if (AlertNotificationHelper(context)
            .notificationExists(AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID)) return
    saveNotifiedSmsFailures(context, emptyList())
}

private fun getNotifiedSmsFailures(context: Context): List<String> =
    getDeviceProtectedPreferences(context)
        .getString(PrefKeys.SMS_FAILURE_NOTIFIED_ALERTS, null)?.split(",").orEmpty()

private fun saveNotifiedSmsFailures(context: Context, alerts: List<String>) {
    getDeviceProtectedPreferences(context).edit(commit = true) {
        putString(PrefKeys.SMS_FAILURE_NOTIFIED_ALERTS, alerts.joinToString(","))
    }
}

class AlertMessageSender @JvmOverloads constructor(
    private val context: Context,
    // Injectable for tests. Default resolves the real SmsManager so production
    // callers don't need to care. Pass null or a mock from unit tests.
    private val smsManager: SmsManager? = getSMSManager(context)
) {

    companion object {
        // the most UTF-16 units that fit one part of a multipart SMS in any encoding. a UCS-2
        //  part holds 67 and carriers without EMS support take 1 more for the page number
        private const val MAX_FALLBACK_SMS_PART_LENGTH = 66
    }

    private val prefs = getAppSharedPreferences(context)
    private val smsContacts: MutableList<SMSEmergencyContactSetting> = loadJSONSharedPreference(prefs,
        "PHONE_NUMBER_SETTINGS")

    init {

        // if this is an emulator or if the device doesn't have an active SIM plan this can be null
        if (smsManager == null) {
            DebugLogger.d("AlertMessageSender", context.getString(R.string.debug_log_failed_getting_sms_manager))

        } else {
            Log.d("AlertMessageSender", "Got SMS manager: $smsManager. " +
                    "subscriptionId is ${smsManager.subscriptionId}")

            Log.d("AlertMessageSender", "Loaded ${smsContacts.size} SMS contacts")

            // other stuff we could check but as long as the smsManager isn't null then we should
            //  still try to send the SMS to reduce the chances of mistakenly preventing an alert
            //  from being sent
            /*
            val telephonyManager = getSystemService(TELEPHONY_SERVICE) as TelephonyManager

            // returns false on a phone without a SIM
            val isSimReady = telephonyManager.simState == TelephonyManager.SIM_STATE_READY

            // this is just whether the phone has a modem?
            val hasTelephony = packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

            // anything other than 0 means there is a cell network available?
            val networkType = if (ActivityCompat.checkSelfPermission(
                    this,
                    Manifest.permission.READ_PHONE_STATE
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                telephonyManager.networkType
            } else {
                -1
            }
            Log.d(tag, "isSimReady: $isSimReady, hasTelephony: $hasTelephony, networkType: $networkType")
            */
        }
    }

    // [alertAt] is when the alert was triggered. without it this is a test alert, which is not
    //  sent again when it fails because the user is there to see that
    fun sendAlertMessage(testWarningMessage: String = "", alertAt: Long? = null) {

        // each test alert counts as an alert of its own
        val failureAlertAt = alertAt ?: System.currentTimeMillis()

        if (smsManager == null) {
            // if smsManager is null we can't send SMS so send a notification to let the user know
            notifySmsFailure(
                context, failureAlertAt,
                context.getString(R.string.sms_service_failure_notification_title),
                context.getString(R.string.sms_service_failure_notification_text),
                AppController.SMS_ALERT_SENT_NOTIFICATION_ID
            )
            return
        }

        DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_sending_alert_sms))

        val contactsToText = mutableListOf<SMSEmergencyContactSetting>()
        for (contact in smsContacts) {
            if (!contact.isEnabled) continue
            if (contact.phoneNumber.isEmpty()) {
                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_sms_phone_blank))
                continue
            }
            contactsToText.add(contact)
        }

        if (alertAt != null) {
            send(AlertSmsQueue.add(context, alertAt,
                contactsToText.map { it.phoneNumber to smsContactAlertMessage(context, it) }))
            return
        }

        // Now actually send the messages.
        for (contact in contactsToText) {

            DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_sending_text_message_to, maskPhoneNumber(contact.phoneNumber)))

            try {

                // if there is a test message, send it first
                if (testWarningMessage != "") {
                    DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_sending_warning_sms, maskPhoneNumber(contact.phoneNumber)))

                    // don't include a sentIntent for the test message
                    sendSms(smsManager, contact.phoneNumber, testWarningMessage)
                }

                sendSms(smsManager, contact.phoneNumber, smsContactAlertMessage(context, contact)) { sentIntent(failureAlertAt) }

            } catch (e: Exception) {
                DebugLogger.d("sendAlertMessage", context.getString(R.string.debug_log_failed_sending_sms, maskPhoneNumber(contact.phoneNumber), e.localizedMessage), e)

                // if we failed while sending the SMS then send a notification
                //  to let the user know
                notifySmsFailure(
                    context, failureAlertAt,
                    context.getString(R.string.sms_alert_failure_notification_title),
                    context.getString(R.string.sms_alert_failure_notification_text),
                    AppController.SMS_ALERT_SENT_NOTIFICATION_ID
                )
            }
        }
    }

    /**
     * Send texts from the queue. Their results are recorded there by [SMSSentReceiver], so that
     * the ones that fail are sent again.
     */
    fun send(texts: List<AlertSmsAttempt>) {
        for (sms in texts) {
            DebugLogger.d("send", context.getString(R.string.debug_log_sending_text_message_to, maskPhoneNumber(sms.phoneNumber)))

            try {
                val manager = smsManager ?: throw IllegalStateException("There is no SMS manager")

                sendSms(manager, sms.phoneNumber, sms.message) { parts -> sentIntent(sms.alertAt, sms, parts) }

            } catch (e: Exception) {
                DebugLogger.d("send", context.getString(R.string.debug_log_failed_sending_sms, maskPhoneNumber(sms.phoneNumber), e.localizedMessage), e)

                notifySmsFailure(
                    context, sms.alertAt,
                    context.getString(R.string.sms_alert_failure_notification_title),
                    context.getString(R.string.sms_alert_failure_notification_text),
                    AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID
                )

                // Android won't report anything for this one
                AlertSmsQueue.onResult(context, sms.alertAt, sms.index, sms.attempt, parts = 1,
                    resultCode = SmsManager.RESULT_ERROR_GENERIC_FAILURE)
            }
        }
    }

    // what Android sends the result to. the receiver is in the manifest, so it gets there
    //  even if the app isn't running anymore by then
    private fun sentIntent(alertAt: Long, sms: AlertSmsAttempt? = null, parts: Int = 1): PendingIntent {
        val intent = Intent(context, SMSSentReceiver::class.java)
        intent.putExtra(SMSSentReceiver.EXTRA_ALERT_AT, alertAt)

        // the extras alone don't make it a different pending intent
        intent.data = "keepalive-sms:$alertAt/${sms?.index}/${sms?.attempt}".toUri()

        if (sms != null) {
            intent.putExtra(SMSSentReceiver.EXTRA_INDEX, sms.index)
            intent.putExtra(SMSSentReceiver.EXTRA_ATTEMPT, sms.attempt)
            intent.putExtra(SMSSentReceiver.EXTRA_PARTS, parts)
        }

        return PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun sendLocationAlertMessage(locationStr: String, alertAt: Long? = null) {
        if (smsManager == null) {
            return
        }
        Log.d("sendLocationAlertMsg", "Sending location alert SMS! loc string is $locationStr")

        if (alertAt != null) {
            val contacts = smsContacts.filter {
                it.isEnabled && it.phoneNumber != "" && it.includeLocation
            }
            send(AlertSmsQueue.add(context, alertAt,
                contacts.map { it.phoneNumber to locationStr }, isLocation = true))
            return
        }

        // iterate through the contacts and send 1 or 2 SMS messages to each
        for (contact in smsContacts) {

            // if the contact is disabled then skip it
            if (!contact.isEnabled) {
                continue
            }

            // this shouldn't ever happen but just in case...
            if (contact.phoneNumber != "") {

                try {

                    // if enabled, send the location details
                    if (contact.includeLocation) {

                        DebugLogger.d("sendLocationAlertMsg", context.getString(R.string.debug_log_sending_location_message_to, maskPhoneNumber(contact.phoneNumber)))

                        // send the location message
                        sendSms(smsManager, contact.phoneNumber, locationStr)
                    }

                } catch (e: Exception) {
                    DebugLogger.d("sendLocationAlertMsg", context.getString(R.string.debug_log_failed_sending_location_sms, maskPhoneNumber(contact.phoneNumber)), e)
                }

            } else {
                DebugLogger.d("sendLocationAlertMsg", context.getString(R.string.debug_log_sms_phone_blank))
            }
        }
        Log.d( "sendLocationAlertMsg", "Done sending location alert messages")
    }

    // on some devices divideMessage needs READ_PHONE_STATE for UCS-2 text over 70 characters
    //  and throws without it. we don't ask for that permission and an alert shouldn't depend
    //  on it, only divideMessage needs it and not the sending, so split the message here instead
    private fun divideSms(manager: SmsManager, message: String): ArrayList<String> {
        return try {
            manager.divideMessage(message)
        } catch (e: Exception) {
            val messageParts = splitSms(message)
            DebugLogger.d("divideSms", context.getString(R.string.debug_log_splitting_sms_without_android, messageParts.size), e)
            messageParts
        }
    }

    private fun splitSms(message: String): ArrayList<String> {
        val messageParts = ArrayList<String>()
        var start = 0

        while (start < message.length) {
            var end = minOf(start + MAX_FALLBACK_SMS_PART_LENGTH, message.length)

            // an emoji is 2 UTF-16 units, don't leave half of it in each part
            if (end < message.length && message[end - 1].isHighSurrogate()) {
                end--
            }

            messageParts.add(message.substring(start, end))
            start = end
        }
        return messageParts
    }

    // one character outside the GSM 7-bit alphabet lowers the limit for a single SMS from
    //  160 to 70, and sendTextMessage drops an oversized message without throwing, so
    //  even a message that looks short has to go through divideMessage.
    // without a [sentIntent], which is given the number of parts, the result isn't reported
    private fun sendSms(
        manager: SmsManager, phoneNumber: String, message: String, sentIntent: ((parts: Int) -> PendingIntent)? = null
    ) {
        val messageParts = divideSms(manager, message)

        // there is a result for each part, they all go to the same pending intent
        val sentPI = sentIntent?.invoke(messageParts.size)

        // only use sendMultipartTextMessage if there is more than 1 part
        if (messageParts.size > 1) {
            DebugLogger.d("sendSms", context.getString(R.string.debug_log_sending_multipart_sms, messageParts.size))

            val sentPIList = sentPI?.let { pi -> ArrayList(messageParts.map { pi }) }
            manager.sendMultipartTextMessage(phoneNumber, null, messageParts, sentPIList, null)
        } else {
            DebugLogger.d("sendSms", context.getString(R.string.debug_log_sending_single_sms))

            manager.sendTextMessage(phoneNumber, null, message, sentPI, null)
        }
    }
}
