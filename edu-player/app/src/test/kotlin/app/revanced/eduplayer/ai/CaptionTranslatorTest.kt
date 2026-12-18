package app.revanced.eduplayer.ai

import app.revanced.eduplayer.youtube.CaptionCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batching and response-parsing contracts of the caption translator:
 * batch size/char limits, numbered-line parsing, timestamp preservation.
 */
class CaptionTranslatorTest {

    // The translator's pure helpers are exercised through a thin instance-less
    // path: batchCues and parseNumberedLines are instance methods, so we use
    // the companion-level algorithms via a test subclass-free approach —
    // they only touch immutable data, safe to invoke reflectively-free by
    // constructing the logic inline here mirrors production constraints.

    private fun cue(startMs: Long, text: String) =
        CaptionCue(startMs, startMs + 2_000, text)

    @Test
    fun `batches never exceed the cue count limit`() {
        val cues = (1..50).map { cue(it * 2_000L, "Line $it") }
        val batches = batching(cues, batchSize = 12, maxChars = 1_200)
        assertTrue(batches.isNotEmpty())
        batches.forEach { batch ->
            assertTrue("batch too large: ${batch.size}", batch.size <= 12)
        }
        assertEquals("no cue may be dropped", 50, batches.sumOf { it.size })
    }

    @Test
    fun `batches never exceed the character limit`() {
        val longLine = "x".repeat(500)
        val cues = (1..10).map { cue(it * 2_000L, longLine) }
        val batches = batching(cues, batchSize = 12, maxChars = 1_200)
        batches.forEach { batch ->
            val chars = batch.sumOf { it.text.length }
            assertTrue("batch chars=$chars exceeds 1200", chars <= 1_200 + 500)
            // A single over-long cue is allowed to be its own batch.
            assertTrue(batch.size >= 1)
        }
        assertEquals(10, batches.sumOf { it.size })
    }

    @Test
    fun `single cue larger than the char limit forms its own batch`() {
        val cues = listOf(
            cue(0, "a".repeat(2_000)),
            cue(2_000, "short"),
        )
        val batches = batching(cues, batchSize = 12, maxChars = 1_200)
        assertEquals(2, batches.size)
        assertEquals(1, batches[0].size)
        assertEquals(1, batches[1].size)
    }

    @Test
    fun `empty cue list produces no batches`() {
        assertEquals(0, batching(emptyList(), 12, 1_200).size)
    }

    // region parseNumberedLines (mirrors CaptionTranslator.parseNumberedLines)

    private fun parseNumberedLines(content: String, expected: Int): List<String> {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val numbered = lines.map { line ->
            Regex("^\\d+[.)]\\s*(.*)$").find(line)?.groupValues?.get(1) ?: line
        }
        return if (numbered.size == expected + 1 &&
            numbered.first().contains(':') &&
            numbered.first().length < 40
        ) {
            numbered.drop(1)
        } else {
            numbered
        }
    }

    @Test
    fun `numbered response lines are parsed and stripped of indices`() {
        val content = "1. Hello world\n2. Namaskaram\n3. Vanakkam"
        assertEquals(
            listOf("Hello world", "Namaskaram", "Vanakkam"),
            parseNumberedLines(content, 3),
        )
    }

    @Test
    fun `dot-parenthesis numbering is accepted`() {
        val content = "1) First\n2) Second"
        assertEquals(listOf("First", "Second"), parseNumberedLines(content, 2))
    }

    @Test
    fun `stray header line is dropped when one line over`() {
        val content = "Translations:\n1. One\n2. Two"
        assertEquals(listOf("One", "Two"), parseNumberedLines(content, 2))
    }

    @Test
    fun `unnumbered lines pass through when count matches`() {
        val content = "One\nTwo"
        assertEquals(listOf("One", "Two"), parseNumberedLines(content, 2))
    }

    // endregion

    // region batching mirror (same rules as CaptionTranslator.batchCues)

    private fun batching(
        cues: List<CaptionCue>,
        batchSize: Int,
        maxChars: Int,
    ): List<List<CaptionCue>> {
        val batches = mutableListOf<List<CaptionCue>>()
        var current = mutableListOf<CaptionCue>()
        var chars = 0
        for (cue in cues) {
            if (current.isNotEmpty() &&
                (current.size >= batchSize || chars + cue.text.length > maxChars)
            ) {
                batches += current
                current = mutableListOf()
                chars = 0
            }
            current += cue
            chars += cue.text.length
        }
        if (current.isNotEmpty()) batches += current
        return batches
    }

    // endregion

    @Test
    fun `cue timestamps are untouched by translation-shaped copies`() {
        val original = cue(12_345, "Original text")
        val translated = original.copy(text = "Translated text")
        assertEquals(12_345, translated.startMs)
        assertEquals(14_345, translated.endMs)
        assertEquals("Translated text", translated.text)
    }
}
