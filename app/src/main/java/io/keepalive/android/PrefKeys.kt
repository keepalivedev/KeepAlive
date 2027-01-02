package io.keepalive.android

/**
 * SharedPreferences key constants. These are the on-disk key names — they must
 * never change or existing users would lose their settings on upgrade.
 *
 * Unit tests intentionally keep using the literal strings so a test fails if a
 * key name is ever changed here by accident.
 */
object PrefKeys {

    // core monitoring settings
    const val ENABLED = "enabled"
    const val TIME_PERIOD_HOURS = "time_period_hours"
    const val FOLLOWUP_TIME_PERIOD_MINUTES = "followup_time_period_minutes"
    const val USE_EXACT_ALARMS = "use_exact_alarms"
    const val AUTO_RESTART_MONITORING = "auto_restart_monitoring"
    const val ARE_YOU_THERE_OVERLAY_ENABLED = "are_you_there_overlay_enabled"

    // whether the "Are you there?" alarm also sounds with the phone on silent or vibrate
    const val ALARM_IN_SILENT_MODE = "alarm_in_silent_mode"
    const val REST_PERIODS = "REST_PERIODS"
    const val APPS_TO_MONITOR = "APPS_TO_MONITOR"

    // alert contacts
    const val PHONE_NUMBER_SETTINGS = "PHONE_NUMBER_SETTINGS"
    const val CONTACT_PHONE = "contact_phone"
    const val LOCATION_ENABLED = "location_enabled"

    // test alert options
    const val TEST_ALERT_SEND_WARNING = "test_alert_send_warning"
    const val TEST_ALERT_WARNING_SMS_MESSAGE = "test_alert_warning_sms_message"

    // webhook settings
    const val WEBHOOK_ENABLED = "webhook_enabled"
    const val WEBHOOK_URL = "webhook_url"
    const val WEBHOOK_METHOD = "webhook_method"
    const val WEBHOOK_INCLUDE_LOCATION = "webhook_include_location"
    const val WEBHOOK_LOCATION_ENABLED = "webhook_location_enabled"
    const val WEBHOOK_TIMEOUT = "webhook_timeout"
    const val WEBHOOK_RETRIES = "webhook_retries"
    const val WEBHOOK_VERIFY_CERTIFICATE = "webhook_verify_certificate"
    const val WEBHOOK_HEADERS = "webhook_headers"

    // runtime state written by the alert pipeline
    const val NEXT_ALARM_TIMESTAMP = "NextAlarmTimestamp"
    const val LAST_ALERT_AT = "LastAlertAt"

    // the texts of the last alert, in device-protected storage (see AlertSmsQueue)
    const val ALERT_SMS_QUEUE = "alert_sms_queue"

    // the last alerts that the user was told about because a text failed (see notifySmsFailure)
    const val SMS_FAILURE_NOTIFIED_ALERTS = "sms_failure_notified_alerts"

    // when the user was last notified about a revoked SMS permission
    const val SMS_PERMISSION_NOTIFIED_AT = "sms_permission_notified_at"

    // when the user was last notified that no SIM can send SMS, in device-protected storage
    const val NO_USABLE_SIM_NOTIFIED_AT = "no_usable_sim_notified_at"

    // when the user was last notified that background activity is restricted
    const val BACKGROUND_RESTRICTED_NOTIFIED_AT = "background_restricted_notified_at"

    // runtime state in device-protected storage (Direct Boot)
    const val LAST_ALARM_STAGE = "last_alarm_stage"
    const val LAST_ACTIVITY_TIMESTAMP = "last_activity_timestamp"
    const val LAST_CHECK_TIMESTAMP = "last_check_timestamp"
    const val DIRECT_BOOT_NOTIFICATION_PENDING = "direct_boot_notification_pending"

    // the "Are you there?" prompt is off the screen and silent because of a phone call
    const val PROMPT_PAUSED_FOR_CALL = "prompt_paused_for_call"

    // when a prompt that has been paused for a call first went up
    const val PROMPT_POSTED_AT = "prompt_posted_at"

    // the alarm could not be played for this prompt, so the notification makes the sound.
    //  holds the number of the boot it happened in: a restart is a fresh start
    const val ALARM_UNAVAILABLE = "alarm_unavailable_in_boot"

    // one-time repair of last_alarm_stage for installs upgrading from builds
    //  that never wrote "alert_sent" (see AlarmRecovery.migrateAlertSentMarker)
    const val ALERT_SENT_MARKER_MIGRATED = "alert_sent_marker_migrated"

    // UI preferences
    const val LOG_DISPLAY_TEXT_SIZE = "log_display_text_size"

    // whether DebugLogger persists entries at all (issue #166); defaults to on
    const val DEBUG_LOGGING_ENABLED = "debug_logging_enabled"
}
