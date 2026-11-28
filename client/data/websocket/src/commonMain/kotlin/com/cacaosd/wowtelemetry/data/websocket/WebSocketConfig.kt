package com.cacaosd.wowtelemetry.data.websocket

data class WebSocketConfig(
    val initialBackoffMs: Long = 500L,
    val maxBackoffMs: Long = 5000L,
    val backoffMultiplier: Double = 1.5,
    val autoReconnect: Boolean = true
)
