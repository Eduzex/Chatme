package com.example.data.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File

/**
 * Simple voice-note recorder (AAC in .m4a), hard-capped at 5 minutes.
 *
 * Single-finalize design (audit B1): the 5-minute handler, the
 * MediaRecorder max-duration info event, and a manual [stop] all funnel
 * into one finalize path, so the recording is produced exactly once and
 * never discarded by a race:
 * - If [onAutoStop] is set, an auto-stop delivers the result to it once;
 *   a later [stop] returns null (already delivered, no double-send).
 * - If [onAutoStop] is NOT set, an auto-stop keeps the result pending and
 *   the next [stop] returns it (so a UI timer calling stop() at 300s
 *   still sends the full recording instead of losing it).
 * - Repeated [stop]/[cancel]/[dispose] calls are safe no-ops, and
 *   [cancel] never deletes a file already handed to the caller.
 */
class VoiceRecorder {

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAtElapsedMs: Long = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var autoStopRunnable: Runnable? = null

    // Result of an auto-stop that nobody has claimed yet (onAutoStop was
    // null). Claimed by the next stop(); discarded by cancel()/start().
    private var pendingResult: Pair<File, Long>? = null
    private var hasPendingResult: Boolean = false

    // Monotonic generation so a stale handler/info callback from a previous
    // recording can never finalize (or deliver) the current one.
    private var generation: Long = 0L

    /**
     * Called (main thread) once when the 300s cap auto-stops recording,
     * with (file, durationSeconds), or null if the recording failed.
     * Set this before [start] to receive the auto-stopped recording.
     */
    @Volatile
    var onAutoStop: ((Pair<File, Long>?) -> Unit)? = null

    val isRecording: Boolean
        @Synchronized get() = recorder != null

    @Synchronized
    fun start(context: Context): File {
        // Never leak a previous recorder / unclaimed recording on re-start.
        cancelLocked()
        generation++
        val gen = generation
        // filesDir, not cacheDir: the system may purge cache mid-record or
        // while a failed upload is waiting for retry (audit W6/B22).
        val dir = File(context.filesDir, "voice_notes").apply { mkdirs() }
        val out = File(dir, "voice_${System.currentTimeMillis()}.m4a")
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
            // ~64kbps * 300s = 2.4MB; cap a little above that.
            rec.setMaxFileSize(4L * 1024 * 1024)
            rec.setOutputFile(out.absolutePath)
            rec.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) {
                    onAutoStopEvent(gen)
                }
            }
            rec.setOnErrorListener { _, _, _ -> onRecorderError(gen) }
            rec.prepare()
            rec.start()
        } catch (e: Exception) {
            try { rec.release() } catch (_: Exception) {}
            out.delete()
            throw e
        }
        recorder = rec
        file = out
        startedAtElapsedMs = SystemClock.elapsedRealtime()
        val runnable = Runnable { onAutoStopEvent(gen) }
        autoStopRunnable = runnable
        handler.postDelayed(runnable, MAX_DURATION_MS.toLong())
        return out
    }

    /**
     * Stops and returns (file, durationSeconds), or null if too
     * short/failed/already delivered. If the 5-minute cap already
     * auto-stopped and no [onAutoStop] claimed the result, returns that
     * pending recording instead of discarding it.
     */
    @Synchronized
    fun stop(): Pair<File, Long>? {
        if (hasPendingResult) {
            val result = pendingResult
            pendingResult = null
            hasPendingResult = false
            return result
        }
        if (recorder == null) return null
        return finalizeLocked()
    }

    /** Discards any in-progress or unclaimed recording. Safe to repeat. */
    @Synchronized
    fun cancel() = cancelLocked()

    /** Alias for [cancel] for lifecycle owners. Safe to repeat. */
    fun dispose() = cancel()

    private fun onAutoStopEvent(gen: Long) {
        var callback: ((Pair<File, Long>?) -> Unit)? = null
        var result: Pair<File, Long>? = null
        synchronized(this) {
            if (gen != generation || recorder == null) return
            result = finalizeLocked()
            callback = onAutoStop
            if (callback == null) {
                // Nobody listening: keep it for the next stop() to claim.
                pendingResult = result
                hasPendingResult = true
                return
            }
        }
        // Deliver outside the lock, exactly once (finalize already ran and
        // recorder is null, so no second event can produce a result).
        try { callback?.invoke(result) } catch (_: Exception) {}
    }

    private fun onRecorderError(gen: Long) {
        var callback: ((Pair<File, Long>?) -> Unit)? = null
        synchronized(this) {
            if (gen != generation || recorder == null) return
            // Recording is unusable (mic revoked / storage full): discard
            // the partial file, but still notify once via onAutoStop.
            discardLocked()
            callback = onAutoStop
            if (callback == null) {
                pendingResult = null
                hasPendingResult = true
                return
            }
        }
        try { callback?.invoke(null) } catch (_: Exception) {}
    }

    /**
     * The one and only finalize path. Caller must hold the lock and have
     * checked recorder != null. Returns the recording or null (too short /
     * failed, file deleted). Afterwards recorder is null, so no other
     * path can finalize again.
     */
    private fun finalizeLocked(): Pair<File, Long>? {
        val rec = recorder ?: return null
        val out = file
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtElapsedMs
        val seconds = ((elapsedMs + 500L) / 1000L)
            .coerceIn(0L, MAX_DURATION_MS / 1000L)
        clearAutoStop()
        recorder = null
        file = null
        startedAtElapsedMs = 0L
        return try {
            rec.stop()
            if (out != null && out.exists() && out.length() > 0 && elapsedMs >= 1000L) {
                out to maxOf(1L, seconds)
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

    private fun discardLocked() {
        clearAutoStop()
        val rec = recorder
        recorder = null
        val out = file
        file = null
        startedAtElapsedMs = 0L
        if (rec != null) {
            try { rec.stop() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}
        }
        out?.delete()
    }

    private fun cancelLocked() {
        generation++
        discardLocked()
        // An unclaimed auto-stopped recording is discarded with the cancel;
        // a result already handed out via stop()/onAutoStop is the caller's
        // file and is never touched here.
        if (hasPendingResult) {
            pendingResult?.first?.delete()
            pendingResult = null
            hasPendingResult = false
        }
    }

    private fun clearAutoStop() {
        autoStopRunnable?.let { handler.removeCallbacks(it) }
        autoStopRunnable = null
    }

    companion object {
        const val MAX_DURATION_MS = 300_000 // 5 minutes
    }
}
