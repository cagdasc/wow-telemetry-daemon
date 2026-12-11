package com.cacaosd.wowtelemetry.data.datastore.keys

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.cacaosd.wowtelemetry.domain.preferences.BatchFlushStrategy
import com.cacaosd.wowtelemetry.domain.preferences.EffortMode
import com.cacaosd.wowtelemetry.domain.preferences.SupporterFeedingMode

abstract class WowTelemetryKey<T>(val key: Preferences.Key<T>, val defaultValue: T) {
    internal companion object {
        const val DEFAULT_MODEL = """{"name":"llama3.2:latest","contextLength":2048}"""
        const val MODEL_KEY = "model"
        const val FLUSH_STRATEGY_KEY = "batchFlushStrategy"
        const val SILENCE_TIMEOUT_KEY = "batchSilenceTimeoutSeconds"
        const val TEMPERATURE_KEY = "temperature"
        const val EFFORT_MODE_KEY = "effortMode"
        const val SUPPORTER_FEEDING_MODE_KEY = "supporterFeedingMode"
        const val SUPPORTER_SUMMARY_MODEL_KEY = "supporterSummaryModel"

        const val DEFAULT_SILENCE_TIMEOUT_SECONDS = 10
        const val DEFAULT_TEMPERATURE = .5

        // Speech preferences
        const val TTS_SPEECH_RATE_KEY = "ttsSpeechRate"
        const val TTS_PITCH_KEY = "ttsPitch"
        const val TTS_LANGUAGE_KEY = "ttsLanguage"
        const val TTS_VOICE_NAME_KEY = "ttsVoiceName"
        const val TTS_ENGINE_PACKAGE_KEY = "ttsEnginePackage"

        const val STT_LANGUAGE_KEY = "sttLanguage"
        const val STT_PARTIAL_RESULTS_KEY = "sttPartialResults"
        const val STT_MAX_RESULTS_KEY = "sttMaxResults"
        const val STT_LANGUAGE_MODEL_KEY = "sttLanguageModel"
        const val AUTO_STOP_TTS_ON_LISTENING_KEY = "autoStopTtsOnListening"
        const val ENABLE_DEFERRED_SPEECH_KEY = "enableDeferredSpeech"

        const val DEFAULT_TTS_SPEECH_RATE = 1.0f
        const val DEFAULT_TTS_PITCH = 1.0f
        const val DEFAULT_TTS_LANGUAGE = "en-US"
        const val DEFAULT_TTS_VOICE_NAME = ""
        const val DEFAULT_TTS_ENGINE_PACKAGE = ""
        const val DEFAULT_STT_LANGUAGE = "en-US"
        const val DEFAULT_STT_PARTIAL_RESULTS = true
        const val DEFAULT_STT_MAX_RESULTS = 3
        const val DEFAULT_STT_LANGUAGE_MODEL = "free_form"
        const val DEFAULT_AUTO_STOP_TTS_ON_LISTENING = true
        const val DEFAULT_ENABLE_DEFERRED_SPEECH = true
    }
}

data object LLModelPreferences : WowTelemetryKey<String>(key = stringPreferencesKey(MODEL_KEY), DEFAULT_MODEL)

data object BatchFlushStrategyPreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(FLUSH_STRATEGY_KEY), BatchFlushStrategy.SILENCE_WATCHDOG.name)

data object BatchSilenceTimeoutSecondsPreferences :
    WowTelemetryKey<Int>(key = intPreferencesKey(SILENCE_TIMEOUT_KEY), DEFAULT_SILENCE_TIMEOUT_SECONDS)

data object TemperaturePreferences :
    WowTelemetryKey<Double>(key = doublePreferencesKey(TEMPERATURE_KEY), DEFAULT_TEMPERATURE)

data object EffortModePreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(EFFORT_MODE_KEY), EffortMode.BALANCED.name)

data object SupporterFeedingModePreferences :
    WowTelemetryKey<String>(
        key = stringPreferencesKey(SUPPORTER_FEEDING_MODE_KEY),
        SupporterFeedingMode.DIRECT_ATTACHMENT.name
    )

data object SupporterSummaryModelPreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(SUPPORTER_SUMMARY_MODEL_KEY), "")

// TTS Preferences
data object TtsSpeechRatePreferences :
    WowTelemetryKey<Float>(key = floatPreferencesKey(TTS_SPEECH_RATE_KEY), DEFAULT_TTS_SPEECH_RATE)

data object TtsPitchPreferences :
    WowTelemetryKey<Float>(key = floatPreferencesKey(TTS_PITCH_KEY), DEFAULT_TTS_PITCH)

data object TtsLanguagePreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(TTS_LANGUAGE_KEY), DEFAULT_TTS_LANGUAGE)

data object TtsVoiceNamePreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(TTS_VOICE_NAME_KEY), DEFAULT_TTS_VOICE_NAME)

data object TtsEnginePackagePreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(TTS_ENGINE_PACKAGE_KEY), DEFAULT_TTS_ENGINE_PACKAGE)

// STT Preferences
data object SttLanguagePreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(STT_LANGUAGE_KEY), DEFAULT_STT_LANGUAGE)

data object SttPartialResultsPreferences :
    WowTelemetryKey<Boolean>(key = booleanPreferencesKey(STT_PARTIAL_RESULTS_KEY), DEFAULT_STT_PARTIAL_RESULTS)

data object SttMaxResultsPreferences :
    WowTelemetryKey<Int>(key = intPreferencesKey(STT_MAX_RESULTS_KEY), DEFAULT_STT_MAX_RESULTS)

data object SttLanguageModelPreferences :
    WowTelemetryKey<String>(key = stringPreferencesKey(STT_LANGUAGE_MODEL_KEY), DEFAULT_STT_LANGUAGE_MODEL)

data object AutoStopTtsOnListeningPreferences :
    WowTelemetryKey<Boolean>(
        key = booleanPreferencesKey(AUTO_STOP_TTS_ON_LISTENING_KEY),
        DEFAULT_AUTO_STOP_TTS_ON_LISTENING,
    )

data object EnableDeferredSpeechPreferences :
    WowTelemetryKey<Boolean>(
        key = booleanPreferencesKey(ENABLE_DEFERRED_SPEECH_KEY),
        DEFAULT_ENABLE_DEFERRED_SPEECH,
    )
