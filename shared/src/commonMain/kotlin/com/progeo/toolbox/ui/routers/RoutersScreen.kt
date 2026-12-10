package com.progeo.toolbox.ui.routers

import com.progeo.toolbox.LocalAppGraph
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.progeo.core.qr.CodeFormat
import com.progeo.lang.tr
import com.progeo.core.qr.CodeScanDialog
import com.progeo.core.ui.MessageCard
import com.progeo.core.ui.theme.StatusColors
import com.progeo.toolbox.router.Phase
import com.progeo.toolbox.router.RouterRecord
import com.progeo.toolbox.router.RouterWifi
import com.progeo.toolbox.ui.SwipeToDelete
import com.progeo.toolbox.router.Via
import com.progeo.toolbox.router.firmwareShort
import com.progeo.teltonika.label.RouterLabels
import com.progeo.toolbox.router.nano.NanoLabels
import com.progeo.toolbox.router.nano.NanoRouter
import com.progeo.toolbox.router.nano.NanoRouterSession

/**
 * The routers on the phone. Scanning the device label opens a router (and sets it up if it is
 * new); the box code or the serial barcode opens a router the backend already knows.
 */
@Composable
fun RoutersScreen(onOpen: () -> Unit, onPhotos: (serial: String) -> Unit) {
    val graph = LocalAppGraph.current
    val routers by graph.routerStore.routers.collectAsState()
    val outbox by graph.routerStore.outbox.collectAsState()
    val session by graph.router.state.collectAsState()
    var via by remember { mutableStateOf(Via.WIFI) }
    var scanning by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var confirmForget by remember { mutableStateOf<RouterRecord?>(null) }
    val loadError by graph.routerStore.loadError.collectAsState()
    val profiles by graph.profiles.profiles.collectAsState()
    var linkWifi by remember { mutableStateOf<RouterWifi?>(null) }
    val nanoRouters by graph.nanoRouters.routers.collectAsState()
    var nanoLabel by remember { mutableStateOf<NanoLabels.Part?>(null) }
    var nanoOpen by remember { mutableStateOf<NanoRouter?>(null) }
    var nanoSearch by remember { mutableStateOf(false) }
    var nanoWeb by remember { mutableStateOf<NanoRouter?>(null) }
    var nanoSetup by remember { mutableStateOf<NanoRouter?>(null) }
    val nanoSession by graph.nanoSession.state.collectAsState()
    val link = rememberWifiLinker()

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text(tr("Routers", "Router"), style = MaterialTheme.typography.headlineMedium) }
        loadError?.let { item { MessageCard(it) } }
        item {
            Text(routerIntro(), style = MaterialTheme.typography.bodySmall)
        }
        if (session.phase != Phase.IDLE && session.serial != null) {
            item {
                Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Router, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr(
                                    "Open: ${session.device?.modelName ?: "router"} ${session.serial}",
                                    "Offen: ${session.device?.modelName ?: "Router"} ${session.serial}",
                                ),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                session.busy ?: when (session.phase) {
                                    Phase.IDLE -> tr("idle", "inaktiv")
                                    Phase.CONNECTING -> tr("connecting", "verbinde")
                                    Phase.CONNECTED -> tr("connected", "verbunden")
                                    Phase.FAILED -> tr("failed", "fehlgeschlagen")
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = onOpen) { Text(tr("Continue", "Weiter")) }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Connect via", "Verbinden über"), style = MaterialTheme.typography.bodyMedium)
                FilterChip(selected = via == Via.WIFI, onClick = { via = Via.WIFI }, label = { Text(tr("Router Wi-Fi", "Router-WLAN")) })
                FilterChip(selected = via == Via.CABLE, onClick = { via = Via.CABLE }, label = { Text(tr("Cable", "Kabel")) })
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scanError = null; scanning = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Scan router", "Router scannen"))
                }
                OutlinedButton(onClick = { typing = true }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.Keyboard, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Serial number", "Seriennummer"))
                }
            }
        }
        item {
            OutlinedButton(onClick = { nanoSearch = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Default.Wifi, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Search for TP-Link nano routers", "TP-Link-Nano-Router suchen"))
            }
        }
        item {
            OutlinedButton(
                onClick = { graph.router.prepareOffline() },
                enabled = session.busy == null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.CloudSync, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("Sync for offline use", "Für Offline-Nutzung synchronisieren"))
            }
        }
        if (session.phase == Phase.IDLE) {
            session.busy?.let { busy ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(busy, style = MaterialTheme.typography.bodySmall)
                        session.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            session.error?.let { item { MessageCard(it) } }
            session.message?.let { item { MessageCard(it, error = false) } }
        }
        if (outbox.isNotEmpty()) {
            item {
                Text(
                    if (outbox.size == 1) {
                        tr(
                            "1 change waits for the server (sent automatically when online).",
                            "1 Änderung wartet auf den Server (wird online automatisch gesendet).",
                        )
                    } else {
                        tr(
                            "${outbox.size} changes wait for the server (sent automatically when online).",
                            "${outbox.size} Änderungen warten auf den Server (werden online automatisch gesendet).",
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StatusColors.warn,
                )
            }
        }
        scanError?.let { item { MessageCard(it) } }
        if (routers.isEmpty()) {
            item { Text(tr("No routers on this phone yet.", "Noch keine Router auf diesem Handy.")) }
        } else {
            item {
                Text(
                    tr("Swipe a router sideways to remove it from this phone.", "Zum Entfernen vom Handy einen Router zur Seite wischen."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        items(routers, key = { it.serial }) { r ->
            SwipeToDelete(onDelete = { confirmForget = r }) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        graph.nanoSession.close()
                        graph.router.openKnown(r.serial, via)
                        onOpen()
                    },
            ) {
                val wifi = RouterWifi.of(r)
                Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${r.model ?: "Router"} · ${r.serial}", style = MaterialTheme.typography.titleMedium)
                    if (wifi != null) {
                        val using = profiles.filter { wifi.usedBy(it.config) }.map { it.name }
                        Text(
                            if (using.isEmpty()) {
                                tr("no profile uses its Wi-Fi", "kein Profil nutzt sein WLAN")
                            } else {
                                tr("profile ${using.joinToString()}", "Profil ${using.joinToString()}")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (using.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                        )
                    }
                    val line = listOfNotNull(
                        r.firmware.firmwareShort()?.let { tr("firmware $it", "Firmware $it") },
                        r.templateId?.let { tr("config $it v${r.templateVersion}", "Konfiguration $it v${r.templateVersion}") },
                        r.access?.ssid?.let { tr("Wi-Fi $it", "WLAN $it") },
                    ).joinToString(" · ")
                    if (line.isNotEmpty()) Text(line, style = MaterialTheme.typography.bodySmall)
                    r.lastSeen?.let {
                        Text(tr("last connected", "zuletzt verbunden") + " ${it.take(16).replace('T', ' ')}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (r.onFactoryPassword) Text(tr("factory password", "Werkspasswort"), style = MaterialTheme.typography.labelMedium, color = StatusColors.warn)
                    if (r.pendingPassword != null) {
                        Text(tr("password change not confirmed", "Passwortänderung nicht bestätigt"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    }
                    if (outbox.any { it.serial == r.serial }) {
                        Text(tr("not on the server yet", "noch nicht auf dem Server"), style = MaterialTheme.typography.labelMedium, color = StatusColors.warn)
                    }
                }
                IconButton(onClick = { onPhotos(r.serial) }) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = tr("Photos of this router", "Fotos dieses Routers"))
                }
                if (wifi != null) {
                    IconButton(onClick = { linkWifi = wifi }) {
                        Icon(Icons.Default.Link, contentDescription = tr("Use this Wi-Fi in a profile", "Dieses WLAN in einem Profil verwenden"))
                    }
                }
                }
            }
            }
        }
        if (nanoRouters.isNotEmpty()) {
            item {
                Text(
                    tr("TP-Link nano routers", "TP-Link-Nano-Router"),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item { NanoSessionCard(onWeb = { nanoWeb = it }) }
            items(nanoRouters, key = { "nano-" + it.mac }) { r ->
                val connected = nanoSession?.let { it.router.mac == r.mac && it.phase == NanoRouterSession.Phase.CONNECTED } == true
                NanoRouterCard(r, connected, onClick = { nanoOpen = r }, onWeb = { nanoWeb = r })
            }
        }
    }

    if (nanoSearch) {
        NanoSearchDialog(onDismiss = { nanoSearch = false }, onPicked = { picked -> nanoSearch = false; nanoOpen = picked })
    }

    nanoLabel?.let { first ->
        NanoLabelDialog(first, onDismiss = { nanoLabel = null }, onSaved = { saved -> nanoLabel = null; nanoOpen = saved })
    }

    nanoOpen?.let { open ->
        // The stored copy: a check updates it while the dialog is open.
        val current = nanoRouters.firstOrNull { it.mac == open.mac } ?: open
        NanoRouterDialog(
            current,
            onDismiss = { nanoOpen = null },
            onWeb = { nanoOpen = null; nanoWeb = current },
            onSetup = { nanoOpen = null; nanoSetup = current },
        )
    }

    nanoSetup?.let { router ->
        NanoSetupDialog(router, onDismiss = { nanoSetup = null; graph.nanoSession.dismissError() })
    }

    nanoWeb?.let { router ->
        NanoWebDialog(router, onDismiss = { nanoWeb = null; graph.nanoSession.dismissError() })
    }

    linkWifi?.let { wifi ->
        ProfilePickerDialog(wifi = wifi, onDismiss = { linkWifi = null }, onPick = { link(it.id, wifi) })
    }

    confirmForget?.let { r ->
        val unsent = outbox.count { it.serial == r.serial }
        AlertDialog(
            onDismissRequest = { confirmForget = null },
            title = { Text(tr("Remove ${r.model ?: "router"} ${r.serial}?", "${r.model ?: "Router"} ${r.serial} entfernen?")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(
                            "The router is removed from this phone. The server keeps its record and passwords: " +
                                "scanning the router again brings them back.",
                            "Der Router wird von diesem Handy entfernt. Der Server behält seinen Eintrag und die Passwörter: " +
                                "Erneutes Scannen des Routers holt sie zurück.",
                        ),
                    )
                    if (r.pendingPassword != null || r.pendingAccess != null) {
                        Text(
                            tr(
                                "A password or Wi-Fi change on this router is not confirmed. Without it, nobody may be able to log in " +
                                    "to the router again except by a factory reset.",
                                "Eine Passwort- oder WLAN-Änderung an diesem Router ist nicht bestätigt. Ohne sie kann sich womöglich " +
                                    "niemand mehr am Router anmelden, außer nach einem Werksreset.",
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (unsent > 0) {
                        Text(
                            if (unsent == 1) {
                                tr(
                                    "1 change has not reached the server yet and will be lost. Sync first if the phone can go online.",
                                    "1 Änderung hat den Server noch nicht erreicht und geht verloren. Synchronisiere zuerst, wenn das Handy online gehen kann.",
                                )
                            } else {
                                tr(
                                    "$unsent changes have not reached the server yet and will be lost. Sync first if the phone can go online.",
                                    "$unsent Änderungen haben den Server noch nicht erreicht und gehen verloren. Synchronisiere zuerst, wenn das Handy online gehen kann.",
                                )
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    graph.router.forget(r.serial)
                    confirmForget = null
                }) { Text(tr("Remove", "Entfernen"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmForget = null }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }

    if (scanning) {
        CodeScanDialog(
            onDismiss = { scanning = false },
            title = tr("Scan router", "Router scannen"),
            hint = tr(
                "The code on the device label. The box code or the serial barcode works for routers we already know. " +
                    "TP-Link nano router: the \"MAC Address\" barcode on its label.",
                "Der Code auf dem Geräteetikett. Für Router, die wir schon kennen, geht auch der Kartoncode oder der Seriennummer-Barcode. " +
                    "TP-Link-Nano-Router: der Strichcode „MAC Address“ auf seinem Etikett.",
            ),
            formats = CodeFormat.LABELS,
            onCode = { text ->
                scanning = false
                val label = RouterLabels.parse(text)
                val nano = if (label == null) NanoLabels.part(text) else null
                if (nano != null) {
                    // A TP-Link nano router label: an existing router opens (maybe found by its Wi-Fi before), else it is added.
                    val known = (nano as? NanoLabels.Part.Mac)?.let { graph.nanoRouters.find(it.mac, NanoLabels.factorySsid(it.mac)) }
                    if (known != null) nanoOpen = known else nanoLabel = nano
                } else if (label == null) {
                    scanError = tr(
                        "This is neither a Teltonika label nor a barcode of a TP-Link nano router.",
                        "Das ist weder ein Teltonika-Etikett noch ein Strichcode eines TP-Link-Nano-Routers.",
                    )
                } else {
                    graph.nanoSession.close()
                    graph.router.open(label, via)
                    onOpen()
                }
            },
        )
    }

    if (typing) {
        var serial by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { typing = false },
            title = { Text(tr("Router serial number", "Seriennummer des Routers")) },
            text = {
                OutlinedTextField(
                    value = serial,
                    onValueChange = { serial = it.filter(Char::isDigit).take(10) },
                    label = { Text(tr("10 digits, on the label", "10 Ziffern, auf dem Etikett")) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = serial.length == 10,
                    onClick = {
                        typing = false
                        graph.nanoSession.close()
                        graph.router.open(RouterLabels.parse(serial)!!, via)
                        onOpen()
                    },
                ) { Text(tr("Open", "Öffnen")) }
            },
            dismissButton = { TextButton(onClick = { typing = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
}
