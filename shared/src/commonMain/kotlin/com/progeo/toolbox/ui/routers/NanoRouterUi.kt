package com.progeo.toolbox.ui.routers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.progeo.toolbox.router.nano.NANO_WEB_URL
import com.progeo.toolbox.router.nano.NanoRouterSession
import com.progeo.toolbox.ui.RouterWebView
import com.progeo.toolbox.ui.rememberWifiScanPermission
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/**
 * A nano router from its label: the "MAC Address" barcode identifies it ([first] is what the
 * router scan found). The "Wireless Password/PIN" barcode is the Wi-Fi password, if the Wi-Fi
 * has one (some come open). Saves the router on the phone and hands it to [onSaved].
 */
@Composable
fun NanoLabelDialog(first: NanoLabels.Part, onDismiss: () -> Unit, onSaved: (NanoRouter) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    var mac by remember { mutableStateOf((first as? NanoLabels.Part.Mac)?.mac.orEmpty()) }
    var key by remember { mutableStateOf((first as? NanoLabels.Part.Pin)?.pin.orEmpty()) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showKey by remember { mutableStateOf(false) }
    val normalized = RouterLabels.normalizeMac(mac)
    val canSave = normalized != null && (key.isEmpty() || NanoLabels.validKey(key))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("TP-Link nano router", "TP-Link Nano-Router")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr(
                        "The label has two barcodes: \"MAC Address\" identifies the router, \"Wireless Password/PIN\" " +
                            "is the Wi-Fi password if its Wi-Fi has one.",
                        "Das Etikett hat zwei Strichcodes: „MAC Address“ kennzeichnet den Router, „Wireless Password/PIN“ " +
                            "ist das WLAN-Passwort, falls sein WLAN eins hat.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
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
                    label = { Text(tr("Wi-Fi password", "WLAN-Passwort")) },
                    supportingText = {
                        Text(tr("8 digits at \"Wireless Password/PIN\"; empty: open Wi-Fi", "8 Ziffern bei „Wireless Password/PIN“; leer: offenes WLAN"))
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
                    Text(tr("Scan a barcode", "Strichcode scannen"))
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
            hint = if (normalized == null) tr("The barcode under \"MAC Address\".", "Der Strichcode bei „MAC Address“.")
            else tr("The barcode under \"Wireless Password/PIN\".", "Der Strichcode bei „Wireless Password/PIN“."),
            formats = setOf(CodeFormat.CODE_128),
            onCode = { text ->
                scanning = false
                when (val part = NanoLabels.part(text)) {
                    is NanoLabels.Part.Mac -> { mac = part.mac; error = null }
                    is NanoLabels.Part.Pin -> { key = part.pin; error = null }
                    null -> error = tr("This barcode is neither MAC nor password.", "Dieser Strichcode ist weder MAC noch Passwort.")
                }
            },
        )
    }
}

/**
 * Searches the Wi-Fi networks nearby for nano routers: `TP-Link_XXXX` networks (factory state)
 * and the networks of routers already on the phone. Picking one saves it (the Wi-Fi's BSSID as
 * its MAC; a protected Wi-Fi asks for its password first) and hands it to [onPicked].
 */
@Composable
fun NanoSearchDialog(onDismiss: () -> Unit, onPicked: (NanoRouter) -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val known by graph.nanoRouters.routers.collectAsState()
    var searching by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<ScannedWifi>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var askKey by remember { mutableStateOf<ScannedWifi?>(null) }

    fun save(w: ScannedWifi, key: String?) {
        val router = NanoRouter(mac = NanoLabels.macFromWifi(w.bssid, w.ssid), ssid = w.ssid, wifiKey = key, scannedAt = nowIso())
        scope.launch {
            try {
                graph.nanoRouters.put(router)
                onPicked(router)
            } catch (e: Exception) {
                error = e.message
            }
        }
    }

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
                "Without the permission \"precise location\" Android does not let the app search for Wi-Fi networks.",
                "Ohne die Berechtigung „genauer Standort“ lässt Android die App nicht nach WLANs suchen.",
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
                        "From the factory the TL-WR802N has the Wi-Fi \"TP-Link_XXXX\". Tap one to add it.",
                        "Ab Werk hat der TL-WR802N das WLAN „TP-Link_XXXX“. Tippe eins an, um ihn hinzuzufügen.",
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
                                when {
                                    mine != null -> onPicked(mine)
                                    w.open -> save(w, null)
                                    else -> askKey = w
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

    askKey?.let { w ->
        WifiKeyDialog(w.ssid, onDismiss = { askKey = null }, onKey = { key -> askKey = null; save(w, key) })
    }
}

/** The password of a nano router's protected Wi-Fi: typed, or the label's "Wireless Password/PIN" barcode. */
@Composable
private fun WifiKeyDialog(ssid: String, onDismiss: () -> Unit, onKey: (String) -> Unit) {
    var key by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(true) }
    var scanning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Password for $ssid", "Passwort für $ssid")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    tr(
                        "This Wi-Fi has a password. From the factory it is the 8 digits at \"Wireless Password/PIN\" on the label.",
                        "Dieses WLAN hat ein Passwort. Ab Werk sind es die 8 Ziffern bei „Wireless Password/PIN“ auf dem Etikett.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.trim().take(63) },
                    label = { Text(tr("Wi-Fi password", "WLAN-Passwort")) },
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
                    Text(tr("Scan the password barcode", "Passwort-Strichcode scannen"))
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = NanoLabels.validKey(key), onClick = { onKey(key) }) { Text(tr("Save", "Speichern")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel", "Abbrechen")) } },
    )
    if (scanning) {
        CodeScanDialog(
            onDismiss = { scanning = false },
            title = tr("Scan barcode", "Strichcode scannen"),
            hint = tr("The barcode under \"Wireless Password/PIN\".", "Der Strichcode bei „Wireless Password/PIN“."),
            formats = setOf(CodeFormat.CODE_128),
            onCode = { text ->
                scanning = false
                when (val part = NanoLabels.part(text)) {
                    is NanoLabels.Part.Pin -> { key = part.pin; error = null }
                    else -> error = tr("That is not the password barcode.", "Das ist nicht der Passwort-Strichcode.")
                }
            },
        )
    }
}

/** A nano router in the list; [onWeb] opens its web interface. */
@Composable
fun NanoRouterCard(router: NanoRouter, connected: Boolean, onClick: () -> Unit, onWeb: () -> Unit) {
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
                        connected -> tr("connected", "verbunden")
                        checked == null -> tr("not checked yet", "noch nicht geprüft")
                        router.webUrl != null -> tr("reached $checked", "erreicht $checked")
                        else -> tr("Wi-Fi ok, no web interface ($checked)", "WLAN ok, keine Weboberfläche ($checked)")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        connected -> StatusColors.ok
                        checked == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        router.webUrl != null -> StatusColors.ok
                        else -> StatusColors.warn
                    },
                )
            }
            IconButton(onClick = onWeb) {
                Icon(Icons.Default.Language, contentDescription = tr("Web interface", "Weboberfläche"))
            }
        }
    }
}

/** A nano router: its label data, a check of Wi-Fi and web interface, removing it from the phone. */
@Composable
fun NanoRouterDialog(router: NanoRouter, onDismiss: () -> Unit, onWeb: () -> Unit, onSetup: () -> Unit) {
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
                Button(enabled = !checking, onClick = onSetup, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Settings, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Set up (Wi-Fi, mode)", "Einrichten (WLAN, Modus)"))
                }
                OutlinedButton(enabled = !checking, onClick = onWeb, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Language, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Open web interface", "Weboberfläche öffnen"))
                }
                Text(
                    tr(
                        "Check: the phone joins the router's Wi-Fi and looks for its web interface.",
                        "Prüfen: Das Handy verbindet sich mit dem WLAN des Routers und sucht seine Weboberfläche.",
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

/**
 * A nano router's web interface ($NANO_WEB_URL) over its Wi-Fi, which the phone keeps although
 * it has no internet. Closing keeps the connection (the list shows it); "Disconnect" ends it.
 */
@Composable
fun NanoWebDialog(router: NanoRouter, onDismiss: () -> Unit) {
    val graph = LocalAppGraph.current
    val session = graph.nanoSession
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    var reload by remember { mutableStateOf(0) }
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(router.mac) { session.connect(router) }
    val mine = state?.takeIf { it.router.mac == router.mac }
    val connected = mine?.phase == NanoRouterSession.Phase.CONNECTED
    if (connected) {
        // The web view uses the app's network: route the app through the router while it shows.
        DisposableEffect(Unit) {
            session.bindApp(true)
            onDispose { session.bindApp(false) }
        }
        LaunchedEffect(Unit) {
            while (true) {
                lost = session.lost
                delay(2_000)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = tr("Close", "Schließen"))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(router.ssid, style = MaterialTheme.typography.titleMedium)
                        Text(
                            when {
                                lost -> tr("Wi-Fi lost", "WLAN verloren")
                                connected -> tr("tplinkwifi.net · connected, kept without internet", "tplinkwifi.net · verbunden, wird ohne Internet gehalten")
                                mine?.phase == NanoRouterSession.Phase.FAILED -> tr("not connected", "nicht verbunden")
                                else -> tr("connecting…", "verbinde…")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (connected && !lost) StatusColors.ok else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (connected) {
                        IconButton(onClick = { reload++ }) {
                            Icon(Icons.Default.Refresh, contentDescription = tr("Reload", "Neu laden"))
                        }
                    }
                    TextButton(onClick = {
                        session.close()
                        onDismiss()
                    }) { Text(tr("Disconnect", "Trennen")) }
                }
                when {
                    connected && !lost -> RouterWebView(NANO_WEB_URL, reload, Modifier.fillMaxSize())
                    mine?.phase == NanoRouterSession.Phase.FAILED || lost -> Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            mine?.error.takeIf { !lost } ?: tr("The router's Wi-Fi went away.", "Das WLAN des Routers ist weg."),
                            color = MaterialTheme.colorScheme.error,
                        )
                        Button(onClick = {
                            lost = false
                            scope.launch {
                                if (session.lost) session.close()
                                session.connect(router)
                            }
                        }) { Text(tr("Try again", "Erneut versuchen")) }
                    }
                    else -> Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            tr(
                                "Connecting to ${router.ssid}, then checking tplinkwifi.net…",
                                "Verbinde mit ${router.ssid}, dann prüfe ich tplinkwifi.net…",
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Sets a nano router up over its Wi-Fi: admin password (created on a new router), Wi-Fi name and
 * WPA2 key, optionally access point mode. Joins the router's Wi-Fi first if needed.
 */
@Composable
fun NanoSetupDialog(router: NanoRouter, onDismiss: () -> Unit) {
    val graph = LocalAppGraph.current
    val session = graph.nanoSession
    val scope = rememberCoroutineScope()
    var ssid by remember { mutableStateOf(router.ssid) }
    var key by remember { mutableStateOf(router.wifiKey.orEmpty()) }
    var showKey by remember { mutableStateOf(false) }
    var accessPoint by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val busy = step != null
    val valid = NanoLabels.validSsid(ssid) && NanoLabels.validKey(key)

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr("Set up ${router.ssid}", "${router.ssid} einrichten")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it.take(32) },
                    label = { Text(tr("Wi-Fi name", "WLAN-Name")) },
                    isError = ssid.isNotEmpty() && !NanoLabels.validSsid(ssid),
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.take(63) },
                    label = { Text(tr("Wi-Fi key (WPA2, 8-63 characters)", "WLAN-Schlüssel (WPA2, 8-63 Zeichen)")) },
                    isError = key.isNotEmpty() && !NanoLabels.validKey(key),
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = accessPoint, onCheckedChange = { accessPoint = it }, enabled = !busy)
                    Column {
                        Text(tr("Access point mode", "Access-Point-Modus"))
                        Text(
                            tr(
                                "The router restarts and then takes its addresses from the network on its cable.",
                                "Der Router startet neu und bezieht seine Adressen danach aus dem Netz an seinem Kabel.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    tr("Admin password", "Admin-Passwort") + ": " +
                        if (router.adminPassword == null) {
                            tr(
                                "${NanoRouter.FACTORY_ADMIN_PASSWORD} (created on a new router)",
                                "${NanoRouter.FACTORY_ADMIN_PASSWORD} (wird bei einem neuen Router angelegt)",
                            )
                        } else {
                            tr("own", "eigenes")
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
                step?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                result?.let { (text, ok) ->
                    Text(text, color = if (ok) StatusColors.ok else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid && !busy, onClick = {
                result = null
                step = tr("Connecting to ${router.ssid}…", "Verbinde mit ${router.ssid}…")
                scope.launch {
                    try {
                        session.connect(router)
                        val st = session.state.value
                        if (st?.phase != NanoRouterSession.Phase.CONNECTED) {
                            result = (st?.error ?: tr("Not connected.", "Nicht verbunden.")) to false
                            return@launch
                        }
                        val r = session.configure(ssid, key, accessPoint) { step = it }
                        result = buildList {
                            if (r.passwordCreated) add(tr("Admin password created.", "Admin-Passwort angelegt."))
                            if (r.wifiChanged) {
                                add(
                                    if (r.unconfirmed) {
                                        tr(
                                            "Wi-Fi sent; the router restarted its Wi-Fi before confirming.",
                                            "WLAN gesendet; der Router hat sein WLAN neu gestartet, bevor er bestätigt hat.",
                                        )
                                    } else {
                                        tr("Wi-Fi \"$ssid\" set.", "WLAN „$ssid“ gesetzt.")
                                    },
                                )
                            }
                            if (r.modeChanged) add(tr("Access point mode set, the router restarts (about 1 minute).", "Access-Point-Modus gesetzt, der Router startet neu (etwa 1 Minute)."))
                            if (!r.wifiChanged && !r.modeChanged) add(tr("Nothing to change.", "Nichts zu ändern."))
                        }.joinToString(" ") to true
                    } catch (e: Exception) {
                        result = (e.message ?: e.toString()) to false
                    } finally {
                        step = null
                    }
                }
            }) { Text(tr("Set up", "Einrichten")) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(tr("Close", "Schließen")) } },
    )
}

/** The held nano router connection, if any: where to get back to it, or end it. */
@Composable
fun NanoSessionCard(onWeb: (NanoRouter) -> Unit) {
    val session = LocalAppGraph.current.nanoSession
    val state by session.state.collectAsState()
    val s = state?.takeIf { it.phase == NanoRouterSession.Phase.CONNECTED } ?: return
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Wifi, contentDescription = null, tint = StatusColors.ok)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("Connected: ${s.router.ssid}", "Verbunden: ${s.router.ssid}"), style = MaterialTheme.typography.titleSmall)
                Text(
                    tr("The phone stays on this Wi-Fi, even without internet.", "Das Handy bleibt in diesem WLAN, auch ohne Internet."),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            TextButton(onClick = { onWeb(s.router) }) { Text(tr("Web", "Web")) }
            TextButton(onClick = { session.close() }) { Text(tr("Disconnect", "Trennen")) }
        }
    }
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
