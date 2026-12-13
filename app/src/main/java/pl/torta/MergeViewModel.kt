package pl.torta

import android.app.Application
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Track(
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = durationMs,
    val cutStartMs: Long = -1L,
    val cutEndMs: Long = -1L
) {
    val effectiveEndMs: Long
        get() = when {
            trimEndMs <= 0L -> durationMs
            trimEndMs > durationMs -> durationMs
            else -> trimEndMs
        }

    val isTrimmed: Boolean
        get() = trimStartMs > 0L ||
                (durationMs > 0L && effectiveEndMs < durationMs) ||
                (cutStartMs >= 0L && cutEndMs > cutStartMs)

    val trimmedDurationMs: Long
        get() {
            val base = (effectiveEndMs - trimStartMs).coerceAtLeast(0L)
            if (cutStartMs < 0L || cutEndMs <= cutStartMs) return base
            val overlapStart = maxOf(trimStartMs, cutStartMs)
            val overlapEnd = minOf(effectiveEndMs, cutEndMs)
            return (base - (overlapEnd - overlapStart).coerceAtLeast(0L)).coerceAtLeast(0L)
        }
}

class MergeViewModel(app: Application) : AndroidViewModel(app) {
    val tracks = mutableStateListOf<Track>()
    var pauseSec by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var currentIndex by mutableIntStateOf(0)
    var message by mutableStateOf<String?>(null)
    var playingUri by mutableStateOf<Uri?>(null)

    private var player: MediaPlayer? = null

    val totalMs: Long
        get() = tracks.sumOf { it.trimmedDurationMs } +
                (if (tracks.size > 1) (tracks.size - 1) * pauseSec * 1000L else 0L)

    fun add(uris: List<Uri>) = viewModelScope.launch {
        val newTracks = withContext(Dispatchers.IO) { uris.map { readTrack(it) } }
        tracks.addAll(newTracks)
    }

    private fun readTrack(uri: Uri): Track {
        val ctx = getApplication<Application>()
        var name = uri.lastPathSegment ?: "plik.mp3"
        ctx.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use {
            if (it.moveToFirst()) name = it.getString(0)
        }

        val retriever = MediaMetadataRetriever()
        val duration = try {
            retriever.setDataSource(ctx, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            retriever.release()
        }

        return Track(uri, name, duration)
    }

    fun moveUp(index: Int) {
        if (index > 0) {
            val track = tracks.removeAt(index)
            tracks.add(index - 1, track)
        }
    }

    fun moveDown(index: Int) {
        if (index < tracks.lastIndex) {
            val track = tracks.removeAt(index)
            tracks.add(index + 1, track)
        }
    }

    fun remove(index: Int) {
        if (tracks.getOrNull(index)?.uri == playingUri) stopPlayback()
        tracks.removeAt(index)
    }

    fun updateTrim(index: Int, start: Long, end: Long, cutStart: Long, cutEnd: Long) {
        val track = tracks.getOrNull(index) ?: return
        tracks[index] = track.copy(
            trimStartMs = start.coerceIn(0L, track.durationMs),
            trimEndMs = end.coerceIn(0L, track.durationMs),
            cutStartMs = cutStart,
            cutEndMs = cutEnd
        )
    }

    fun togglePlay(uri: Uri) {
        if (playingUri == uri) {
            stopPlayback()
            return
        }
        stopPlayback()
        try {
            val p = MediaPlayer().apply {
                setDataSource(getApplication(), uri)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
            player = p
            playingUri = uri
        } catch (e: Exception) {
            stopPlayback()
            message = "Nie można odtworzyć: ${e.message}"
        }
    }

    private fun stopPlayback() {
        player?.release()
        player = null
        playingUri = null
    }

    fun merge() {
        if (tracks.size < 2 || busy) return
        stopPlayback()
        busy = true
        progress = 0f
        currentIndex = 0
        message = null
        val snapshot = tracks.toList()

        viewModelScope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    Mp3Merger.merge(getApplication(), snapshot, pauseSec) { fraction, index ->
                        progress = fraction
                        currentIndex = index
                    }
                }
                "Gotowe. Plik zapisano w Muzyka/Torta."
            } catch (e: Exception) {
                "Błąd: ${e.message}"
            }
            busy = false
        }
    }

    override fun onCleared() {
        stopPlayback()
        super.onCleared()
    }
}

fun formatTime(ms: Long): String {
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
