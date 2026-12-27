package com.example.data.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File

/** Simple voice-note recorder (AAC in .m4a), hard-capped at 5 minutes. */
class VoiceRecorder {

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt: Long = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var autoStopRunnable: Runnable? = null

    /** Called (main thread) when the 300s cap auto-stops recording. */
    var onAutoStop: ((Pair<File, Long>?) -> Unit)? = null

    val isRecording: Boolean get() = recorder != null

    @Synchronized
    fun start(context: Context): File {
        // Never leak a previous recorder if start() is called twice.
        cancelLocked()
        val out = File(
            context.cacheDir,
            "voice_${System.currentTimeMillis()}.m4a"
        )
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64000)
            rec.setAudioSamplingRate(44100)
            rec.setMaxDuration(MAX_DURATION_MS)
            rec.setOutputFile(out.absolutePath)
            rec.prepare()
            rec.start()
        } catch (e: Exception) {
            try { rec.release() } catch (_: Exception) {}
            out.delete()
            throw e
        }
        recorder = rec
        file = out
        startedAt = System.currentTimeMillis()
        val runnable = Runnable {
            val result = stop()
            onAutoStop?.invoke(result)
        }
        autoStopRunnable = runnable
        handler.postDelayed(runnable, MAX_DURATION_MS.toLong())
        return out
    }

    /** Stops and returns (file, durationSeconds), or null if too short/failed. */
    @Synchronized
    fun stop(): Pair<File, Long>? {
        val rec = recorder ?: return null
        val out = file
        val seconds = ((System.currentTimeMillis() - startedAt) / 1000L)
            .coerceIn(0L, MAX_DURATION_MS / 1000L)
        clearAutoStop()
        recorder = null
        file = null
        startedAt = 0L
        return try {
            rec.stop()
            if (out != null && out.exists() && out.length() > 0 && seconds >= 1) {
                out to seconds
            } else {
                out?.delete()
                null
            }
        } catch (e: Exception) {
            out?.delete()
            null
        } finally {
            try { rec.release() } catch (_: Exception) {}
        }
    }

    @Synchronized
    fun cancel() = cancelLocked()

    private fun cancelLocked() {
        clearAutoStop()
        val rec = recorder
        recorder = null
        val out = file
        file = null
        startedAt = 0L
        if (rec != null) {
            try { rec.stop() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}
        }
        out?.delete()
    }

    private fun clearAutoStop() {
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
    }

    companion object {
        const val MAX_DURATION_MS = 300_000 // 5 minutes
    }
}
