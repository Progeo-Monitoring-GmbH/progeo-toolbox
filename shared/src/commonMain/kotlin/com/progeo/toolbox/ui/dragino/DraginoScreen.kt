package com.progeo.toolbox.ui.dragino

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.progeo.lang.tr
import com.progeo.toolbox.LocalAppGraph
import com.progeo.toolbox.core.dragino.Dragino
import com.progeo.toolbox.core.dragino.DraginoResult
import com.progeo.toolbox.dragino.DraginoSession
import com.progeo.toolbox.ui.KeepScreenOn
import com.progeo.toolbox.ui.SaveResult
import com.progeo.toolbox.ui.rememberDocumentSaver
import kotlinx.coroutines.launch

/**
 * Dragino PS-NB sensors one after another: wiring hint on top, connect the CP210x cable, PIN and
 * ICCID, configure, log, result, next sensor or end; the protocol with CSV export below.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DraginoScreen(onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    val session = graph.dragino
    val scope = rememberCoroutineScope()
    val state by session.state.collectAsState()
    val rows by session.protocol.rows.collectAsState()
    val loadError by session.protocol.loadError.collectAsState()
    var pin by rememberSaveable { mutableStateOf("") }
    var iccid by rememberSaveable { mutableStateOf("") }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var askClear by remember { mutableStateOf(false) }
    val connected = state.cable != null

    KeepScreenOn(state.running)

    val save = rememberDocumentSaver("text/csv") { result ->
        exportMessage = when (result) {
            SaveResult.Saved -> tr("Protocol saved.", "Protokoll gespeichert.")
            SaveResult.Cancelled -> null
            is SaveResult.Failed -> tr("Not saved", "Nicht gespeichert") + ": ${result.error.message}"
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(tr("Dragino PS-NB", "Dragino PS-NB")) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "Zurück")) }
            },
        )
        // The wiring, always in view.
        Column(
            Modifier.fillMaxWidth().background(Color(0xFF1F2A44)).padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(Dragino.WIRING, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            Text(
                tr("No answer at all: RX and TX are usually swapped.", "Gar keine Antwort: meist sind RX und TX vertauscht."),
                color = Color(0xFFC9D3EA),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    tr(
                        "Sets a Dragino PS-NB (smartex io point sensor) to the 1NCE network with AT commands over the USB-TTL cable " +
                            "(CP210x, 9600 baud). The firmware is not changed; it should be ${Dragino.TARGET_FIRMWARE}.",
                        "Stellt einen Dragino PS-NB (smartex io Punktsensor) per AT-Befehlen über das USB-TTL-Kabel (CP210x, 9600 Baud) " +
                            "auf das 1NCE-Netz ein. Die Firmware wird nicht verändert; sie sollte ${Dragino.TARGET_FIRMWARE} sein.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (connected) {
                        Text(tr("Connected", "Verbunden") + ": ${state.cable}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = session::disconnect) { Text(tr("End", "Ende")) }
                    } else {
                        Text(tr("Not connected", "Nicht verbunden"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = session::connect, enabled = !state.running) { Text(tr("Connect port", "Port verbinden")) }
                    }
                }
            }
            state.error?.let { item { ErrorCard(it) } }
            if (connected && state.result == null) {
                item {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.trim() },
                        label = { Text(tr("PIN (label in the box)", "PIN (Etikett in der Box)")) },
                        singleLine = true,
                        enabled = !state.running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    OutlinedTextField(
                        value = iccid,
                        onValueChange = { v -> iccid = v.filter { it.isDigit() } },
                        label = { Text(tr("ICCID (optional)", "ICCID (optional)")) },
                        singleLine = true,
                        enabled = !state.running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.running) {
                            CircularProgressIndicator(Modifier.size(24.dp))
                            Text(state.status.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            OutlinedButton(onClick = session::cancel) { Text(tr("Cancel", "Abbrechen")) }
                        } else {
                            Button(onClick = { session.configure(pin, iccid) }, enabled = pin.isNotBlank()) {
                                Text(tr("Configure sensor", "Sensor konfigurieren"))
                            }
                        }
                    }
                }
            }
            state.result?.let { r ->
                item { ResultCard(r) }
                if (connected) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = {
                                pin = ""
                                iccid = ""
                                session.next()
                            }) { Text(tr("Next sensor", "Nächster Sensor")) }
                            OutlinedButton(onClick = session::disconnect) { Text(tr("End", "Ende")) }
                        }
                    }
                    item {
                        Text(
                            tr("Next sensor: move the cable to it; the port stays open.", "Nächster Sensor: Kabel umstecken, der Port bleibt offen."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (state.log.isNotEmpty()) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        SelectionContainer {
                            Column(Modifier.padding(12.dp).heightIn(max = 4000.dp)) {
                                state.log.takeLast(LOG_SHOWN).forEach {
                                    Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
            item { HorizontalDivider() }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Protocol", "Protokoll") + " (${rows.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { save(DraginoSession.exportName(), session.protocol.csv()) }, enabled = rows.isNotEmpty()) {
                        Text(tr("Export CSV", "CSV exportieren"))
                    }
                    TextButton(onClick = { askClear = true }, enabled = rows.isNotEmpty() && !state.running) {
                        Text(tr("Clear", "Leeren"))
                    }
                }
            }
            loadError?.let { item { ErrorCard(it) } }
            exportMessage?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
            items(rows.asReversed()) { r -> ProtocolRow(r) }
        }
    }

    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(tr("Clear the protocol?", "Protokoll leeren?")) },
            text = { Text(tr("Export it first if you still need it.", "Exportier es vorher, wenn du es noch brauchst.")) },
            confirmButton = {
                TextButton(onClick = {
                    askClear = false
                    scope.launch {
                        try {
                            session.protocol.clear()
                        } catch (e: Exception) {
                            exportMessage = e.message
                        }
                    }
                }) { Text(tr("Clear", "Leeren")) }
            },
            dismissButton = { TextButton(onClick = { askClear = false }) { Text(tr("Keep", "Behalten")) } },
        )
    }
}

@Composable
private fun ErrorCard(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Text(text, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer)
    }
}

@Composable
private fun ResultCard(r: DraginoResult) {
    val good = r.aborted == null && r.configOk && r.uploadOk
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (good) Color(0xFFDFF3E4) else MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                when {
                    r.aborted != null -> tr("Aborted", "Abgebrochen") + ": ${r.aborted}"
                    good -> tr("Sensor done", "Sensor fertig")
                    else -> tr("Sensor done with problems", "Sensor mit Problemen")
                },
                fontWeight = FontWeight.Bold,
                color = Color(0xFF1B1B1B),
            )
            Field(tr("Model", "Modell"), r.model)
            Field("Firmware", r.version + if (r.version.isNotEmpty() && r.version != Dragino.TARGET_FIRMWARE) " ⚠" else "")
            Field("IMEI", r.imei)
            Field(tr("Config OK", "Konfig OK"), yesNo(r.configOk))
            Field(tr("Upload OK", "Upload OK"), yesNo(r.uploadOk))
            if (r.failedCommands.isNotEmpty()) {
                Field(tr("Without OK", "Ohne OK"), r.failedCommands.joinToString("\n"))
            }
            val other = r.notes.filter { it != r.aborted && !it.startsWith("ohne OK") }
            if (other.isNotEmpty()) Field(tr("Remark", "Bemerkung"), other.joinToString(", "))
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row {
        Text("$label: ", fontWeight = FontWeight.SemiBold, color = Color(0xFF1B1B1B), style = MaterialTheme.typography.bodyMedium)
        Text(value.ifEmpty { "–" }, color = Color(0xFF1B1B1B), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ProtocolRow(r: DraginoResult) {
    Column {
        Text(
            "${r.date}  ${r.imei.ifEmpty { "–" }}  ${r.version}",
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            tr("config", "Konfig") + " ${yesNo(r.configOk)} · upload ${yesNo(r.uploadOk)}" +
                if (r.notes.isNotEmpty()) " · " + r.notes.joinToString(", ") else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (r.configOk && r.uploadOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }
}

private fun yesNo(b: Boolean) = if (b) tr("yes", "ja") else tr("no", "nein")

private const val LOG_SHOWN = 400
