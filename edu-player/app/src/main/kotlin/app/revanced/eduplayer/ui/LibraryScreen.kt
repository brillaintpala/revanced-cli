package app.revanced.eduplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.data.HistoryRepository
import app.revanced.eduplayer.data.PlaylistRepository
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import app.revanced.eduplayer.ui.components.VideoCard

/**
 * Library: watch history, search history and local playlists.
 */
@Composable
fun LibraryScreen(
    onOpenVideo: (String) -> Unit,
    onSearch: (String) -> Unit,
) {
    val app = remember { EduPlayerApp.instance }
    val history = remember { HistoryRepository(app.settings) }
    @Suppress("UNUSED_VARIABLE")
    val settingsRev by app.settings.revision.collectAsState()
    val playlists = remember { PlaylistRepository(app.settings) }

    var playlistVersion by remember { mutableStateOf(0) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var expandedPlaylist by remember { mutableStateOf<String?>(null) }

    val watchHistory = remember(playlistVersion) { history.watchHistory() }
    val playlistNames = remember(playlistVersion) { playlists.names() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // ── Playlists ──
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                SectionHeader("Playlists")
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                IconButton(onClick = { showCreateDialog = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "New playlist")
                }
            }
        }

        if (playlistNames.isEmpty()) {
            item {
                StatusText(
                    "No playlists yet — tap + to create one, " +
                        "then save videos from the player.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            items(playlistNames, key = { "pl-$it" }) { name ->
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(
                            onClick = {
                                expandedPlaylist = if (expandedPlaylist == name) null else name
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                "$name (${playlists.videos(name).size})",
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        IconButton(onClick = {
                            playlists.delete(name)
                            playlistVersion++
                            if (expandedPlaylist == name) expandedPlaylist = null
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete playlist")
                        }
                    }
                    if (expandedPlaylist == name) {
                        playlists.videos(name).forEach { video ->
                            VideoCard(video = video, onClick = { onOpenVideo(video.id) })
                        }
                    }
                    HorizontalDivider()
                }
            }
        }

        // ── Watch history ──
        item { SectionHeader("Watch history") }
        if (watchHistory.isEmpty()) {
            item {
                StatusText(
                    "Nothing watched yet.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            items(watchHistory.take(30), key = { "h-${it.id}" }) { video ->
                VideoCard(video = video, onClick = { onOpenVideo(video.id) })
            }
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    TextButton(onClick = {
                        history.clearWatchHistory()
                        playlistVersion++
                    }) { Text("Clear history") }
                }
            }
        }

        // ── Recent searches ──
        item { SectionHeader("Recent searches") }
        val searches = history.searchHistory()
        if (searches.isEmpty()) {
            item {
                StatusText(
                    "No searches yet.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else {
            items(searches, key = { "q-$it" }) { q ->
                TextButton(
                    onClick = { onSearch(q) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                ) {
                    Text(q, modifier = Modifier.fillMaxWidth())
                }
            }
            item {
                TextButton(
                    onClick = { history.clearSearchHistory(); playlistVersion++ },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Clear searches") }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New playlist") },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("e.g. Physics revision") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (playlists.create(newPlaylistName)) {
                        playlistVersion++
                    }
                    newPlaylistName = ""
                    showCreateDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            },
        )
    }
}
