package app.revanced.eduplayer.ui

import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Abc
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.ui.PlayerView
import app.revanced.eduplayer.ai.DubbingPipeline
import app.revanced.eduplayer.ai.EducationalAssistant
import app.revanced.eduplayer.player.GateUiState
import app.revanced.eduplayer.player.PlayerViewModel
import app.revanced.eduplayer.ui.components.SectionHeader
import app.revanced.eduplayer.ui.components.StatusText
import app.revanced.eduplayer.ui.components.VideoCard
import app.revanced.eduplayer.youtube.CaptionCue
import app.revanced.eduplayer.youtube.CaptionTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen video player:
 *  - AI content gate runs before playback (press play → decider decides),
 *  - caption overlay with original + translated lines and style settings,
 *  - bottom sheets for captions/translation, dubbing and the AI assistant,
 *  - resolution + speed controls, related video discovery.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    videoId: String,
    onBack: () -> Unit,
    onOpenVideo: (String) -> Unit,
    vm: PlayerViewModel = viewModel(),
) {
    val scope = rememberCoroutineScope()
    val settings = vm.settings
    @Suppress("UNUSED_VARIABLE")
    val settingsRev by settings.revision.collectAsState()
    val dubPlan by vm.dubbing.currentPlan.collectAsState()

    LaunchedEffect(videoId) { vm.load(videoId) }

    // ── Current caption line, polled from the playback position ──
    var currentCue by remember { mutableStateOf<CaptionCue?>(null) }
    LaunchedEffect(vm.sourceCues, vm.translatedCues, vm.player) {
        while (true) {
            val pos = vm.player.currentPosition
            currentCue = vm.sourceCues.firstOrNull { pos in it.startMs until it.endMs }
                ?: vm.translatedCues?.firstOrNull { pos in it.startMs until it.endMs }
            delay(200)
        }
    }

    // ── Dubbing scheduler: plays cached TTS segments in sync with the video ──
    val dubState = remember { DubScheduler(vm.player) }
    LaunchedEffect(dubPlan, vm.settings.audioTrackMode) {
        while (true) {
            val plan = dubPlan
            if (vm.settings.audioTrackMode == "dubbed_audio" && plan != null &&
                plan.state != DubbingPipeline.State.FAILED
            ) {
                dubState.tick(plan, duck = true)
            } else {
                dubState.stop()
                vm.player.volume = 1f
            }
            delay(150)
        }
    }
    DisposableEffect(Unit) { onDispose { dubState.stop() } }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            vm.loading && vm.details == null -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    StatusText(
                        if (vm.gateState == GateUiState.CHECKING) {
                            "AI Decider is checking this video…"
                        } else {
                            "Loading video…"
                        },
                    )
                }
            }
            vm.errorMessage != null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatusText(vm.errorMessage ?: "Unknown error")
                    FilledTonalButton(onClick = { vm.retryPlayback() }) { Text("Retry") }
                    TextButton(onClick = onBack) { Text("Back") }
                }
            }
            else -> {
                PlayerContent(
                    vm = vm,
                    currentCue = currentCue,
                    onBack = onBack,
                    onOpenVideo = onOpenVideo,
                    scope = scope,
                )
            }
        }

        // ── Content gate dialog: blocked videos require an explicit override ──
        if (vm.gateState == GateUiState.BLOCKED) {
            AlertDialog(
                onDismissRequest = { },
                title = { Text("AI Decider: not educational") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(vm.gateVerdictText)
                        Text(
                            vm.gateReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        )
                        Text(
                            "This app prioritises educational content. You can still " +
                                "play this video once.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { vm.overrideGateAndPlay() }) { Text("Play anyway") }
                },
                dismissButton = {
                    TextButton(onClick = onBack) { Text("Back") }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerContent(
    vm: PlayerViewModel,
    currentCue: CaptionCue?,
    onBack: () -> Unit,
    onOpenVideo: (String) -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var showCaptionSheet by remember { mutableStateOf(false) }
    var showDubSheet by remember { mutableStateOf(false) }
    var showAssistantSheet by remember { mutableStateOf(false) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var assistantResult by remember { mutableStateOf<EducationalAssistant.AssistantResult?>(null) }
    var assistantBusy by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        // ── Player surface with caption overlay ──
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black),
        ) {
            AndroidView(
                factory = { context ->
                    PlayerView(context).apply {
                        useController = true
                        player = vm.player
                        setShowSubtitleButton(false)
                    }
                },
                update = { view ->
                    if (view.player !== vm.player) view.player = vm.player
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Caption overlay: original + translated, styled per settings.
            val showOriginalLine = settings_showOriginal(vm)
            val translatedLine = vm.translatedCues?.firstOrNull {
                currentCue != null && it.startMs == currentCue.startMs
            } ?: vm.translatedCues?.firstOrNull { currentCue != null && currentCue.startMs in it.startMs until it.endMs }
            val originalLine = currentCue

            if (vm.settings.captionsEnabled && (originalLine != null || translatedLine != null)) {
                val fontScale = vm.settings.captionFontScale
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = (vm.settings.captionPositionBottom * 180).dp)
                        .background(
                            color = Color(vm.settings.captionBackgroundColor),
                            shape = RoundedCornerShape(6.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (showOriginalLine && originalLine != null && translatedLine != null) {
                        Text(
                            text = originalLine.text,
                            color = Color(vm.settings.captionTextColor).copy(alpha = 0.85f),
                            fontSize = 13.sp * fontScale,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val primary = translatedLine ?: originalLine
                    if (primary != null) {
                        Text(
                            text = primary.text,
                            color = Color(vm.settings.captionTextColor),
                            fontSize = 16.sp * fontScale,
                            textAlign = TextAlign.Center,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Translation progress ribbon.
            vm.translationProgress?.let { progress ->
                LinearProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 48.dp, vertical = 8.dp),
                )
                Text(
                    text = progress,
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 28.dp),
                )
            }

            // Gate verdict chip (inform mode) + back button.
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                if (vm.gateState == GateUiState.PASSED && vm.gateVerdictText.isNotEmpty()) {
                    Text(
                        text = "AI: ${vm.gateVerdictText}",
                        color = Color.White,
                        fontSize = 11.sp,
                        modifier = Modifier
                            .background(Color(0x88000000), RoundedCornerShape(10.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
            }
        }

        // ── Title + action row ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = vm.details?.title ?: "",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = vm.details?.channelName ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            )
            vm.playbackError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PlayerAction(Icons.Filled.Subtitles, "Captions") { showCaptionSheet = true }
            PlayerAction(Icons.Filled.Abc, "Dubbing") { showDubSheet = true }
            PlayerAction(Icons.Filled.GraphicEq, "AI Tutor") { showAssistantSheet = true }
            PlayerAction(Icons.Filled.PictureAsPdf, "Quality") { showQualityMenu = true }
            PlayerAction(Icons.Filled.Speed, "Speed") { showSpeedMenu = true }
        }

        if (showQualityMenu) {
            AlertDialog(
                onDismissRequest = { showQualityMenu = false },
                title = { Text("Resolution") },
                text = {
                    Column {
                        if (vm.availableHeights.isEmpty()) {
                            Text("Adaptive stream (auto quality)")
                        } else {
                            vm.availableHeights.forEach { h ->
                                TextButton(onClick = {
                                    vm.selectResolution(h)
                                    showQualityMenu = false
                                }) {
                                    Text(if (h == vm.selectedHeight) "${h}p  ✓" else "${h}p")
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showQualityMenu = false }) { Text("Close") }
                },
            )
        }

        if (showSpeedMenu) {
            AlertDialog(
                onDismissRequest = { showSpeedMenu = false },
                title = { Text("Playback speed") },
                text = {
                    Column {
                        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { s ->
                            TextButton(onClick = {
                                vm.setSpeed(s)
                                showSpeedMenu = false
                            }) {
                                Text(if (s == vm.playbackSpeed) "${s}x  ✓" else "${s}x")
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSpeedMenu = false }) { Text("Close") }
                },
            )
        }

        // ── Related videos ──
        if (vm.relatedVideos.isNotEmpty()) {
            SectionHeader("More like this")
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(vm.relatedVideos, key = { "rel-${it.id}" }) { video ->
                    VideoCard(video = video, onClick = { onOpenVideo(video.id) })
                }
            }
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
    }

    // ── Captions & translation sheet ──
    if (showCaptionSheet) {
        ModalBottomSheet(onDismissRequest = { showCaptionSheet = false }) {
            CaptionPanel(vm = vm, onClose = { showCaptionSheet = false })
        }
    }

    // ── Dubbing sheet ──
    if (showDubSheet) {
        ModalBottomSheet(onDismissRequest = { showDubSheet = false }) {
            DubPanel(vm = vm, onClose = { showDubSheet = false })
        }
    }

    // ── AI tutor sheet ──
    if (showAssistantSheet) {
        ModalBottomSheet(onDismissRequest = { showAssistantSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("AI Tutor", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Works from this video's transcript only — no invented content.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
                EducationalAssistant.Action.entries.forEach { action ->
                    OutlinedButton(
                        onClick = {
                            if (!assistantBusy) {
                                assistantBusy = true
                                assistantResult = null
                                scope.launch {
                                    assistantResult = vm.runAssistant(action)
                                    assistantBusy = false
                                }
                            }
                        },
                        enabled = !assistantBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(action.label)
                    }
                }
                if (assistantBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Thinking…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                assistantResult?.let { result ->
                    Text(
                        text = if (result.ok) result.text else "⚠ ${result.text}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.ok) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(240.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(8.dp),
                            )
                            .padding(8.dp)
                            .verticalScroll(
                                rememberScrollState(),
                            ),
                    )
                }
                TextButton(onClick = { showAssistantSheet = false }, modifier = Modifier.align(Alignment.End)) {
                    Text("Close")
                }
            }
        }
    }
}

@Composable
private fun PlayerAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp))
        Text(label, fontSize = 10.sp, maxLines = 1)
    }
}

private fun settings_showOriginal(vm: PlayerViewModel): Boolean = vm.settings.showOriginalCaption

// ── Dubbing audio scheduler ────────────────────────────────────────────────

/**
 * Plays cached TTS segment files in sync with the ExoPlayer position.
 * Missing segments degrade to original audio; drift > 180 ms resyncs.
 */
class DubScheduler(private val player: androidx.media3.exoplayer.ExoPlayer) {
    private var mediaPlayer: MediaPlayer? = null
    private var activeKey: String? = null

    fun tick(plan: DubbingPipeline.DubPlan, duck: Boolean) {
        val pos = player.currentPosition
        val segment = plan.segments.firstOrNull {
            pos >= it.cue.startMs && pos < it.cue.endMs && it.audioPath != null
        }

        if (segment == null) {
            stop()
            if (duck) player.volume = 1f
            return
        }

        val key = "${segment.cue.startMs}:${segment.audioPath}"
        if (key != activeKey) {
            start(segment.audioPath!!, key, pos - segment.cue.startMs)
        } else {
            // Drift correction.
            val mp = mediaPlayer ?: return
            val expected = (pos - segment.cue.startMs).toInt().coerceAtLeast(0)
            val actual = try {
                mp.currentPosition
            } catch (_: IllegalStateException) {
                return
            }
            if (kotlin.math.abs(actual - expected) > 180) {
                runCatching { mp.seekTo(expected) }
            }
        }
        if (duck) player.volume = 0.12f
    }

    private fun start(path: String, key: String, offsetMs: Long) {
        stop()
        runCatching {
            val mp = MediaPlayer()
            mp.setDataSource(path)
            mp.setOnPreparedListener { p ->
                runCatching { p.seekTo(offsetMs.toInt().coerceAtLeast(0)) }
                p.start()
            }
            mp.setOnErrorListener { _, _, _ -> true }
            mp.prepareAsync()
            mediaPlayer = mp
            activeKey = key
        }.onFailure {
            mediaPlayer = null
            activeKey = null
        }
    }

    fun stop() {
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        activeKey = null
    }
}
