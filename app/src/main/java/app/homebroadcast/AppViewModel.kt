package app.homebroadcast

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.homebroadcast.audio.ClipPlayer
import app.homebroadcast.audio.RecordedClip
import app.homebroadcast.audio.Recorder
import app.homebroadcast.cast.CastBroadcaster
import app.homebroadcast.cast.CastJson
import app.homebroadcast.cast.Phase
import app.homebroadcast.cast.SpeakerProgress
import app.homebroadcast.cast.string
import app.homebroadcast.data.ClipInfo
import app.homebroadcast.data.ManualSpeaker
import app.homebroadcast.data.Speaker
import app.homebroadcast.data.SpeakerPrefs
import app.homebroadcast.discovery.SpeakerDiscovery
import app.homebroadcast.http.ClipServer
import app.homebroadcast.net.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

data class UiState(
    val discovered: List<Speaker> = emptyList(),
    val manual: List<Speaker> = emptyList(),
    val selected: Map<String, Boolean> = emptyMap(),
    val volumes: Map<String, Int> = emptyMap(),
    val discovering: Boolean = true,
    val recording: Boolean = false,
    val recordElapsedMs: Long = 0L,
    val clip: ClipInfo? = null,
    val previewPlaying: Boolean = false,
    val progress: Map<String, SpeakerProgress> = emptyMap(),
    val broadcasting: Boolean = false,
    val autoBroadcast: Boolean = true,
) {
    /** All speakers, discovered first; manual entries whose IP is already discovered are hidden. */
    val speakers: List<Speaker>
        get() {
            val discoveredHosts = discovered.map { it.host }.toSet()
            return (discovered + manual.filter { it.host !in discoveredHosts })
                .sortedWith(compareBy<Speaker>({ it.name.lowercase() }, { it.id }))
        }

    val selectedSpeakers: List<Speaker>
        get() = speakers.filter { selected[it.id] ?: true }
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = SpeakerPrefs(app)
    private val clipServer = ClipServer()
    private val recorder = Recorder(app)
    private val player = ClipPlayer()
    private val broadcaster = CastBroadcaster()
    private val discovery = SpeakerDiscovery(app) { found -> onDiscovered(found) }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val manualSpeakers = mutableListOf<Speaker>()
    private var recordingJob: Job? = null
    private var recordStartedAt = 0L
    private var currentClip: RecordedClip? = null
    private var broadcastJob: Job? = null
    private val generation = AtomicLong(0)

    /** Debug/test-only override for the host:port speakers fetch the clip from. */
    private var mediaAuthorityOverride: String? = null

    init {
        clipServer.start()
        manualSpeakers.addAll(prefs.manualSpeakers().map { it.toSpeaker() })
        _state.update {
            it.copy(
                discovered = emptyList(),
                manual = manualSpeakers.toList(),
                autoBroadcast = prefs.autoBroadcastOnRelease(),
            )
        }
        val existing = _state.value.speakers
        if (existing.isNotEmpty()) {
            val sel = existing.associate { it.id to prefs.isSelected(it.id) }
            val vol = existing.associate { it.id to prefs.volumePercent(it.id) }
            _state.update { it.copy(selected = it.selected + sel, volumes = it.volumes + vol) }
        }
        discovery.start()
    }

    // ---- Discovery ---------------------------------------------------------

    private fun onDiscovered(found: List<Speaker>) {
        _state.update { st ->
            val sel = st.selected.toMutableMap()
            val vol = st.volumes.toMutableMap()
            for (sp in found) {
                if (sp.id !in sel) sel[sp.id] = prefs.isSelected(sp.id)
                if (sp.id !in vol) vol[sp.id] = prefs.volumePercent(sp.id)
            }
            st.copy(discovered = found, selected = sel, volumes = vol, discovering = true)
        }
    }

    fun rescan() {
        // Keep the current speaker list visible while a fresh query round runs.
        _state.update { it.copy(discovering = true) }
        discovery.restart()
    }

    // ---- Speaker selection / volumes --------------------------------------

    fun setSelected(id: String, selected: Boolean) {
        prefs.setSelected(id, selected)
        _state.update { it.copy(selected = it.selected + (id to selected)) }
    }

    fun setAllSelected(selected: Boolean) {
        _state.value.speakers.forEach { setSelected(it.id, selected) }
    }

    fun setVolume(id: String, percent: Int) {
        val p = percent.coerceIn(0, 100)
        prefs.setVolumePercent(id, p)
        _state.update { it.copy(volumes = it.volumes + (id to p)) }
    }

    /** Auto-broadcast on release (default) vs. record-only so the clip can be previewed first. */
    fun setAutoBroadcast(enabled: Boolean) {
        prefs.setAutoBroadcastOnRelease(enabled)
        _state.update { it.copy(autoBroadcast = enabled) }
    }

    // ---- Manually added speakers ------------------------------------------

    fun addManualSpeaker(input: String) {
        val host = input.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        if (host.isEmpty() || host.length > 253 || !host.matches(Regex("[A-Za-z0-9._-]+"))) {
            _messages.trySend("Enter a valid IP address or hostname")
            return
        }
        if (_state.value.speakers.any { it.host.equals(host, ignoreCase = true) } ||
            _state.value.discovered.any { it.host.equals(host, ignoreCase = true) }
        ) {
            _messages.trySend("That speaker is already in the list")
            return
        }
        val speaker = Speaker(
            id = "manual:$host",
            name = "Speaker $host",
            model = "Added by IP",
            host = host,
            port = 8009,
            manual = true,
        )
        manualSpeakers.add(speaker)
        saveManual()
        _state.update { st ->
            val sel = st.selected + (speaker.id to prefs.isSelected(speaker.id))
            val vol = st.volumes + (speaker.id to prefs.volumePercent(speaker.id))
            st.copy(manual = manualSpeakers.toList(), selected = sel, volumes = vol)
        }
        // Try to fetch a friendly name/model from the device's local info endpoint.
        viewModelScope.launch {
            val info = fetchEurekaInfo(host)
            if (info != null) {
                val idx = manualSpeakers.indexOfFirst { it.id == speaker.id }
                if (idx >= 0) {
                    manualSpeakers[idx] = manualSpeakers[idx].copy(name = info.first, model = info.second)
                    saveManual()
                    _state.update { it.copy(manual = manualSpeakers.toList()) }
                }
            }
        }
    }

    fun removeManualSpeaker(id: String) {
        if (manualSpeakers.removeAll { it.id == id }) {
            saveManual()
            _state.update { it.copy(manual = manualSpeakers.toList()) }
        }
    }

    private fun saveManual() {
        prefs.saveManualSpeakers(
            manualSpeakers.map { ManualSpeaker(it.id, it.name, it.model, it.host, it.port) }
        )
    }

    private suspend fun fetchEurekaInfo(host: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        try {
            val conn = URL("http://$host:8008/setup/eureka_info?options=detail").openConnection() as HttpURLConnection
            conn.connectTimeout = 1500
            conn.readTimeout = 1500
            try {
                if (conn.responseCode != 200) return@withContext null
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val obj = CastJson.parseObject(text) ?: return@withContext null
                val name = obj.string("name")?.takeIf { it.isNotBlank() } ?: return@withContext null
                val di = obj["device_info"] as? JsonObject
                val model = (di?.string("model_name") ?: di?.string("product_name"))?.takeIf { it.isNotBlank() }
                name to (model ?: "Added by IP")
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    // ---- Debug/test hook ---------------------------------------------------

    fun setDebugMediaAuthority(authority: String?) {
        if (BuildConfig.DEBUG) mediaAuthorityOverride = authority?.takeIf { it.isNotBlank() }
    }

    // ---- Recording ---------------------------------------------------------

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun startRecording() {
        if (_state.value.recording) return
        if (!hasMicPermission()) {
            _messages.trySend("Microphone permission is needed to record")
            return
        }
        player.stop()
        _state.update { it.copy(previewPlaying = false) }
        cancelBroadcastState(clearProgress = true, announce = false)
        if (!recorder.start()) {
            _messages.trySend("Couldn't start recording — is the microphone in use?")
            return
        }
        recordStartedAt = SystemClock.elapsedRealtime()
        _state.update { it.copy(recording = true, recordElapsedMs = 0L) }
        recordingJob?.cancel()
        recordingJob = viewModelScope.launch {
            while (isActive) {
                val elapsed = SystemClock.elapsedRealtime() - recordStartedAt
                _state.update { if (it.recording) it.copy(recordElapsedMs = elapsed) else it }
                if (elapsed >= MAX_RECORD_MS) {
                    finishRecording()
                    break
                }
                delay(50)
            }
        }
    }

    fun finishRecording() {
        if (!_state.value.recording) return
        val job = recordingJob
        recordingJob = null
        job?.cancel()
        val elapsed = SystemClock.elapsedRealtime() - recordStartedAt
        _state.update { it.copy(recording = false, recordElapsedMs = 0L) }

        val clip = recorder.stop()
        if (clip == null || elapsed < MIN_RECORD_MS || clip.durationMs < MIN_RECORD_MS) {
            clip?.file?.delete()
            _messages.trySend("Too short — hold the button while you speak")
            return
        }
        currentClip = clip
        clipServer.start()
        clipServer.setClip(clip.bytes, CONTENT_TYPE)
        _state.update {
            it.copy(clip = ClipInfo(clip.durationMs, clip.bytes.size, clip.file.absolutePath))
        }
        if (_state.value.selectedSpeakers.isEmpty()) {
            _messages.trySend("Select at least one speaker to broadcast")
        } else if (_state.value.autoBroadcast) {
            broadcastCurrentClip()
        } else {
            _messages.trySend("Recorded — preview it, then tap Broadcast")
        }
    }

    // ---- Broadcast ---------------------------------------------------------

    /**
     * A tap on a speaker card: with a recorded message it broadcasts to just that
     * speaker (one-off, regardless of its checkbox); without one it toggles selection.
     */
    fun onSpeakerTapped(id: String) {
        val st = _state.value
        val speaker = st.speakers.firstOrNull { it.id == id } ?: return
        if (st.clip != null && !st.recording) {
            broadcastToSpeaker(speaker)
        } else {
            setSelected(id, !(st.selected[id] ?: true))
        }
    }

    fun broadcastCurrentClip() {
        if (_state.value.recording) return
        startBroadcast(_state.value.selectedSpeakers)
    }

    fun broadcastToSpeaker(speaker: Speaker) {
        if (_state.value.recording) return
        startBroadcast(listOf(speaker))
    }

    private fun startBroadcast(speakers: List<Speaker>) {
        val clip = currentClip ?: run {
            _messages.trySend("Hold the button to record a message first")
            return
        }
        if (_state.value.recording) return
        if (speakers.isEmpty()) {
            _messages.trySend("Select at least one speaker to broadcast")
            return
        }
        val override = if (BuildConfig.DEBUG) mediaAuthorityOverride else null
        val localIp = NetworkUtils.localIpv4Address(getApplication())
        if (localIp == null && override == null) {
            _messages.trySend("Not connected to Wi-Fi")
            return
        }
        clipServer.start()
        val url = clipServer.url(localIp ?: "", override) ?: run {
            _messages.trySend("Recording server isn't ready")
            return
        }
        val gen = generation.incrementAndGet()
        val previous = broadcastJob
        previous?.cancel()
        val volumes = _state.value.volumes
        _state.update { st ->
            val prog = st.progress.toMutableMap()
            for (s in speakers) {
                val target = (volumes[s.id] ?: SpeakerPrefs.DEFAULT_VOLUME_PERCENT).coerceIn(0, 100) / 100f
                prog[s.id] = SpeakerProgress(Phase.CONNECTING, target = target)
            }
            st.copy(progress = prog, broadcasting = true)
        }
        broadcastJob = viewModelScope.launch {
            // Let any cancelled broadcast finish restoring speaker volumes before we read them.
            if (previous != null) {
                try {
                    previous.join()
                } catch (_: CancellationException) {
                }
            }
            if (!isActive || generation.get() != gen) return@launch
            val jobs = speakers.map { speaker ->
                val target = (volumes[speaker.id] ?: SpeakerPrefs.DEFAULT_VOLUME_PERCENT).coerceIn(0, 100) / 100f
                speaker to async(Dispatchers.IO) {
                    broadcaster.broadcast(speaker, url, CONTENT_TYPE, clip.durationMs, target) { p ->
                        if (generation.get() == gen) updateProgress(speaker.id, p)
                    }
                }
            }
            val results = mutableListOf<Pair<Speaker, SpeakerProgress>>()
            for ((speaker, deferred) in jobs) {
                val result = try {
                    deferred.await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    SpeakerProgress(Phase.FAILED, error = e.message ?: "Failed")
                }
                results.add(speaker to result)
            }
            if (generation.get() == gen) {
                _state.update { it.copy(broadcasting = false) }
                val failed = results.count { it.second.phase == Phase.FAILED }
                val notRestored = results.count { it.second.phase == Phase.DONE && !it.second.restored }
                val msg = buildString {
                    if (failed == 0) {
                        append(
                            if (results.size == 1) "Broadcast sent to ${results[0].first.name}"
                            else "Broadcast sent to ${results.size} speakers"
                        )
                    } else {
                        append("Broadcast finished: ${results.size - failed} of ${results.size} speakers worked")
                    }
                    if (notRestored > 0) append(" · volume not restored on $notRestored")
                }
                _messages.trySend(msg)
            }
        }
    }

    private fun updateProgress(speakerId: String, p: SpeakerProgress) {
        _state.update { st -> st.copy(progress = st.progress + (speakerId to p)) }
    }

    fun cancelBroadcast() {
        cancelBroadcastState(clearProgress = true, announce = true)
    }

    private fun cancelBroadcastState(clearProgress: Boolean, announce: Boolean) {
        val wasBroadcasting = _state.value.broadcasting
        generation.incrementAndGet()
        broadcastJob?.cancel()
        _state.update { st ->
            if (clearProgress) st.copy(broadcasting = false, progress = emptyMap())
            else st.copy(broadcasting = false)
        }
        if (announce && wasBroadcasting) {
            _messages.trySend("Broadcast cancelled — restoring speaker volumes")
        }
    }

    // ---- Local preview -----------------------------------------------------

    fun togglePreview() {
        val clip = currentClip ?: return
        if (_state.value.previewPlaying) {
            player.stop()
            _state.update { it.copy(previewPlaying = false) }
            return
        }
        if (_state.value.recording) return
        val ok = player.play(clip.file) {
            _state.update { it.copy(previewPlaying = false) }
        }
        _state.update { it.copy(previewPlaying = ok) }
        if (!ok) _messages.trySend("Couldn't play the recording")
    }

    override fun onCleared() {
        generation.incrementAndGet()
        broadcastJob?.cancel()
        recordingJob?.cancel()
        if (_state.value.recording) recorder.cancel()
        player.stop()
        discovery.stop()
        clipServer.stop()
        super.onCleared()
    }

    companion object {
        const val CONTENT_TYPE = "audio/mp4"
        const val MIN_RECORD_MS = 350L
        const val MAX_RECORD_MS = 60_000L
    }
}
