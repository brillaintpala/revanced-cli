package app.revanced.eduplayer.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Downloads: saved subtitle files and generated dubbing segments.
 * Files live in app-specific storage (no permission prompts) and can be
 * shared out via the system share sheet.
 */
@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    val app = remember { EduPlayerApp.instance }
    val scope = rememberCoroutineScope()

    var filesVersion by remember { mutableStateOf(0) }

    val subtitleDir = remember {
        File(context.getExternalFilesDir(null), "downloads")
    }
    val dubDir = remember { File(app.settings.cacheRoot, "dub_segments") }

    val subtitles = remember(filesVersion) {
        subtitleDir.listFiles()?.filter { it.isFile && it.name.endsWith(".srt") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }
    val dubSegments = remember(filesVersion) {
        dubDir.listFiles()?.filter { it.isFile && it.length() > 0 }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item { SectionHeader("Saved subtitles") }
        if (subtitles.isEmpty()) {
            item {
                StatusText(
                    "No saved subtitles yet.\n" +
                        "Open a video → Captions → Save SRT.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            items(subtitles, key = { "srt-${it.name}" }) { file ->
                FileRow(
                    title = file.name,
                    subtitle = "${file.length() / 1024} KB",
                    onShare = {
                        val uri = androidx.core.content.FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file,
                        )
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/x-subrip"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Share subtitles"))
                    },
                    onDelete = {
                        scope.launch {
                            withContext(Dispatchers.IO) { file.delete() }
                            filesVersion++
                        }
                    },
                )
            }
        }

        item { SectionHeader("Dubbing segments") }
        if (dubSegments.isEmpty()) {
            item {
                StatusText(
                    "No dubbing audio generated yet.\n" +
                        "Open a video → Dubbing → Generate dubbing.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            item {
                Text(
                    "${dubSegments.size} cached segment(s) · " +
                        "${dubSegments.sumOf { it.length() } / (1024 * 1024)} MB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            items(dubSegments.take(50), key = { "dub-${it.name}" }) { file ->
                FileRow(
                    title = file.name.take(48),
                    subtitle = "${file.length() / 1024} KB",
                    onShare = null,
                    onDelete = {
                        scope.launch {
                            withContext(Dispatchers.IO) { file.delete() }
                            filesVersion++
                        }
                    },
                )
            }
            item {
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { dubSegments.forEach { it.delete() } }
                            filesVersion++
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Clear all segments") }
            }
        }
    }
}

@Composable
private fun FileRow(
    title: String,
    subtitle: String,
    onShare: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        }
        if (onShare != null) {
            IconButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = "Share")
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = "Delete")
        }
    }
}
