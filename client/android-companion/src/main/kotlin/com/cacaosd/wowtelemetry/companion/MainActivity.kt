package com.cacaosd.wowtelemetry.companion

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.androidx.viewmodel.ext.android.viewModel

private const val LOCAL_NETWORK_PERMISSION_API = 37
private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

class MainActivity : ComponentActivity() {

    private val viewModel: CompanionViewModel by viewModel()
    private var hasAudioPermission by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasAudioPermission = isGranted
    }

    private val localNetworkMutex = Mutex()
    private var pendingLocalNetwork: CompletableDeferred<Boolean>? = null
    private lateinit var localNetworkPermission: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Keep screen awake while foreground companion screen is active
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        checkAudioPermission()
        requestLocalNetworkPermission()
        lifecycleScope.launch {
            ensureLocalNetworkAccess()
        }

        setContent {
            val state by viewModel.uiState.collectAsState()

            ChronicleTheme {
                CompanionScreen(
                    state = state,
                    hasAudioPermission = hasAudioPermission,
                    onRequestPermission = {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onUpdateHost = viewModel::updateHost,
                    onUpdatePort = viewModel::updatePort,
                    onToggleConnectionConfig = viewModel::toggleConnectionConfig,
                    onConnect = viewModel::connect,
                    onDisconnect = viewModel::disconnect,
                    onStartListening = viewModel::startListening,
                    onStopListening = viewModel::stopListening,
                    onStopSpeaking = viewModel::stopSpeaking,
                    onToggleExpansion = viewModel::toggleMessageExpansion,
                    onReplayMessage = viewModel::replayMessage,
                    onClearMessages = viewModel::clearMessages,
                    onDismissError = viewModel::clearError,
                    onSendMessage = viewModel::sendMessage,
                    onSelectEncounters = viewModel::selectEncounters,
                    onUpdateTtsSettings = viewModel::updateTtsSettings,
                    onTestTts = { viewModel.speechEngine.speak("Test message from WoW Telemetry companion") },
                )
            }
        }
    }

    private fun checkAudioPermission() {
        hasAudioPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocalNetworkPermission() {
        localNetworkPermission = registerForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { granted ->
            pendingLocalNetwork?.complete(granted)
            pendingLocalNetwork = null
        }
    }

    private suspend fun ensureLocalNetworkAccess(): String? {
        if (Build.VERSION.SDK_INT < LOCAL_NETWORK_PERMISSION_API) return null
        val permission = LOCAL_NETWORK_PERMISSION
        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val granted = localNetworkMutex.withLock {
            val result = CompletableDeferred<Boolean>()
            pendingLocalNetwork = result
            localNetworkPermission.launch(permission)
            result.await()
        }
        return if (granted) {
            null
        } else {
            "Local network access was denied. Allow \"Nearby devices\" for this app in system settings to reach the daemon."
        }
    }
}