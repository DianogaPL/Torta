package pl.torta

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

class MainActivity : ComponentActivity() {
    private val vm: MergeViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Screen(vm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Screen(vm: MergeViewModel) {
    var editing by remember { mutableStateOf<Track?>(null) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> vm.add(uris) }

    Scaffold(topBar = { TopAppBar(title = { Text("Torta") }) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .padding(16.dp)
                .fillMaxSize()
        ) {
            Button(
                onClick = { picker.launch(arrayOf("audio/mpeg")) },
                enabled = !vm.busy
            ) {
                Text("Dodaj pliki MP3")
            }

            Spacer(Modifier.height(8.dp))

            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(vm.tracks) { i, t ->
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                t.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    formatTime(t.trimmedDurationMs),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (t.isTrimmed) {
                                    Text(
                                        "  z ${formatTime(t.durationMs)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                IconButton(
                                    onClick = { vm.togglePlay(t.uri) },
                                    enabled = !vm.busy
                                ) {
                                    Icon(
                                        if (vm.playingUri == t.uri) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (vm.playingUri == t.uri) "Zatrzymaj" else "Odsłuchaj"
                                    )
                                }
                                IconButton(
                                    onClick = { editing = t },
                                    enabled = !vm.busy && t.durationMs > 0
                                ) {
                                    Icon(Icons.Default.Edit, "Przytnij")
                                }
                                IconButton(
                                    onClick = { vm.moveUp(i) },
                                    enabled = !vm.busy && i > 0
                                ) {
                                    Icon(Icons.Default.KeyboardArrowUp, "W górę")
                                }
                                IconButton(
                                    onClick = { vm.moveDown(i) },
                                    enabled = !vm.busy && i < vm.tracks.lastIndex
                                ) {
                                    Icon(Icons.Default.KeyboardArrowDown, "W dół")
                                }
                                IconButton(
                                    onClick = { vm.remove(i) },
                                    enabled = !vm.busy
                                ) {
                                    Icon(Icons.Default.Delete, "Usuń")
                                }
                            }
                        }
                    }
                }
            }

            Text("Pauza między utworami: ${if (vm.pauseSec == 0) "brak" else "${vm.pauseSec} s"}")
            Slider(
                value = vm.pauseSec.toFloat(),
                onValueChange = { vm.pauseSec = it.toInt() },
                valueRange = 0f..5f,
                steps = 4,
                enabled = !vm.busy
            )

            Text("Utworów: ${vm.tracks.size}, czas całkowity: ${formatTime(vm.totalMs)}")
            Spacer(Modifier.height(8.dp))

            if (vm.busy) {
                Text("Łączenie: plik ${vm.currentIndex + 1} z ${vm.tracks.size} (${(vm.progress * 100).toInt()}%)")
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { vm.progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }

            vm.message?.let { Text(it) }

            Button(
                onClick = { vm.merge() },
                enabled = !vm.busy && vm.tracks.size >= 2,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Połącz")
            }
        }
    }

    editing?.let { track ->
        val index = vm.tracks.indexOfFirst { it.uri == track.uri }
        if (index >= 0) {
            TrimDialog(
                track = track,
                onDismiss = { editing = null },
                onSave = { start, end, cutStart, cutEnd ->
                    vm.updateTrim(index, start, end, cutStart, cutEnd)
                    editing = null
                }
            )
        }
    }
}

@Composable
private fun TrimDialog(
    track: Track,
    onDismiss: () -> Unit,
    onSave: (Long, Long, Long, Long) -> Unit
) {
    val durationSec = (track.durationMs.coerceAtLeast(1L) / 1000f)
    val initialStart = (track.trimStartMs / 1000f).coerceIn(0f, durationSec)
    val initialEnd = (if (track.trimEndMs > 0L) track.trimEndMs else track.durationMs)
        .toFloat().div(1000f).coerceIn(initialStart, durationSec)

    var start by remember(track.uri) { mutableFloatStateOf(initialStart) }
    var end by remember(track.uri) { mutableFloatStateOf(initialEnd) }
    var cutEnabled by remember(track.uri) {
        mutableStateOf(track.cutStartMs >= 0L && track.cutEndMs > track.cutStartMs)
    }
    var cutStart by remember(track.uri) {
        mutableFloatStateOf(
            if (track.cutStartMs >= 0L) (track.cutStartMs / 1000f).coerceIn(start, end)
            else start + (end - start) * 0.25f
        )
    }
    var cutEnd by remember(track.uri) {
        mutableFloatStateOf(
            if (track.cutEndMs > track.cutStartMs) (track.cutEndMs / 1000f).coerceIn(start, end)
            else start + (end - start) * 0.75f
        )
    }

    val preview = track.copy(
        trimStartMs = (start * 1000).toLong(),
        trimEndMs = (end * 1000).toLong(),
        cutStartMs = if (cutEnabled) (cutStart * 1000).toLong() else -1L,
        cutEndMs = if (cutEnabled) (cutEnd * 1000).toLong() else -1L
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp
        ) {
            Column(
                Modifier
                    .padding(20.dp)
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text("Przytnij plik", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(4.dp))
                Text(track.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "Oryginał: ${formatTime(track.durationMs)}",
                    style = MaterialTheme.typography.bodySmall
                )

                Spacer(Modifier.height(16.dp))
                Text("Początek: ${formatTime((start * 1000).toLong())}")
                Slider(
                    value = start,
                    onValueChange = { start = it.coerceAtMost(end - 0.1f).coerceAtLeast(0f) },
                    valueRange = 0f..(end - 0.1f).coerceAtLeast(0.1f)
                )

                Text("Koniec: ${formatTime((end * 1000).toLong())}")
                Slider(
                    value = end,
                    onValueChange = { end = it.coerceAtLeast(start + 0.1f).coerceAtMost(durationSec) },
                    valueRange = (start + 0.1f).coerceAtMost(durationSec)..durationSec
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Wytnij środek")
                    Switch(
                        checked = cutEnabled,
                        onCheckedChange = { enabled ->
                            cutEnabled = enabled
                            if (enabled) {
                                cutStart = start + (end - start) * 0.25f
                                cutEnd = start + (end - start) * 0.75f
                            }
                        }
                    )
                }

                if (cutEnabled) {
                    Text("Wytnij od: ${formatTime((cutStart * 1000).toLong())}")
                    Slider(
                        value = cutStart,
                        onValueChange = { cutStart = it.coerceIn(start, cutEnd - 0.1f) },
                        valueRange = start..(cutEnd - 0.1f).coerceAtLeast(start + 0.1f)
                    )
                    Text("Wytnij do: ${formatTime((cutEnd * 1000).toLong())}")
                    Slider(
                        value = cutEnd,
                        onValueChange = { cutEnd = it.coerceIn(cutStart + 0.1f, end) },
                        valueRange = (cutStart + 0.1f).coerceAtMost(end)..end
                    )
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "Po przycięciu: ${formatTime(preview.trimmedDurationMs)}",
                    style = MaterialTheme.typography.titleSmall
                )

                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("Anuluj") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onSave(
                                (start * 1000).toLong(),
                                (end * 1000).toLong(),
                                if (cutEnabled) (cutStart * 1000).toLong() else -1L,
                                if (cutEnabled) (cutEnd * 1000).toLong() else -1L
                            )
                        }
                    ) { Text("Zapisz") }
                }
            }
        }
    }
}
