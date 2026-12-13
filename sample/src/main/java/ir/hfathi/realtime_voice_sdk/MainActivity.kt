package ir.hfathi.realtime_voice_sdk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import ir.hfathi.realtime_voice_sdk.databinding.ActivityMainBinding
import ir.hfathi.realtime_voice_sdk.session.EndpointStatus
import ir.hfathi.realtime_voice_sdk.session.SampleFailure
import ir.hfathi.realtime_voice_sdk.session.SampleAdvice
import ir.hfathi.realtime_voice_sdk.session.SampleOperation
import ir.hfathi.realtime_voice_sdk.session.SampleState
import ir.hfathi.realtime_voice_sdk.session.SampleStatus
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private val model by lazy { ViewModelProvider(this)[SampleViewModel::class.java] }
    private lateinit var binding: ActivityMainBinding
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.controller.permissionChanged(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setAccessibilityHeading(binding.sampleTitle, true)
        ViewCompat.setAccessibilityHeading(binding.eventsTitle, true)
        ViewCompat.setAccessibilityHeading(binding.transcriptsTitle, true)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.endpoint.setText(model.controller.state.value.endpoint)
        binding.endpoint.addTextChangedListener { model.controller.editEndpoint(it.toString()) }
        binding.allowMicrophone.setOnClickListener { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) }
        binding.appSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        }
        binding.startSession.setOnClickListener { refreshPermission(); model.controller.start() }
        binding.stopSession.setOnClickListener { model.controller.stop() }
        binding.interruptSession.setOnClickListener { model.controller.interrupt() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.controller.state.collect { render(it) } }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshPermission()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.controller.stop()
        super.onStop()
    }

    private fun refreshPermission() {
        model.controller.permissionChanged(ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED)
    }

    private fun render(state: SampleState) {
        binding.endpoint.isEnabled = state.canEdit
        binding.endpointLayout.error = if (state.configuration == EndpointStatus.INVALID) getString(R.string.invalid_endpoint) else null
        binding.permissionStatus.setText(if (state.permissionGranted) R.string.microphone_allowed else R.string.microphone_required)
        binding.allowMicrophone.isEnabled = state.canRequestPermission
        binding.appSettings.isEnabled = state.canRequestPermission
        binding.startSession.isEnabled = state.canStart
        binding.stopSession.isEnabled = state.canStop
        binding.interruptSession.isEnabled = state.canInterrupt
        binding.sessionStatus.setText(when (state.status) {
            SampleStatus.IDLE -> R.string.status_idle
            SampleStatus.CONNECTING -> R.string.status_connecting
            SampleStatus.CONNECTED -> R.string.status_connected
            SampleStatus.LISTENING -> R.string.status_listening
            SampleStatus.SPEAKING -> R.string.status_speaking
            SampleStatus.DISCONNECTING -> R.string.status_disconnecting
            SampleStatus.FAILED -> R.string.status_failed
        })
        binding.sessionProgress.visibility = if (state.operation == SampleOperation.NONE) View.GONE else View.VISIBLE
        val error = when (state.advice) {
            SampleAdvice.NETWORK -> R.string.advice_network
            SampleAdvice.AUTHENTICATION -> R.string.advice_authentication
            SampleAdvice.AUDIO -> R.string.advice_audio
            SampleAdvice.PROTOCOL -> R.string.advice_protocol
            SampleAdvice.UNKNOWN -> R.string.advice_unknown
            SampleAdvice.NONE -> when (state.failure) {
                SampleFailure.PREPARE -> R.string.error_prepare
                SampleFailure.START -> R.string.error_start
                SampleFailure.STOP -> R.string.error_stop
                SampleFailure.INTERRUPT -> R.string.error_interrupt
                null -> null
            }
        }
        binding.sessionError.visibility = if (error == null) View.GONE else View.VISIBLE
        error?.let { binding.sessionError.setText(it) }
        val events = state.events
        binding.eventCounters.text = getString(R.string.event_counters, events.received, events.audioChunks,
            events.audioBytes, events.interruptions, events.disconnects)
        binding.speechStatus.setText(if (events.userSpeaking) R.string.speech_started else R.string.speech_stopped)
        binding.transcripts.text = if (events.transcripts.isEmpty()) getString(R.string.no_transcripts)
            else events.transcripts.joinToString("\n\n") { entry ->
                getString(R.string.transcript_entry,
                    getString(if (entry.isUser) R.string.speaker_user else R.string.speaker_server),
                    getString(if (entry.isFinal) R.string.transcript_final else R.string.transcript_partial), entry.text)
            }
    }
}
