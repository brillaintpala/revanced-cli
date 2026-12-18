package app.revanced.eduplayer.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI Decider selection logic: capability inference, size parsing, ranking
 * priority (availability → latency → size → quality floor) and the
 * "never assume a dead model still works" rule.
 */
class AiDeciderTest {

    private fun model(
        id: String,
        caps: Set<String>,
        sizeB: Double? = null,
        latencyMs: Double? = null,
        availability: AiDecider.Availability = AiDecider.Availability.AVAILABLE,
    ) = AiDecider.ModelInfo(
        id = id,
        capabilities = caps,
        sizeB = sizeB,
        latencyMs = latencyMs,
        availability = availability,
    )

    // region Capability inference

    @Test
    fun `llama-family models are text capable`() {
        val caps = AiDecider.inferCapabilities("meta/llama-3.1-8b-instruct")
        assertTrue("text expected in $caps", "text" in caps)
        assertTrue("gate expected in $caps", "gate" in caps)
    }

    @Test
    fun `whisper models are caption capable`() {
        val caps = AiDecider.inferCapabilities("openai/whisper-large-v3")
        assertTrue("captioning expected in $caps", "captioning" in caps)
    }

    @Test
    fun `tts models are speech capable`() {
        val caps = AiDecider.inferCapabilities("nvidia/magpie-tts-multilingual")
        assertTrue("speech expected in $caps", "speech" in caps)
    }

    @Test
    fun `translation specific models are translation capable`() {
        val caps = AiDecider.inferCapabilities("facebook/nllb-200-3.3B")
        assertTrue("translation expected in $caps", "translation" in caps)
    }

    @Test
    fun `unknown model ids get no capabilities instead of wrong ones`() {
        val caps = AiDecider.inferCapabilities("mystery-9000")
        assertTrue("unexpected caps for unknown model: $caps", caps.isEmpty())
    }

    // endregion

    // region Size parsing

    @Test
    fun `parameter size is parsed from model ids`() {
        assertEquals(8.0, AiDecider.parseSize("meta/llama-3.1-8b-instruct")!!, 0.01)
        assertEquals(70.0, AiDecider.parseSize("llama-2-70b-chat")!!, 0.01)
        assertEquals(0.5, AiDecider.parseSize("phi-3-mini-0.5b")!!, 0.01)
        assertEquals(null, AiDecider.parseSize("whisper-large-v3"))
    }

    // endregion

    // region Ranking

    @Test
    fun `available low latency model beats unavailable fast model`() {
        val models = listOf(
            model("a-dead", setOf("text"), 1.0, latencyMs = 10.0,
                availability = AiDecider.Availability.UNAVAILABLE),
            model("b-alive", setOf("text"), 8.0, latencyMs = 900.0),
        )
        val selection = AiDecider.selectModelsStatic(models, AiDecider.Task.TEXT)
        assertEquals("b-alive", selection)
    }

    @Test
    fun `lower latency wins between two available models`() {
        val models = listOf(
            model("slow-8b", setOf("text"), 8.0, latencyMs = 800.0),
            model("fast-8b", setOf("text"), 8.0, latencyMs = 120.0),
        )
        assertEquals("fast-8b", AiDecider.selectModelsStatic(models, AiDecider.Task.TEXT))
    }

    @Test
    fun `equal latency prefers smaller model but never below quality floor`() {
        // Same latency: 0.5B is below the 1B floor for text → 3B wins.
        val belowFloor = listOf(
            model("tiny-0.5b", setOf("text"), 0.5, latencyMs = 100.0),
            model("ok-3b", setOf("text"), 3.0, latencyMs = 100.0),
        )
        assertEquals("ok-3b", AiDecider.selectModelsStatic(belowFloor, AiDecider.Task.TEXT))

        // Both above floor: smaller wins.
        val bothFine = listOf(
            model("mid-3b", setOf("text"), 3.0, latencyMs = 100.0),
            model("mid-8b", setOf("text"), 8.0, latencyMs = 100.0),
        )
        assertEquals("mid-3b", AiDecider.selectModelsStatic(bothFine, AiDecider.Task.TEXT))
    }

    @Test
    fun `selection only considers models with the task capability`() {
        val models = listOf(
            model("speech-only", setOf("speech"), 1.0, latencyMs = 10.0),
            model("text-model", setOf("text"), 8.0, latencyMs = 500.0),
        )
        assertEquals(
            "text-model",
            AiDecider.selectModelsStatic(models, AiDecider.Task.TEXT),
        )
        assertEquals(
            "speech-only",
            AiDecider.selectModelsStatic(models, AiDecider.Task.SPEECH),
        )
    }

    @Test
    fun `unknown latency sorts after measured latency`() {
        val models = listOf(
            model("measured", setOf("text"), 8.0, latencyMs = 900.0),
            model("unmeasured", setOf("text"), 1.0, latencyMs = null),
        )
        assertEquals("measured", AiDecider.selectModelsStatic(models, AiDecider.Task.TEXT))
    }

    @Test
    fun `selection falls back when no candidate exists`() {
        val models = listOf(model("speech-only", setOf("speech")))
        assertEquals(
            AiDecider.FALLBACK_MODEL,
            AiDecider.selectModelsStatic(models, AiDecider.Task.TRANSLATION),
        )
    }

    @Test
    fun `empty listing falls back instead of crashing`() {
        assertEquals(
            AiDecider.FALLBACK_MODEL,
            AiDecider.selectModelsStatic(emptyList(), AiDecider.Task.GATE),
        )
    }

    // endregion

    // region Model JSON round-trip (cache integrity)

    @Test
    fun `model info survives json round trip`() {
        val original = AiDecider.ModelInfo(
            id = "meta/llama-3.1-8b-instruct",
            ownedBy = "meta",
            capabilities = setOf("text", "gate"),
            sizeB = 8.0,
            latencyMs = 142.5,
            availability = AiDecider.Availability.AVAILABLE,
            lastError = null,
        )
        val restored = AiDecider.ModelInfo.fromJson(original.toJson())
        assertEquals(original.id, restored.id)
        assertEquals(original.capabilities, restored.capabilities)
        assertEquals(original.sizeB!!, restored.sizeB!!, 0.01)
        assertEquals(original.latencyMs!!, restored.latencyMs!!, 0.01)
        assertEquals(original.availability, restored.availability)
    }

    @Test
    fun `unavailable state survives json round trip for deprecation memory`() {
        val dead = AiDecider.ModelInfo(
            id = "gone-model",
            capabilities = setOf("text"),
            availability = AiDecider.Availability.UNAVAILABLE,
            lastError = "HTTP 404",
        )
        val restored = AiDecider.ModelInfo.fromJson(dead.toJson())
        assertEquals(AiDecider.Availability.UNAVAILABLE, restored.availability)
        assertEquals("HTTP 404", restored.lastError)
        assertNotNull(restored.lastError)
        assertFalse(
            "dead model must stay dead after reload",
            restored.availability == AiDecider.Availability.AVAILABLE,
        )
    }

    // endregion
}
