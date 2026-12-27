package io.keepalive.android.receivers

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.keepalive.android.testing.installPendingResult
import io.keepalive.android.testing.pendingResultWithCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Verifies which notification [SMSSentReceiver] posts for a result. What it means for an
 * alert, which is sent again if it failed, is covered by AlertSmsRetryTest.
 */
@RunWith(RobolectricTestRunner::class)
class SMSSentReceiverTest {

    private val appCtx: Context = ApplicationProvider.getApplicationContext()

    // ---- Result-code → notification mapping --------------------------------
    //
    // SMSSentReceiver.onReceive reads `resultCode` (the broadcast's ordered-
    // result code) and posts a status notification: success on RESULT_OK,
    // failure with an error string for any other code.

    private fun fireWithCode(code: Int) {
        // Grant POST_NOTIFICATIONS so AlertNotificationHelper actually posts.
        org.robolectric.Shadows.shadowOf(appCtx as android.app.Application)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
        nm.cancelAll()

        val receiver = SMSSentReceiver()
        receiver.installPendingResult(pendingResultWithCode(code))
        receiver.onReceive(appCtx, Intent())
    }

    @Test fun `RESULT_OK posts the SMS_ALERT_SENT success notification`() {
        fireWithCode(android.app.Activity.RESULT_OK)

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
        val active = nm.activeNotifications
        assertEquals("RESULT_OK should post exactly the success notification",
            1, active.size)
        assertEquals(io.keepalive.android.AppController.SMS_ALERT_SENT_NOTIFICATION_ID,
            active[0].id)
    }

    @Test fun `error result codes post the SMS_ALERT_FAILURE notification with a different ID`() {
        // Spec-locking: success and failure notifications use DIFFERENT IDs
        // so a partially-failed multipart batch surfaces both. If a future
        // refactor accidentally collapses the IDs the user would lose this
        // disambiguation.
        fireWithCode(android.telephony.SmsManager.RESULT_ERROR_NO_SERVICE)

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
        val active = nm.activeNotifications
        assertEquals(1, active.size)
        assertEquals(io.keepalive.android.AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID,
            active[0].id)
    }

    @Test fun `success and failure within the same batch produce both notifications`() {
        // The real motivating case: a 3-part SMS where part 2 fails. The
        // receiver must post BOTH the success notification (one of the
        // successful parts) and the failure notification (the failed part)
        // so the user can tell something went wrong even though most parts
        // got through. A future refactor that uses a single notification ID
        // for both would break this and the user could mistake a partial
        // failure for a full success.
        org.robolectric.Shadows.shadowOf(appCtx as android.app.Application)
            .grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
                as android.app.NotificationManager
        nm.cancelAll()

        val receiver = SMSSentReceiver()
        receiver.installPendingResult(pendingResultWithCode(android.app.Activity.RESULT_OK))
        receiver.onReceive(appCtx, Intent())
        receiver.installPendingResult(
            pendingResultWithCode(android.telephony.SmsManager.RESULT_ERROR_GENERIC_FAILURE)
        )
        receiver.onReceive(appCtx, Intent())
        receiver.installPendingResult(pendingResultWithCode(android.app.Activity.RESULT_OK))
        receiver.onReceive(appCtx, Intent())

        val ids = nm.activeNotifications.map { it.id }.toSet()
        assertTrue("success notification must be posted",
            io.keepalive.android.AppController.SMS_ALERT_SENT_NOTIFICATION_ID in ids)
        assertTrue("failure notification must be posted alongside success",
            io.keepalive.android.AppController.SMS_ALERT_FAILURE_NOTIFICATION_ID in ids)
    }

}
