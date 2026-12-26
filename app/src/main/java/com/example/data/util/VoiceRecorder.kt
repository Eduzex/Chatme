package com.example.data.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Simple voice-note recorder (AAC in .m4a). */
class VoiceRecorder {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt: Long = 0L

    fun start(context: Context): File {
        val out = File(
            context.cacheDir,
            "voice_${System.currentTimeMillis()}.m4a"
        )
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION") MediaRecorder()
        }
        rec.setAudioSource(MediaRecorder.AudioSource.MIC)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        rec.setAudioEncodingBitRate(64000)
        rec.setAudioSamplingRate(44100)
        rec.setOutputFile(out.absolutePath)
        rec.prepare()
        rec.start()
        recorder = rec
        file = out
        startedAt = System.currentTimeMillis()
        return out
    }

    /** Stops and returns (file, durationSeconds), or null if too short/failed. */
    fun stop(): Pair<File, Long>? {
        val rec = recorder ?: return null
        val out = file
        val seconds = (System.currentTimeMillis() - startedAt) / 1000L
        return try {
            rec.stop()
            rec.release()
            recorder = null
            if (out != null && out.exists() && out.length() > 0 && seconds >= 1) {
                out to seconds
            } else {
                out?.delete()
                null
            }
        } catch (e: Exception) {
            try { rec.release() } catch (_: Exception) {}
            recorder = null
            out?.delete()
            null
        }
    }

    fun cancel() {
        try {
            recorder?.stop()
        } catch (_: Exception) {}
        try {
            recorder?.release()
        } catch (_: Exception) {}
        recorder = null
        file?.delete()
        file = null
    }
}
