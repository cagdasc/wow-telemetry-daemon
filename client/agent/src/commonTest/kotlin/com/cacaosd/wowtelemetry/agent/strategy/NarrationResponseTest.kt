package com.cacaosd.wowtelemetry.agent.strategy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NarrationResponseTest {
    @Test
    fun keepsFullAnswerAndUsesShortSpeechFromSameResponse() {
        val result = parseNarrationResponse(
            "The full answer with detail.\n<tts>The short answer.</tts>",
            inputTokens = 123,
            model = "model",
        )
        assertEquals("The full answer with detail.", result.text)
        assertEquals("The short answer.", result.ttsText)
        assertEquals(123, result.inputTokens)
        assertNull(result.ttsError)
    }

    @Test
    fun refusesLongOrMissingSpeechWithoutLosingFullAnswer() {
        val fullText = "A".repeat(361)
        for (speech in listOf(null, " ", "word ".repeat(51), "B".repeat(361))) {
            val response = if (speech == null) fullText else "$fullText\n<tts>$speech</tts>"
            val result = parseNarrationResponse(response, null, "model")
            assertEquals(fullText, result.text)
            assertNull(result.ttsText)
            assertNotNull(result.ttsError)
        }
    }

    @Test
    fun reusesShortFullTextWhenSpeechIsMissingAndRejectsEmptyText() {
        val result = parseNarrationResponse("Short answer.", null, "model")
        assertEquals("Short answer.", result.ttsText)
        assertNull(result.ttsError)
        assertFailsWith<IllegalStateException> {
            parseNarrationResponse(" ", null, "model")
        }
    }

    @Test
    fun malformedMarkersDoNotDiscardTheResponseOrBecomeSpeech() {
        val response = "Full answer.\n<tts>unfinished summary"
        val result = parseNarrationResponse(response, null, "model")
        assertEquals(response, result.text)
        assertNull(result.ttsText)
        assertNotNull(result.ttsError)
    }

    @Test
    fun preservesTextAfterSpeechSection() {
        val result = parseNarrationResponse("Answer.\n<TTS>Short answer.</TTS>\nMore detail.", null, "model")
        assertEquals("Answer.\n\nMore detail.", result.text)
        assertEquals("Short answer.", result.ttsText)
    }
}
