package com.progeo.toolbox.ui.lcd349

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.progeo.core.ui.MessageCard
import com.progeo.core.ui.Section
import com.progeo.core.ui.theme.StatusColors
import com.progeo.lang.tr
import com.progeo.toolbox.LocalAppGraph
import com.progeo.toolbox.core.lcd349.Lcd349Config
import com.progeo.toolbox.core.lcd349.Lcd349DeviceInfo
import com.progeo.toolbox.core.lcd349.Lcd349Mode
import com.progeo.toolbox.core.lcd349.Lcd349Wifi
import com.progeo.toolbox.lcd349.Lcd349Profile
import com.progeo.toolbox.lcd349.Lcd349SessionState
import com.progeo.toolbox.platform.localDateTime
import com.progeo.toolbox.ui.KeepScreenOn
import kotlinx.coroutines.launch

private const val TITLE = "Rx-Prüfgerät LCD 3.49"

/**
 * The tester profiles (Waveshare ESP32-S3-Touch-LCD-3.49 with the Rx firmware): loaded from the server
 * when the list opens, created here and saved there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Lcd349ListScreen(onOpen: (String) -> Unit, onNew: () -> Unit, onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val profiles by graph.lcd349Profiles.profiles.collectAsState()
    val sync by graph.lcd349Profiles.sync.collectAsState()
    val loadError by graph.lcd349Profiles.loadError.collectAsState()

    LaunchedEffect(Unit) { graph.lcd349Profiles.refresh() }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(tr("Rx tester LCD 3.49", TITLE)) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "Zurück")) }
            },
            actions = {
                IconButton(onClick = { scope.launch { graph.lcd349Profiles.refresh() } }, enabled = !sync.running) {
                    Icon(Icons.Default.Sync, contentDescription = tr("Load from the server", "Vom Server laden"))
                }
            },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    tr(
                        "Settings for the Rx tester (Waveshare ESP32-S3-Touch-LCD-3.49, firmware 2.2.0 or newer): upload server, " +
                            "token, up to 5 Wi-Fi networks and the mode. They are kept on the ProGeo server and written to a tester " +
                            "over USB. Calibration and measurement counter of the tester are not touched.",
                        "Einstellungen für das Rx-Prüfgerät (Waveshare ESP32-S3-Touch-LCD-3.49, Firmware 2.2.0 oder neuer): Upload-Server, " +
                            "Token, bis zu 5 WLANs und der Modus. Sie liegen auf dem ProGeo-Server und werden per USB auf ein Prüfgerät " +
                            "geschrieben. Kalibrierung und Messzähler des Prüfgeräts bleiben unberührt.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            loadError?.let { item { MessageCard(it) } }
            item {
                Text(
                    when {
                        sync.running -> tr("Loading from the server…", "Wird vom Server geladen…")
                        sync.lastSuccess != null -> tr("Loaded from the server", "Vom Server geladen") + " · " + clock(sync.lastSuccess!!)
                        else -> tr("Not loaded from the server yet: log in and go online.", "Noch nicht vom Server geladen: Melde dich an und geh online.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                sync.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            item {
                Button(onClick = onNew, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("New tester config", "Neue Prüfgerät-Konfiguration"))
                }
            }
            if (profiles.isEmpty()) {
                item { Text(tr("No tester configs yet.", "Noch keine Prüfgerät-Konfigurationen.")) }
            }
            items(profiles, key = { it.id }) { p ->
                Card(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onOpen(p.id) },
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(summary(p.config), style = MaterialTheme.typography.bodySmall)
                        ServerLabel(p, conflict = sync.conflict?.id == p.id)
                    }
                }
            }
        }
    }
}

/** One tester profile: edit, save on the server, write to the tester at the USB port. [id] null: a new one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Lcd349ProfileScreen(id: String?, onBack: () -> Unit, onSaved: (String) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val store = graph.lcd349Profiles
    val profiles by store.profiles.collectAsState()
    val sync by store.sync.collectAsState()
    val session by graph.lcd349.state.collectAsState()
    val devices by graph.usb.devices.collectAsState()
    val profile = profiles.firstOrNull { it.id == id }
    KeepScreenOn(session.running)

    // The form starts from the stored profile; edits stay here until saved.
    val initial = remember(id) { store.get(id) }
    var name by rememberSaveable(id) { mutableStateOf(initial?.name.orEmpty()) }
    var project by rememberSaveable(id) { mutableStateOf(initial?.config?.projectId.orEmpty()) }
    var url by rememberSaveable(id) { mutableStateOf(initial?.config?.serverUrl.orEmpty()) }
    var token by rememberSaveable(id) { mutableStateOf(initial?.config?.serverToken.orEmpty()) }
    var wifi by remember(id) { mutableStateOf(initial?.config?.wifi.orEmpty()) }
    var mode by rememberSaveable(id) { mutableStateOf(initial?.config?.mode?.name) }
    var showSecrets by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val config = Lcd349Config(project.trim(), url.trim(), token.trim(), wifi, mode?.let { Lcd349Mode.valueOf(it) })
    val problems = config.problems() + listOfNotNull(tr("The name is missing", "Der Name fehlt").takeIf { name.isBlank() })
    val edited = profile == null || profile.name != name.trim() || profile.config != config

    LaunchedEffect(id) { if (!session.running && session.profileId != id) graph.lcd349.clear() }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(profile?.name ?: tr("New tester config", "Neue Prüfgerät-Konfiguration")) },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "Zurück")) }
            },
            actions = {
                if (profile != null) {
                    IconButton(onClick = { confirmDelete = true }, enabled = !session.running) {
                        Icon(Icons.Default.Delete, contentDescription = tr("Delete", "Löschen"))
                    }
                }
            },
        )
        if (id != null && profile == null && initial == null) {
            Text(tr("The profile is gone.", "Das Profil ist nicht mehr da."), Modifier.padding(16.dp))
            return@Column
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section(tr("Config", "Konfiguration")) {
                Field(tr("Name", "Name"), name) { name = it }
                Field(tr("Project number", "Projektnummer"), project, keyboard = KeyboardType.Number) { project = it }
                Text(
                    tr(
                        "The server files the config under this project; it is not written to the tester.",
                        "Der Server legt die Konfiguration unter diesem Projekt ab; auf das Prüfgerät wird sie nicht geschrieben.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Field(tr("Upload server (URL)", "Upload-Server (URL)"), url, keyboard = KeyboardType.Uri) { url = it }
                Text(
                    tr("Empty: measurements stay on the SD card.", "Leer: Messungen bleiben auf der SD-Karte."),
                    style = MaterialTheme.typography.bodySmall,
                )
                Field(tr("Token (Bearer)", "Token (Bearer)"), token, secret = !showSecrets) { token = it }
            }

            Section(tr("Wi-Fi for the upload", "WLAN für den Upload")) {
                Text(
                    tr(
                        "Up to ${Lcd349Config.MAX_WIFI} networks the tester joins to upload (office, phone hotspot). Writing replaces " +
                            "the tester's list.",
                        "Bis zu ${Lcd349Config.MAX_WIFI} Netze, über die das Prüfgerät hochlädt (Büro, Handy-Hotspot). Beim Schreiben " +
                            "wird die Liste des Prüfgeräts ersetzt.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                wifi.forEachIndexed { index, w ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Field(tr("Wi-Fi name (SSID)", "WLAN-Name (SSID)"), w.ssid) { v ->
                                wifi = wifi.toMutableList().also { it[index] = w.copy(ssid = v) }
                            }
                            Field(tr("Password (empty: open)", "Passwort (leer: offen)"), w.pwd, secret = !showSecrets) { v ->
                                wifi = wifi.toMutableList().also { it[index] = w.copy(pwd = v) }
                            }
                        }
                        IconButton(onClick = { wifi = wifi.filterIndexed { i, _ -> i != index } }) {
                            Icon(Icons.Default.Close, contentDescription = tr("Remove", "Entfernen"))
                        }
                    }
                }
                TextButton(onClick = { wifi = wifi + Lcd349Wifi("") }, enabled = wifi.size < Lcd349Config.MAX_WIFI) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Add Wi-Fi", "WLAN hinzufügen"))
                }
                TextButton(onClick = { showSecrets = !showSecrets }) {
                    Icon(if (showSecrets) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (showSecrets) tr("Hide token and passwords", "Token und Passwörter verbergen") else tr("Show token and passwords", "Token und Passwörter anzeigen"))
                }
            }

            Section(tr("Mode", "Modus")) {
                ModeRow(tr("Leave as it is on the tester", "Wie auf dem Prüfgerät lassen"), mode == null) { mode = null }
                ModeRow(tr("Factory (werk)", "Werk"), mode == Lcd349Mode.WERK.name) { mode = Lcd349Mode.WERK.name }
                ModeRow(tr("Site (baustelle): NFC writes locked", "Baustelle: NFC-Schreiben gesperrt"), mode == Lcd349Mode.BAUSTELLE.name) {
                    mode = Lcd349Mode.BAUSTELLE.name
                }
            }

            if (problems.isNotEmpty()) MessageCard(problems.joinToString("\n"))
            profile?.let { ServerLabel(it, conflict = sync.conflict?.id == it.id) }
            // Why it is not on the server yet (offline, logged out, refused).
            if (profile?.unsent == true) sync.error?.let { MessageCard(it) }
            Button(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            val saved = store.save(id, name.trim(), config)
                            if (id == null) onSaved(saved.id)
                        } finally {
                            saving = false
                        }
                    }
                },
                enabled = edited && problems.isEmpty() && !saving && !session.running,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(tr("Save (phone and server)", "Speichern (Handy und Server)")) }
            if (profile?.unsent == true && !edited) {
                OutlinedButton(onClick = { scope.launch { store.push(profile.id) } }, enabled = !sync.running, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Send to the server again", "Erneut an den Server senden"))
                }
            }

            if (profile != null) {
                Section(tr("Connected tester (USB)", "Angeschlossenes Prüfgerät (USB)")) {
                    Text(
                        tr(
                            "Connect the tester with a USB-C data cable through the OTG adapter and switch it on. The app sets server, " +
                                "token, Wi-Fi and mode with the tester's own commands and reads them back. The tester keeps running.",
                            "Schließ das Prüfgerät mit einem USB-C-Datenkabel über den OTG-Adapter an und schalte es ein. Die App setzt " +
                                "Server, Token, WLAN und Modus mit den Befehlen des Prüfgeräts und liest sie zurück. Das Prüfgerät läuft weiter.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        devices.firstOrNull()?.let { "Adapter: ${it.label}" } ?: tr(
                            "No USB device found. Use an OTG adapter and a data cable.",
                            "Kein USB-Gerät gefunden. Verwende einen OTG-Adapter und ein Datenkabel.",
                        ),
                        color = if (devices.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                    if (edited) {
                        Text(
                            tr("Save your changes first.", "Speichere zuerst deine Änderungen."),
                            style = MaterialTheme.typography.bodySmall,
                            color = StatusColors.warn,
                        )
                    }
                    Button(
                        onClick = { graph.lcd349.start(profile.id) },
                        enabled = !session.running && devices.isNotEmpty() && !edited && profile.config.problems().isEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr("Write to the tester", "Auf das Prüfgerät schreiben")) }
                    SessionProgress(session)
                }
            }
        }
    }

    sync.conflict?.takeIf { it.id == id }?.let { conflict ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(tr("Changed on the server", "Auf dem Server geändert")) },
            text = {
                Text(
                    if (conflict.server == null) {
                        tr(
                            "Someone deleted this config on the server after you loaded it.",
                            "Jemand hat diese Konfiguration auf dem Server gelöscht, nachdem du sie geladen hast.",
                        )
                    } else {
                        tr(
                            "Someone changed this config on the server after you loaded it (now v${conflict.serverVersion}" +
                                (conflict.server.updatedBy?.let { ", $it" } ?: "") + "): " + summary(conflict.server.config),
                            "Jemand hat diese Konfiguration auf dem Server geändert, nachdem du sie geladen hast (jetzt v${conflict.serverVersion}" +
                                (conflict.server.updatedBy?.let { ", $it" } ?: "") + "): " + summary(conflict.server.config),
                        )
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { scope.launch { store.overwriteServer(conflict.id) } }) {
                    Text(tr("Keep mine (overwrite server)", "Meine behalten (Server überschreiben)"))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    scope.launch {
                        store.takeServerCopy(conflict.id)
                        if (conflict.server == null) onBack()
                    }
                }) { Text(if (conflict.server == null) tr("Delete mine", "Meine löschen") else tr("Take the server's", "Die vom Server übernehmen")) }
            },
        )
    }

    if (confirmDelete && profile != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr("Delete ${profile.name}?", "${profile.name} löschen?")) },
            text = {
                Text(
                    tr(
                        "The config is deleted on the server and on this phone. Testers already written keep their settings.",
                        "Die Konfiguration wird auf dem Server und auf diesem Handy gelöscht. Bereits beschriebene Prüfgeräte behalten ihre Einstellungen.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    scope.launch { if (store.delete(profile.id).isSuccess) onBack() }
                }) { Text(tr("Delete", "Löschen")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
}

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Text, secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ModeRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Where the profile stands on the server. */
@Composable
private fun ServerLabel(p: Lcd349Profile, conflict: Boolean) {
    val (text, color) = when {
        conflict -> tr("Changed on the server meanwhile", "Inzwischen auf dem Server geändert") to StatusColors.warn
        p.unsent -> tr("Not on the server yet", "Noch nicht auf dem Server") to StatusColors.warn
        else -> (tr("On the server", "Auf dem Server") + " · v${p.version}" + (p.updatedBy?.let { " · $it" } ?: "")) to MaterialTheme.colorScheme.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (conflict || p.unsent) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun SessionProgress(session: Lcd349SessionState) {
    if (session.running) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Text(session.step?.label?.let { "$it…" } ?: tr("Starting…", "Wird gestartet…"))
        }
    }
    session.before?.let { Text(tr("Before", "Vorher") + ": " + describe(it), style = MaterialTheme.typography.bodySmall) }
    session.after?.let { Text(tr("Now", "Jetzt") + ": " + describe(it), style = MaterialTheme.typography.bodySmall) }
    session.done?.let { done ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = StatusColors.ok)
            Spacer(Modifier.width(8.dp))
            Text(done)
        }
    }
    session.error?.let { MessageCard(it) }
    if (session.log.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        TextButton(onClick = { open = !open }) { Text(if (open) tr("Hide log", "Log verbergen") else tr("Show log", "Log anzeigen")) }
        if (open) {
            SelectionContainer {
                Text(session.log.joinToString("\n"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun describe(d: Lcd349DeviceInfo): String = listOfNotNull(
    d.firmware?.let { "Firmware $it" },
    tr("server", "Server") + " " + d.serverUrl.ifEmpty { "–" },
    tr("token", "Token") + " " + if (d.tokenSet) tr("set", "gesetzt") else "–",
    tr("Wi-Fi", "WLAN") + " " + d.wifi.joinToString().ifEmpty { "–" },
).joinToString(" · ")

private fun summary(c: Lcd349Config): String = listOfNotNull(
    c.projectId.takeIf { it.isNotEmpty() }?.let { tr("project $it", "Projekt $it") },
    c.serverUrl.substringAfter("://").substringBefore('/').takeIf { it.isNotEmpty() } ?: tr("no server", "kein Server"),
    tr("${c.wifi.size} Wi-Fi", "${c.wifi.size} WLAN"),
    when (c.mode) {
        Lcd349Mode.WERK -> tr("factory", "Werk")
        Lcd349Mode.BAUSTELLE -> tr("site", "Baustelle")
        null -> null
    },
).joinToString(" · ")

private fun clock(millis: Long): String =
    localDateTime(millis).let { t -> "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}" }
