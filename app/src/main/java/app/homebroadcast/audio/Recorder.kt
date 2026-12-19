package app.homebroadcast.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File

data class RecordedClip(
    val bytes: ByteArray,
    val durationMs: Long,
    val file: File,
)

/** Records an AAC-LC / MP4 (m4a) clip from the microphone. */
class Recorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAtMs = 0L

    private fun recordingsDir(): File = File(context.cacheDir, "recordings").apply { mkdirs() }

    @Synchronized
    fun start(): Boolean {
        releaseRecorder()
        val out = File(recordingsDir(), "clip-${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96000)
            r.setAudioChannels(1)
            r.setOutputFile(out.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            file = out
            startedAtMs = SystemClock.elapsedRealtime()
            true
        } catch (_: Exception) {
            try {
                r.release()
            } catch (_: Exception) {
            }
            out.delete()
            false
        }
    }

    /** Stops recording and returns the clip, or null if nothing usable was recorded. */
    @Synchronized
    fun stop(): RecordedClip? {
        val r = recorder ?: return null
        val out = file
        val elapsed = SystemClock.elapsedRealtime() - startedAtMs
        recorder = null
        file = null
        var stoppedOk = true
        try {
            r.stop()
        } catch (_: Exception) {
            stoppedOk = false
        } finally {
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
        if (!stoppedOk || out == null || !out.exists()) {
            out?.delete()
            return null
        }
        val bytes = try {
            out.readBytes()
        } catch (_: Exception) {
            ByteArray(0)
        }
        if (bytes.isEmpty()) {
            out.delete()
            return null
        }
        val durationMs = readDurationMs(out) ?: elapsed
        // Keep only the newest recording file.
        try {
            recordingsDir().listFiles()?.forEach { f ->
                if (f.name != out.name && f.name.endsWith(".m4a")) f.delete()
            }
        } catch (_: Exception) {
        }
        return RecordedClip(bytes, durationMs, out)
    }

    @Synchronized
    fun cancel() {
        releaseRecorder()
        file?.delete()
        file = null
    }

    private fun releaseRecorder() {
        val r = recorder
        recorder = null
        if (r != null) {
            try {
                r.stop()
            } catch (_: Exception) {
            }
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
        file?.delete()
        file = null
    }

    private fun readDurationMs(f: File): Long? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
        } catch (_: Exception) {
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }
}
