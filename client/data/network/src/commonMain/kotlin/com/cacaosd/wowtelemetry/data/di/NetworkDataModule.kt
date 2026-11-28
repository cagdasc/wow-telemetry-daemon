package com.cacaosd.wowtelemetry.data.di

import com.cacaosd.wowtelemetry.data.companion.CompanionServerControllerImpl
import com.cacaosd.wowtelemetry.data.mapper.CombatEventMapper
import com.cacaosd.wowtelemetry.data.mapper.CombatStreamMessageDecoder
import com.cacaosd.wowtelemetry.data.repository.CombatEventRepositoryImpl
import com.cacaosd.wowtelemetry.data.repository.CombatSessionReplayerImpl
import com.cacaosd.wowtelemetry.data.repository.DesktopOllamaModelRepository
import com.cacaosd.wowtelemetry.data.websocket.ManagedWebSocketClient
import com.cacaosd.wowtelemetry.domain.CombatEventRepository
import com.cacaosd.wowtelemetry.domain.companion.CompanionServerController
import com.cacaosd.wowtelemetry.domain.ollama.OllamaModelRepository
import com.cacaosd.wowtelemetry.domain.session.CombatSessionReplayer
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.pingInterval
import org.koin.dsl.module
import kotlin.time.Duration.Companion.seconds

fun networkDataModule() = module {
    single {
        HttpClient(CIO) {
            install(WebSockets) {
                pingInterval = 10.seconds
            }
        }
    }

    single {
        ManagedWebSocketClient(
            httpClient = get(),
            logError = { println(it) }
        )
    }

    single<CombatEventRepository> {
        CombatEventRepositoryImpl(
            managedWebSocketClient = get(),
            streamMessageDecoder = get(),
            sessionStore = get(),
        )
    }

    single<CombatSessionReplayer> {
        CombatSessionReplayerImpl(store = get(), decoder = get())
    }

    single { CombatEventMapper() }
    single { CombatStreamMessageDecoder(combatEventMapper = get()) }

    single<OllamaModelRepository> { DesktopOllamaModelRepository(get()) }

    single<CompanionServerController> {
        CompanionServerControllerImpl()
    }
}
