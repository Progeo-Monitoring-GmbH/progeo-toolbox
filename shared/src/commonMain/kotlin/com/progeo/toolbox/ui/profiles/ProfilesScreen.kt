package com.progeo.toolbox.ui.profiles

import com.progeo.toolbox.platform.localDateTime
import com.progeo.toolbox.LocalAppGraph
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.progeo.lang.tr
import com.progeo.lang.trCount
import com.progeo.toolbox.core.config.LuaJson
import com.progeo.core.ui.MessageCard
import com.progeo.core.ui.theme.StatusColors
import com.progeo.toolbox.data.AssignedRef
import com.progeo.toolbox.data.AssignedSyncState
import com.progeo.toolbox.data.Profile
import com.progeo.toolbox.data.StoreUnreadableException
import com.progeo.toolbox.m5.M5Source
import com.progeo.toolbox.ui.SwipeToDelete
import com.progeo.toolbox.router.RouterWifi
import com.progeo.toolbox.ui.routers.RouterPickerDialog
import com.progeo.toolbox.ui.routers.rememberWifiLinker
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * The profiles on the phone. A profile is created in one of two ways: from a config QR code
 * ([onScan]: the editor opens with the scanner) or read from a board over USB ([onRead]).
 */
@Composable
fun ProfilesScreen(
    onEdit: (String) -> Unit,
    onScan: () -> Unit,
    onRead: () -> Unit,
    onFlash: (String) -> Unit,
    onOpenM5: (String) -> Unit,
    onReadM5: () -> Unit,
    onLcd349: () -> Unit,
) {
        val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val profiles by graph.profiles.profiles.collectAsState()
    val m5Profiles by graph.m5Profiles.profiles.collectAsState()
    var confirmDelete by remember { mutableStateOf<Profile?>(null) }
    val loadError by graph.profiles.loadError.collectAsState()
    val m5LoadError by graph.m5Profiles.loadError.collectAsState()
    var deleteError by remember { mutableStateOf<String?>(null) }
    val routers by graph.routerStore.routers.collectAsState()
    val routerWifis = remember(routers) { RouterWifi.of(routers) }
    var linkProfile by remember { mutableStateOf<Profile?>(null) }
    val link = rememberWifiLinker()
    val assignedState by graph.assigned.state.collectAsState()
    val divergent = remember(profiles) { graph.profiles.divergentIds(profiles) }
    val m5Divergent = remember(m5Profiles) { graph.m5Profiles.divergentIds(m5Profiles) }

    // Opening the list checks for configurations assigned on the server (quietly when offline).
    LaunchedEffect(Unit) { graph.assigned.check() }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text(tr("Profiles", "Profile"), style = MaterialTheme.typography.headlineMedium) }
            listOfNotNull(loadError, m5LoadError, deleteError).forEach { item { MessageCard(it) } }
            item {
                Text(
                    tr(
                        "A profile is a complete device_config.lua, named after its device hash. Scan it from a config QR code " +
                            "or read it from a controller over USB; then every value can be edited. The QR code of an M5Stack " +
                            "(config.py) is recognised and listed under M5Stack. Profiles are encrypted on the phone.",
                        "Ein Profil ist eine vollständige device_config.lua, benannt nach dem Device-Hash. Scanne es von einem " +
                            "Konfigurations-QR-Code oder lies es per USB von einem Controller; danach ist jeder Wert bearbeitbar. Der " +
                            "QR-Code eines M5Stack (config.py) wird erkannt und unter M5Stack geführt. Profile sind auf dem Handy verschlüsselt.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onScan, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Scan QR code", "QR-Code scannen"))
                    }
                    Button(onClick = onRead, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Usb, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Read from controller", "Vom Controller lesen"))
                    }
                }
            }
            item {
                AssignedStatus(assignedState, divergent.size + m5Divergent.size) { scope.launch { graph.assigned.check() } }
            }
            item {
                Row {
                    TextButton(onClick = onReadM5) {
                        Icon(Icons.Default.Usb, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Read from M5Stack", "Vom M5Stack lesen"))
                    }
                    TextButton(onClick = onLcd349) {
                        Icon(Icons.Default.Speed, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(tr("Rx tester (LCD 3.49)", "Rx-Prüfgerät (LCD 3.49)"))
                    }
                }
            }
            if (m5Profiles.isNotEmpty()) {
                item { Text("M5Stack", style = MaterialTheme.typography.titleMedium) }
                items(m5Profiles, key = { "m5-" + it.id }) { p ->
                    Card(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onOpenM5(p.id) },
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                listOfNotNull(
                                    p.config.projectId?.let { tr("project $it", "Projekt $it") },
                                    p.config.model,
                                    if (p.config.rs485Enabled) "RS485" else null,
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                when (p.source) {
                                    M5Source.QR -> tr("config QR code", "Konfigurations-QR-Code")
                                    M5Source.DEVICE -> tr("read from M5", "vom M5 gelesen")
                                    M5Source.SERVER -> tr("loaded from the server", "vom Server geladen")
                                } + " · ${p.savedAt.take(16).replace('T', ' ')}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            AssignedLabels(p.assigned, divergent = p.id in m5Divergent)
                        }
                    }
                }
                item { Text(tr("Controllers (LUA)", "Controller (LUA)"), style = MaterialTheme.typography.titleMedium) }
            }
            if (profiles.isEmpty()) item { Text(tr("No profiles yet. Scan a config QR code or read one from a controller.", "Noch keine Profile. Scanne einen Konfigurations-QR-Code oder lies eines von einem Controller.")) }
            if (profiles.isNotEmpty()) item { Text(tr("Swipe a profile sideways to delete it.", "Zum Löschen ein Profil zur Seite wischen."), style = MaterialTheme.typography.bodySmall) }
            items(profiles, key = { it.id }) { p ->
                SwipeToDelete(onDelete = { confirmDelete = p }) {
                Card(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onEdit(p.id) },
                ) {
                    val router = routerWifis.firstOrNull { it.usedBy(p.config) }
                    fun value(path: String) = (LuaJson.get(p.config, path) as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                    val ssid = value("wifi.ssid")
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleMedium)
                            val summary = listOfNotNull(
                                value("device.project_id")?.let { tr("project $it", "Projekt $it") },
                                value("device.model"),
                            ).joinToString(" · ")
                            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodySmall)
                            Text(
                                when {
                                    ssid == null -> tr("no Wi-Fi set", "kein WLAN gesetzt")
                                    router != null -> tr("Wi-Fi $ssid · router ${router.label}", "WLAN $ssid · Router ${router.label}")
                                    else -> tr("Wi-Fi $ssid", "WLAN $ssid")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (router != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            p.boardReadAt?.let {
                                Text(
                                    tr("read from board", "vom Board gelesen") + " · ${it.take(16).replace('T', ' ')}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            AssignedLabels(p.assigned, divergent = p.id in divergent)
                        }
                        IconButton(onClick = { linkProfile = p }) {
                            // Green: the profile's Wi-Fi is one of the routers on the phone. Gray: no Wi-Fi set.
                            Icon(
                                Icons.Default.Router,
                                contentDescription = when {
                                    router != null -> tr("Wi-Fi from router ${router.label}", "WLAN von Router ${router.label}")
                                    ssid == null -> tr("No Wi-Fi set: take it from a router", "Kein WLAN gesetzt: von einem Router übernehmen")
                                    else -> tr("Wi-Fi from a router", "WLAN von einem Router")
                                },
                                tint = when {
                                    router != null -> StatusColors.ok
                                    ssid == null -> MaterialTheme.colorScheme.outline
                                    else -> LocalContentColor.current
                                },
                            )
                        }
                        IconButton(onClick = { onFlash(p.id) }) { Icon(Icons.Default.FlashOn, contentDescription = tr("Flash", "Flashen")) }
                        IconButton(onClick = { confirmDelete = p }) { Icon(Icons.Default.Delete, contentDescription = tr("Delete", "Löschen")) }
                    }
                }
                }
            }
        }
    }

    linkProfile?.let { p ->
        RouterPickerDialog(
            routers = routerWifis,
            currentSsid = (LuaJson.get(p.config, "wifi.ssid") as? JsonPrimitive)?.content,
            onDismiss = { linkProfile = null },
            onPick = { wifi -> link(p.id, wifi) },
        )
    }

    confirmDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(tr("Delete ${p.name}?", "${p.name} löschen?")) },
            text = {
                Text(
                    tr(
                        "The profile is removed from this phone. Boards already flashed with it keep their config.",
                        "Das Profil wird von diesem Handy entfernt. Bereits damit geflashte Boards behalten ihre Konfiguration.",
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        deleteError = try {
                            graph.profiles.delete(p.id)
                            null
                        } catch (e: StoreUnreadableException) {
                            e.message
                        }
                    }
                    confirmDelete = null
                }) { Text(tr("Delete", "Löschen")) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(tr("Cancel", "Abbrechen")) } },
        )
    }
}

/**
 * What the last check of the assignments found (staff assign profiles and routers on the server),
 * with a button to check again.
 */
@Composable
private fun AssignedStatus(state: AssignedSyncState, divergent: Int, onCheck: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val checked = state.lastSuccess?.let {
                localDateTime(it).let { t -> "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}" }
            }
            Text(
                when {
                    state.running -> tr("Checking the configurations assigned to you…", "Die dir zugewiesenen Konfigurationen werden geprüft…")
                    checked == null -> tr(
                        "Configurations assigned to you are loaded when you are logged in and online.",
                        "Dir zugewiesene Konfigurationen werden geladen, sobald du angemeldet und online bist.",
                    )
                    else -> tr("Assigned to you", "Dir zugewiesen") + ": " +
                        trCount(state.profiles, "profile", "profiles", "Profil", "Profile") + ", " +
                        trCount(state.routers, "router", "routers", "Router", "Router") + " · " +
                        tr("checked $checked", "geprüft $checked")
                },
                style = MaterialTheme.typography.bodySmall,
            )
            val c = state.changes
            if (!state.running && c.changed) {
                Text(
                    listOfNotNull(
                        tr("${c.added} new", "${c.added} neu").takeIf { c.added > 0 },
                        tr("${c.updated} updated", "${c.updated} aktualisiert").takeIf { c.updated > 0 },
                        tr("${c.removed} no longer assigned", "${c.removed} nicht mehr zugewiesen").takeIf { c.removed > 0 },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (divergent > 0) {
                Text(
                    if (divergent == 1) {
                        tr(
                            "1 assigned profile differs from a profile of the same name on this phone – yours was kept.",
                            "1 zugewiesenes Profil weicht von einem gleichnamigen Profil auf diesem Handy ab – deines bleibt erhalten.",
                        )
                    } else {
                        tr(
                            "$divergent assigned profiles differ from profiles of the same name on this phone – yours were kept.",
                            "$divergent zugewiesene Profile weichen von gleichnamigen Profilen auf diesem Handy ab – deine bleiben erhalten.",
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = StatusColors.warn,
                )
            }
            state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        IconButton(onClick = onCheck, enabled = !state.running) {
            Icon(Icons.Default.Sync, contentDescription = tr("Check assigned configurations", "Zugewiesene Konfigurationen prüfen"))
        }
    }
}

/** A server copy: "assigned" with its version - and "divergent" when the phone has another profile of that name. */
@Composable
private fun AssignedLabels(assigned: AssignedRef?, divergent: Boolean) {
    assigned ?: return
    Text(
        tr("assigned on the server", "auf dem Server zugewiesen") + " · v${assigned.version}" +
            (assigned.updatedBy?.let { " · $it" } ?: ""),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
    )
    if (divergent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = StatusColors.warn)
            Spacer(Modifier.width(4.dp))
            Text(
                tr("Divergent: differs from your profile of the same name", "Abweichend: unterscheidet sich von deinem gleichnamigen Profil"),
                style = MaterialTheme.typography.labelMedium,
                color = StatusColors.warn,
            )
        }
    }
}
