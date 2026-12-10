package pl.torta

import android.app.Application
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

data class Track(val uri: Uri, val name: String, val durationMs: Long)

class MergeViewModel(app: Application) : AndroidViewModel(app) {
    val tracks = mutableStateListOf<Track>()
    var pauseSec by mutableIntStateOf(0)
    var busy by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var message by mutableStateOf<String?>(null)

    val totalMs: Long get() = tracks.sumOf { it.durationMs } +
            (if (tracks.size > 1) (tracks.size - 1) * pauseSec * 1000L else 0L)

    fun add(uris: List<Uri>) = viewModelScope.launch {
        val new = withContext(Dispatchers.IO) { uris.map { readTrack(it) } }
        tracks.addAll(new)
    }

    private fun readTrack(uri: Uri): Track {
        val ctx = getApplication<Application>()
        var name = uri.lastPathSegment ?: "plik.mp3"
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0)
        }
        val r = MediaMetadataRetriever()
        val dur = try {
            r.setDataSource(ctx, uri)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        } catch (e: Exception) { 0L } finally { r.release() }
        return Track(uri, name, dur)
    }

    fun moveUp(i: Int) { if (i > 0) { val t = tracks.removeAt(i); tracks.add(i - 1, t) } }
    fun moveDown(i: Int) { if (i < tracks.lastIndex) { val t = tracks.removeAt(i); tracks.add(i + 1, t) } }
    fun remove(i: Int) { tracks.removeAt(i) }

    fun merge() {
        if (tracks.size < 2 || busy) return
        busy = true; progress = 0f; message = null
        val uris = tracks.map { it.uri }
        viewModelScope.launch {
            message = try {
                withContext(Dispatchers.IO) {
                    Mp3Merger.merge(getApplication(), uris, pauseSec) { progress = it }
                }
                "Gotowe. Plik zapisano w Muzyka/Torta."
            } catch (e: Exception) { "Błąd: ${e.message}" }
            busy = false
        }
    }
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
