package com.cacaosd.wowtelemetry.data.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import okio.Path.Companion.toPath

fun createDataStore(producePath: () -> String): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(
        produceFile = { producePath().toPath() }
    )

internal const val settingsDataStoreFileName = "wow-telemetry-settings.preferences_pb"
internal const val companionSettingsDataStoreFileName = "companion-settings.preferences_pb"