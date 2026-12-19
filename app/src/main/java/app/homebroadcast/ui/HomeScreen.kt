package app.homebroadcast.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.homebroadcast.AppViewModel
import app.homebroadcast.R
import app.homebroadcast.UiState
import app.homebroadcast.cast.Phase
import app.homebroadcast.cast.SpeakerProgress
import app.homebroadcast.data.Speaker
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HomeScreen(vm: AppViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var hasMic by remember { mutableStateOf(vm.hasMicPermission()) }
    var showAddDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMic = granted
        if (!granted) {
            scope.launch { snackbarHostState.showSnackbar("Microphone permission is needed to record") }
        }
    }

    LaunchedEffect(Unit) {
        vm.messages.collect { msg ->
            launch { snackbarHostState.showSnackbar(msg) }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) hasMic = vm.hasMicPermission()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = { HomeTopBar(state = state, onRescan = { vm.rescan() }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (!hasMic) {
                MicPermissionBanner(
                    onGrant = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                )
            }
            SpeakerList(
                state = state,
                modifier = Modifier.weight(1f),
                onToggle = { id, sel -> vm.setSelected(id, sel) },
                onSpeakerTap = { id -> vm.onSpeakerTapped(id) },
                onVolume = { id, p -> vm.setVolume(id, p) },
                onSelectAll = { vm.setAllSelected(it) },
                onAddManual = { showAddDialog = true },
                onRemoveManual = { id -> vm.removeManualSpeaker(id) },
            )
            BroadcastDeck(
                state = state,
                hasMic = hasMic,
                onRequestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onStartRecord = { vm.startRecording() },
                onFinishRecord = { vm.finishRecording() },
                onTogglePreview = { vm.togglePreview() },
                onBroadcast = { vm.broadcastCurrentClip() },
                onCancelBroadcast = { vm.cancelBroadcast() },
                onAutoBroadcast = { vm.setAutoBroadcast(it) },
            )
        }
    }

    if (showAddDialog) {
        AddSpeakerDialog(
            onDismiss = { showAddDialog = false },
            onAdd = { host ->
                vm.addManualSpeaker(host)
                showAddDialog = false
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeTopBar(state: UiState, onRescan: () -> Unit) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
        ),
        title = {
            Column {
                Text(
                    text = "Home Broadcast",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                val count = state.speakers.size
                val selectedCount = state.selectedSpeakers.size
                val subtitle = when {
                    count == 0 && state.discovering -> "Looking for speakers…"
                    count == 0 -> "No speakers found yet"
                    count == 1 -> "1 speaker found · $selectedCount selected"
                    else -> "$count speakers found · $selectedCount selected"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        actions = {
            IconButton(onClick = onRescan) {
                Icon(
                    painter = painterResource(R.drawable.ic_refresh),
                    contentDescription = "Rescan for speakers",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun MicPermissionBanner(onGrant: () -> Unit) {
    Surface(
        color = Color(0xFF2A2320),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mic),
                contentDescription = null,
                tint = RecOrange,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "Allow microphone access to record messages",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onGrant) {
                Text("Grant", color = RecOrange, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun SpeakerList(
    state: UiState,
    modifier: Modifier = Modifier,
    onToggle: (String, Boolean) -> Unit,
    onSpeakerTap: (String) -> Unit,
    onVolume: (String, Int) -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onAddManual: () -> Unit,
    onRemoveManual: (String) -> Unit,
) {
    val speakers = state.speakers
    val clipReady = state.clip != null && !state.recording
    val allSelected = speakers.isNotEmpty() && speakers.all { state.selected[it.id] ?: true }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (speakers.isEmpty()) {
            item(key = "empty") {
                EmptySpeakersCard(discovering = state.discovering, onAddManual = onAddManual)
            }
        } else {
            item(key = "header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SPEAKERS",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            letterSpacing = 1.2.sp,
                        )
                        if (clipReady) {
                            Text(
                                text = "Tap a speaker to broadcast only to it",
                                style = MaterialTheme.typography.bodySmall,
                                color = BrightBlue,
                            )
                        }
                    }
                    TextButton(
                        onClick = { onSelectAll(!allSelected) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) {
                        Text(
                            text = if (allSelected) "Clear all" else "Select all",
                            style = MaterialTheme.typography.labelLarge,
                            color = BrightBlue,
                        )
                    }
                }
            }
            items(speakers, key = { it.id }) { speaker ->
                SpeakerCard(
                    speaker = speaker,
                    selected = state.selected[speaker.id] ?: true,
                    volumePercent = state.volumes[speaker.id] ?: 70,
                    progress = state.progress[speaker.id],
                    onTap = { onSpeakerTap(speaker.id) },
                    onToggle = { onToggle(speaker.id, it) },
                    onVolume = { onVolume(speaker.id, it) },
                    onRemove = if (speaker.manual) ({ onRemoveManual(speaker.id) }) else null,
                )
            }
            item(key = "add") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = onAddManual) {
                        Icon(
                            painter = painterResource(R.drawable.ic_add),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Add speaker by IP",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptySpeakersCard(discovering: Boolean, onAddManual: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 26.dp),
        ) {
            if (discovering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    strokeWidth = 3.dp,
                    color = BrightBlue,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Searching for speakers on your Wi-Fi…",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
            }
            Text(
                text = "Google Home and Google Home Mini speakers on the same network will appear here automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = onAddManual) {
                Icon(
                    painter = painterResource(R.drawable.ic_add),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Add speaker by IP")
            }
        }
    }
}

@Composable
private fun SpeakerCard(
    speaker: Speaker,
    selected: Boolean,
    volumePercent: Int,
    progress: SpeakerProgress?,
    onTap: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onVolume: (Int) -> Unit,
    onRemove: (() -> Unit)?,
) {
    val cardColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
        label = "cardColor",
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = cardColor),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable { onTap() },
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        ),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_speaker),
                        contentDescription = null,
                        tint = if (selected) BrightBlue else DimText,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = speaker.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${speaker.model} · ${speaker.host}",
                        style = MaterialTheme.typography.bodySmall,
                        color = DimText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onRemove != null) {
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete),
                            contentDescription = "Remove ${speaker.name}",
                            tint = DimText,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onToggle(it) },
                    colors = CheckboxDefaults.colors(
                        checkedColor = BrightBlue,
                        uncheckedColor = DimText,
                        checkmarkColor = OnBrightBlue,
                    ),
                )
            }
            AnimatedVisibility(visible = selected) {
                Column(modifier = Modifier.padding(start = 4.dp, end = 10.dp, bottom = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Broadcast volume",
                            style = MaterialTheme.typography.bodySmall,
                            color = DimText,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "$volumePercent%",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Slider(
                        value = volumePercent.toFloat(),
                        onValueChange = { onVolume(it.roundToInt()) },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = BrightBlue,
                            activeTrackColor = BrightBlue,
                            inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                    )
                }
            }
            if (progress != null) {
                val (color, text) = progressDisplay(progress)
                val working = progress.phase != Phase.DONE && progress.phase != Phase.FAILED
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
                ) {
                    if (working) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = color,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(color)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = color,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun BroadcastDeck(
    state: UiState,
    hasMic: Boolean,
    onRequestPermission: () -> Unit,
    onStartRecord: () -> Unit,
    onFinishRecord: () -> Unit,
    onTogglePreview: () -> Unit,
    onBroadcast: () -> Unit,
    onCancelBroadcast: () -> Unit,
    onAutoBroadcast: (Boolean) -> Unit,
) {
    val recording = state.recording
    val clip = state.clip
    val autoBroadcast = state.autoBroadcast
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 10.dp,
        tonalElevation = 2.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Broadcast on release",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (autoBroadcast) {
                            "Releasing the button sends the message right away"
                        } else {
                            "Releasing only saves the message so you can preview it first"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = DimText,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = autoBroadcast,
                    onCheckedChange = onAutoBroadcast,
                    enabled = !recording,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = OnBrightBlue,
                        checkedTrackColor = BrightBlue,
                        uncheckedThumbColor = DimText,
                        uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                        uncheckedBorderColor = MaterialTheme.colorScheme.outline,
                        disabledCheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
                        disabledUncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                )
            }
            Spacer(Modifier.height(6.dp))
            if (clip != null && !recording) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "LAST MESSAGE",
                            style = MaterialTheme.typography.labelSmall,
                            color = DimText,
                            letterSpacing = 1.2.sp,
                        )
                        Text(
                            text = "${formatSeconds(clip.durationMs)} · ${formatSize(clip.sizeBytes)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    FilledTonalIconButton(
                        onClick = onTogglePreview,
                        modifier = Modifier.size(42.dp),
                    ) {
                        Icon(
                            painter = painterResource(
                                if (state.previewPlaying) R.drawable.ic_stop else R.drawable.ic_play
                            ),
                            contentDescription = if (state.previewPlaying) "Stop preview" else "Play preview",
                            tint = BrightBlue,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onBroadcast,
                        enabled = !state.broadcasting,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BrightBlue,
                            contentColor = OnBrightBlue,
                        ),
                    ) {
                        Text(
                            text = if (state.broadcasting) "Sending…" else "Broadcast",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (state.broadcasting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Broadcasting — speaker volumes will be restored after",
                        style = MaterialTheme.typography.bodySmall,
                        color = BrightBlue,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onCancelBroadcast) {
                        Text("Cancel", color = DimText)
                    }
                }
            }

            val pulse by rememberInfiniteTransition(label = "recordPulse").animateFloat(
                initialValue = 1f,
                targetValue = 1.14f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 650),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "recordPulseScale",
            )

            val currentHasMic by rememberUpdatedState(hasMic)
            val currentOnStart by rememberUpdatedState(onStartRecord)
            val currentOnFinish by rememberUpdatedState(onFinishRecord)
            val currentOnRequest by rememberUpdatedState(onRequestPermission)

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(112.dp),
            ) {
                if (recording) {
                    Box(
                        modifier = Modifier
                            .size(104.dp)
                            .graphicsLayer {
                                scaleX = pulse
                                scaleY = pulse
                                alpha = 0.22f
                            }
                            .clip(CircleShape)
                            .background(RecOrange)
                    )
                }
                val buttonColor by animateColorAsState(
                    targetValue = when {
                        recording -> RecOrange
                        hasMic -> BrightBlue
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    label = "recordButtonColor",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(buttonColor)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onPress = {
                                    if (!currentHasMic) {
                                        currentOnRequest()
                                        return@detectTapGestures
                                    }
                                    currentOnStart()
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        currentOnFinish()
                                    }
                                }
                            )
                        },
                ) {
                    Icon(
                        painter = painterResource(
                            if (recording) R.drawable.ic_stop else R.drawable.ic_mic
                        ),
                        contentDescription = "Hold to record",
                        tint = when {
                            recording -> OnRecOrange
                            hasMic -> OnBrightBlue
                            else -> DimText
                        },
                        modifier = Modifier.size(38.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            val label = when {
                recording -> "Recording ${formatSeconds(state.recordElapsedMs)} · " +
                    if (autoBroadcast) "release to broadcast" else "release when done"
                !hasMic -> "Microphone access needed to record"
                autoBroadcast -> "Hold to record · release to broadcast"
                else -> "Hold to record · release to preview"
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (recording) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    recording -> RecOrange
                    !hasMic -> DimText
                    else -> MaterialTheme.colorScheme.onSurface
                },
                textAlign = TextAlign.Center,
            )
            if (clip == null && !recording) {
                Text(
                    text = if (autoBroadcast) {
                        "Your message plays on the selected speakers; their volumes are restored afterwards."
                    } else {
                        "Auto-broadcast is off: release saves the message so you can listen before sending."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = DimText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 2.dp, start = 8.dp, end = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun AddSpeakerDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        title = {
            Text("Add speaker by IP", fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column {
                Text(
                    text = "If a speaker doesn't show up automatically, enter its IP address on your Wi-Fi.",
                    style = MaterialTheme.typography.bodySmall,
                    color = DimText,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("IP address") },
                    placeholder = { Text("192.168.10.220") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(text) },
                enabled = text.isNotBlank(),
            ) {
                Text("Add", color = if (text.isNotBlank()) BrightBlue else DimText, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = DimText)
            }
        },
    )
}

internal fun formatSeconds(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000.0
    return String.format(Locale.US, "%.1f s", seconds)
}

private fun formatSize(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> "${(bytes / 1024.0).roundToInt().coerceAtLeast(1)} KB"
}

internal fun formatVolume(level: Float, muted: Boolean): String {
    val pct = (level.coerceIn(0f, 1f) * 100f).roundToInt()
    return if (muted) "$pct% (muted)" else "$pct%"
}

internal fun progressDisplay(p: SpeakerProgress): Pair<Color, String> {
    val orig = p.original?.let { formatVolume(it.level, it.muted) }
    val tgt = p.target?.let { formatVolume(it, false) }
    return when (p.phase) {
        Phase.CONNECTING -> BrightBlue to "Connecting to speaker…"
        Phase.READING_VOLUME -> BrightBlue to "Reading speaker volume…"
        Phase.SETTING_VOLUME -> BrightBlue to "Speaker at ${orig ?: "?"} → setting $tgt…"
        Phase.LAUNCHING -> BrightBlue to "Starting playback at $tgt (was $orig)…"
        Phase.PLAYING -> BrightBlue to "Playing at $tgt…"
        Phase.RESTORING_VOLUME -> BrightBlue to "Restoring volume to $orig…"
        Phase.DONE -> if (p.restored) {
            OkGreen to "Done · volume restored to $orig"
        } else {
            RecOrange to "Done · couldn't restore volume to $orig"
        }
        Phase.FAILED -> ErrRed to if (p.restored && orig != null) {
            "${p.error ?: "Failed"} · volume restored to $orig"
        } else {
            "${p.error ?: "Failed"}${if (orig != null) " · volume NOT restored (was $orig)" else ""}"
        }
    }
}
