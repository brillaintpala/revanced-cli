package app.revanced.eduplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.data.HistoryRepository
import app.revanced.eduplayer.ui.components.EduChip
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import app.revanced.eduplayer.ui.components.VideoCard

/**
 * Home: education-first entry point. Category chips jump straight into
 * educational searches (JEE/NEET/tutorials/…), plus local history.
 * Every entry point leads to YouTube search results — nothing else.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    onSearch: (String) -> Unit,
    onOpenVideo: (String) -> Unit,
) {
    val app = remember { EduPlayerApp.instance }
    val history = remember { HistoryRepository(app.settings) }
    @Suppress("UNUSED_VARIABLE")
    val settingsRev by app.settings.revision.collectAsState()

    var query by remember { mutableStateOf("") }

    val categories = listOf(
        "JEE Physics" to "JEE physics full chapter lecture",
        "JEE Chemistry" to "JEE chemistry one shot",
        "JEE Maths" to "JEE maths complete revision",
        "NEET Biology" to "NEET biology full course",
        "NEET Physics" to "NEET physics one shot",
        "NEET Chemistry" to "NEET chemistry full chapter",
        "Tutorials" to "programming tutorial for beginners",
        "Academic Lectures" to "university lecture course",
        "Concept Explanations" to "concept explained simply",
        "One-Shot Revisions" to "one shot revision lecture",
    )

    val searchHistory = history.searchHistory()
    val watchHistory = history.watchHistory()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search YouTube for lectures…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
            )
        }

        item {
            FlowRow(
                modifier = Modifier.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                categories.forEach { (label, q) ->
                    EduChip(label = label, selected = false, onClick = { onSearch(q) })
                }
            }
        }

        if (query.isNotBlank() && query.length >= 3) {
            item {
                androidx.compose.material3.TextButton(
                    onClick = { onSearch(query.trim()) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                ) {
                    Text("Search YouTube for “$query”")
                }
            }
        }

        if (searchHistory.isNotEmpty()) {
            item { SectionHeader("Recent searches") }
            items(searchHistory.take(6), key = { "s-$it" }) { q ->
                androidx.compose.material3.ListItem(
                    headlineContent = { Text(q) },
                    leadingContent = { Icon(Icons.Filled.Search, contentDescription = null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSearch(q) },
                )
            }
        }

        if (watchHistory.isNotEmpty()) {
            item { SectionHeader("Continue learning") }
            items(watchHistory.take(8), key = { "w-${it.id}" }) { video ->
                VideoCard(video = video, onClick = { onOpenVideo(video.id) })
            }
        }

        if (searchHistory.isEmpty() && watchHistory.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 48.dp, start = 32.dp, end = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusText(
                        "YouTube-only educational player.\n" +
                            "Pick a category above or search for a lecture.",
                    )
                }
            }
        }
    }
}
