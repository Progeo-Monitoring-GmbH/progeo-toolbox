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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.progeo.core.ui.MessageCard
import com.progeo.lang.tr
import com.progeo.core.ui.Section
import com.progeo.core.ui.rememberClipboard
import com.progeo.toolbox.platform.fixed
import com.progeo.core.ui.theme.StatusColors
import com.progeo.toolbox.router.CheckItem
import com.progeo.toolbox.router.MobileChecks
import com.progeo.toolbox.router.Phase
import com.progeo.toolbox.router.RouterRecord
import com.progeo.toolbox.router.RouterUi
import com.progeo.toolbox.router.RouterWifi
import com.progeo.toolbox.router.SetupStep
import com.progeo.toolbox.router.StepLog
import com.progeo.toolbox.router.Via
import com.progeo.toolbox.router.firmwareShort
import com.progeo.toolbox.router.mask
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.progeo.teltonika.api.SignalQuality
import com.progeo.teltonika.api.WifiRules
import com.progeo.teltonika.credentials.Passwords
import com.progeo.teltonika.firmware.FirmwareCheck

/** Portal permission to read router passwords in the app. */
private const val PERMISSION_CREDENTIALS = "module_routers_credentials"

/** One router: connecting, the setup checklist and its status. */
@Composable
fun RouterScreen(onBack: () -> Unit, onAntenna: () -> Unit, onWifi: () -> Unit, onPhotos: (serial: String) -> Unit) {
    val graph = LocalAppGraph.current
    val controller = graph.router
    val s by controller.state.collectAsState()
    val routers by graph.routerStore.routers.collectAsState()
    val record = routers.firstOrNull { it.serial == s.serial }

    var confirmClose by remember { mutableStateOf(false) }

    LaunchedEffect(s.phase) { if (s.phase == Phase.IDLE) onBack() }

    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text(tr("Stop \"${s.busy}\"?", "\"${s.busy}\" abbrechen?")) },
            text = {
                Text(
                    tr(
                        "Closing now stops the running step. During a firmware installation, leave the router powered and reconnect later.",
                        "Schließen bricht den laufenden Schritt ab. Lass den Router während einer Firmware-Installation an der " +
                            "Stromversorgung und verbinde dich später wieder.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmClose = false; controller.close() }) { Text(tr("Close anyway", "Trotzdem schließen")) }
            },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text(tr("Keep open", "Offen lassen")) } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "Zurück")) }
            Column(Modifier.weight(1f)) {
                Text(s.device?.modelName ?: record?.model ?: "Router", style = MaterialTheme.typography.titleMedium)
                Text(s.serial ?: "", style = MaterialTheme.typography.bodySmall)
            }
            s.serial?.let { serial ->
                IconButton(onClick = { onPhotos(serial) }) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = tr("Photos of this router", "Fotos dieses Routers"))
                }
            }
            IconButton(onClick = { if (s.busy != null) confirmClose = true else controller.close() }) {
                Icon(Icons.Default.Close, contentDescription = tr("Close session", "Sitzung schließen"))
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            s.busy?.let { busy ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(busy, style = MaterialTheme.typography.bodyMedium)
                        s.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            s.error?.let { item { MessageCard(it) } }
            s.message?.let { item { MessageCard(it, error = false, modifier = Modifier.clickable { controller.dismissMessage() }) } }

            if (s.phase == Phase.CONNECTING || s.phase == Phase.FAILED) {
                item { ConnectionLog(s.log) }
            }
            if (s.phase == Phase.FAILED) {
                item { FailedActions(s) }
            }
            if (s.phase == Phase.CONNECTED) {
                item { SetupChecklist(s, record) }
                item { SignalSection(s, onAntenna) }
                item { WifiSection(s, onWifi) }
                item { SystemSection(s, record) }
                item { MobileSection(s) }
                item { NetworkSection(s) }
                item { MoreSection(s) }
            }
        }
    }
}

@Composable
private fun ConnectionLog(log: List<StepLog>) {
    Section(tr("Connection", "Verbindung")) {
        log.forEach { step ->
            Row(verticalAlignment = Alignment.Top) {
                when (step.ok) {
                    null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    true -> Icon(Icons.Default.CheckCircle, contentDescription = null, tint = StatusColors.ok)
                    false -> Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(step.text, style = MaterialTheme.typography.bodyMedium)
                    step.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun FailedActions(s: RouterUi) {
    val controller = LocalAppGraph.current.router
    var password by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.needsPassword) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(tr("Router password", "Router-Passwort")) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { controller.submitPassword(password) }, enabled = password.isNotEmpty() && s.busy == null) {
                Text(tr("Log in", "Anmelden"))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { controller.retry(Via.WIFI) }, enabled = s.busy == null) { Text(tr("Retry via Wi-Fi", "Erneut über WLAN")) }
            OutlinedButton(onClick = { controller.retry(Via.CABLE) }, enabled = s.busy == null) { Text(tr("Retry via cable", "Erneut über Kabel")) }
        }
    }
}

@Composable
private fun SetupChecklist(s: RouterUi, record: RouterRecord?) {
    val graph = LocalAppGraph.current
    val controller = graph.router
    val idle = s.busy == null
    var confirmPassword by remember { mutableStateOf(false) }
    var confirmFirmware by remember { mutableStateOf(false) }
    var wifiOpen by remember { mutableStateOf(false) }
    var wifiChange by remember { mutableStateOf<Pair<String, String>?>(null) }
    var reportOpen by remember { mutableStateOf(false) }
    var chooseProfile by remember { mutableStateOf(false) }

    Section(tr("Setup", "Einrichtung")) {
        StepRow(
            SetupStep.BACKUP,
            s,
            tr("Saves the router's configuration before any change.", "Sichert die Konfiguration des Routers vor jeder Änderung."),
        ) {
            TextButton(onClick = { controller.backup() }, enabled = idle) { Text(tr("Save", "Sichern")) }
        }
        StepRow(
            SetupStep.FIRMWARE, s,
            when (val c = s.firmwareCheck) {
                null -> tr("Installed", "Installiert") + ": ${s.device?.firmware.firmwareShort() ?: tr("unknown", "unbekannt")}"
                FirmwareCheck.AlreadyInstalled -> tr(
                    "The approved version is installed (${s.device?.firmware.firmwareShort()}).",
                    "Die freigegebene Version ist installiert (${s.device?.firmware.firmwareShort()}).",
                )
                is FirmwareCheck.Ok -> "${s.device?.firmware.firmwareShort()} → ${s.firmwareImage?.version.firmwareShort()}" +
                    if (c.downgrade) tr(" (older version!)", " (ältere Version!)") else ""
                is FirmwareCheck.Refused -> c.reason
            },
        ) {
            if (s.firmwareCheck is FirmwareCheck.Ok) {
                TextButton(onClick = { confirmFirmware = true }, enabled = idle) { Text(tr("Install", "Installieren")) }
            } else {
                TextButton(onClick = { controller.checkFirmware() }, enabled = idle) { Text(tr("Check", "Prüfen")) }
            }
        }
        val wifiNow = record?.access ?: record?.factoryAccess
        StepRow(
            SetupStep.WIFI, s,
            when {
                record?.pendingAccess != null -> tr(
                    "A change to \"${record.pendingAccess.ssid}\" was not confirmed. Set it again.",
                    "Eine Änderung auf \"${record.pendingAccess.ssid}\" wurde nicht bestätigt. Setze sie erneut.",
                )
                wifiNow?.ssid != null -> tr("Now: \"${wifiNow.ssid}\"", "Jetzt: \"${wifiNow.ssid}\"") +
                    if (record?.access == null) tr(" (factory)", " (Werkseinstellung)") else ""
                else -> tr("Name and password of the router's Wi-Fi.", "Name und Passwort des Router-WLANs.")
            },
        ) {
            TextButton(onClick = { wifiOpen = !wifiOpen }, enabled = idle) {
                Text(if (wifiOpen) tr("Cancel", "Abbrechen") else tr("Change", "Ändern"))
            }
        }
        if (wifiOpen) {
            WifiPanel(
                currentSsid = record?.pendingAccess?.ssid ?: wifiNow?.ssid.orEmpty(),
                idle = idle,
                onSet = { ssid, key -> wifiChange = ssid to key },
            )
        } else if (wifiNow?.ssid != null && record?.pendingAccess == null) {
            TextButton(onClick = { chooseProfile = true }, enabled = idle, modifier = Modifier.padding(start = 28.dp)) {
                Text(tr("Use this Wi-Fi in a microBOX profile", "Dieses WLAN in einem microBOX-Profil verwenden"))
            }
        }
        StepRow(
            SetupStep.PASSWORD, s,
            when {
                record?.pendingPassword != null -> tr(
                    "A password change was not confirmed. Set it again.",
                    "Eine Passwortänderung wurde nicht bestätigt. Setze es erneut.",
                )
                record?.onFactoryPassword != false -> tr(
                    "The router uses its factory password (printed on its label).",
                    "Der Router nutzt sein Werkspasswort (auf seinem Etikett aufgedruckt).",
                )
                else -> tr("The router has its own password.", "Der Router hat ein eigenes Passwort.")
            },
        ) {
            TextButton(onClick = { confirmPassword = true }, enabled = idle) {
                Text(if (record?.onFactoryPassword == false) tr("Renew", "Erneuern") else tr("Set", "Setzen"))
            }
        }
        StepRow(SetupStep.MOBILE, s, tr("SIM, network, signal and mobile data.", "SIM, Netz, Signal und mobile Daten.")) {
            TextButton(onClick = { controller.mobileCheck() }, enabled = idle) { Text(tr("Check", "Prüfen")) }
        }
        if (SetupStep.MOBILE in s.done || s.modems.isNotEmpty()) {
            MobileChecks.of(s.modems, s.interfaces).forEach { CheckLine(it) }
        }
        StepRow(SetupStep.REPORT, s, tr("Installation report for the server.", "Installationsbericht für den Server.")) {
            TextButton(onClick = { reportOpen = true }, enabled = idle) { Text(tr("Send", "Senden")) }
        }
    }

    if (confirmPassword) {
        AlertDialog(
            onDismissRequest = { confirmPassword = false },
            title = { Text(tr("Set a new password?", "Neues Passwort setzen?")) },
            text = {
                Text(
                    tr(
                        "The app creates a random password, stores it on the phone and the server first, then sets it on the router " +
                            "and logs in with it. Afterwards the label's password no longer works; colleagues get the new one from the server.",
                        "Die App erzeugt ein zufälliges Passwort, speichert es zuerst auf dem Handy und dem Server, setzt es dann am " +
                            "Router und meldet sich damit an. Danach funktioniert das Passwort vom Etikett nicht mehr; Kollegen " +
                            "bekommen das neue vom Server.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmPassword = false; controller.rotatePassword() }) { Text(tr("Set password", "Passwort setzen")) }
            },
            dismissButton = { TextButton(onClick = { confirmPassword = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
    if (confirmFirmware) {
        val downgrade = (s.firmwareCheck as? FirmwareCheck.Ok)?.downgrade == true
        AlertDialog(
            onDismissRequest = { confirmFirmware = false },
            title = {
                Text(
                    tr(
                        "Install ${s.firmwareImage?.version.firmwareShort()}?",
                        "${s.firmwareImage?.version.firmwareShort()} installieren?",
                    ),
                )
            },
            text = {
                Text(
                    (if (downgrade) tr("This is OLDER than the installed version. ", "Diese ist ÄLTER als die installierte Version. ") else "") +
                        tr(
                            "The router keeps its settings, installs the firmware and restarts. This takes several minutes: " +
                                "keep it powered and stay close.",
                            "Der Router behält seine Einstellungen, installiert die Firmware und startet neu. Das dauert einige " +
                                "Minuten: Lass ihn an der Stromversorgung und bleib in der Nähe.",
                        ),
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmFirmware = false; controller.installFirmware() }) { Text(tr("Install", "Installieren")) }
            },
            dismissButton = { TextButton(onClick = { confirmFirmware = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
    wifiChange?.let { (ssid, key) ->
        AlertDialog(
            onDismissRequest = { wifiChange = null },
            title = { Text(tr("Set the Wi-Fi to \"$ssid\"?", "WLAN auf \"$ssid\" setzen?")) },
            text = {
                Text(
                    tr(
                        "Name and password are stored on the phone and the server first, then set on the router. " +
                            "The router restarts its Wi-Fi: devices on it lose the connection",
                        "Name und Passwort werden zuerst auf dem Handy und dem Server gespeichert, dann am Router gesetzt. " +
                            "Der Router startet sein WLAN neu: Geräte darin verlieren die Verbindung",
                    ) +
                        (if (s.via == Via.WIFI) tr(" and the app reconnects with the new values.", " und die App verbindet sich mit den neuen Werten neu.") else ".") +
                        tr(" Afterwards the Wi-Fi on the label no longer works.", " Danach funktioniert das WLAN vom Etikett nicht mehr."),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    wifiChange = null
                    wifiOpen = false
                    controller.setWifi(ssid, key)
                }) { Text(tr("Set Wi-Fi", "WLAN setzen")) }
            },
            dismissButton = { TextButton(onClick = { wifiChange = null }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
    if (chooseProfile) {
        ProfilePickerDialog(
            wifi = record?.let(RouterWifi::of),
            onDismiss = { chooseProfile = false },
            onPick = { controller.copyWifiToProfile(it.id) },
        )
    }
    if (reportOpen) {
        var note by remember { mutableStateOf("") }
        val measured = s.serial?.let { controller.wifi.recordingOf(it) }
        var withWifi by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { reportOpen = false },
            title = { Text(tr("Installation report", "Installationsbericht")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(
                            "Router data, firmware, Wi-Fi name and signal values are added automatically.",
                            "Routerdaten, Firmware, WLAN-Name und Signalwerte werden automatisch ergänzt.",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text(tr("Note (site, mounting, antenna)", "Notiz (Standort, Montage, Antenne)")) },
                        minLines = 3,
                    )
                    if (measured != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = withWifi, onCheckedChange = { withWifi = it })
                            Text(
                                tr(
                                    "Attach the Wi-Fi measurement (${measured.stats.rating.label}, ${measured.points.size} points)",
                                    "WLAN-Messung anhängen (${measured.stats.rating.label}, ${measured.points.size} Messpunkte)",
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { reportOpen = false; controller.sendReport(note, withWifi) }) { Text(tr("Send", "Senden")) } },
            dismissButton = { TextButton(onClick = { reportOpen = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
}

@Composable
private fun StepRow(step: SetupStep, s: RouterUi, detail: String, action: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (step in s.done) {
            Icon(Icons.Default.CheckCircle, contentDescription = tr("done", "erledigt"), tint = StatusColors.ok)
        } else {
            Icon(Icons.Default.RadioButtonUnchecked, contentDescription = tr("open", "offen"), tint = MaterialTheme.colorScheme.outline)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(step.title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        action()
    }
}

/** New Wi-Fi name and password; a random password is suggested. */
@Composable
private fun WifiPanel(currentSsid: String, idle: Boolean, onSet: (ssid: String, key: String) -> Unit) {
    var ssid by remember { mutableStateOf(currentSsid) }
    var key by remember { mutableStateOf(Passwords.generate(12)) }
    val problem = WifiRules.problem(ssid, key)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ssid,
                onValueChange = { ssid = it },
                label = { Text(tr("Wi-Fi name (SSID)", "WLAN-Name (SSID)")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text(tr("Wi-Fi password", "WLAN-Passwort")) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                trailingIcon = {
                    IconButton(onClick = { key = Passwords.generate(12) }) {
                        Icon(Icons.Default.Refresh, contentDescription = tr("New random password", "Neues zufälliges Passwort"))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (problem != null && (ssid.isNotEmpty() || key.isNotEmpty())) {
                Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = { onSet(ssid, key) }, enabled = idle && problem == null) { Text(tr("Set Wi-Fi", "WLAN setzen")) }
        }
    }
}

@Composable
private fun CheckLine(item: CheckItem) {
    Row(Modifier.padding(start = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        when (item.ok) {
            true -> Icon(Icons.Default.CheckCircle, contentDescription = null, tint = StatusColors.ok, modifier = Modifier.size(18.dp))
            false -> Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
            null -> Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(item.title + (item.detail?.let { ": $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
    }
}

fun qualityColor(q: SignalQuality, fallback: Color): Color = when (q) {
    SignalQuality.EXCELLENT, SignalQuality.GOOD -> StatusColors.ok
    SignalQuality.FAIR -> StatusColors.warn
    SignalQuality.POOR, SignalQuality.NONE -> fallback
}

/** The phone's measurement of the router's Wi-Fi: the last result and the way to the measuring screen. */
@Composable
private fun WifiSection(s: RouterUi, onWifi: () -> Unit) {
    val graph = LocalAppGraph.current
    val m by graph.router.wifi.state.collectAsState()
    val last = s.serial?.let { graph.router.wifi.recordingOf(it) }
    Section(tr("Wi-Fi", "WLAN")) {
        if (last == null) {
            Text(
                tr(
                    "Measure the Wi-Fi where devices will sit: delay, losses and signal strength in high resolution.",
                    "Miss das WLAN dort, wo Geräte sitzen werden: Verzögerung, Verluste und Signalstärke in hoher Auflösung.",
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            val st = last.stats
            Text(st.rating.label, style = MaterialTheme.typography.headlineSmall)
            Text(
                listOfNotNull(
                    st.rssiMedianDbm?.let { "RSSI $it dBm" },
                    tr("loss", "Verlust") + " " + st.lossPct.toDouble().fixed(2) + " %",
                    st.rttP95Ms?.let { "95 % " + it.toDouble().fixed(0) + " ms" },
                    tr("${last.points.size} points", "${last.points.size} Messpunkte").takeIf { last.points.isNotEmpty() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        OutlinedButton(onClick = onWifi, enabled = s.via == Via.WIFI) {
            Icon(Icons.Default.NetworkCheck, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (m.running) tr("Measurement running", "Messung läuft") else tr("Measure Wi-Fi quality", "WLAN-Qualität messen"))
        }
        if (s.via != Via.WIFI) {
            Text(tr("Only over the router's Wi-Fi, not by cable.", "Nur über das WLAN des Routers, nicht per Kabel."), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SignalSection(s: RouterUi, onAntenna: () -> Unit) {
    val modem = s.modems.firstOrNull()
    Section(tr("Signal", "Signal")) {
        if (modem == null) {
            Text(tr("No modem reported.", "Kein Modem gemeldet."), style = MaterialTheme.typography.bodySmall)
        } else {
            val q = modem.signal.quality
            Text(q.label, style = MaterialTheme.typography.headlineSmall, color = qualityColor(q, MaterialTheme.colorScheme.error))
            Text(
                listOfNotNull(
                    modem.signal.rsrp?.let { "RSRP $it dBm" },
                    modem.signal.sinr?.let { "SINR " + it.toDouble().fixed(0) + " dB" },
                    modem.signal.rsrq?.let { "RSRQ " + it.toDouble().fixed(0) + " dB" },
                    modem.signal.rssi?.let { "RSSI $it dBm" },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(listOfNotNull(modem.operator, modem.technology, modem.band).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        OutlinedButton(onClick = onAntenna) {
            Icon(Icons.Default.SettingsInputAntenna, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(tr("Antenna mode", "Antennenmodus"))
        }
    }
}

@Composable
private fun Field(name: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row {
        Text(name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(130.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SystemSection(s: RouterUi, record: RouterRecord?) {
    val clipboard = rememberClipboard()
    val graph = LocalAppGraph.current
    var canReveal by remember { mutableStateOf(false) }
    var reveal by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        canReveal = runCatching { graph.backend.modulePermissions().has(PERMISSION_CREDENTIALS) }.getOrDefault(false)
    }
    val d = s.device
    Section("Router") {
        Field(tr("Model", "Modell"), d?.modelName ?: record?.model)
        Field(tr("Product code", "Produktcode"), d?.productCode ?: record?.productCode)
        Field(tr("Serial number", "Seriennummer"), d?.serial ?: record?.serial)
        Field("MAC", d?.mac ?: record?.mac)
        Field("IMEI", s.modems.firstOrNull()?.imei ?: record?.imei)
        Field("Firmware", d?.firmware ?: record?.firmware)
        Field("Hardware", d?.hardwareRevision)
        Field(tr("Uptime", "Laufzeit"), d?.uptimeSeconds?.let { "${it / 86400}d ${(it / 3600 % 24).toString().padStart(2, '0')}h ${(it / 60 % 60).toString().padStart(2, '0')}m" })
        Field(tr("Logged in with", "Angemeldet mit"), s.loginKind?.label)
        Field(tr("Certificate", "Zertifikat"), record?.certFingerprint?.take(23)?.let { "$it…" })
        val password = record?.password ?: record?.factoryPassword
        if (password != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Password", "Passwort"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(130.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (reveal) password else mask(password), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                if (canReveal) {
                    TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) tr("Hide", "Verbergen") else tr("Show", "Anzeigen")) }
                    TextButton(onClick = { clipboard.copy(tr("Router password", "Router-Passwort"), password, sensitive = true) }) {
                        Text(tr("Copy", "Kopieren"))
                    }
                }
            }
        }
    }
}

@Composable
private fun MobileSection(s: RouterUi) {
    if (s.modems.isEmpty()) return
    Section(tr("SIM and mobile", "SIM und Mobilfunk")) {
        s.modems.forEach { m ->
            Field("Modem", listOfNotNull(m.name, m.id).joinToString(" "))
            Field(tr("Active SIM", "Aktive SIM"), m.activeSim)
            Field(tr("SIM state", "SIM-Status"), m.simState)
            Field("PIN", m.pinState)
            Field("ICCID", m.iccid)
            Field("IMSI", m.imsi)
            Field(tr("Operator", "Netzbetreiber"), m.operator)
            Field(tr("Network", "Netz"), listOfNotNull(m.technology, m.band, m.registration).joinToString(" · "))
            Field(tr("Cell", "Zelle"), m.cellId)
            Field(tr("Temperature", "Temperatur"), m.temperature?.let { it.toDouble().fixed(0) + " °C" })
        }
    }
}

@Composable
private fun NetworkSection(s: RouterUi) {
    Section(tr("Network", "Netzwerk")) {
        s.interfaces.forEach { i ->
            val state = when (i.up) {
                true -> tr("up", "aktiv")
                false -> tr("down", "inaktiv")
                null -> "?"
            }
            Field(i.name, listOfNotNull(state, i.ipv4, i.protocol, i.rxBytes?.let { "rx ${it / 1024} KB" }, i.txBytes?.let { "tx ${it / 1024} KB" }).joinToString(" · "))
        }
        Text(tr("Connected devices (${s.leases.size})", "Verbundene Geräte (${s.leases.size})"), style = MaterialTheme.typography.bodyMedium)
        s.leases.forEach { l -> Field(l.hostname ?: tr("device", "Gerät"), listOfNotNull(l.ip, l.mac).joinToString(" · ")) }
    }
}

@Composable
private fun MoreSection(s: RouterUi) {
    val controller = LocalAppGraph.current.router
    var confirmReboot by remember { mutableStateOf(false) }
    Section(tr("More", "Mehr")) {
        s.statusErrors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { controller.refresh() }, enabled = s.busy == null) { Text(tr("Refresh", "Aktualisieren")) }
            OutlinedButton(onClick = { confirmReboot = true }, enabled = s.busy == null) { Text(tr("Restart router", "Router neu starten")) }
        }
    }
    if (confirmReboot) {
        AlertDialog(
            onDismissRequest = { confirmReboot = false },
            title = { Text(tr("Restart the router?", "Router neu starten?")) },
            text = {
                Text(
                    tr(
                        "The connection drops for one to two minutes; the app reconnects.",
                        "Die Verbindung bricht für ein bis zwei Minuten ab; die App verbindet sich neu.",
                    ),
                )
            },
            confirmButton = { TextButton(onClick = { confirmReboot = false; controller.reboot() }) { Text(tr("Restart", "Neu starten")) } },
            dismissButton = { TextButton(onClick = { confirmReboot = false }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
}
