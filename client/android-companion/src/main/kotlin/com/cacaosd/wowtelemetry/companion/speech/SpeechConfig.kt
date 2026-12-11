package com.cacaosd.wowtelemetry.companion.speech

import android.speech.RecognizerIntent
import kotlinx.serialization.Serializable

@Serializable
data class SpeechConfig(
    // TTS Configuration
    val ttsLanguage: String = "en-US",
    val ttsVoiceName: String = "",
    val ttsSpeechRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,

    // STT Configuration
    val sttLanguage: String = "en-US",
    val sttPartialResults: Boolean = true,
    val sttMaxResults: Int = 3,
    val sttLanguageModel: String = RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,

    // Behavior
    val autoStopTtsOnListening: Boolean = true,
    val enableDeferredSpeech: Boolean = true,

    // Advanced
    val ttsEnginePackageName: String = "",
) {
}

@Serializable
data class VoiceInfo(
    val name: String,
    val locale: String,
    val quality: Int,
    val latency: Int,
    val networkRequired: Boolean,
    val features: Set<String>,
    val isDefault: Boolean = false,
)

data class TtsEngineInfo(
    val packageName: String,
    val label: String,
)

enum class TtsQuality(val value: Int) {
    LOW(1),
    NORMAL(2),
    HIGH(3),
    VERY_HIGH(4),
}

enum class TtsLatency(val value: Int) {
    LOW(1),
    NORMAL(2),
    HIGH(3),
}