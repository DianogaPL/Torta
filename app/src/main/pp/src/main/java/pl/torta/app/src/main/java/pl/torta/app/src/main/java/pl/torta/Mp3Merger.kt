package pl.torta

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Mp3Merger {
    private val BR_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BR_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val SR_BASE = intArrayOf(44100, 48000, 32000, 0)

    private fun valid(h: Int): Boolean =
        (h ushr 21) == 0x7FF &&
        ((h ushr 19) and 3) != 1 &&          // wersja zarezerwowana
        ((h ushr 17) and 3) == 1 &&          // Layer III
        ((h ushr 12) and 15).let { it != 0 && it != 15 } &&
        ((h ushr 10) and 3) != 3

    private fun version(h: Int) = (h ushr 19) and 3          // 3=MPEG1, 2=MPEG2, 0=MPEG2.5
    private fun sampleRate(h: Int): Int {
        val shift = when (version(h)) { 3 -> 0; 2 -> 1; else -> 2 }
        return SR_BASE[(h ushr 10) and 3] shr shift
    }
    private fun samplesPerFrame(h: Int) = if (version(h) == 3) 1152 else 576

    private fun frameLen(h: Int): Int {
        val v1 = version(h) == 3
        val br = (if (v1) BR_V1 else BR_V2)[(h ushr 12) and 15] * 1000
        val pad = (h ushr 9) and 1
        return (if (v1) 144 else 72) * br / sampleRate(h) + pad
    }

    private fun readFully(i: InputStream, b: ByteArray, off: Int, len: Int): Int {
        var n = 0
        while (n < len) {
            val r = i.read(b, off + n, len - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private fun skipFully(i: InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val s = i.skip(left)
            if (s <= 0) { if (i.read() < 0) return; left-- } else left -= s
        }
    }

    private fun isInfoFrame(f: ByteArray, len: Int): Boolean {
        fun at(pos: Int, s: String) = pos + s.length <= len &&
            s.indices.all { f[pos + it] == s[it].code.toByte() }
        for (p in 4..40) if (at(p, "Xing") || at(p, "Info")) return true
        return at(36, "VBRI")
    }

    private fun putHeader(buf: ByteArray, h: Int) {
        buf[0] = (h ushr 24).toByte(); buf[1] = (h ushr 16).toByte()
        buf[2] = (h ushr 8).toByte();  buf[3] = h.toByte()
    }

    // Kopiuje ramki jednego pliku; zwraca ostatni nagłówek (format) lub null.
    private fun copyFrames(input: BufferedInputStream, os: OutputStream): Int? {
        var last: Int? = null
        // pominięcie ID3v2
        input.mark(10)
        val id = ByteArray(10)
        if (readFully(input, id, 0, 10) == 10 &&
            id[0] == 'I'.code.toByte() && id[1] == 'D'.code.toByte() && id[2] == '3'.code.toByte()) {
            val size = (id[6].toInt() and 0x7F shl 21) or (id[7].toInt() and 0x7F shl 14) or
                    (id[8].toInt() and 0x7F shl 7) or (id[9].toInt() and 0x7F)
            val footer = if (id[5].toInt() and 0x10 != 0) 10 else 0
            skipFully(input, (size + footer).toLong())
        } else input.reset()

        val hb = ByteArray(4)
        val frame = ByteArray(2048)
        if (readFully(input, hb, 0, 4) < 4) return null
        var h = ((hb[0].toInt() and 255) shl 24) or ((hb[1].toInt() and 255) shl 16) or
                ((hb[2].toInt() and 255) shl 8) or (hb[3].toInt() and 255)
        var first = true
        while (true) {
            while (!valid(h)) {
                val b = input.read()
                if (b < 0) return last
                h = (h shl 8) or b           // tag ID3v1 i śmieci są pomijane przez przesuwanie
            }
            val len = frameLen(h)
            if (len < 24 || len > frame.size) { h = h shl 8 or (input.read().also { if (it < 0) return last }); continue }
            putHeader(frame, h)
            if (readFully(input, frame, 4, len - 4) < len - 4) return last   // urwana ramka
            if (!(first && isInfoFrame(frame, len))) { os.write(frame, 0, len); last = h }
            first = false
            if (readFully(input, hb, 0, 4) < 4) return last
            h = ((hb[0].toInt() and 255) shl 24) or ((hb[1].toInt() and 255) shl 16) or
                ((hb[2].toInt() and 255) shl 8) or (hb[3].toInt() and 255)
        }
    }

    // Cisza: nagłówek bez CRC i paddingu + same zera = ramka dekodowana jako cisza.
    private fun writeSilence(os: OutputStream, lastHeader: Int, seconds: Int) {
        val h = (lastHeader and 0x200.inv()) or 0x10000
        val len = frameLen(h)
        val frame = ByteArray(len)
        putHeader(frame, h)
        val count = Math.ceil(seconds.toDouble() * sampleRate(h) / samplesPerFrame(h)).toInt()
        repeat(count) { os.write(frame) }
    }

    fun merge(ctx: Context, uris: List<Uri>, pauseSec: Int, progress: (Float) -> Unit): Uri {
        val cr = ctx.contentResolver
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "Torta_$stamp.mp3")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Torta")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val out = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Nie można utworzyć pliku wyjściowego")
        try {
            cr.openOutputStream(out)!!.buffered(256 * 1024).use { os ->
                var last: Int? = null
                for ((i, u) in uris.withIndex()) {
                    if (i > 0 && pauseSec > 0 && last != null) writeSilence(os, last, pauseSec)
                    cr.openInputStream(u)!!.buffered(256 * 1024).use { ins ->
                        copyFrames(ins, os)?.let { last = it }
                    }
                    progress((i + 1f) / uris.size)
                }
            }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            cr.update(out, values, null, null)
            return out
        } catch (e: Exception) {
            cr.delete(out, null, null)
            throw e
        }
    }
}
