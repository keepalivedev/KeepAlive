package io.keepalive.android

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * Robolectric tests for the plain on/off switches on [SettingsActivity].
 * The dialog-driven settings are covered by the instrumented
 * SettingsPersistence tests.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsActivityTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        getAppSharedPreferences(appCtx).edit().clear().commit()
    }

    // closed again afterwards: an activity left open with its dialogs keeps its memory
    //  for the rest of the test run
    private val launched = mutableListOf<ActivityController<SettingsActivity>>()

    @After fun tearDown() {
        launched.forEach { it.close() }
    }

    private fun launch(): SettingsActivity =
        Robolectric.buildActivity(SettingsActivity::class.java).setup().also { launched.add(it) }.get()

    // ---- debug logging switch (issue #166) ---------------------------------

    @Test fun `debug logging switch is on by default`() {
        val activity = launch()

        val switch: SwitchCompat = activity.findViewById(R.id.debugLoggingSwitch)
        assertTrue("logging stays on unless the user turns it off", switch.isChecked)
    }

    @Test fun `turning the debug logging switch off persists the preference`() {
        val activity = launch()

        val switch: SwitchCompat = activity.findViewById(R.id.debugLoggingSwitch)
        switch.isChecked = false

        assertFalse("switch must write the preference the logger reads",
            getAppSharedPreferences(appCtx).getBoolean("debug_logging_enabled", true))
    }

    // ---- alarm in silent mode switch -----------------------------------------

    @Test fun `the alarm sounds in silent mode by default`() {
        val activity = launch()

        val switch: SwitchCompat = activity.findViewById(R.id.alarmInSilentModeSwitch)
        assertTrue("an alarm that keeps quiet in silent mode is the old behaviour", switch.isChecked)
    }

    @Test fun `turning the silent mode switch off persists the preference`() {
        val activity = launch()

        val switch: SwitchCompat = activity.findViewById(R.id.alarmInSilentModeSwitch)
        switch.isChecked = false

        assertFalse("switch must write the preference the alarm reads",
            getAppSharedPreferences(appCtx).getBoolean("alarm_in_silent_mode", true))
    }

    // ---- monitoring switch --------------------------------------------------

    @Test fun `turning monitoring off takes down a prompt that is still showing`() {
        // the prompt repeats its sound until it is cancelled, so one left over from the
        //  cancelled cycle would keep sounding after monitoring is off
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, true).commit()
        val activity = launch()
        AlertNotificationHelper(appCtx).sendNotification(
            "Are you still there?", "Tap here", AppController.ARE_YOU_THERE_NOTIFICATION_ID)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertNotNull(shadowOf(nm).getNotification(AppController.ARE_YOU_THERE_NOTIFICATION_ID))

        activity.findViewById<SwitchCompat>(R.id.monitoringEnabledSwitch).isChecked = false

        assertNull(shadowOf(nm).getNotification(AppController.ARE_YOU_THERE_NOTIFICATION_ID))
    }

    @Test fun `saving a new check period takes down a prompt that is still showing`() {
        // saving re-arms monitoring with a periodic alarm, replacing the final one the
        //  prompt was counting down to
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        getAppSharedPreferences(appCtx).edit().putBoolean(PrefKeys.ENABLED, true).commit()
        val dialog = openTimeDialog(R.id.timePeriodRow)
        AlertNotificationHelper(appCtx).sendNotification(
            "Are you still there?", "Tap here", AppController.ARE_YOU_THERE_NOTIFICATION_ID)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        dialog.timeInput().setText("6")
        dialog.pressSave()

        assertNull(shadowOf(nm).getNotification(AppController.ARE_YOU_THERE_NOTIFICATION_ID))
    }

    // ---- contact label (issue #188) ----------------------------------------

    private fun addContactThroughDialog(label: String): SMSEmergencyContactSetting {
        val activity = launch()
        activity.findViewById<Button>(R.id.addButton).performClick()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.findViewById<EditText>(R.id.labelInput)!!.setText(label)
        dialog.findViewById<EditText>(R.id.phoneNumberInput)!!.setText("5550100")
        dialog.findViewById<EditText>(R.id.alertMessageInput)!!.setText("Please check on me")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val saved: MutableList<SMSEmergencyContactSetting> =
            loadJSONSharedPreference(getAppSharedPreferences(appCtx), "PHONE_NUMBER_SETTINGS")
        return saved.single()
    }

    @Test fun `the label heading is sized to its own text so a wrapped translation is not clipped`() {
        // the dialog's older headings share height by weight; a heading that wraps while
        //  the others stay on one line would get an equal share and lose its second line
        val activity = launch()
        activity.findViewById<Button>(R.id.addButton).performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        val params = dialog.findViewById<TextView>(R.id.labelDialogTitle)!!.layoutParams
                as LinearLayout.LayoutParams

        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, params.height)
        assertEquals(0f, params.weight, 0f)
    }

    @Test fun `the contact form can scroll so nothing is cut off on a short screen`() {
        // AlertDialog does not scroll a custom view by itself, and the label made the form
        //  taller. the location switch at the bottom has to stay reachable
        val activity = launch()
        activity.findViewById<Button>(R.id.addButton).performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog

        var ancestor = dialog.findViewById<View>(R.id.dialogLocationSwitch)!!.parent
        var insideScrollView = false
        while (ancestor != null) {
            if (ancestor is ScrollView) {
                insideScrollView = true
                break
            }
            ancestor = ancestor.parent
        }

        assertTrue("the form should sit inside a ScrollView", insideScrollView)
    }

    @Test fun `adding a contact with a label saves the label`() {
        assertEquals("Daughter", addContactThroughDialog("Daughter").label)
    }

    @Test fun `a blank label is saved as no label`() {
        assertNull(addContactThroughDialog("   ").label)
    }

    // ---- a contact always has a message --------------------------------------

    private fun openAddContactDialog(activity: SettingsActivity): AlertDialog {
        activity.findViewById<Button>(R.id.addButton).performClick()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun AlertDialog.type(viewId: Int, text: String) =
        findViewById<EditText>(viewId)!!.setText(text)

    private fun AlertDialog.addButton(): Button = getButton(AlertDialog.BUTTON_POSITIVE)

    @Test fun `every new contact starts with the default message, not just the first`() {
        // the second contact used to start empty, could be saved like that, and was then
        //  left out of every alert
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.SEND_SMS)
        seedEnabledContact()
        val dialog = openAddContactDialog(launch())

        dialog.type(R.id.phoneNumberInput, "5550101")
        dialog.addButton().performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val saved: MutableList<SMSEmergencyContactSetting> =
            loadJSONSharedPreference(getAppSharedPreferences(appCtx), "PHONE_NUMBER_SETTINGS")
        assertEquals(2, saved.size)
        assertEquals(appCtx.getString(R.string.default_alert_message), saved[1].alertMessage)
    }

    @Test fun `editing a contact saved without a message fills in the default one`() {
        getAppSharedPreferences(appCtx).edit().putString(
            PrefKeys.PHONE_NUMBER_SETTINGS,
            """[{"phoneNumber":"5550100","alertMessage":"","isEnabled":true,"includeLocation":false}]"""
        ).commit()
        val contacts = launch().findViewById<RecyclerView>(R.id.recyclerView)

        contacts.findViewHolderForAdapterPosition(0)!!.itemView.performClick()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(appCtx.getString(R.string.default_alert_message),
            dialog.findViewById<EditText>(R.id.alertMessageInput)!!.text.toString())
    }

    @Test fun `a contact cannot be added without a phone number`() {
        val dialog = openAddContactDialog(launch())

        dialog.type(R.id.alertMessageInput, "Please check on me")

        assertFalse(dialog.addButton().isEnabled)
    }

    @Test fun `a contact cannot be added with a message of only spaces`() {
        val dialog = openAddContactDialog(launch())

        dialog.type(R.id.phoneNumberInput, "5550101")
        dialog.type(R.id.alertMessageInput, "   ")

        assertFalse(dialog.addButton().isEnabled)
    }

    @Test fun `a cancelled dialog does not affect the next one`() {
        val activity = launch()
        val cancelled = openAddContactDialog(activity)
        cancelled.type(R.id.alertMessageInput, "")
        cancelled.dismiss()

        val dialog = openAddContactDialog(activity)
        dialog.type(R.id.phoneNumberInput, "5550101")

        assertTrue(dialog.addButton().isEnabled)
    }

    // ---- SMS permission asked for when it becomes needed --------------------

    private fun denySms() {
        shadowOf(appCtx as Application).denyPermissions(Manifest.permission.SEND_SMS)
    }

    private fun seedEnabledContact() {
        getAppSharedPreferences(appCtx).edit().putString(
            PrefKeys.PHONE_NUMBER_SETTINGS,
            """[{"phoneNumber":"5550100","alertMessage":"x","isEnabled":true,"includeLocation":false}]"""
        ).commit()
    }

    private fun latestDialogTitle(): String =
        (ShadowDialog.getLatestDialog() as AlertDialog)
            .findViewById<TextView>(androidx.appcompat.R.id.alertTitle)!!.text.toString()

    @Test fun `adding a contact without the SMS permission asks for it`() {
        // setup used to look finished at this point, with no SMS alert possible
        denySms()

        addContactThroughDialog("")

        assertEquals(appCtx.getString(R.string.permission_send_sms_title), latestDialogTitle())
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test fun `adding a contact with the SMS permission asks for nothing`() {
        shadowOf(appCtx as Application).grantPermissions(Manifest.permission.SEND_SMS)

        addContactThroughDialog("")

        assertFalse(ShadowDialog.getLatestDialog().isShowing)
    }

    @Test fun `turning monitoring on without the SMS permission asks for it`() {
        denySms()
        seedEnabledContact()
        val activity = launch()

        activity.findViewById<SwitchCompat>(R.id.monitoringEnabledSwitch).isChecked = true

        assertEquals(appCtx.getString(R.string.permission_send_sms_title), latestDialogTitle())
    }

    @Test fun `switching a contact back on without the SMS permission asks for it`() {
        denySms()
        getAppSharedPreferences(appCtx).edit().putString(
            PrefKeys.PHONE_NUMBER_SETTINGS,
            """[{"phoneNumber":"5550100","alertMessage":"x","isEnabled":false,"includeLocation":false}]"""
        ).commit()
        val activity = launch()
        val list = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.recyclerView)
        list.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        list.layout(0, 0, 1080, 1920)

        list.findViewHolderForAdapterPosition(0)!!.itemView
            .findViewById<SwitchCompat>(R.id.enabledSwitch).isChecked = true

        assertEquals(appCtx.getString(R.string.permission_send_sms_title), latestDialogTitle())
    }

    @Test fun `turning monitoring on without an SMS contact asks for nothing`() {
        denySms()
        val activity = launch()

        activity.findViewById<SwitchCompat>(R.id.monitoringEnabledSwitch).isChecked = true

        assertNull(ShadowDialog.getLatestDialog())
    }

    // ---- time period dialogs -----------------------------------------------

    private fun openTimeDialog(rowId: Int): AlertDialog {
        val activity = launch()
        activity.findViewById<View>(rowId).performClick()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun AlertDialog.timeInput(): EditText = findViewById(R.id.customDialogEditText)!!

    private fun AlertDialog.pressSave() {
        getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `typing a short value on the way to a valid one shows no warning`() {
        // typing 0.17 passes through 0, 0. and 0.1, which used to raise a toast each
        val dialog = openTimeDialog(R.id.timePeriodRow)

        for (typed in listOf("0", "0.", "0.1", "0.17")) {
            dialog.timeInput().setText(typed)
        }

        assertNull(ShadowToast.getLatestToast())
        assertNull(dialog.timeInput().error)
    }

    @Test fun `saving a too short hours value keeps the dialog open with the limit in hours`() {
        val dialog = openTimeDialog(R.id.timePeriodRow)
        dialog.timeInput().setText("0.16")

        dialog.pressSave()

        assertTrue("the dialog stays open so the value can be fixed", dialog.isShowing)
        assertEquals(appCtx.getString(R.string.time_period_too_short_message),
            dialog.timeInput().error?.toString())
        assertNull(getAppSharedPreferences(appCtx).getString(PrefKeys.TIME_PERIOD_HOURS, null))
    }

    @Test fun `saving a valid hours value saves it and closes the dialog`() {
        val dialog = openTimeDialog(R.id.timePeriodRow)
        dialog.timeInput().setText("0.17")

        dialog.pressSave()

        assertFalse(dialog.isShowing)
        assertEquals("0.17", getAppSharedPreferences(appCtx).getString(PrefKeys.TIME_PERIOD_HOURS, null))
    }

    @Test fun `the minutes dialog gives its limit in minutes`() {
        val dialog = openTimeDialog(R.id.followupPeriodRow)
        dialog.timeInput().setText("9")

        dialog.pressSave()

        assertTrue(dialog.isShowing)
        assertEquals(appCtx.getString(R.string.followup_period_too_short_message),
            dialog.timeInput().error?.toString())
    }

    @Test fun `an empty time value cannot be saved`() {
        val dialog = openTimeDialog(R.id.timePeriodRow)
        dialog.timeInput().setText("")

        assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
    }
}
