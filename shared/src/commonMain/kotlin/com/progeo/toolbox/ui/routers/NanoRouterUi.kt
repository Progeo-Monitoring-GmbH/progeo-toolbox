package com.progeo.toolbox.ui.routers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.progeo.core.qr.CodeFormat
import com.progeo.core.qr.CodeScanDialog
import com.progeo.core.ui.theme.StatusColors
import com.progeo.lang.tr
import com.progeo.teltonika.label.RouterLabels
import com.progeo.toolbox.LocalAppGraph
import com.progeo.toolbox.platform.nowIso
import com.progeo.toolbox.router.nano.NanoLabels
import com.progeo.toolbox.router.ScannedWifi
import com.progeo.toolbox.router.nano.NanoRouter
import com.progeo.toolbox.ui.rememberWifiScanPermission
import kotlinx.coroutines.launch

/**
 * A nano router from its label: the "MAC Address" barcode is all it takes ([first] is what the
 * router scan found). The factory Wi-Fi is open; a password is only needed if someone set one.
 * Saves the router on the phone and hands it to [onSaved].
 */
@Composable
fun NanoLabelDialog(first: NanoLabels.Part, onDismiss: () -> Unit, onSaved: (NanoRouter) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    var mac by remember { mutableStateOf((first as? NanoLabels.Part.Mac)?.mac.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var hint by remember { mutableStateOf(first is NanoLabels.Part.Pin) }
    var showKey by remember { mutableStateOf(false) }
    val normalized = RouterLabels.normalizeMac(mac)
    val canSave = normalized != null && (key.isEmpty() || NanoLabels.validKey(key))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("TP-Link nano router", "TP-Link Nano-Router")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (hint) {
                        tr(
                            "That was the \"Wireless Password/PIN\" barcode: the WPS PIN, not needed. " +
                                "Scan the barcode under \"MAC Address\" instead.",
                            "Das war der Strichcode „Wireless Password/PIN“: die WPS-PIN, wird nicht gebraucht. " +
                                "Scanne stattdessen den Strichcode bei „MAC Address“.",
                        )
                    } else {
                        tr(
                            "The barcode under \"MAC Address\" on the label identifies the router.",
                            "Der Strichcode bei „MAC Address“ auf dem Etikett kennzeichnet den Router.",
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hint) StatusColors.warn else MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = mac,
                    onValueChange = { mac = it.uppercase().take(17) },
                    label = { Text(tr("MAC address", "MAC-Adresse")) },
                    supportingText = {
                        Text(normalized?.let { tr("Wi-Fi ", "WLAN ") + NanoLabels.factorySsid(it) } ?: "E0-D3-62-5B-7F-06")
                    },
                    isError = mac.isNotEmpty() && normalized == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.trim().take(63) },
                    label = { Text(tr("Wi-Fi password (optional)", "WLAN-Passwort (optional)")) },
                    supportingText = {
                        Text(tr("Empty: open Wi-Fi, as from the factory", "Leer: offenes WLAN wie ab Werk"))
                    },
                    isError = key.isNotEmpty() && !NanoLabels.validKey(key),
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { scanning = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Scan MAC barcode", "MAC-Strichcode scannen"))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = {
                val m = normalized ?: return@TextButton
                // Maybe found by its Wi-Fi before, then stored under its SSID.
                val existing = graph.nanoRouters.find(m, NanoLabels.factorySsid(m))
                val router = NanoRouter(
                    mac = m,
                    ssid = existing?.ssid ?: NanoLabels.factorySsid(m),
                    wifiKey = key.ifEmpty { existing?.wifiKey },
                    adminPassword = existing?.adminPassword,
                    scannedAt = nowIso(),
                    checkedAt = existing?.checkedAt,
                    webUrl = existing?.webUrl,
                    note = existing?.note,
                )
                scope.launch {
                    try {
                        graph.nanoRouters.put(router)
                        if (existing != null && existing.mac != m) graph.nanoRouters.delete(existing.mac)
                        onSaved(router)
                    } catch (e: Exception) {
                        error = e.message
                    }
                }
            }) { Text(tr("Save", "Speichern")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) } },
    )

    if (scanning) {
        CodeScanDialog(
            onDismiss = { scanning = false },
            title = tr("Scan barcode", "Strichcode scannen"),
            hint = tr("The barcode under \"MAC Address\".", "Der Strichcode bei „MAC Address“."),
            formats = setOf(CodeFormat.CODE_128),
            onCode = { text ->
                scanning = false
                when (val part = NanoLabels.part(text)) {
                    is NanoLabels.Part.Mac -> { mac = part.mac; error = null; hint = false }
                    is NanoLabels.Part.Pin -> { hint = true; error = null }
                    null -> error = tr("This barcode is not a MAC address.", "Dieser Strichcode ist keine MAC-Adresse.")
                }
            },
        )
    }
}

/**
 * Searches the Wi-Fi networks nearby for nano routers: open `TP-Link_XXXX` networks (factory
 * state) and the networks of routers already on the phone. Picking one saves it (the Wi-Fi's
 * BSSID as its MAC) and hands it to [onPicked].
 */
@Composable
fun NanoSearchDialog(onDismiss: () -> Unit, onPicked: (NanoRouter) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val known by graph.nanoRouters.routers.collectAsState()
    var searching by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<ScannedWifi>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun search() {
        searching = true
        error = null
        scope.launch {
            try {
                val ssids = graph.nanoRouters.routers.value.map { it.ssid }.toSet()
                found = graph.platform.routerNetwork.scanWifi()
                    .filter { NanoLabels.isFactorySsid(it.ssid) || it.ssid in ssids }
                    .groupBy { it.ssid }.map { (_, same) -> same.maxBy { it.level } }
                    .sortedByDescending { it.level }
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                searching = false
            }
        }
    }
    val ask = rememberWifiScanPermission { granted ->
        if (granted) {
            search()
        } else {
            error = tr(
                "Without the permission \"Nearby devices\" (before Android 13: location) the phone cannot search for Wi-Fi networks.",
                "Ohne die Berechtigung „Geräte in der Nähe“ (vor Android 13: Standort) kann das Handy nicht nach WLANs suchen.",
            )
        }
    }
    LaunchedEffect(Unit) { ask() }

    AlertDialog(
        onDismissRequest = { if (!searching) onDismiss() },
        title = { Text(tr("Search for nano routers", "Nano-Router suchen")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    tr(
                        "From the factory the TL-WR802N has an open Wi-Fi \"TP-Link_XXXX\". Tap one to add it.",
                        "Ab Werk hat der TL-WR802N ein offenes WLAN „TP-Link_XXXX“. Tippe eins an, um ihn hinzuzufügen.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (searching) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Searching…", "Suche…"))
                    }
                }
                found?.let { list ->
                    if (list.isEmpty() && !searching) {
                        Text(
                            tr(
                                "No TP-Link_XXXX network found. Is the router powered and close by? Android allows only a few searches per minute.",
                                "Kein TP-Link_XXXX-WLAN gefunden. Hat der Router Strom und ist in der Nähe? Android erlaubt nur wenige Suchen pro Minute.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    list.forEach { w ->
                        val mine = known.firstOrNull { it.ssid == w.ssid }
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !searching) {
                                if (mine != null) {
                                    onPicked(mine)
                                    return@clickable
                                }
                                val router = NanoRouter(
                                    mac = NanoLabels.macFromWifi(w.bssid, w.ssid),
                                    ssid = w.ssid,
                                    wifiKey = null,
                                    scannedAt = nowIso(),
                                )
                                scope.launch {
                                    try {
                                        graph.nanoRouters.put(router)
                                        onPicked(router)
                                    } catch (e: Exception) {
                                        error = e.message
                                    }
                                }
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Wifi, contentDescription = null)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(w.ssid, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    listOfNotNull(
                                        "${w.level} dBm",
                                        if (w.open) tr("open", "offen") else tr("password protected", "mit Passwort"),
                                        mine?.let { tr("on this phone", "auf diesem Handy") },
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (w.open || mine != null) MaterialTheme.colorScheme.onSurfaceVariant else StatusColors.warn,
                                )
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !searching, onClick = { ask() }) { Text(tr("Search again", "Erneut suchen")) }
        },
        dismissButton = { TextButton(enabled = !searching, onClick = onDismiss) { Text(tr("Close", "Schließen")) } },
    )
}

/** A nano router in the list. */
@Composable
fun NanoRouterCard(router: NanoRouter, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Wifi, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${router.model} · ${router.mac}", style = MaterialTheme.typography.titleMedium)
                Text(tr("Wi-Fi ${router.ssid}", "WLAN ${router.ssid}"), style = MaterialTheme.typography.bodySmall)
                val checked = router.checkedAt?.take(16)?.replace('T', ' ')
                Text(
                    when {
                        checked == null -> tr("not checked yet", "noch nicht geprüft")
                        router.webUrl != null -> tr("reached $checked", "erreicht $checked")
                        else -> tr("Wi-Fi ok, no web interface ($checked)", "WLAN ok, keine Weboberfläche ($checked)")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        checked == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        router.webUrl != null -> StatusColors.ok
                        else -> StatusColors.warn
                    },
                )
            }
        }
    }
}

/** A nano router: its label data, a check of Wi-Fi and web interface, removing it from the phone. */
@Composable
fun NanoRouterDialog(router: NanoRouter, onDismiss: () -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var showKey by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        title = { Text("${router.model} · ${router.ssid}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("MAC address", "MAC-Adresse") + ": ${router.mac}", style = MaterialTheme.typography.bodyMedium)
                Text(tr("Wi-Fi", "WLAN") + ": ${router.ssid}", style = MaterialTheme.typography.bodyMedium)
                if (router.wifiKey == null) {
                    Text(tr("Wi-Fi password: none (open)", "WLAN-Passwort: keins (offen)"), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("Wi-Fi password", "WLAN-Passwort") + ": " + if (showKey) router.wifiKey else "••••••••",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                    }
                }
                Text(
                    tr("Admin password", "Admin-Passwort") + ": " +
                        if (router.adminPassword == null) tr("factory (${NanoRouter.FACTORY_ADMIN_PASSWORD})", "ab Werk (${NanoRouter.FACTORY_ADMIN_PASSWORD})")
                        else tr("own", "eigenes"),
                    style = MaterialTheme.typography.bodyMedium,
                )
                router.webUrl?.let { Text(tr("Web interface", "Weboberfläche") + ": $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    tr(
                        "Check: the phone joins the router's Wi-Fi and looks for its web interface. " +
                            "Setting the Wi-Fi name and key follows in a later version.",
                        "Prüfen: Das Handy verbindet sich mit dem WLAN des Routers und sucht seine " +
                            "Weboberfläche. WLAN-Name und Schlüssel setzen folgt in einer späteren Version.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (checking) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Connecting to ${router.ssid}…", "Verbinde mit ${router.ssid}…"))
                    }
                }
                message?.let { (text, ok) ->
                    Text(text, color = if (ok) StatusColors.ok else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (confirmRemove) {
                    Text(
                        tr(
                            "Remove from this phone? The label can be scanned again at any time.",
                            "Vom Handy entfernen? Das Etikett lässt sich jederzeit wieder scannen.",
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !checking, onClick = {
                checking = true
                message = null
                scope.launch {
                    message = try {
                        val result = graph.nanoCheck.check(router)
                        when {
                            result.webUrl == null -> tr(
                                "Joined the Wi-Fi, but the web interface did not answer (192.168.0.1 / 192.168.0.254).",
                                "Mit dem WLAN verbunden, aber die Weboberfläche hat nicht geantwortet (192.168.0.1 / 192.168.0.254).",
                            ) to false
                            result.looksLikeTpLink -> tr(
                                "Reached: TP-Link web interface at ${result.webUrl}.",
                                "Erreicht: TP-Link-Weboberfläche unter ${result.webUrl}.",
                            ) to true
                            else -> tr(
                                "Something answered at ${result.webUrl}, but it does not look like a TP-Link.",
                                "Unter ${result.webUrl} hat etwas geantwortet, sieht aber nicht nach TP-Link aus.",
                            ) to false
                        }
                    } catch (e: Exception) {
                        (e.message ?: e.toString()) to false
                    } finally {
                        checking = false
                    }
                }
            }) { Text(tr("Check", "Prüfen")) }
        },
        dismissButton = {
            Row {
                if (confirmRemove) {
                    TextButton(onClick = {
                        scope.launch { graph.nanoRouters.delete(router.mac) }
                        onDismiss()
                    }) { Text(tr("Remove", "Entfernen"), color = MaterialTheme.colorScheme.error) }
                } else {
                    TextButton(enabled = !checking, onClick = { confirmRemove = true }) { Text(tr("Remove", "Entfernen")) }
                }
                TextButton(enabled = !checking, onClick = onDismiss) { Text(tr("Close", "Schließen")) }
            }
        },
    )
}

/** The text of the router list's intro, the nano routers included. */
internal fun routerIntro(): String = tr(
    "Teltonika RUT241, RUT986 and RUT901: scan the code on the device label; the phone joins the router's Wi-Fi " +
        "and logs in with the stored password, or with the factory password for a new router. " +
        "TP-Link TL-WR802N nano router: search for its Wi-Fi TP-Link_XXXX, or scan the MAC barcode of its label.",
    "Teltonika RUT241, RUT986 und RUT901: Scanne den Code auf dem Geräteetikett; das Handy verbindet sich mit dem " +
        "WLAN des Routers und meldet sich mit dem gespeicherten Passwort an, bei einem neuen Router mit dem Werkspasswort. " +
        "TP-Link-Nano-Router TL-WR802N: nach seinem WLAN TP-Link_XXXX suchen oder den MAC-Strichcode seines Etiketts scannen.",
)
