package ir.hfathi.realtime_voice_sdk

import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.*
import org.junit.Test

/** No endpoint is started, no permission dialog/microphone/socket is opened. */
class SampleScreenSmokeTest {
    @Test fun missingAndInvalidConfigurationRemainDisconnectedAcrossRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<Button>(R.id.start_session).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.stop_session).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.interrupt_session).isEnabled)
                assertEquals(activity.getString(R.string.status_idle), activity.findViewById<TextView>(R.id.session_status).text)
                activity.findViewById<TextInputEditText>(R.id.endpoint).setText("ws://server.example")
            }
            // A second UI turn lets lifecycle-aware StateFlow collection render the edit.
            scenario.onActivity { activity ->
                assertNotNull(activity.findViewById<TextInputLayout>(R.id.endpoint_layout).error)
                assertFalse(activity.findViewById<Button>(R.id.start_session).isEnabled)
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals("ws://server.example", activity.findViewById<TextInputEditText>(R.id.endpoint).text.toString())
                assertEquals(activity.getString(R.string.status_idle), activity.findViewById<TextView>(R.id.session_status).text)
            }
        }
    }
}
