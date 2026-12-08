package com.cacaosd.wowtelemetry.agent.di

import com.cacaosd.wowtelemetry.agent.SpringAiCombatNarrator
import com.cacaosd.wowtelemetry.agent.provider.ChatModelProvider
import com.cacaosd.wowtelemetry.agent.provider.OllamaChatModelProvider
import com.cacaosd.wowtelemetry.domain.agent.CombatNarrator
import org.koin.dsl.module
import org.springframework.ai.ollama.api.OllamaApi

fun agentModule() = module {
    single { OllamaApi.builder().baseUrl("http://localhost:11434").build() }
    single<ChatModelProvider> { OllamaChatModelProvider(get()) }
    single<CombatNarrator> { SpringAiCombatNarrator(get(), get(), get()) }
}
