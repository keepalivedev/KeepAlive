package io.keepalive.android

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.keepalive.android.testing.FakeSharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the names of the settings that are saved as JSON. Release builds up to 1.5.3
 * saved them under the short names R8 had given the fields ("a", "b", ...) and debug
 * builds under the full names, so both have to load. A contact that loads blank means
 * an alert that goes to nobody.
 */
class SavedSettingsFormatTest {

    private val prefs = FakeSharedPreferences()

    private inline fun <reified T> load(json: String): List<T> {
        prefs.edit().putString("key", json).commit()
        return loadJSONSharedPreference(prefs, "key")
    }

    private val contact = SMSEmergencyContactSetting("5550100", "help", true, true, label = "Daughter")
    private val restPeriod = RestPeriod(22, 15, 7, 45)
    private val app = MonitoredAppDetails("com.example.app", "Example", 1234567890123, "com.example.Main")

    // ---- short names, from release builds up to 1.5.3 --------------------------

    @Test fun `contacts saved with short names load`() {
        assertEquals(listOf(contact),
            load<SMSEmergencyContactSetting>("""[{"a":"5550100","b":"help","c":true,"d":true,"e":"Daughter"}]"""))
    }

    @Test fun `contacts saved with short names before labels existed load`() {
        assertEquals(listOf(contact.copy(label = null)),
            load<SMSEmergencyContactSetting>("""[{"a":"5550100","b":"help","c":true,"d":true}]"""))
    }

    @Test fun `rest periods saved with short names load`() {
        assertEquals(listOf(restPeriod), load<RestPeriod>("""[{"a":22,"b":15,"c":7,"d":45}]"""))
    }

    @Test fun `monitored apps saved with short names load`() {
        assertEquals(listOf(app),
            load<MonitoredAppDetails>("""[{"a":"com.example.app","b":"Example","c":1234567890123,"d":"com.example.Main"}]"""))
    }

    // ---- full names, what is saved now -----------------------------------------

    private val contactJson =
        """[{"phoneNumber":"5550100","alertMessage":"help","isEnabled":true,"includeLocation":true,"label":"Daughter"}]"""
    private val restPeriodJson =
        """[{"startHour":22,"startMinute":15,"endHour":7,"endMinute":45}]"""
    private val appJson =
        """[{"packageName":"com.example.app","appName":"Example","lastUsed":1234567890123,"className":"com.example.Main"}]"""

    @Test fun `settings saved with full names load`() {
        assertEquals(listOf(contact), load<SMSEmergencyContactSetting>(contactJson))
        assertEquals(listOf(restPeriod), load<RestPeriod>(restPeriodJson))
        assertEquals(listOf(app), load<MonitoredAppDetails>(appJson))
    }

    @Test fun `settings are saved with full names`() {
        assertEquals(contactJson, Gson().toJson(listOf(contact)))
        assertEquals(restPeriodJson, Gson().toJson(listOf(restPeriod)))
        assertEquals(appJson, Gson().toJson(listOf(app)))
    }

    // unit tests aren't minified, so a field without a fixed name would only go wrong
    //  in a release build
    @Test fun `every saved field has a fixed name`() {
        for (saved in listOf(SMSEmergencyContactSetting::class.java, RestPeriod::class.java,
            MonitoredAppDetails::class.java)) {

            for (field in saved.declaredFields.filterNot { it.isSynthetic }) {
                assertTrue("${saved.simpleName}.${field.name} needs @SerializedName",
                    field.isAnnotationPresent(SerializedName::class.java))
            }
        }
    }
}
