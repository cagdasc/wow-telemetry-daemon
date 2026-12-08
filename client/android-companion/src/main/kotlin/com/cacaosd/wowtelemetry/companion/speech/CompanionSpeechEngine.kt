package com.cacaosd.wowtelemetry.companion.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class CompanionVoiceState {
    IDLE,
    LISTENING,
    WAITING_FOR_DESKTOP,
    SPEAKING,
    ERROR,
}

class CompanionSpeechEngine(
    private val context: Context,
    private val onFinalTranscript: (String) -> Unit,
    private val onRecognitionError: (String) -> Unit,
    private val onError: (String) -> Unit,
) : TextToSpeech.OnInitListener {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false
    private val pendingUtterances = mutableSetOf<String>()
    private var recognitionActive = false
    private var recognitionStopping = false
    private val deferredSpeech = ArrayDeque<SpeechRequest>()

    private data class SpeechRequest(val text: String, val utteranceId: String, val enqueue: Boolean)

    private val _voiceState = MutableStateFlow(CompanionVoiceState.IDLE)
    val voiceState: StateFlow<CompanionVoiceState> = _voiceState.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()

    init {
        initializeSpeechRecognizer()
        textToSpeech = TextToSpeech(context.applicationContext, this)
    }

    private fun initializeSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onRecognitionError("Speech recognition is not available on this device.")
            return
        }
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context.applicationContext).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (!recognitionActive) return
                    _voiceState.value = CompanionVoiceState.LISTENING
                    _partialText.value = ""
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (recognitionActive) {
                        recognitionStopping = true
                        _voiceState.value = CompanionVoiceState.WAITING_FOR_DESKTOP
                    }
                }

                override fun onError(error: Int) {
                    if (!recognitionActive) return
                    recognitionActive = false
                    recognitionStopping = false
                    val message = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                        SpeechRecognizer.ERROR_CLIENT -> "Client side error"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Insufficient permissions"
                        SpeechRecognizer.ERROR_NETWORK -> "Network error"
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                        SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech input"
                        else -> "Speech recognition error ($error)"
                    }
                    _voiceState.value = CompanionVoiceState.ERROR
                    _partialText.value = ""
                    onRecognitionError(message)
                    flushDeferredSpeech()
                }

                override fun onResults(results: Bundle?) {
                    if (!recognitionActive) return
                    recognitionActive = false
                    recognitionStopping = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val transcript = matches?.firstOrNull()?.trim().orEmpty()
                    _voiceState.value = CompanionVoiceState.IDLE
                    _partialText.value = ""
                    if (transcript.isNotEmpty()) {
                        onFinalTranscript(transcript)
                    } else {
                        onRecognitionError("No speech recognized")
                    }
                    flushDeferredSpeech()
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!recognitionActive) return
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    matches?.firstOrNull()?.let { _partialText.value = it }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            textToSpeech?.let { tts ->
                val result = tts.setLanguage(Locale.UK)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.language = Locale.US
                }
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        synchronized(pendingUtterances) {
                            if (utteranceId != null && utteranceId in pendingUtterances) {
                                _voiceState.value = CompanionVoiceState.SPEAKING
                            }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        synchronized(pendingUtterances) {
                            if (utteranceId != null && pendingUtterances.remove(utteranceId) && pendingUtterances.isEmpty()) {
                                _voiceState.value = CompanionVoiceState.IDLE
                            }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        synchronized(pendingUtterances) {
                            if (utteranceId != null && pendingUtterances.remove(utteranceId)) {
                                _voiceState.value = CompanionVoiceState.ERROR
                            }
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        synchronized(pendingUtterances) {
                            if (utteranceId != null && pendingUtterances.remove(utteranceId)) {
                                _voiceState.value = CompanionVoiceState.ERROR
                            }
                        }
                    }
                })
                isTtsReady = true
            }
        } else {
            onError("Failed to initialize TextToSpeech engine.")
        }
    }

    fun startListening() {
        if (recognitionActive) {
            onRecognitionError("Speech recognition is still processing.")
            return
        }
        val recognizer = speechRecognizer
        if (recognizer == null) {
            onRecognitionError("Speech recognition is not available on this device.")
            return
        }
        stopTts() // Stop any ongoing TTS playback

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            recognitionActive = true
            recognitionStopping = false
            recognizer.startListening(intent)
            _voiceState.value = CompanionVoiceState.LISTENING
        } catch (e: Exception) {
            recognitionActive = false
            _voiceState.value = CompanionVoiceState.ERROR
            onRecognitionError("Failed to start speech recognition: ${e.message}")
        }
    }

    fun stopListening() {
        if (recognitionActive && !recognitionStopping) {
            recognitionStopping = true
            try {
                speechRecognizer?.stopListening()
                _voiceState.value = CompanionVoiceState.WAITING_FOR_DESKTOP
            } catch (error: Exception) {
                recognitionActive = false
                recognitionStopping = false
                _voiceState.value = CompanionVoiceState.ERROR
                onRecognitionError("Failed to stop speech recognition: ${error.message}")
                flushDeferredSpeech()
            }
        }
    }

    fun speak(text: String, utteranceId: String = System.currentTimeMillis().toString(), enqueue: Boolean = false) {
        if (text.isBlank()) return
        if (!isTtsReady) {
            onError("Text-to-speech is not ready.")
            return
        }
        if (recognitionActive) {
            if (!enqueue) deferredSpeech.clear()
            deferredSpeech.addLast(SpeechRequest(text, utteranceId, enqueue))
            return
        }
        if (!enqueue) stopTts() // Ensure previous TTS stops before new speak
        synchronized(pendingUtterances) {
            pendingUtterances.add(utteranceId)
            _voiceState.value = CompanionVoiceState.SPEAKING
        }
        val result = textToSpeech?.speak(
            text, if (enqueue) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, null, utteranceId
        )
        if (result != TextToSpeech.SUCCESS) {
            synchronized(pendingUtterances) { pendingUtterances.remove(utteranceId) }
            _voiceState.value = CompanionVoiceState.ERROR
            onError("Failed to start text-to-speech playback.")
        }
    }

    fun stopTts() {
        deferredSpeech.clear()
        val hasPending = synchronized(pendingUtterances) {
            val pending = pendingUtterances.isNotEmpty()
            pendingUtterances.clear()
            pending
        }
        if (hasPending || textToSpeech?.isSpeaking == true) {
            textToSpeech?.stop()
        }
        if (_voiceState.value == CompanionVoiceState.SPEAKING) {
            _voiceState.value = CompanionVoiceState.IDLE
        }
    }

    fun setIdleState() {
        _voiceState.value = CompanionVoiceState.IDLE
    }

    private fun flushDeferredSpeech() {
        val requests = deferredSpeech.toList()
        deferredSpeech.clear()
        requests.forEach { speak(it.text, it.utteranceId, it.enqueue) }
    }

    fun destroy() {
        speechRecognizer?.destroy()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
    }
}
