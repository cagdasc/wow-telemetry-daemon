package com.cacaosd.wowtelemetry.companion.speech

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class CompanionVoiceState {
    IDLE,
    LISTENING,
    WAITING_FOR_DESKTOP,
    SPEAKING,
    ERROR,
}

class CompanionSpeechEngine(
    private val context: Context,
    private var config: SpeechConfig = SpeechConfig(),
) {

    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var isTtsReady = false
    private val pendingUtterances = ConcurrentHashMap.newKeySet<String>()
    private var recognitionActive = false
    private var recognitionStopping = false
    private var rawAvailableVoices: List<VoiceInfo> = emptyList()
    private val deferredSpeech = ArrayDeque<SpeechRequest>()

    private data class SpeechRequest(val text: String, val utteranceId: String, val enqueue: Boolean)

    private val _voiceState = MutableStateFlow(CompanionVoiceState.IDLE)
    val voiceState: StateFlow<CompanionVoiceState> = _voiceState.asStateFlow()

    private val _partialText = MutableStateFlow("")
    val partialText: StateFlow<String> = _partialText.asStateFlow()
    private val _finalTranscripts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val finalTranscripts: SharedFlow<String> = _finalTranscripts.asSharedFlow()
    private val _errors = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 8)
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    private val _availableVoices = MutableStateFlow<List<VoiceInfo>>(emptyList())
    val availableVoices: StateFlow<List<VoiceInfo>> = _availableVoices.asStateFlow()
    private val _availableEngines = MutableStateFlow<List<TtsEngineInfo>>(emptyList())
    val availableEngines: StateFlow<List<TtsEngineInfo>> = _availableEngines.asStateFlow()
    private var ttsGeneration = 0

    init {
        initializeSpeechRecognizer()
        loadAvailableEngines()
        initializeTts()
    }

    fun updateConfig(newConfig: SpeechConfig) {
        val engineChanged = config.ttsEnginePackageName != newConfig.ttsEnginePackageName
        config = newConfig
        if (engineChanged) {
            initializeTts()
        } else if (isTtsReady) {
            textToSpeech?.let { tts ->
                val locale = Locale.forLanguageTag(config.ttsLanguage)
                tts.setLanguage(locale)
                applyTtsSettings(tts)
                loadAvailableVoices(tts)
            }
        }
    }

    fun getCurrentConfig(): SpeechConfig = config

    fun getAvailableVoices(): List<VoiceInfo> = _availableVoices.value

    private fun initializeSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            emitError("Speech recognition is not available on this device.")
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
                    emitError(message)
                    if (config.enableDeferredSpeech) flushDeferredSpeech()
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
                        _finalTranscripts.tryEmit(transcript)
                    } else {
                        emitError("No speech recognized")
                    }
                    if (config.enableDeferredSpeech) flushDeferredSpeech()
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

    private fun initializeTts() {
        isTtsReady = false
        stopTts()
        textToSpeech?.shutdown()
        textToSpeech = null
        _availableVoices.value = emptyList()
        val generation = ++ttsGeneration
        textToSpeech = if (config.ttsEnginePackageName.isNotBlank()) {
            TextToSpeech(
                context.applicationContext,
                { status -> onInit(generation, status) },
                config.ttsEnginePackageName
            )
        } else {
            TextToSpeech(context.applicationContext) { status -> onInit(generation, status) }
        }
    }

    private fun onInit(generation: Int, status: Int) {
        if (generation != ttsGeneration) return
        if (status == TextToSpeech.SUCCESS) {
            textToSpeech?.let { tts ->
                val locale = Locale.forLanguageTag(config.ttsLanguage)
                var result = tts.setLanguage(locale)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    result = tts.setLanguage(Locale.US)
                }

                loadAvailableVoices(tts)
                applyTtsSettings(tts)

                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId != null && utteranceId in pendingUtterances) {
                            _voiceState.value = CompanionVoiceState.SPEAKING
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && pendingUtterances.remove(utteranceId) && pendingUtterances.isEmpty()) {
                            _voiceState.value = CompanionVoiceState.IDLE
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId != null && pendingUtterances.remove(utteranceId)) {
                            _voiceState.value = CompanionVoiceState.ERROR
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId != null && pendingUtterances.remove(utteranceId)) {
                            _voiceState.value = CompanionVoiceState.ERROR
                        }
                    }
                })
                isTtsReady = true
            }
        } else {
            isTtsReady = false
            emitError("Failed to initialize TextToSpeech engine.")
        }
    }

    private fun loadAvailableEngines() {
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val engines = context.packageManager
            .queryIntentServices(intent, PackageManager.MATCH_ALL)
            .mapNotNull { resolveInfo ->
                val packageName = resolveInfo.serviceInfo?.packageName ?: return@mapNotNull null
                val label = resolveInfo.loadLabel(context.packageManager).toString()
                TtsEngineInfo(packageName = packageName, label = label)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
        _availableEngines.value = engines
    }

    private fun applyTtsSettings(tts: TextToSpeech) {
        tts.setSpeechRate(config.ttsSpeechRate)
        tts.setPitch(config.ttsPitch)
        // Note: setVolume is not available on TextToSpeech, volume is controlled by system

        if (config.ttsVoiceName.isNotBlank()) {
            // Find the Voice object from tts.voices that matches the selected name
            tts.voices.find { it.name == config.ttsVoiceName }?.let { voice ->
                tts.setVoice(voice)
            }
        }
    }

    private fun loadAvailableVoices(tts: TextToSpeech) {
        CoroutineScope(Dispatchers.IO).launch {
            val voices = tts.voices.map { voice ->
                val networkRequired = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    try {
                        // Use reflection to access networkRequired which is only available on API 29+
                        val method = Voice::class.java.getDeclaredMethod("getNetworkRequired")
                        method.isAccessible = true
                        method.invoke(voice) as Boolean
                    } catch (e: Exception) {
                        false
                    }
                } else {
                    false
                }
                VoiceInfo(
                    name = voice.name,
                    locale = "${voice.locale.language}-${voice.locale.country}",
                    quality = voice.quality,
                    latency = voice.latency,
                    networkRequired = networkRequired,
                    features = voice.features.toSet(),
                    isDefault = voice == tts.defaultVoice,
                )
            }
            rawAvailableVoices = voices
            _availableVoices.value = voices
        }
    }

    fun startListening() {
        if (recognitionActive) {
            emitError("Speech recognition is still processing.")
            return
        }
        val recognizer = speechRecognizer
        if (recognizer == null) {
            emitError("Speech recognition is not available on this device.")
            return
        }
        if (config.autoStopTtsOnListening) {
            stopTts()
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, config.sttLanguageModel)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, config.sttLanguage)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, config.sttPartialResults)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, config.sttMaxResults)
        }
        try {
            recognitionActive = true
            recognitionStopping = false
            recognizer.startListening(intent)
            _voiceState.value = CompanionVoiceState.LISTENING
        } catch (e: Exception) {
            recognitionActive = false
            _voiceState.value = CompanionVoiceState.ERROR
            emitError("Failed to start speech recognition: ${e.message}")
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
                emitError("Failed to stop speech recognition: ${error.message}")
                if (config.enableDeferredSpeech) flushDeferredSpeech()
            }
        }
    }

    fun speak(text: String, utteranceId: String = System.currentTimeMillis().toString(), enqueue: Boolean = false) {
        speakInternal(text, utteranceId, enqueue)
    }

    fun speakRaw(text: String, utteranceId: String = System.currentTimeMillis().toString(), enqueue: Boolean = false) {
        speakInternal(text, utteranceId, enqueue)
    }

    private fun speakInternal(text: String, utteranceId: String, enqueue: Boolean) {
        if (text.isBlank()) return
        if (!isTtsReady) {
            emitError("Text-to-speech is not ready.")
            return
        }
        if (recognitionActive) {
            if (config.enableDeferredSpeech) {
                if (!enqueue) deferredSpeech.clear()
                deferredSpeech.addLast(SpeechRequest(text, utteranceId, enqueue))
            }
            return
        }
        if (!enqueue) stopTts()
        pendingUtterances.add(utteranceId)
        _voiceState.value = CompanionVoiceState.SPEAKING
        val result = textToSpeech?.speak(
            text, if (enqueue) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, null, utteranceId
        )
        if (result != TextToSpeech.SUCCESS) {
            pendingUtterances.remove(utteranceId)
            _voiceState.value = CompanionVoiceState.ERROR
            emitError("Failed to start text-to-speech playback.")
        }
    }

    fun stopTts() {
        deferredSpeech.clear()
        val hasPending = pendingUtterances.isNotEmpty()
        pendingUtterances.clear()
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
        requests.forEach { speakInternal(it.text, it.utteranceId, it.enqueue) }
    }

    private fun emitError(message: String) {
        _errors.tryEmit(message)
    }

    fun destroy() {
        speechRecognizer?.destroy()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
    }
}