@file:OptIn(ExperimentalComposeUiApi::class)

package com.cacaosd.wowtelemetry.client

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.application
import androidx.compose.ui.window.v2.Window
import androidx.lifecycle.ViewModelStore
import com.cacaosd.platform.core.config.PlatformConfiguration
import com.cacaosd.platform.core.di.platformConfiguration
import com.cacaosd.platform.coroutines.di.platformCoroutines
import com.cacaosd.wowtelemetry.agent.di.agentModule
import com.cacaosd.wowtelemetry.client.cli.CommandLineParser
import com.cacaosd.wowtelemetry.client.di.appModule
import com.cacaosd.wowtelemetry.client.filechooser.chooseLogFile
import com.cacaosd.wowtelemetry.client.filechooser.chooseSessionFile
import com.cacaosd.wowtelemetry.data.database.AppDatabase
import com.cacaosd.wowtelemetry.data.database.CharacterProfileDatabase
import com.cacaosd.wowtelemetry.domain.logging.logClientError
import io.ktor.client.HttpClient
import org.koin.compose.KoinApplication
import org.koin.compose.LocalKoinApplication
import org.koin.core.Koin
import java.awt.SystemTray

private const val WINDOW_TITLE = "WoW Telemetry Client"
private val WINDOW_MIN_SIZE = DpSize(width = 1400.dp, height = 1100.dp)

fun main(args: Array<String>) = application {
    val config = CommandLineParser.parse(args) ?: return@application

    KoinApplication(
        application = {
            platformCoroutines()
            platformConfiguration(PlatformConfiguration())

            allowOverride(false)
            modules(appModule(), agentModule())
        },
        content = {
            val koin = LocalKoinApplication.current
            val database = koin.get<AppDatabase>()
            val profileDatabase = koin.get<CharacterProfileDatabase>()
            val httpClient = koin.get<HttpClient>()
            val viewModel = koin.get<TelemetryViewModel>()
            val viewModelStore = remember(viewModel) {
                ViewModelStore().apply { put("TelemetryViewModel", viewModel) }
            }
            val traySupported = remember { SystemTray.isSupported() }
            var windowVisible by remember { mutableStateOf(true) }
            val trayIcon = remember {
                object : Painter() {
                    override val intrinsicSize = Size(32f, 32f)
                    override fun DrawScope.onDraw() {
                        drawCircle(Color(0xFFCAAA64))
                        drawCircle(Color(0xFF292136), radius = size.minDimension * 0.32f)
                    }
                }
            }
            viewModel.start()

            if (traySupported) {
                Tray(
                    icon = trayIcon,
                    tooltip = WINDOW_TITLE,
                    onAction = { windowVisible = true },
                    menu = {
                        Item("Show", onClick = { windowVisible = true })
                        Item("Quit", onClick = {
                            shutdown(viewModelStore, httpClient, database, profileDatabase, koin)
                            exitApplication()
                        })
                    },
                )
            }
            Window(
                onCloseRequest = {
                    if (traySupported) {
                        windowVisible = false
                    } else {
                        shutdown(viewModelStore, httpClient, database, profileDatabase, koin)
                        exitApplication()
                    }
                },
                title = WINDOW_TITLE,
                minSize = WINDOW_MIN_SIZE,
                visible = windowVisible,
            ) {
                App(
                    initialWebsocketUrl = config.websocketUrl,
                    viewModel = viewModel,
                    pickSessionFile = ::chooseSessionFile,
                    pickLogFile = ::chooseLogFile,
                )
            }
        }
    )
}

private fun shutdown(
    viewModelStore: ViewModelStore,
    httpClient: HttpClient,
    database: AppDatabase,
    profileDatabase: CharacterProfileDatabase,
    koin: Koin,
) {
    runCatching { viewModelStore.clear() }.onFailure { logClientError("Could not clear view models", it) }
    runCatching { httpClient.close() }.onFailure { logClientError("Could not close HTTP client", it) }
    runCatching { database.close() }.onFailure { logClientError("Could not close app database", it) }
    runCatching { profileDatabase.close() }.onFailure { logClientError("Could not close profile database", it) }
    runCatching { koin.close() }.onFailure { logClientError("Could not close dependency container", it) }
}
