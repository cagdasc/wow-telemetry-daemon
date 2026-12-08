package com.cacaosd.wowtelemetry.agent.provider

import org.springframework.ai.chat.model.ChatModel

interface ChatModelProvider {
    fun chatModel(
        modelName: String,
        temperature: Double,
        contextLength: Long,
    ): ChatModel
}
