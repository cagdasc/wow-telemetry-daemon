package com.cacaosd.wowtelemetry.companion.speech

import com.cacaosd.wowtelemetry.data.datastore.DataStoreManager
import com.cacaosd.wowtelemetry.data.datastore.keys.AutoStopTtsOnListeningPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.EnableDeferredSpeechPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.SttLanguageModelPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.SttLanguagePreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.SttMaxResultsPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.SttPartialResultsPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.TtsEnginePackagePreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.TtsLanguagePreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.TtsPitchPreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.TtsSpeechRatePreferences
import com.cacaosd.wowtelemetry.data.datastore.keys.TtsVoiceNamePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

class SpeechSettingsRepository(private val dataStoreManager: DataStoreManager) {

    val speechConfig: Flow<SpeechConfig> = combine(
        dataStoreManager.readData(TtsSpeechRatePreferences),
        dataStoreManager.readData(TtsPitchPreferences),
        dataStoreManager.readData(TtsLanguagePreferences),
        dataStoreManager.readData(TtsVoiceNamePreferences),
        dataStoreManager.readData(SttLanguagePreferences),
        dataStoreManager.readData(SttPartialResultsPreferences),
        dataStoreManager.readData(SttMaxResultsPreferences),
        dataStoreManager.readData(SttLanguageModelPreferences),
        dataStoreManager.readData(AutoStopTtsOnListeningPreferences),
        dataStoreManager.readData(EnableDeferredSpeechPreferences),
        dataStoreManager.readData(TtsEnginePackagePreferences),
    ) { values: Array<Any> ->
        SpeechConfig(
            ttsSpeechRate = values[0] as Float,
            ttsPitch = values[1] as Float,
            ttsLanguage = values[2] as String,
            ttsVoiceName = values[3] as String,
            sttLanguage = values[4] as String,
            sttPartialResults = values[5] as Boolean,
            sttMaxResults = values[6] as Int,
            sttLanguageModel = values[7] as String,
            autoStopTtsOnListening = values[8] as Boolean,
            enableDeferredSpeech = values[9] as Boolean,
            ttsEnginePackageName = values[10] as String,
        )
    }

    suspend fun saveConfig(config: SpeechConfig) {
        dataStoreManager.updateData { preferences ->
            preferences[TtsSpeechRatePreferences.key] = config.ttsSpeechRate
            preferences[TtsPitchPreferences.key] = config.ttsPitch
            preferences[TtsLanguagePreferences.key] = config.ttsLanguage
            preferences[TtsVoiceNamePreferences.key] = config.ttsVoiceName
            preferences[SttLanguagePreferences.key] = config.sttLanguage
            preferences[SttPartialResultsPreferences.key] = config.sttPartialResults
            preferences[SttMaxResultsPreferences.key] = config.sttMaxResults
            preferences[SttLanguageModelPreferences.key] = config.sttLanguageModel
            preferences[AutoStopTtsOnListeningPreferences.key] = config.autoStopTtsOnListening
            preferences[EnableDeferredSpeechPreferences.key] = config.enableDeferredSpeech
            preferences[TtsEnginePackagePreferences.key] = config.ttsEnginePackageName
        }
    }
}