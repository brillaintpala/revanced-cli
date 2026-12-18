package app.revanced.eduplayer.captions

import app.revanced.eduplayer.youtube.CaptionCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SrtExporterTest {

    @Test
    fun `timestamps format as srt`() {
        assertEquals("00:00:01,500", SrtExporter.timestamp(1_500))
        assertEquals("01:02:03,004", SrtExporter.timestamp(3_723_004))
        assertEquals("00:00:00,000", SrtExporter.timestamp(0))
        assertEquals("00:00:00,000", SrtExporter.timestamp(-5)) // clamped
    }

    @Test
    fun `srt output contains index arrow and text`() {
        val srt = SrtExporter.toSrt(
            listOf(
                CaptionCue(0, 1_500, "First line"),
                CaptionCue(1_500, 3_000, "Second line"),
            ),
        )
        assertTrue(srt.startsWith("1\n00:00:00,000 --> 00:00:01,500\nFirst line"))
        assertTrue(srt.contains("2\n00:00:01,500 --> 00:00:03,000\nSecond line"))
    }

    @Test
    fun `round trip parse preserves timing and text`() {
        val cues = listOf(
            CaptionCue(0, 1_000, "Hello"),
            CaptionCue(1_000, 2_500, "World of lectures"),
            CaptionCue(75_000, 78_000, "Later segment"),
        )
        val parsed = SrtExporter.parse(SrtExporter.toSrt(cues))
        assertEquals(cues.size, parsed.size)
        cues.forEachIndexed { i, cue ->
            assertEquals(cue.startMs, parsed[i].startMs)
            assertEquals(cue.endMs, parsed[i].endMs)
            assertEquals(cue.text, parsed[i].text)
        }
    }

    @Test
    fun `multi-line cue text is flattened to one line`() {
        val srt = SrtExporter.toSrt(listOf(CaptionCue(0, 1_000, "Line A\nLine B")))
        assertTrue(srt.contains("Line A Line B"))
        assertEquals(1, SrtExporter.parse(srt).size)
    }

    @Test
    fun `parse tolerates windows line endings and blank blocks`() {
        val srt = "1\r\n00:00:00,000 --> 00:00:01,000\r\nHello\r\n\r\n2\r\n00:00:01,000 --> 00:00:02,000\r\nWorld\r\n"
        val parsed = SrtExporter.parse(srt)
        assertEquals(2, parsed.size)
        assertEquals("Hello", parsed[0].text)
        assertEquals("World", parsed[1].text)
    }

    @Test
    fun `save writes a sanitized srt file`() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "srt-test-${System.nanoTime()}")
        val file = SrtExporter.save(dir, "My Video: Lecture #1?", listOf(CaptionCue(0, 500, "Hi")))
        assertTrue(file.exists())
        assertTrue(file.name.endsWith(".srt"))
        assertTrue("unsafe chars in name: ${file.name}",
            !file.name.contains(':') && !file.name.contains('?') && !file.name.contains('#'))
        assertEquals(1, SrtExporter.parse(file.readText()).size)
        file.delete()
        dir.delete()
    }
}
