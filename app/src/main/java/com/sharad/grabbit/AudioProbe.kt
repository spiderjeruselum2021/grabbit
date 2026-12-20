package com.sharad.grabbit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.nio.ByteBuffer

data class AudioInfo(
    val name: String,
    val durationSec: Long,
    val codec: String,
    val kbps: Int?,
    val sampleRate: Int?,
    val channels: Int?,
    val lossless: Boolean,
) {
    fun describe(): String = buildString {
        append(codec)
        append(kbps?.let { " · ~$it kbps" } ?: " · bitrate unknown")
        sampleRate?.let { append(" · ${"%.1f".format(it / 1000.0)} kHz") }
        channels?.let { append(if (it == 1) " · mono" else if (it == 2) " · stereo" else " · $it ch") }
        if (durationSec > 0) append(" · ${durationSec / 60}:${"%02d".format(durationSec % 60)}")
    }
}

/** Reads the audio track of a video so the converter can suggest the right bitrate. */
object AudioProbe {

    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { return it } }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment ?: "video"
    }

    /** Returns null if the file has no audio track. Throws if the file can't be read. */
    fun probe(context: Context, uri: Uri): AudioInfo? {
        val name = displayName(context, uri)
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            var index = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    index = i; break
                }
            }
            if (index < 0) return null
            val fmt = ex.getTrackFormat(index)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
            val duration = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) / 1_000_000 else 0L
            val lossless = mime in setOf("audio/raw", "audio/flac", "audio/alac", "audio/x-flac") ||
                mime.contains("pcm")
            var kbps = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) fmt.getInteger(MediaFormat.KEY_BIT_RATE) / 1000 else null
            if (kbps == null || kbps <= 0) kbps = estimate(ex, index)
            return AudioInfo(
                name = name,
                durationSec = duration,
                codec = codecName(mime),
                kbps = kbps?.takeIf { it > 0 },
                sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else null,
                channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else null,
                lossless = lossless,
            )
        } finally {
            ex.release()
        }
    }

    /** Measures the audio bitrate from the first ~60 seconds of samples. */
    private fun estimate(ex: MediaExtractor, index: Int): Int? = try {
        ex.selectTrack(index)
        val buf = ByteBuffer.allocate(2 * 1024 * 1024)
        var bytes = 0L
        var first = -1L
        var last = 0L
        while (true) {
            val n = ex.readSampleData(buf, 0)
            if (n < 0) break
            val t = ex.sampleTime
            if (first < 0) first = t
            bytes += n
            last = t
            if (t - first > 60_000_000L) break
            ex.advance()
        }
        val secs = (last - first) / 1_000_000.0
        if (secs > 1) (bytes * 8 / secs / 1000).toInt() else null
    } catch (e: Exception) {
        null
    }

    private fun codecName(mime: String) = when (mime) {
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/ac3" -> "Dolby AC-3"
        "audio/eac3" -> "Dolby E-AC-3"
        "audio/flac", "audio/x-flac" -> "FLAC (lossless)"
        "audio/alac" -> "ALAC (lossless)"
        "audio/raw" -> "PCM (lossless)"
        "audio/3gpp", "audio/amr-wb" -> "AMR"
        else -> mime.removePrefix("audio/").uppercase()
    }

    val bitratesFor = mapOf(
        "mp3" to listOf(320, 256, 192, 160, 128, 96, 64),
        "m4a" to listOf(320, 256, 192, 160, 128, 96, 64),
        "opus" to listOf(256, 192, 160, 128, 96, 64),
    )

    /** Highest bitrate worth using: just enough to keep the source's quality, never more than the format allows. */
    fun bestBitrate(format: String, info: AudioInfo?): Int? {
        val options = bitratesFor[format] ?: return null
        val src = info?.kbps
        if (info == null || src == null || info.lossless) return options.max()
        return options.sorted().firstOrNull { it >= src * 0.95 } ?: options.max()
    }
}
