package pl.torta

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CountingInputStream(
    src: InputStream,
    private val onBytes: (Int) -> Unit
) : FilterInputStream(src) {
    override fun read(): Int = super.read().also { if (it >= 0) onBytes(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) onBytes(it) }
}

object Mp3Merger {
    private val BITRATE_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATE_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val SAMPLE_RATE = intArrayOf(44100, 48000, 32000, 0)

    private fun validHeader(h: Int): Boolean {
        if ((h ushr 21) != 0x7FF) return false
        if (((h ushr 19) and 3) == 1) return false
        if (((h ushr 17) and 3) != 1) return false
        val bitrate = (h ushr 12) and 15
        if (bitrate == 0 || bitrate == 15) return false
        return ((h ushr 10) and 3) != 3
    }

    private fun version(h: Int): Int = (h ushr 19) and 3

    private fun sampleRate(h: Int): Int {
        val shift = when (version(h)) {
            3 -> 0
            2 -> 1
            else -> 2
        }
        return SAMPLE_RATE[(h ushr 10) and 3] shr shift
    }

    private fun samplesPerFrame(h: Int): Int = if (version(h) == 3) 1152 else 576

    private fun frameLength(h: Int): Int {
        val mpeg1 = version(h) == 3
        val bitrate = (if (mpeg1) BITRATE_V1 else BITRATE_V2)[(h ushr 12) and 15] * 1000
        val padding = (h ushr 9) and 1
        return (if (mpeg1) 144 else 72) * bitrate / sampleRate(h) + padding
    }

    private fun readFully(input: InputStream, buffer: ByteArray, offset: Int, length: Int): Int {
        var total = 0
        while (total < length) {
            val read = input.read(buffer, offset + total, length - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() < 0) return
                left--
            } else {
                left -= skipped
            }
        }
    }

    private fun readHeader(input: InputStream): Int? {
        val bytes = ByteArray(4)
        if (readFully(input, bytes, 0, 4) < 4) return null
        return ((bytes[0].toInt() and 255) shl 24) or
                ((bytes[1].toInt() and 255) shl 16) or
                ((bytes[2].toInt() and 255) shl 8) or
                (bytes[3].toInt() and 255)
    }

    private fun isInfoFrame(frame: ByteArray, length: Int): Boolean {
        fun matches(position: Int, text: String): Boolean {
            if (position + text.length > length) return false
            return text.indices.all { frame[position + it] == text[it].code.toByte() }
        }
        for (position in 4..40) {
            if (matches(position, "Xing") || matches(position, "Info")) return true
        }
        return matches(36, "VBRI")
    }

    private fun putHeader(buffer: ByteArray, header: Int) {
        buffer[0] = (header ushr 24).toByte()
        buffer[1] = (header ushr 16).toByte()
        buffer[2] = (header ushr 8).toByte()
        buffer[3] = header.toByte()
    }

    private fun copyFrames(
        input: BufferedInputStream,
        output: OutputStream,
        track: Track
    ): Int? {
        var lastHeader: Int? = null

        input.mark(10)
        val id3 = ByteArray(10)
        if (readFully(input, id3, 0, 10) == 10 &&
            id3[0] == 'I'.code.toByte() &&
            id3[1] == 'D'.code.toByte() &&
            id3[2] == '3'.code.toByte()
        ) {
            val size = ((id3[6].toInt() and 0x7F) shl 21) or
                    ((id3[7].toInt() and 0x7F) shl 14) or
                    ((id3[8].toInt() and 0x7F) shl 7) or
                    (id3[9].toInt() and 0x7F)
            val footer = if ((id3[5].toInt() and 0x10) != 0) 10 else 0
            skipFully(input, (size + footer).toLong())
        } else {
            input.reset()
        }

        var header = readHeader(input) ?: return null
        var firstFrame = true
        var timeMs = 0.0
        val frame = ByteArray(2048)

        val startMs = track.trimStartMs.coerceAtLeast(0L)
        val endMs = when {
            track.trimEndMs > 0L -> track.trimEndMs
            track.durationMs > 0L -> track.durationMs
            else -> Long.MAX_VALUE
        }
        val cutStartMs = track.cutStartMs
        val cutEndMs = track.cutEndMs

        while (true) {
            while (!validHeader(header)) {
                val next = input.read()
                if (next < 0) return lastHeader
                header = (header shl 8) or next
            }

            val length = frameLength(header)
            if (length < 24 || length > frame.size) {
                val next = input.read()
                if (next < 0) return lastHeader
                header = (header shl 8) or next
                continue
            }

            putHeader(frame, header)
            if (readFully(input, frame, 4, length - 4) < length - 4) return lastHeader

            val frameMs = samplesPerFrame(header) * 1000.0 / sampleRate(header)
            val inRange = timeMs >= startMs - 0.5 && timeMs < endMs - 0.5
            val inCut = cutStartMs >= 0L && cutEndMs > cutStartMs &&
                    timeMs >= cutStartMs - 0.5 && timeMs < cutEndMs - 0.5

            if (!(firstFrame && isInfoFrame(frame, length))) {
                lastHeader = header
                if (inRange && !inCut) output.write(frame, 0, length)
            }

            firstFrame = false
            timeMs += frameMs
            header = readHeader(input) ?: return lastHeader
        }
    }

    private fun writeSilence(output: OutputStream, lastHeader: Int, seconds: Int) {
        val header = (lastHeader and 0x200.inv()) or 0x10000
        val length = frameLength(header)
        val frame = ByteArray(length)
        putHeader(frame, header)
        val count = Math.ceil(
            seconds.toDouble() * sampleRate(header) / samplesPerFrame(header)
        ).toInt()
        repeat(count) { output.write(frame) }
    }

    fun merge(
        context: Context,
        tracks: List<Track>,
        pauseSeconds: Int,
        progress: (Float, Int) -> Unit
    ): Uri {
        val resolver = context.contentResolver
        val sizes = tracks.map { track ->
            try {
                resolver.openAssetFileDescriptor(track.uri, "r")?.use { it.length } ?: 0L
            } catch (e: Exception) {
                0L
            }.coerceAtLeast(0L)
        }
        val totalBytes = sizes.sum().coerceAtLeast(1L)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "Torta_$stamp.mp3")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Torta")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val outputUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Nie można utworzyć pliku wyjściowego")

        try {
            resolver.openOutputStream(outputUri)!!.buffered(256 * 1024).use { output ->
                var lastHeader: Int? = null
                var doneBytes = 0L
                var lastReport = 0L

                for ((index, track) in tracks.withIndex()) {
                    if (index > 0 && pauseSeconds > 0 && lastHeader != null) {
                        writeSilence(output, lastHeader!!, pauseSeconds)
                    }

                    val base = doneBytes
                    val raw = CountingInputStream(resolver.openInputStream(track.uri)!!) { count ->
                        doneBytes += count
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 100) {
                            lastReport = now
                            progress((doneBytes.toFloat() / totalBytes).coerceAtMost(1f), index)
                        }
                    }

                    raw.buffered(256 * 1024).use { input ->
                        copyFrames(input, output, track)?.let { lastHeader = it }
                    }

                    doneBytes = base + sizes[index]
                    progress((doneBytes.toFloat() / totalBytes).coerceAtMost(1f), index)
                }
            }

            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(outputUri, values, null, null)
            return outputUri
        } catch (e: Exception) {
            resolver.delete(outputUri, null, null)
            throw e
        }
    }
}
