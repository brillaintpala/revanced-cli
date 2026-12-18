package app.revanced.eduplayer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.revanced.eduplayer.EduPlayerApp
import app.revanced.eduplayer.ai.AiDecider
import app.revanced.eduplayer.data.SettingsRepository
import app.revanced.eduplayer.net.RequestManager
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * AI Settings: NVIDIA API configuration, the AI Decider model manager with
 * automatic/manual refresh, RPM meter, request queue and error log —
 * everything the spec's "AI settings" section requires.
 */
@Composable
fun AiSettingsScreen() {
    val app = remember { EduPlayerApp.instance }
    val settings = app.settings
    val decider = app.aiDecider
    val requestManager = app.requestManager
    val scope = rememberCoroutineScope()

    val deciderState by decider.state.collectAsState()
    val stats by requestManager.stats.collectAsState()
    val log by requestManager.log.collectAsState()
    // Subscription so switches/radios re-render when a setting changes.
    @Suppress("UNUSED_VARIABLE")
    val settingsRev by settings.revision.collectAsState()

    var apiKeyInput by remember { mutableStateOf(settings.apiKey ?: "") }
    var apiBaseUrlInput by remember { mutableStateOf(settings.apiBaseUrl) }
    var keyVisible by remember { mutableStateOf(false) }
    var savedFlash by remember { mutableStateOf<String?>(null) }
    var refreshResult by remember { mutableStateOf<String?>(null) }
    var showRefreshDialog by remember { mutableStateOf(false) }

    // Kick the automatic 24 h refresh when the screen opens.
    LaunchedEffect(Unit) {
        if (settings.apiKey != null && decider.isAutoRefreshDue()) {
            scope.launch {
                refreshResult = decider.refresh("auto-24h")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // ── API configuration ──
        SectionHeader("NVIDIA API")

        OutlinedTextField(
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            label = { Text("API key (build.nvidia.com)") },
            supportingText = {
                Text("Stored encrypted on-device. Never committed to the repo.")
            },
            singleLine = true,
            visualTransformation = if (keyVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                TextButton(onClick = { keyVisible = !keyVisible }) {
                    Text(if (keyVisible) "Hide" else "Show")
                }
            },
        )

        OutlinedTextField(
            value = apiBaseUrlInput,
            onValueChange = { apiBaseUrlInput = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            label = { Text("API base URL") },
            singleLine = true,
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Button(onClick = {
                settings.apiKey = apiKeyInput.trim().ifEmpty { null }
                settings.apiBaseUrl = apiBaseUrlInput.trim()
                savedFlash = "Saved."
            }) { Text("Save") }
            OutlinedButton(onClick = {
                apiKeyInput = ""
                settings.apiKey = null
                savedFlash = "API key removed."
            }) { Text("Clear key") }
        }
        savedFlash?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        HorizontalDivider()

        // ── Model manager / AI Decider ──
        SectionHeader("AI Decider — model manager")

        val state = deciderState
        Text(
            if (state.lastRefreshMs > 0) {
                "Last refresh: " + SimpleDateFormat("dd MMM HH:mm", Locale.US)
                    .format(Date(state.lastRefreshMs)) +
                    if (state.fromCache) " (cached)" else ""
            } else {
                "Never refreshed"
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Button(
                onClick = {
                    if (settings.apiKey == null) {
                        refreshResult = "Add your NVIDIA API key first."
                    } else {
                        showRefreshDialog = true
                        scope.launch {
                            val summary = decider.refresh("manual")
                            val probe = if (settings.apiKey != null) {
                                "\n" + decider.probeSelection()
                            } else {
                                ""
                            }
                            refreshResult = summary + probe
                            showRefreshDialog = false
                        }
                    }
                },
                enabled = !state.refreshing,
            ) { Text("Refresh models") }
            OutlinedButton(
                onClick = {
                    scope.launch { refreshResult = decider.probeSelection() }
                },
                enabled = settings.apiKey != null && state.models.isNotEmpty() &&
                    !state.refreshing,
            ) { Text("Probe now") }
        }

        if (state.refreshing) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Text(
                state.refreshProgress ?: "Refreshing…",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        state.lastRefreshError?.let {
            Text(
                "Last refresh error: $it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        refreshResult?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        // Per-task selection table
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Selected models", style = MaterialTheme.typography.labelLarge)
                if (state.models.isEmpty()) {
                    StatusText("No models fetched yet — save your API key and refresh.")
                } else {
                    AiDecider.Task.entries.forEach { task ->
                        val id = decider.modelFor(task)
                        val model = state.models.find { it.id == id }
                        Column {
                            Text(
                                "${task.name.lowercase()}: $id",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                buildString {
                                    append(model?.availability ?: AiDecider.Availability.UNKNOWN)
                                    model?.latencyMs?.let { append(" · ${it.toInt()}ms") }
                                    model?.sizeB?.let { append(" · ${it}B") }
                                    model?.lastError?.let { append(" · $it") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            )
                        }
                    }
                    Text(
                        "${state.models.size} model(s) in listing · " +
                            "${state.models.count { it.availability == AiDecider.Availability.UNAVAILABLE }} unavailable",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    )
                }
            }
        }

        HorizontalDivider()

        // ── RPM meter ──
        SectionHeader("Rate limit (RPM 30)")
        val s = stats
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "${s.requestsLastMinute} / 30 requests in the last minute " +
                        "(cap ${RequestManager.EFFECTIVE_LIMIT} with margin)",
                    style = MaterialTheme.typography.bodySmall,
                )
                LinearProgressIndicator(
                    progress = { s.requestsLastMinute / 30f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Queued: ${s.queued} · In flight: ${s.inFlight} · " +
                        "Total: ${s.totalRequests} · 429s: ${s.rateLimitHits}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                )
            }
        }

        HorizontalDivider()

        // ── Content gate mode ──
        SectionHeader("Content gate (AI Decider on play)")
        listOf(
            SettingsRepository.MODE_GATE to "Block non-educational videos",
            SettingsRepository.MODE_INFORM to "Show verdict, play anyway",
            SettingsRepository.MODE_OFF to "Off (no request sent)",
        ).forEach { (mode, label) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                RadioButton(
                    selected = settings.contentGateMode == mode,
                    onClick = { settings.contentGateMode = mode },
                )
                Text(label, style = MaterialTheme.typography.bodyMedium)
            }
        }

        HorizontalDivider()

        // ── Error log ──
        SectionHeader("Request log")
        val entries = log
        if (entries.isEmpty()) {
            StatusText(
                "No errors — all requests clean.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            entries.takeLast(20).reversed().forEach { entry ->
                val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timeMs))
                Text(
                    "$time  ${entry.key}\n      ${entry.message}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }
    }

    if (showRefreshDialog) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Refreshing models") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Fetching listing and probing availability…")
                }
            },
            confirmButton = { },
        )
    }
}
