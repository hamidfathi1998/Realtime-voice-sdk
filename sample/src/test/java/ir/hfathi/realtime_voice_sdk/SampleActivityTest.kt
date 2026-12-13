package ir.hfathi.realtime_voice_sdk

import android.Manifest
import android.widget.Button
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SampleActivityTest {
    @Test
    @Config(sdk = [26, 27, 28, 35])
    fun `accessibility nodes mark the screen and section titles as headings`() {
        val owner = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun isHeading(id: Int): Boolean {
            val view = owner.get().findViewById<TextView>(id)
            return AccessibilityNodeInfoCompat.wrap(view.createAccessibilityNodeInfo()).isHeading
        }

        assertTrue(isHeading(R.id.sample_title))
        assertTrue(isHeading(R.id.events_title))
        assertTrue(isHeading(R.id.transcripts_title))
        assertFalse(isHeading(R.id.event_counters))
        assertFalse(isHeading(R.id.transcripts))
        owner.pause().stop().destroy()
    }

    @Test fun `missing address or denied microphone cannot start or claim a connection`() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val owner = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = owner.get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(activity.findViewById<Button>(R.id.start_session).isEnabled)
        assertFalse(activity.findViewById<Button>(R.id.stop_session).isEnabled)
        assertFalse(activity.findViewById<Button>(R.id.interrupt_session).isEnabled)
        assertTrue(activity.findViewById<Button>(R.id.allow_microphone).isEnabled)
        assertEquals(activity.getString(R.string.status_idle), activity.findViewById<TextView>(R.id.session_status).text)
        activity.findViewById<TextInputEditText>(R.id.endpoint).setText("wss://server.example")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(activity.findViewById<Button>(R.id.start_session).isEnabled)
        activity.findViewById<TextInputEditText>(R.id.endpoint).setText("ws://server.example")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertNotNull(activity.findViewById<TextInputLayout>(R.id.endpoint_layout).error)
        owner.pause().stop().destroy()
    }

    @Test fun `permission refresh enables only a configured start and recreation retains the draft`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val owner = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = owner.get()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(activity.findViewById<Button>(R.id.start_session).isEnabled)
        activity.findViewById<TextInputEditText>(R.id.endpoint).setText("wss://server.example/voice")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.findViewById<Button>(R.id.start_session).isEnabled)
        assertFalse(activity.findViewById<Button>(R.id.allow_microphone).isEnabled)
        owner.recreate()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("wss://server.example/voice", owner.get().findViewById<TextInputEditText>(R.id.endpoint).text.toString())
        assertTrue(owner.get().findViewById<Button>(R.id.start_session).isEnabled)
        assertEquals(owner.get().getString(R.string.status_idle), owner.get().findViewById<TextView>(R.id.session_status).text)
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        owner.pause().stop().start().resume().visible()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(owner.get().findViewById<Button>(R.id.start_session).isEnabled)
        owner.pause().stop().destroy()
    }
}
