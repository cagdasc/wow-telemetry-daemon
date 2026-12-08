package com.cacaosd.wowtelemetry.agent.provider

import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.ollama.OllamaChatModel
import org.springframework.ai.ollama.api.OllamaApi
import org.springframework.ai.ollama.api.OllamaChatOptions

class OllamaChatModelProvider(
    private val ollamaApi: OllamaApi
) : ChatModelProvider {

    override fun chatModel(
        modelName: String,
        temperature: Double,
        contextLength: Long,
    ): ChatModel {
        val options = OllamaChatOptions.builder()
            .model(modelName)
            .temperature(temperature)
            .apply {
                if (contextLength > 0) {
                    numCtx(contextLength.toInt())
                }
            }
            .build()

        return OllamaChatModel.builder()
            .ollamaApi(ollamaApi)
            .options(options)
            .build()
    }
}
