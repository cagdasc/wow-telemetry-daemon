package com.cacaosd.wowtelemetry.companion

import android.app.Application
import com.cacaosd.platform.core.config.PlatformConfiguration
import com.cacaosd.platform.core.di.platformConfiguration
import com.cacaosd.platform.coroutines.di.platformCoroutines
import com.cacaosd.wowtelemetry.companion.di.companionModule
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin

class CompanionApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@CompanionApplication)
            platformCoroutines()
            platformConfiguration(PlatformConfiguration(context = this@CompanionApplication))
            modules(companionModule())
        }
    }
}
