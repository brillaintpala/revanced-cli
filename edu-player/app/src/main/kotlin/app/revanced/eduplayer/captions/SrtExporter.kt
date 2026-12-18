package app.revanced.eduplayer.captions

import app.revanced.eduplayer.youtube.CaptionCue
import java.io.File

/**
 * Subtitle file export (SRT), used for "save translated subtitle files".
 * Timestamps are preserved exactly from the source cues.
 */
object SrtExporter {

    fun toSrt(cues: List<CaptionCue>): String = buildString {
        cues.forEachIndexed { index, cue ->
            append(index + 1).append('\n')
            append(timestamp(cue.startMs)).append(" --> ").append(timestamp(cue.endMs)).append('\n')
            append(cue.text.replace("\n", " ").trim()).append('\n').append('\n')
        }
    }

    /** 01:02:03,456 */
    fun timestamp(ms: Long): String {
        val total = ms.coerceAtLeast(0)
        val h = total / 3_600_000
        val m = (total % 3_600_000) / 60_000
        val s = (total % 60_000) / 1_000
        val millis = total % 1_000
        return "%02d:%02d:%02d,%03d".format(h, m, s, millis)
    }

    /**
     * Writes [cues] to an .srt file and returns it.
     * Uses the app-specific external files dir (no runtime permission needed).
     */
    fun save(dir: File, fileName: String, cues: List<CaptionCue>): File {
        dir.mkdirs()
        val safe = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "captions" }
        val file = File(dir, if (safe.endsWith(".srt")) safe else "$safe.srt")
        file.writeText(toSrt(cues))
        return file
    }

    /** Minimal parser for importing existing .srt files (used by tests + downloads). */
    fun parse(srt: String): List<CaptionCue> {
        val cues = mutableListOf<CaptionCue>()
        val blocks = srt.split(Regex("\\r?\\n\\r?\\n"))
        val timeRegex = Regex(
            "(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})\\s*-->\\s*(\\d{2}):(\\d{2}):(\\d{2}),(\\d{3})",
        )
        for (block in blocks) {
            val lines = block.lines().filter { it.isNotBlank() }
            if (lines.size < 2) continue
            val timeLineIndex = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIndex < 0) continue
            val m = timeRegex.find(lines[timeLineIndex]) ?: continue
            val g = m.groupValues
            fun t(i: Int) = g[i].toLong() * 3600_000 + g[i + 1].toLong() * 60_000 +
                g[i + 2].toLong() * 1_000 + g[i + 3].toLong()
            val start = t(1)
            val end = t(5)
            val text = lines.drop(timeLineIndex + 1).joinToString(" ").trim()
            if (text.isNotEmpty()) cues += CaptionCue(start, end, text)
        }
        return cues
    }
}
