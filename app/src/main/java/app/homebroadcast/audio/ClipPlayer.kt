package app.homebroadcast.audio

import android.media.MediaPlayer
import java.io.File

/** Plays the last recorded clip locally on the phone (preview). */
class ClipPlayer {
    private var player: MediaPlayer? = null

    fun play(file: File, onDone: () -> Unit): Boolean {
        stop()
        val mp = MediaPlayer()
        return try {
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener { p ->
                if (player === p) {
                    player = null
                    onDone()
                }
                try {
                    p.release()
                } catch (_: Exception) {
                }
            }
            mp.setOnErrorListener { p, _, _ ->
                if (player === p) {
                    player = null
                    onDone()
                }
                try {
                    p.release()
                } catch (_: Exception) {
                }
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            true
        } catch (_: Exception) {
            try {
                mp.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    fun stop() {
        val p = player ?: return
        player = null
        try {
            if (p.isPlaying) p.stop()
        } catch (_: Exception) {
        }
        try {
            p.release()
        } catch (_: Exception) {
        }
    }
}
