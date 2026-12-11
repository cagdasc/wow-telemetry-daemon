package com.cacaosd.wowtelemetry.companion.di

import com.cacaosd.wowtelemetry.companion.CompanionViewModel
import com.cacaosd.wowtelemetry.companion.speech.CompanionSpeechEngine
import com.cacaosd.wowtelemetry.data.di.localDataModule
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

fun companionModule() = module {
    includes(localDataModule())

    single { CompanionSpeechEngine(get()) }

    viewModel {
        CompanionViewModel(
            dataStoreManager = get(named("companionDataStore")),
            speechEngine = get(),
        )
    }
}