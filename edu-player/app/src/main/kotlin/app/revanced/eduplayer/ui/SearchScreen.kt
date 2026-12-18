package app.revanced.eduplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.data.HistoryRepository
import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import app.revanced.eduplayer.ui.components.VideoCard
import app.revanced.eduplayer.youtube.SearchSuggestion
import app.revanced.eduplayer.youtube.VideoItem
import app.revanced.eduplayer.youtube.YouTubeClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Search: YouTube search results with debounced suggestions, error surfacing
 * and local search history. Results are YouTube videos only.
 */
@Composable
fun SearchScreen(
    initialQuery: String,
    onOpenVideo: (String) -> Unit,
) {
    val app = remember { EduPlayerApp.instance }
    val yt = remember { YouTubeClient(app.requestManager) }
    val history = remember { HistoryRepository(app.settings) }
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf(initialQuery) }
    var suggestions by remember { mutableStateOf<List<SearchSuggestion>>(emptyList()) }
    var results by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSuggestions by remember { mutableStateOf(false) }

    // Debounced suggestion fetch (300 ms) — one request per pause, not per keystroke.
    LaunchedEffect(query) {
        suggestions = emptyList()
        if (query.length < 3) return@LaunchedEffect
        delay(300)
        runCatching { yt.suggestions(query) }
            .onSuccess { suggestions = it }
            .onFailure { suggestions = emptyList() }
    }

    fun runSearch(term: String) {
        val q = term.trim()
        if (q.isEmpty()) return
        query = q
        showSuggestions = false
        loading = true
        error = null
        history.addSearch(q)
        scope.launch {
            runCatching { yt.search(q) }
                .onSuccess { page ->
                    results = page.videos
                    if (page.videos.isEmpty()) {
                        error = "No results for “$q”. Try different keywords."
                    }
                }
                .onFailure { t ->
                    error = "Search failed: ${t.message ?: t.javaClass.simpleName}"
                    results = emptyList()
                }
            loading = false
        }
    }

    // Auto-run the initial query when arriving from Home chips.
    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) runSearch(initialQuery)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = { results = emptyList(); query = ""; showSuggestions = false }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    showSuggestions = true
                },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Search YouTube…") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = ""; suggestions = emptyList() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
            )
        }

        when {
            showSuggestions && suggestions.isNotEmpty() -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(suggestions, key = { "sg-${it.query}" }) { s ->
                        ListItem(
                            headlineContent = { Text(s.query) },
                            leadingContent = { Icon(Icons.Filled.Search, contentDescription = null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { runSearch(s.query) },
                        )
                    }
                }
            }
            loading -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    StatusText("Searching YouTube…")
                }
            }
            error != null -> {
                StatusText(
                    text = error ?: "",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                )
            }
            results.isNotEmpty() -> {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    item { SectionHeader("${results.size} results") }
                    items(results, key = { it.id }) { video ->
                        VideoCard(video = video, onClick = { onOpenVideo(video.id) })
                    }
                }
            }
            else -> {
                StatusText(
                    text = "Type at least 3 letters for suggestions,\n" +
                        "or press search to find lectures.",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                )
            }
        }
    }
}
