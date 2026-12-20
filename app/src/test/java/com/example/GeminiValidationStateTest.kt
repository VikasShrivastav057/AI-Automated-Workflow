package com.example

import com.example.data.GeminiAiService
import com.example.ui.AiflowViewModel
import com.example.ui.GeminiValidationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiValidationStateTest {

    @Test
    fun preservedGeminiModelsMatchExistingConfiguration() {
        assertEquals("gemini-4-hydrogen", GeminiAiService.PRIMARY_MODEL)
        assertEquals("gemini-3.5-flash-lite", GeminiAiService.FALLBACK_MODEL)
        assertEquals(
            listOf("gemini-4-hydrogen", "gemini-3.5-flash-lite"),
            AiflowViewModel.PRESERVED_GEMINI_MODELS
        )
        assertEquals("openai/gpt-oss-20b", AiflowViewModel.DEFAULT_GROQ_MODEL)
    }

    @Test
    fun validationStateDefaultsAreHonestNotMocked() {
        val state = GeminiValidationState()
        assertEquals("IDLE", state.status)
        assertEquals("NOT_CHECKED", state.appCheckStatus)
        assertEquals("gemini-4-hydrogen", state.primaryModel)
        assertEquals("gemini-3.5-flash-lite", state.fallbackModel)
        assertEquals(0L, state.durationMs)
        assertTrue(state.responsePreview.isEmpty())
        assertTrue(state.errorMessage.isEmpty())
    }

    @Test
    fun resolveAgentProviderDoesNotSilentlySwitchWhenDisabled() {
        val disabled = AiflowViewModel.resolveAgentProvider(
            requestedProvider = "GROQ",
            defaultProvider = "GEMINI",
            enabledProviders = setOf("GEMINI"),
            autoSwitch = false
        )
        assertTrue(disabled.isFailure)
        assertTrue(disabled.exceptionOrNull()?.message.orEmpty().contains("automatic switching is disabled"))

        val explicitFallback = AiflowViewModel.resolveAgentProvider(
            requestedProvider = "GROQ",
            defaultProvider = "GEMINI",
            enabledProviders = setOf("GEMINI"),
            autoSwitch = true
        )
        assertTrue(explicitFallback.isSuccess)
        assertEquals("GEMINI", explicitFallback.getOrNull())

        val direct = AiflowViewModel.resolveAgentProvider(
            requestedProvider = "groq",
            defaultProvider = "GEMINI",
            enabledProviders = setOf("GEMINI", "GROQ"),
            autoSwitch = false
        )
        assertEquals("GROQ", direct.getOrNull())
    }
}
