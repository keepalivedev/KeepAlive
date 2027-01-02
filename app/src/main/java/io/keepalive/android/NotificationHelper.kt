package io.keepalive.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat


class AlertNotificationHelper(private val context: Context) {

    private val notificationManager: NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {

        // create a channel for each notification type
        // notification channels are only available in API 26+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {

            // the 'Are you there?' notification
            createNotificationChannel(
                AppController.ARE_YOU_THERE_NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.default_notification_channel_title),
                context.getString(R.string.default_notification_channel_description)
            )

            // the same, for when the app plays the alarm itself. a channel's sound can't
            //  be changed once it exists, and a notification can't be silenced on its own
            //  without also losing its full-screen prompt
            createNotificationChannel(
                AppController.ARE_YOU_THERE_SILENT_NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.silent_prompt_notification_channel_title),
                context.getString(R.string.silent_prompt_notification_channel_description),
                silent = true
            )

            // notification sent when an SMS Alert is sent
            createNotificationChannel(
                AppController.SMS_SENT_NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.sms_sent_notification_channel_title),
                context.getString(R.string.sms_sent_notification_channel_description)
            )

            // notification sent when a Phone Call Alert is sent
            createNotificationChannel(
                AppController.CALL_SENT_NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.call_sent_notification_channel_title),
                context.getString(R.string.call_sent_notification_channel_description)
            )

            // service notification used when an alert is being sent
            createNotificationChannel(
                AppController.ALERT_SERVICE_NOTIFICATION_CHANNEL_ID,
                context.getString(R.string.alert_service_notification_channel_title),
                context.getString(R.string.alert_service_notification_channel_description)
            )

            if (BuildConfig.INCLUDE_WEBHOOK) {
                // notification sent when a Webhook Alert is sent
                createNotificationChannel(
                    AppController.WEBHOOK_SENT_NOTIFICATION_CHANNEL_ID,
                    context.getString(R.string.webhook_sent_notification_channel_title),
                    context.getString(R.string.webhook_sent_notification_channel_description)
                )
            }
        }
    }

    companion object {
        operator fun invoke(context: Context): AlertNotificationHelper {
            return AlertNotificationHelper(context)
        }
    }

    @SuppressLint("NewApi")
    private fun createNotificationChannel(
        channelId: String,
        channelTitle: String,
        channelDesc: String,
        silent: Boolean = false
    ) {

        // ONCE THESE SETTINGS ARE SET WE CAN'T MAKE THEM MORE INTRUSIVE UNLESS WE REINSTALL
        //  THE APP ENTIRELY OR ASK THE USER TO GO INTO SETTINGS AND ADJUST THEM MANUALLY
        // ALSO, THE USER COULD COME IN AT ANY TIME AND ADJUST THE SETTINGS AND WE WOULDN'T KNOW

        // check if the channel already exists
        if (notificationManager.getNotificationChannel(channelId) != null) {
            Log.d("createNotifyChannel", "Notification channel already exists for $channelId")
            return
        }

        // this controls the notification settings for the app that can be viewed in the phone settings
        val channel = NotificationChannel(
            channelId,

            // this is what is displayed in the Notification section in the app Settings
            channelTitle,

            NotificationManager.IMPORTANCE_HIGH
        )

        // when a particular notification channel is clicked on it will display this as subtext
        channel.description = channelDesc

        // this works
        channel.setShowBadge(true)
        channel.canShowBadge()

        // couldn't seem to get this to work?
        channel.enableLights(true)
        channel.lightColor = Color.RED

        if (silent) {
            channel.setSound(null, null)
            channel.enableVibration(false)
        } else {
            // this works
            channel.enableVibration(true)
            channel.vibrationPattern = longArrayOf(100, 200, 300, 400, 500)
        }

        // Register the channel with the system
        notificationManager.createNotificationChannel(channel)

        Log.d(
            "createNotifyChannel", "Creating notification channel $channelId: " +
                    "sound: ${channel.sound}, priority ${channel.importance}, " +
                    "vibrate: ${channel.vibrationPattern}, lights: ${channel.lightColor}, " +
                    "badge: ${channel.canShowBadge()}, lockscreen: ${channel.lockscreenVisibility}"
        )

        if (!notificationManager.areNotificationsEnabled()) {
            Log.d("notificationManager", "unable to create notifications?!")
        }
    }

    fun notificationExists(notificationId: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return notificationManager.activeNotifications.any { it.id == notificationId }
        }
        return false
    }

    // the USE_FULL_SCREEN_INTENT special access only exists from API 34; below
    //  that the manifest permission is granted at install
    private fun canUseFullScreenIntent(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            notificationManager.canUseFullScreenIntent()
        } else {
            true
        }
    }

    // whether the last notification was shown. without permission for it, or with the app's
    //  notifications switched off, Android drops it without an error
    var wasPosted = false
        private set

    fun cancelNotification(notificationId: Int) {
        notificationManager.cancel(notificationId)
    }

    fun sendNotification(title: String, content: String, notificationId: Int, overwrite: Boolean = false) {
        try {
            Log.d(
                "sendNotification",
                "Sending notification: $title, $content"
            )

            // make sure we have notification permissions on Android 13+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                Log.d("sendNotification", "No notification permissions!")
                return
            }

            if (notificationExists(notificationId) && !overwrite) {
                Log.d("sendNotification", "Notification already exists!")
                return
            }

            val isAreYouThere = notificationId == AppController.ARE_YOU_THERE_NOTIFICATION_ID

            // where the app can play the prompt's sound itself, as an alarm, the
            //  notification goes out without one
            val alarm = if (isAreYouThere) AreYouThereAlarm.start(context) else null
            val appOwnedSound = alarm?.appOwned == true

            // Always try to create the PendingIntent, even during Direct Boot.
            // PendingIntent.getActivity() creates a system-level token that doesn't
            // resolve the target activity at creation time. Normally the "Are you there?"
            // notification sent during Direct Boot gets cancelled by BOOT_COMPLETED
            // (unlock = proof of activity), so this PendingIntent won't be tapped.
            // But it serves as a safety net: if BOOT_COMPLETED doesn't fire for any
            // reason, the notification persists after unlock and the PendingIntent works.
            var pendingIntent: PendingIntent? = null

            try {
                // Default tap action: open MainActivity
                val intent = if (isAreYouThere) {
                    MainActivity.createAlertCheckIntent(context)
                } else {
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                }

                // need to have FLAG_UPDATE_CURRENT or the extras won't be updated
                pendingIntent = PendingIntent.getActivity(
                    context,
                    0,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                Log.d("sendNotification", "PendingIntent created successfully (isUserUnlocked=${isUserUnlocked(context)})")
            } catch (e: Exception) {
                Log.w("sendNotification", "Failed to create PendingIntent (Direct Boot?), notification will not be tappable", e)
            }

            // get the correct channel id based on which notification id this is
            val notificationChannelId = when (notificationId) {
                AppController.ARE_YOU_THERE_NOTIFICATION_ID ->
                    if (appOwnedSound) AppController.ARE_YOU_THERE_SILENT_NOTIFICATION_CHANNEL_ID
                    else AppController.ARE_YOU_THERE_NOTIFICATION_CHANNEL_ID
                AppController.SMS_ALERT_SENT_NOTIFICATION_ID -> AppController.SMS_SENT_NOTIFICATION_CHANNEL_ID
                AppController.CALL_ALERT_SENT_NOTIFICATION_ID -> AppController.CALL_SENT_NOTIFICATION_CHANNEL_ID
                AppController.ALERT_SERVICE_NOTIFICATION_ID -> AppController.ALERT_SERVICE_NOTIFICATION_CHANNEL_ID
                AppController.WEBHOOK_ALERT_SENT_NOTIFICATION_ID -> AppController.WEBHOOK_SENT_NOTIFICATION_CHANNEL_ID
                else -> AppController.ARE_YOU_THERE_NOTIFICATION_CHANNEL_ID
            }

            // notification channels were added in API 26
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, notificationChannelId)
            } else {
                // settings are normally controlled via the channels so without them we have to
                //  set whatever we need to here
                Notification.Builder(context)
                    .setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(Notification.DEFAULT_ALL)
                    .setVibrate(longArrayOf(0, 800, 250, 800, 250, 800))
                    .setLights(Color.RED, 300, 100)
            }

            builder.setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(content)

                // recent API versions auto expand if the text is too long but older ones don't?
                // regardless, we can set this everytime and it will only expand if needed?
                .setStyle(Notification.BigTextStyle().bigText(content))

            // set the tap action if we have a valid pending intent
            if (pendingIntent != null) {
                builder.setContentIntent(pendingIntent)
            } else {
                Log.w("sendNotification", "No PendingIntent for notification $notificationId — notification will not be tappable!")
            }

            if (isAreYouThere) {
                builder
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setOngoing(true)

                    // channels decide this on API 26+, but the Zepp app reads this legacy field
                    //  and won't forward an ongoing notification to the watch below high (issue
                    //  #230). the system raises it when a full-screen intent is attached, but
                    //  that isn't always the case
                    .setPriority(Notification.PRIORITY_HIGH)


                // Don't auto dismiss just because they tapped the notification.
                // We cancel it explicitly on acknowledgement.
                builder.setAutoCancel(false)

                // Full-screen intent: when the device is locked or the screen is
                //  off, the system launches AreYouThereActivity over the keyguard
                //  instead of only posting the notification. While the device is
                //  actively in use this degrades to a heads-up notification and
                //  the window overlay covers the full-screen role instead.
                //  Gated on the same setting as the overlay and, on API 34+, on
                //  the Full Screen special access — the Play Store revokes the
                //  default grant at install for apps without an approved
                //  calling/alarm core function (issue #182).
                try {
                    val fullScreenEnabled = getAppSharedPreferences(context)
                        .getBoolean(PrefKeys.ARE_YOU_THERE_OVERLAY_ENABLED, true)

                    // a full-screen intent wakes the screen even when this user is not the one
                    //  in front, where the prompt can't be seen. the lit screen would later be
                    //  read by the check for another user being active as someone using the
                    //  device, and the alert would be skipped (issue #215)
                    val inBackgroundUser = isInBackgroundUser(context)

                    if (fullScreenEnabled && canUseFullScreenIntent() && !inBackgroundUser) {
                        val fullScreenIntent = Intent(context, AreYouThereActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            putExtra(AreYouThereActivity.EXTRA_MESSAGE, content)
                        }
                        val fullScreenPendingIntent = PendingIntent.getActivity(
                            context,
                            1,
                            fullScreenIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        builder.setFullScreenIntent(fullScreenPendingIntent, true)
                        Log.d("sendNotification", "Full-screen intent attached")
                    } else {
                        Log.d("sendNotification", "Full-screen intent not attached " +
                                "(enabled=$fullScreenEnabled, canUse=${canUseFullScreenIntent()}, " +
                                "backgroundUser=$inBackgroundUser)")
                    }
                } catch (e: Exception) {
                    // the notification itself must still go out
                    Log.w("sendNotification", "Failed to attach full-screen intent", e)
                }

            } else {
                // auto close the notification when it is touched
                builder.setAutoCancel(true)
            }

            val notification = builder.build()

            // repeat the sound until the prompt is acknowledged (which cancels it). a single
            //  sound is easy to miss over background noise
            if (isAreYouThere && !appOwnedSound) {
                notification.flags = notification.flags or Notification.FLAG_INSISTENT
            }

            // it has no sound to repeat, and without this an update pops it up again as a
            //  banner over its own full-screen prompt
            if (appOwnedSound) {
                notification.flags = notification.flags or Notification.FLAG_ONLY_ALERT_ONCE
            }

            // so the repost timer can tell which of the two is posted
            if (isAreYouThere) {
                notification.extras.putBoolean(AreYouThereAlarm.EXTRA_APP_OWNED_SOUND, appOwnedSound)
            }

            notificationManager.notify(notificationId, notification)

            // android stops the repeating sound for the shade or the next notification.
            //  and the timer looks after the alarm: it may start it where this code was
            //  not allowed to, and it checks that an alarm that was asked for is playing
            if (isAreYouThere) {
                if (alarm == AreYouThereAlarm.Start.REFUSED || AreYouThereAlarm.isStarting) {
                    AreYouThereRepost.schedule(context, AppController.ARE_YOU_THERE_ALARM_RETRY_MS)
                } else {
                    AreYouThereRepost.schedule(context)
                }

                // and the prompt has to step aside for a phone call
                AreYouThereCallPause.watch(context)
            }

            wasPosted = Build.VERSION.SDK_INT < Build.VERSION_CODES.N ||
                    notificationManager.areNotificationsEnabled()

        } catch (e: Exception) {
            Log.e("sendNotification", "Failed sending notification?!", e)
        }
    }
}