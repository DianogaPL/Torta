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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> vm.add(uris) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Torta") }) }
    ) { pad ->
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
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${i + 1}. ${t.name}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                formatTime(t.durationMs),
                                style = MaterialTheme.typography.bodySmall
                            )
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
                    HorizontalDivider()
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
}
