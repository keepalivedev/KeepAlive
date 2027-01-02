package io.keepalive.android

import android.app.ActivityManager
import android.content.Context
import androidx.appcompat.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.text.Html
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.content.PackageManagerCompat
import androidx.core.content.UnusedAppRestrictionsConstants
import androidx.core.content.edit
import androidx.core.net.toUri
import com.google.common.util.concurrent.ListenableFuture
import io.keepalive.android.databinding.ActivityMainBinding
import java.util.Locale
import java.util.TimeZone


class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var sharedPrefs: SharedPreferences

    private val tag = this.javaClass.name

    // the pass over the missing permissions started by the Grant Permissions button, and
    //  whether the user has just been sent off to grant one of them. when they come back
    //  the next one is requested, so the requests appear one after another
    private var permissionRequests: PermissionManager? = null
    private var continuePermissionRequests = false

    // whatever takes the alarm away also ends the process, so restoring it once is enough
    private var alarmRestored = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // boiler plate stuff to create the view and action bar
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        // load the preferences
        sharedPrefs = getAppSharedPreferences(this.applicationContext)

        // pick up a pass over the missing permissions that was under way when the
        //  activity was recreated, which rotating the device on a settings page does
        savedInstanceState?.getStringArrayList(STATE_PERMISSIONS_ASKED)?.let {
            permissionRequests = newPermissionRequests(it.toMutableSet())
            continuePermissionRequests =
                savedInstanceState.getBoolean(STATE_CONTINUE_PERMISSION_REQUESTS)
        }

        Log.d(tag, "KeepAlive onCreate")

        // don't need to do anything else here, onResume also gets called...
    }

    override fun onResume() {
        super.onResume()

        Log.d(tag, "onResume, updating text views and checking permissions")

        // without usage access no activity is ever found, so the contacts would get an alert
        //  while the phone is in use. a restored phone has to grant it again, which is why
        //  this is here: it also has to run when the user comes back from doing that
        if (!alarmRestored && PermissionManager(this, this).checkUsageStatsPermissions(false)) {
            alarmRestored = true
            AlarmRecovery.restoreOnAppOpened(this)
        }

        // Safety net: if an "Are you there?" notification was posted during Direct Boot
        // and BOOT_COMPLETED failed to re-post it with a working PendingIntent (race
        // condition, process death, etc.), the user may have opened the app manually.
        // Check the flag and treat it as an acknowledgement.
        checkDirectBootNotificationPending()

        val needPermissions = PermissionManager(this, this).checkNeedAnyPermissions()
        updateMainContent(needPermissions)

        if (continuePermissionRequests) {
            continuePermissionRequests = false
            requestNextPermission()
        }
    }

    // someone is there, so the last alert doesn't have to be sent anymore. not in onResume(),
    //  which also runs when a call or a notification lights up a phone without a lock screen
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            AlertSmsQueue.stop(this)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        permissionRequests?.let {
            outState.putStringArrayList(STATE_PERMISSIONS_ASKED, ArrayList(it.asked))
            outState.putBoolean(STATE_CONTINUE_PERMISSION_REQUESTS, continuePermissionRequests)
        }
    }

    // a pass over the missing permissions: it carries on when the user comes back from a
    //  request, and straight away when they cancel one
    private fun newPermissionRequests(asked: MutableSet<String> = mutableSetOf()) =
        PermissionManager(
            this,
            this,
            onRequestLaunched = { continuePermissionRequests = true },
            onRequestCancelled = { requestNextPermission() },
            asked = asked
        )

    // ask for the next missing permission of the current pass, if there is one
    private fun requestNextPermission() {
        val haveAllPerms = permissionRequests?.checkHavePermissions() ?: return

        // if we don't actually need any more then hide the permissions button
        adjustPermissionsComponents(!haveAllPerms)

        // unused app restrictions would take the permissions away again later, so
        //  finish setup by asking for those to be turned off
        if (haveAllPerms) {
            val future: ListenableFuture<Int> =
                PackageManagerCompat.getUnusedAppRestrictionsStatus(this)

            future.addListener(
                {
                    when (val status = future.get()) {
                        UnusedAppRestrictionsConstants.API_30_BACKPORT,
                        UnusedAppRestrictionsConstants.API_30,
                        UnusedAppRestrictionsConstants.API_31 -> requestDisableAppRestrictions(status)
                    }
                },
                ContextCompat.getMainExecutor(this)
            )
        }
    }

    /**
     * If a Direct Boot "Are you there?" notification is still pending, treat the
     * user opening the app as an implicit acknowledgement — they're clearly alive.
     */
    private fun checkDirectBootNotificationPending() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return

        try {
            val devicePrefs = getDeviceProtectedPreferences(this)
            val pending = devicePrefs.getBoolean(PrefKeys.DIRECT_BOOT_NOTIFICATION_PENDING, false)
            if (pending) {
                Log.d(tag, "Direct Boot notification still pending — user opened app manually, acknowledging")
                DebugLogger.d(tag, getString(R.string.debug_log_direct_boot_notification_pending_app_open))

                AcknowledgeAreYouThere.acknowledge(this)

                // show the user that the alert was cancelled
                binding.root.findViewById<TextView>(R.id.textviewMonitoringMessage).text =
                    getString(R.string.activity_notification_message)
            }
        } catch (e: Exception) {
            Log.e(tag, "Error checking Direct Boot notification flag", e)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        // Inflate the menu; this adds items to the action bar if it is present.
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        // Handle action bar item clicks here. The action bar will
        // automatically handle clicks on the Home/Up button, so long
        // as you specify a parent activity in AndroidManifest.xml.
        return when (item.itemId) {

            // launch the settings activity
            R.id.action_settings -> {
                val i = Intent(this, SettingsActivity::class.java)
                this.startActivity(i)
                true
            }

            // launch the log display activity
            R.id.action_logdisplay -> {
                val i = Intent(this, LogDisplayActivity::class.java)
                this.startActivity(i)
                true
            }

            // show an About dialog with information about the app
            R.id.action_about -> {

                // fill in the build version
                val messageStr = String.format(
                    getString(R.string.about_message_content),
                    BuildConfig.VERSION_NAME
                )

                // use HTML to make the formatting easier...
                val htmlMessage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    Html.fromHtml(messageStr, Html.FROM_HTML_MODE_LEGACY)
                } else {
                    @Suppress("DEPRECATION")
                    Html.fromHtml(messageStr)
                }

                val dialog = AlertDialog.Builder(this, R.style.AlertDialogTheme)
                    .setTitle(getString(R.string.about_dialog_title))
                    .setMessage(htmlMessage)
                    .setPositiveButton(getString(R.string.close), null)
                    .show()

                val dialogMessage = dialog.findViewById<TextView>(android.R.id.message)

                // make the link clickable
                dialogMessage?.movementMethod = LinkMovementMethod.getInstance()
                dialogMessage?.textSize = 18f

                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        Log.d(
            tag,
            "requestCode: $requestCode, permissions: ${permissions.contentToString()}, grantResults: ${grantResults.contentToString()}"
        )

        // if a permission was permanently denied the system dialog won't appear
        //  anymore, so route the user to the app's settings page instead of
        //  silently no-op'ing the request. that dialog goes through the pass in
        //  progress, which carries on once the user has dealt with it
        val permissionManager = permissionRequests ?: PermissionManager(this, this)
        if (permissionManager.handlePermissionResult(permissions, grantResults)) {
            continuePermissionRequests = false
        }

        // don't really need to check whether the permissions were granted or not?
        //  just check all of the permissions and hide the button appropriately
        adjustPermissionsComponents(PermissionManager(this, this).checkNeedAnyPermissions())
    }

    private fun updateMainContent(needPermissions: Boolean) {

        // check whether we have any permissions left to request and, if not, hide
        //  the permissions button and set a message
        adjustPermissionsComponents(needPermissions)

        // so that the notification doesn't say something else than this screen
        takeBackSimWarning(this)

        // update the text views and buttons based on preferences
        updateStatusTextViews(needPermissions)
        updateTestAlertTextViews(needPermissions)
        configureButtons()

        // this should go after we update the text views because, depending on whats in the extras,
        //  we may be updating some of the text views
        Log.d(tag, "extras are ${intent.extras}")

        // check the intent extras and update the views accordingly
        checkExtras(intent.extras)

    }

    // set onClick listeners for the buttons on the main page
    private fun configureButtons() {

        // listener for the permissions button
        binding.permissionsButton.setOnClickListener { _ ->

            // start a new pass over the missing permissions
            permissionRequests = newPermissionRequests()
            requestNextPermission()
        }

        // listener for the Check App Restrictions button (only visible if app restrictions are enabled)
        val checkAppRestrictionsButton: Button = findViewById(R.id.buttonCheckAppRestriction)
        checkAppRestrictionsButton.setOnClickListener { _ ->

            // the "Restricted" battery setting lives on the app's own settings page and
            //  has no hibernation-style dialog to route through (issue #194)
            if (isBackgroundRestricted(this)) {
                openAppSettings()
                return@setOnClickListener
            }

            val future: ListenableFuture<Int> =
                PackageManagerCompat.getUnusedAppRestrictionsStatus(this)

            // check the current app restrictions status and pass the result to the callback
            future.addListener(
                { requestDisableAppRestrictions(future.get()) },
                ContextCompat.getMainExecutor(this)
            )
        }

        // listener for the Test Alert SMS button
        val testAlertSmsButton: Button = findViewById(R.id.buttonTestAlertSms)

        // make sure it clickable (in case it was previously disabled)
        testAlertSmsButton.isClickable = true
        testAlertSmsButton.setOnClickListener { _ ->

            // build a dialog so that the user can confirm the test alert before sending
            showTestAlertSMSDialog(testAlertSmsButton)
        }

        // listener for the Test Alert Call button
        val testAlertCallButton: Button = findViewById(R.id.buttonTestAlertCall)
        testAlertCallButton.isClickable = true
        testAlertCallButton.setOnClickListener { _ ->

            testAlertCallButton.isClickable = false

            makeAlertCall(this)
        }

        // listener for the restart monitoring button; this button will not always be visible
        val restartMonitoringButton: Button = findViewById(R.id.buttonRestartMonitoring)
        restartMonitoringButton.isClickable = true
        restartMonitoringButton.setOnClickListener { _ ->

            restartMonitoringButton.isClickable = false

            // set the alarm
            val checkPeriodHours = sharedPrefs.getString(PrefKeys.TIME_PERIOD_HOURS, "12")?.toFloatOrNull() ?: 12f
            val restPeriods: MutableList<RestPeriod> = loadJSONSharedPreference(sharedPrefs,PrefKeys.REST_PERIODS)

            // if they are hitting the restart button then use now as the last activity time
            setAlarm(this, System.currentTimeMillis(), (checkPeriodHours * 60).toInt(), "periodic", restPeriods)

            // wait a second for the alarm to be set and then update the text views
            Handler(Looper.getMainLooper()).postDelayed({

                // the button to restart monitoring shows whether or not permissions are
                //  missing, so check instead of showing monitoring as healthy regardless
                updateStatusTextViews(PermissionManager(this, this).checkNeedAnyPermissions())
            }, 1000)
        }
    }

    private fun showTestAlertSMSDialog(testAlertSmsButton: Button) {

        // build a custom dialog layout for the test alert confirmation
        val dialogView = layoutInflater.inflate(R.layout.dialog_test_alert_confirmation, null)
        val messageTextView = dialogView.findViewById<TextView>(R.id.testConfirmationDialogMessage)
        val proceedMessageTextView = dialogView.findViewById<TextView>(R.id.testProceedConfirmationDialogMessage)
        val switchSendWarning = dialogView.findViewById<SwitchCompat>(R.id.switchSendWarning)
        val editTextWarningMessage = dialogView.findViewById<EditText>(R.id.editTextWarningMessage)
        val warningMessageLayout = dialogView.findViewById<LinearLayout>(R.id.warningMessageLayout)

        // load the status of the warning message checkbox
        val warningMessageEnabled = sharedPrefs.getBoolean(PrefKeys.TEST_ALERT_SEND_WARNING, false)
        switchSendWarning.isChecked = warningMessageEnabled

        // if they saved a custom message use that
        val testAlertSMSMessage = sharedPrefs.getString(PrefKeys.TEST_ALERT_WARNING_SMS_MESSAGE, "")
        if (testAlertSMSMessage != "") {
            editTextWarningMessage.setText(testAlertSMSMessage)
        } else {

            // otherwise set default warning message
            editTextWarningMessage.setText(getString(R.string.test_alert_sms_default_message))
        }

        // Initially set visibility based on checkbox state
        warningMessageLayout.visibility = if (switchSendWarning.isChecked) View.VISIBLE else View.GONE

        fun buildProceedSMSCountMessage(messageCount: Int): Spanned {

            val proceedMessage = resources.getQuantityString(
                R.plurals.test_alert_confirmation_message_with_count, messageCount, messageCount)

            // deal with fromHtml deprecation
            val formattedProceedMessage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(proceedMessage, Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                Html.fromHtml(proceedMessage)
            }
            return formattedProceedMessage
        }

        // get the SMS contact phone numbers as a csv string
        val phoneNumberStr = getSMSContactString()
        messageTextView.text = getString(R.string.test_sms_configured_contacts_message, phoneNumberStr)

        // get the message count based on the enabled contacts and whether they have location
        val messageCount = getSMSMessageCount(switchSendWarning.isChecked)

        // set the message for the initial dialog load
        proceedMessageTextView.text = buildProceedSMSCountMessage(messageCount)

        // Show/hide warningMessageLayout based on switch state
        switchSendWarning.setOnCheckedChangeListener { _, isChecked ->
            warningMessageLayout.visibility = if (isChecked) View.VISIBLE else View.GONE

            // get the message count based on the enabled contacts and whether they have location
            val msgCount = getSMSMessageCount(switchSendWarning.isChecked)

            // recalculate the message count when the warning message is enabled/disabled
            proceedMessageTextView.text = buildProceedSMSCountMessage(msgCount)
        }

        AlertDialog.Builder(this, R.style.AlertDialogTheme)
            .setView(dialogView)
            .setTitle(getString(R.string.test_alert_confirmation_title))
            .setPositiveButton(getString(R.string.confirm)) { _, _ ->

                // make it unclickable so we don't fire this more than once at a time
                testAlertSmsButton.isClickable = false

                // disable it to make it evident that the button won't work
                testAlertSmsButton.isEnabled = false

                // save the status of the warning message checkbox
                sharedPrefs.edit {
                    putBoolean(PrefKeys.TEST_ALERT_SEND_WARNING, switchSendWarning.isChecked)
                }

                // if the message isn't still the default message then save it to shared prefs
                if (editTextWarningMessage.text.toString() != getString(R.string.test_alert_sms_default_message)) {
                    sharedPrefs.edit {
                        putString(PrefKeys.TEST_ALERT_WARNING_SMS_MESSAGE, editTextWarningMessage.text.toString())
                    }
                }

                // if the switch is checked then include the warning message to send
                val warningMessage = if (switchSendWarning.isChecked) editTextWarningMessage.text.toString() else ""

                val alertSender = AlertMessageSender(this)

                // send the configured alert message
                alertSender.sendAlertMessage(testWarningMessage = warningMessage)

                // if location is enabled, try to get that and then send the message
                if (sharedPrefs.getBoolean(PrefKeys.LOCATION_ENABLED, false)) {

                    val locationHelper = LocationHelper(this) { _, locationResult ->
                        alertSender.sendLocationAlertMessage(locationResult.formattedLocationString)

                        // re-enable the buttons after sending the location message
                        runOnUiThread {
                            testAlertSmsButton.isEnabled = true
                            testAlertSmsButton.isClickable = true
                        }
                    }
                    locationHelper.getLocationAndExecute()
                } else {

                    // re-enable the buttons after sending the alert message
                    testAlertSmsButton.isEnabled = true
                    testAlertSmsButton.isClickable = true
                }
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // show or hide the 'Grant Permissions' button depending
    //  on whether or not there we still need permissions
    private fun adjustPermissionsComponents(needPermissions: Boolean) {

        if (needPermissions) {
            binding.permissionsButton.show()

        } else {
            binding.permissionsButton.hide()
        }
    }

    /*
    4 situations, unused components will be hidden
    monitoring active - monitoringStatusTextView and monitoringMessageTextView
    monitoring inactive - buttonRestartMonitoring and monitoringMessageTextView
    monitoring not possible - monitoringStatusTextView and monitoringMessageTextView
    monitoring impaired - monitoringStatusTextView and monitoringMessageTextView and checkAppRestrictionsButton
     */
    // based on the preferences, update the text views on the main page and which
    //  views and buttons are displayed
    private fun updateStatusTextViews(needPerms: Boolean) {

        val alarmTimestamp = sharedPrefs.getLong(PrefKeys.NEXT_ALARM_TIMESTAMP, -1)
        val isEnabled = sharedPrefs.getBoolean(PrefKeys.ENABLED, false)

        // the message will always be visible
        val monitoringMessageTextView =
            binding.root.findViewById<TextView>(R.id.textviewMonitoringMessage)

        // either the status text or the restart button will be shown
        val monitoringStatusTextView =
            binding.root.findViewById<TextView>(R.id.textviewMonitoringStatus)
        val restartMonitoringButton =
            binding.root.findViewById<Button>(R.id.buttonRestartMonitoring)

        monitoringStatusTextView.textSize = 24F
        monitoringStatusTextView.setTypeface(null, Typeface.BOLD)

        // this should only happen the first time the app is run or if the user has disabled it
        if (alarmTimestamp == -1L || !isEnabled) {
            DebugLogger.d(tag, getString(R.string.debug_log_no_alarm_or_monitoring_disabled))

            // set a big red message indicating that monitoring is not active
            monitoringStatusTextView.text = getString(R.string.monitoring_disabled_title)
            monitoringStatusTextView.setTextColor(
                getColorCompat(this, R.color.monitoringInActive)
            )
            monitoringMessageTextView.text = getString(R.string.monitoring_disabled_message)

        } else {

            // convert to system timezone when displaying to the user
            val alarmDtStr = getDateTimeStrFromTimestamp(alarmTimestamp, TimeZone.getDefault().id)

            DebugLogger.d(tag, getString(R.string.debug_log_current_alarm_time, alarmDtStr))

            // if the time is positive then there is an active alarm so let
            //  the user know that the monitoring is enabled
            if (alarmTimestamp - System.currentTimeMillis() > 0) {

                // hide the button to restart monitoring and show the status text
                restartMonitoringButton.visibility = View.INVISIBLE
                monitoringStatusTextView.visibility = View.VISIBLE

                var checkPeriodHours = sharedPrefs.getString(PrefKeys.TIME_PERIOD_HOURS, "12")?.toFloatOrNull() ?: 12f
                checkPeriodHours =
                    maxOf(checkPeriodHours, AppController.LAST_ACTIVITY_MAX_PERIOD_CHECK_HOURS)

                val appsToMonitor: MutableList<MonitoredAppDetails> = loadJSONSharedPreference(
                    sharedPrefs,"APPS_TO_MONITOR")

                // as a sanity check, look back either 48 hours or, if the user has set a
                //  longer time period, use that instead
                val lastInteractiveEvent = getLastDeviceActivity(
                    this,
                    (System.currentTimeMillis() - (checkPeriodHours * 1000 * 60 * 60)).toLong(),
                    appsToMonitor.map { it.packageName }
                )

                // if we haven't found any events then the user probably doesn't have a lock screen
                //  and the app isn't going to work
                if (lastInteractiveEvent == null) {
                    DebugLogger.d(tag, getString(R.string.debug_log_no_events_found_lock_screen))

                    // set a big red message indicating that we can't enable monitoring
                    monitoringStatusTextView.text =
                        getString(R.string.monitoring_no_activity_detected_title)
                    monitoringStatusTextView.setTextColor(
                        getColorCompat(
                            this,
                            R.color.monitoringInActive,
                        )
                    )

                    // and a message indicating why
                    monitoringMessageTextView.text = String.format(
                        getString(R.string.monitoring_no_activity_detected_message),
                        checkPeriodHours.toString()
                    )

                } else {

                    // if we still need permissions then show a message indicating that
                    if (needPerms) {
                        Log.d(tag, "Still need some permissions, making sure user is aware..")

                        // a missing SMS permission means no SMS alert can go out, which
                        //  the user has to be told in so many words
                        val smsMissing = smsPermissionMissing(this, sharedPrefs)

                        monitoringStatusTextView.text = getString(
                            if (smsMissing) {
                                R.string.monitoring_sms_permission_required_title
                            } else {
                                R.string.monitoring_permissions_required_title
                            }
                        )
                        monitoringStatusTextView.setTextColor(
                            getColorCompat(this, R.color.monitoringImpaired)
                        )
                        monitoringMessageTextView.text = getString(
                            if (smsMissing) {
                                R.string.monitoring_sms_permission_required_message
                            } else {
                                R.string.monitoring_permissions_required_message
                            }
                        )

                    } else if (!hasActiveAlertChannel(sharedPrefs)) {

                        // monitoring is running but there is no enabled contact (or
                        //  webhook) so no alert could actually be delivered - don't
                        //  show a reassuring green state (issue #187)
                        DebugLogger.d(tag, getString(R.string.debug_log_no_alert_channel))

                        monitoringStatusTextView.text =
                            getString(R.string.monitoring_no_recipient_title)
                        monitoringStatusTextView.setTextColor(
                            getColorCompat(this, R.color.monitoringImpaired)
                        )
                        monitoringMessageTextView.text =
                            getString(R.string.monitoring_no_recipient_message)

                    } else if (hasEnabledSmsContact(sharedPrefs) && canSimSendSms(this) == false) {

                        // everything else on the phone can keep working over wi-fi, so the
                        //  user may not notice by themselves (issue #260)
                        DebugLogger.d(tag, getString(R.string.debug_log_no_usable_sim))

                        monitoringStatusTextView.text =
                            getString(R.string.monitoring_no_usable_sim_title)
                        monitoringStatusTextView.setTextColor(
                            getColorCompat(this, R.color.monitoringImpaired)
                        )
                        monitoringMessageTextView.text =
                            getString(R.string.monitoring_no_usable_sim_message)

                    } else if (locationNeededButDisabled(this, sharedPrefs)) {

                        // a contact or the webhook includes location but the device's
                        //  location services are off, so the alert would only carry the
                        //  "unable to determine location" fallback - warn here rather
                        //  than let the recipient find out (issue #213)
                        DebugLogger.d(tag, getString(R.string.debug_log_location_services_disabled))

                        monitoringStatusTextView.text =
                            getString(R.string.monitoring_location_disabled_title)
                        monitoringStatusTextView.setTextColor(
                            getColorCompat(this, R.color.monitoringImpaired)
                        )
                        monitoringMessageTextView.text =
                            getString(R.string.monitoring_location_disabled_message)

                    } else {
                        Log.d(tag, "Don't need any permissions, we are all set?!")

                        // minutes until the next activity check, shown in a
                        //  friendly format without a leading zero-hours unit
                        val minutesUntilCheck =
                            (alarmTimestamp - System.currentTimeMillis()) / 1000 / 60

                        // set a big green message indicating that monitoring is active
                        monitoringStatusTextView.text = getString(R.string.monitoring_active_title)
                        monitoringStatusTextView.setTextColor(
                            getColorCompat(this,R.color.monitoringActive)
                        )

                        // set the message to show the last detected activity and when the next check is
                        monitoringMessageTextView.text = String.format(
                            getString(R.string.monitoring_active_message),
                            formatLastActivityTimestamp(this, lastInteractiveEvent.timeStamp),
                            formatCountdown(this, minutesUntilCheck)
                        )

                        // check whether app restrictions are enabled and adjust the components based
                        //  on the result
                        val future: ListenableFuture<Int> =
                            PackageManagerCompat.getUnusedAppRestrictionsStatus(this)

                        // check the current app restrictions status and pass the result to the callback
                        future.addListener(
                            { updateTextViewsFromAppRestrictionStatus(future.get()) },
                            ContextCompat.getMainExecutor(this)
                        )
                    }
                }

                // the reboot limitation of a secondary user holds whichever of the states above
                //  is showing while an alarm is scheduled, so its note goes under all of them,
                //  not only the healthy one. the restriction check leaves an existing note alone
                if (isSecondaryUser(this)) {
                    monitoringMessageTextView.text = impairedStatusMessage(
                        monitoringMessageTextView.text.toString(),
                        null,
                        getString(R.string.monitoring_secondary_user_message)
                    )
                }
            } else {
                DebugLogger.d(tag, getString(R.string.debug_log_no_active_alarm_showing_restart_button))

                monitoringMessageTextView.text = getString(R.string.monitoring_inactive_message)

                // show the button here instead of the status text view
                monitoringStatusTextView.visibility = View.INVISIBLE
                restartMonitoringButton.visibility = View.VISIBLE

                val param = monitoringMessageTextView.layoutParams as ViewGroup.MarginLayoutParams
                param.setMargins(0, 60, 0, 0)
                monitoringMessageTextView.layoutParams = param

            }
        }

    }

    // update the text views related to the Test Alert buttons
    private fun updateTestAlertTextViews(needPerms: Boolean) {

        // update the phone call phone number text view
        val callPhoneTextView = binding.root.findViewById<TextView>(R.id.textviewCallPhoneNumber)
        val testAlertCallButton = binding.root.findViewById<TextView>(R.id.buttonTestAlertCall)
        val smsPhoneTextView = binding.root.findViewById<TextView>(R.id.textviewSmsPhoneNumber)
        val testAlertSMSButton = binding.root.findViewById<TextView>(R.id.buttonTestAlertSms)

        // make everything visible by default
        callPhoneTextView.visibility = View.VISIBLE
        smsPhoneTextView.visibility = View.VISIBLE
        testAlertCallButton.visibility = View.VISIBLE
        testAlertSMSButton.visibility = View.VISIBLE

        // if we still need any permissions then disable the buttons and hide the text views
        if (needPerms) {
            testAlertCallButton.isEnabled = false
            testAlertSMSButton.isEnabled = false
            callPhoneTextView.visibility = View.INVISIBLE
            smsPhoneTextView.visibility = View.INVISIBLE
            Log.d(tag, "Still need some permissions, disabling test alert buttons")
            return
        }

        // default value is empty string in case the user later decides to remove the phone number
        var callPhoneNumber = sharedPrefs.getString(PrefKeys.CONTACT_PHONE, "")

        // if nothing is configured then disable the button and set a red message
        if (callPhoneNumber == "") {
            testAlertCallButton.isEnabled = false
            callPhoneTextView.text = getString(R.string.no_configured_contacts_message)
            callPhoneTextView.setTextColor(getColorCompat(this, R.color.red))
        } else {
            testAlertCallButton.isEnabled = true
            // format the phone number and show the text view and button
            callPhoneNumber =
                PhoneNumberUtils.formatNumber(callPhoneNumber, Locale.getDefault().country)
            callPhoneTextView.visibility = View.VISIBLE
            testAlertCallButton.visibility = View.VISIBLE
            callPhoneTextView.text =
                String.format(getString(R.string.test_phone_call_message), callPhoneNumber)
        }

        // next configure the SMS phone number text view and button

        // load SMS contacts as csv string
        val smsPhoneNumbers = getSMSContactString()

        // set the text color to the default, may change below
        smsPhoneTextView.setTextColor(getColorCompat(this, R.color.textColor))

        // if we don't have any SMS contacts then disable the button and set a red message
        if (smsPhoneNumbers == "") {
            testAlertSMSButton.isEnabled = false
            smsPhoneTextView.text = getString(R.string.no_configured_contacts_message)
            smsPhoneTextView.setTextColor(getColorCompat(this, R.color.red))
        } else {

            // first see if we can even send SMS
            val smsManager = getSMSManager(this)
            if (smsManager == null) {

                DebugLogger.d(tag, getString(R.string.debug_log_failed_getting_sms_manager_disable_button))

                // make the test alert button visible but disabled
                smsPhoneTextView.visibility = View.VISIBLE
                testAlertSMSButton.visibility = View.VISIBLE
                testAlertSMSButton.isEnabled = false

                // showing the message here so that its display is independent
                //  from the main status text view
                smsPhoneTextView.text = getString(R.string.unable_to_send_sms_message)
                smsPhoneTextView.setTextColor(getColorCompat(this, R.color.red))

            } else {
                testAlertSMSButton.isEnabled = true
                smsPhoneTextView.visibility = View.VISIBLE
                testAlertSMSButton.visibility = View.VISIBLE

                // the sentence has no number in it, so only one message vs more matters (a
                //  contact with location gets two). plurals would follow the number instead
                //  (Russian uses the singular for 21)
                val testSMSMessage = if (getSMSMessageCount(false) == 1) {
                    R.string.test_sms_message_one
                } else {
                    R.string.test_sms_message
                }
                smsPhoneTextView.text = String.format(getString(testSMSMessage), smsPhoneNumbers)
            }
        }
    }

    private fun getSMSContactString(): String {
        val smsContacts: MutableList<SMSEmergencyContactSetting> = loadJSONSharedPreference(sharedPrefs,
            "PHONE_NUMBER_SETTINGS")

        // csv of the enabled contacts, each shown as its optional label plus the number.
        //  formatNumber returns null for a number it can't parse, so fall back to the raw one
        return smsContactsDisplayString(smsContacts) { number ->
            PhoneNumberUtils.formatNumber(number, Locale.getDefault().country) ?: number
        }
    }

    // get the number of SMS messages that will be sent when the test alert is triggered
    private fun getSMSMessageCount(includeWarning: Boolean): Int {
        val smsContacts: MutableList<SMSEmergencyContactSetting> = loadJSONSharedPreference(sharedPrefs,
            "PHONE_NUMBER_SETTINGS")

        var messageCount = 0

        // loop through the SMS contacts and create a csv string of the enabled contacts
        for (contact in smsContacts) {

            if (contact.isEnabled && contact.phoneNumber != "") {

                // add one for the alert message
                messageCount++

                // add one for the location message
                if (contact.includeLocation) {
                    messageCount++
                }

                // add one for the warning message
                if (includeWarning) {
                    messageCount++
                }
            }
        }
        return messageCount
    }

    // check to see if any data was passed to the activity
    private fun checkExtras(extras: Bundle?) {

        if (extras != null) {

            // this should only get set on the 'Are you there?' notification
            val alertCheck = extras.getBoolean(EXTRA_ALERT_CHECK, false)

            Log.d(tag, "$EXTRA_ALERT_CHECK extra is $alertCheck")

            // if the AlertCheck is true, meaning the user clicked on the 'Are you there?'
            // notification. since we cancel this notification when sending an alert,
            //  this should only ever be hit BEFORE an alert is sent so we can assume that
            //  it hasn't been sent yet and just re-set it and let the user know that
            //  the Alert isn't going to go off
            if (alertCheck) {

                Log.d(tag, "Alert notification was clicked on!")

                // Centralized behavior so notification tap behaves the same.
                AcknowledgeAreYouThere.acknowledge(this)

                // let the user know that the alert was cancelled
                binding.root.findViewById<TextView>(R.id.textviewMonitoringMessage).text =
                    getString(R.string.activity_notification_message)
            }
        } else {
            Log.d(tag, "extras bundle is null?!")
        }
    }

    // update the text views based on the app restriction status
    private fun updateTextViewsFromAppRestrictionStatus(appRestrictionsStatus: Int) {

        val monitoringStatusTextView =
            binding.root.findViewById<TextView>(R.id.textviewMonitoringStatus)
        val checkAppRestrictionsButton =
            binding.root.findViewById<Button>(R.id.buttonCheckAppRestriction)

        // by default hide the button
        checkAppRestrictionsButton.visibility = View.GONE

        when (appRestrictionsStatus) {
            UnusedAppRestrictionsConstants.ERROR -> {
                Log.d(
                    "updViewsAppResStatus",
                    "Error checking app restriction status"
                )
            }
            // Restrictions don't apply to your app on this device.
            UnusedAppRestrictionsConstants.FEATURE_NOT_AVAILABLE -> {
                Log.d(
                    "updViewsAppResStatus",
                    "App restriction not available on this device"
                )
            }
            // The user has disabled restrictions for your app; which is what we want
            UnusedAppRestrictionsConstants.DISABLED -> {
                Log.d("updViewsAppResStatus", "App restriction disabled")
            }
            // restrictions are enabled
            UnusedAppRestrictionsConstants.API_30_BACKPORT,
            UnusedAppRestrictionsConstants.API_30,
            UnusedAppRestrictionsConstants.API_31 -> {
                Log.d("updViewsAppResStatus", "App restrictions enabled?!")

                // show a warning to the user indicating that app restrictions are enabled
                monitoringStatusTextView.text = getString(R.string.monitoring_impaired_title)
                monitoringStatusTextView.setTextColor(
                    getColorCompat(this, R.color.monitoringImpaired)
                )
                checkAppRestrictionsButton.visibility = View.VISIBLE
            }

            else -> {
                Log.d(
                    "updViewsAppResStatus",
                    "App restrictions disabled or not applicable?"
                )
            }
        }

        // the per-app "Restricted" battery setting is a separate mechanism from
        //  hibernation but has the same effect on monitoring - checks get delayed or
        //  dropped - so it shares the impaired state and the button (issue #194)
        val backgroundRestricted = isBackgroundRestricted(this)
        if (backgroundRestricted) {
            DebugLogger.d(tag, getString(R.string.debug_log_background_restricted))
            checkAppRestrictionsButton.visibility = View.VISIBLE
        }

        // an install in a secondary user can't run after a reboot until someone switches
        //  to that user, and no setting fixes that, so it gets an explanation but no
        //  button (issue #215)
        val secondaryUser = isSecondaryUser(this)
        if (secondaryUser) {
            DebugLogger.d(tag, getString(R.string.debug_log_secondary_user))
        }

        if (backgroundRestricted || secondaryUser) {
            monitoringStatusTextView.text = getString(R.string.monitoring_impaired_title)
            monitoringStatusTextView.setTextColor(
                getColorCompat(this, R.color.monitoringImpaired)
            )

            // both can apply at once, and then both messages have to stay visible
            val messageTextView =
                binding.root.findViewById<TextView>(R.id.textviewMonitoringMessage)
            messageTextView.text = impairedStatusMessage(
                messageTextView.text.toString(),
                if (backgroundRestricted) {
                    getString(R.string.monitoring_background_restricted_message)
                } else {
                    null
                },
                if (secondaryUser) getString(R.string.monitoring_secondary_user_message) else null
            )
        }
    }

    // open the app's own settings page, where the battery usage restriction is changed
    private fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
        startActivity(intent)
    }

    // check whether app restrictions/hibernation is enabled and,
    //  if so, prompt the user to disable it
    private fun requestDisableAppRestrictions(appRestrictionsStatus: Int) {
        try {
            // default to the suffixless message, which carries the newest wording
            var dialogMessage = getString(R.string.hibernation_dialog_message)


            // don't need to check the other status values as this function is only called if
            //  app restrictions are enabled
            when (appRestrictionsStatus) {

                // the settings appear in different places depending on which API version it is...

                // for API_30_BACKPORT normally they would have to go
                //  Play app > Menu > Play Protect > Permissions for Unused Apps but
                //  createManageUnusedAppRestrictionsIntent will take them there directly
                UnusedAppRestrictionsConstants.API_30_BACKPORT -> {
                    Log.d(
                        "reqDisableAppHiber",
                        "App hibernation enabled on API 30 backport"
                    )
                    dialogMessage = getString(R.string.hibernation_dialog_message_api_backport)
                }

                UnusedAppRestrictionsConstants.API_30 -> {
                    Log.d("reqDisableAppHiber", "App hibernation enabled on API 30")
                    dialogMessage = getString(R.string.hibernation_dialog_message_api30)
                }

                // ugh there is no 32+ constant and the wording used in the app Settings is different
                //  in 31 than it is in 32-34 and 35+ so we need to detect which the device is using...
                UnusedAppRestrictionsConstants.API_31 -> {
                    Log.d(
                        "reqDisableAppHiber",
                        "App hibernation enabled on API 31 or higher. SDK_INT is ${Build.VERSION.SDK_INT}"
                    )

                    // the wording differs by API level so pick the matching message string
                    dialogMessage = getString(hibernationDialogMessageResId(Build.VERSION.SDK_INT))
                }
            }

            // the hibernation dialog messages use HTML tags for formatting
            val formattedDialogMessage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(dialogMessage, Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                Html.fromHtml(dialogMessage)
            }

            // create a dialog to explain what we want the user to do and then, if they
            //  click ok, take them to the app settings page
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.hibernation_dialog_title))
                .setMessage(formattedDialogMessage)
                .setPositiveButton(getString(R.string.go_to_settings)) { _, _ ->

                    // regardless of the API version this will take the user to the correct place
                    val intent = IntentCompat.createManageUnusedAppRestrictionsIntent(
                        this,
                        packageName
                    )

                    // docs say to use startActivityForResult even if we aren't using the result?
                    ActivityCompat.startActivityForResult(
                        this,
                        intent,
                        AppController.APP_HIBERNATION_ACTIVITY_RESULT_CODE,
                        null
                    )
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()

        } catch (e: Exception) {
            Log.e("reqDisableAppHiber", "Failed requesting disable app hibernation?!", e)
        }
    }

    // todo implement this?
    // also requires android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
    // BatteryLife: REQUEST_IGNORE_BATTERY_OPTIMIZATIONS is a legitimate acceptable-use
    //  case for a dead-man's-switch alarm app that must fire reliably under Doze.
    @Suppress("BatteryLife")
    private fun checkAppBatteryRestrictions() {
        try {

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager?
                if (activityManager!!.isBackgroundRestricted) {
                    Log.d(tag, "Background battery use restricted")
                } else {
                    Log.d(tag, "Background battery use not restricted")
                }
            }

            // this launches a UI prompt asking the user whether to 'Let app always run in background'
            //  if allowed, the battery optimization settings page will have NO options selected
            //  and activityManager.isBackgroundRestricted will still return true
            // the prompt WILL NOT be displayed if the app is set to Optimized or Unrestricted or
            //  if the permissions aren't declared in the manifest

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                intent.setData("package:$packageName".toUri())
                ActivityCompat.startActivity(this, intent, null)
            }

        } catch (e: Exception) {
            Log.e("checkAppBattRestriction", "Failed checking app battery restrictions?!", e)
        }
    }

    companion object {
        private const val EXTRA_ALERT_CHECK = "AlertCheck"
        private const val STATE_PERMISSIONS_ASKED = "permissions_asked"
        private const val STATE_CONTINUE_PERMISSION_REQUESTS = "continue_permission_requests"

        /**
         * Used to open the app in the same way as tapping the "Are you there?" notification.
         */
        fun createAlertCheckIntent(context: Context): Intent {
            return Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                putExtra(EXTRA_ALERT_CHECK, true)
            }
        }
    }
}

/**
 * Which hibernation dialog wording matches [sdkInt], within the API_31
 * unused-app-restrictions status (the androidx constant covers all of 31+).
 *
 * Descending thresholds so that new API levels inherit the newest wording
 * (the suffixless string) instead of falling through to an older variant
 * (issue #196). A new suffixed string is only needed when Android actually
 * changes the wording again. The API-30-and-below and backport variants are
 * selected by the status constant, not by SDK level.
 */
internal fun hibernationDialogMessageResId(sdkInt: Int): Int {
    return when {
        // 35 and newer: 'Manage app if unused'
        sdkInt >= 35 -> R.string.hibernation_dialog_message
        // 32-34: 'Pause app activity if unused'
        sdkInt >= 32 -> R.string.hibernation_dialog_message_api32
        // 31: 'Remove permissions and free up space'
        else -> R.string.hibernation_dialog_message_api31
    }
}
