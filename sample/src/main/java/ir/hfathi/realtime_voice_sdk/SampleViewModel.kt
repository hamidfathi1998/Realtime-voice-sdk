package ir.hfathi.realtime_voice_sdk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ir.hfathi.realtime_voice_sdk.session.SampleSessionController
import ir.hfathi.realtime_voice_sdk.session.SampleClientFactory

class SampleViewModel(factory: SampleClientFactory = AndroidSampleClientFactory()) : ViewModel() {
    val controller = SampleSessionController(factory, viewModelScope)
}
