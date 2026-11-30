package com.cacaosd.wowtelemetry.domain.logging

import kotlinx.coroutines.CancellationException

fun logClientError(operation: String, error: Throwable) {
    if (error !is CancellationException) {
        println("[ERROR] $operation\n${error.stackTraceToString()}")
    }
}
