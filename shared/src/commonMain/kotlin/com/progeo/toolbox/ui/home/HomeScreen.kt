package com.progeo.toolbox.ui.home

import com.progeo.toolbox.APP_NAME
import com.progeo.toolbox.platform.formatDateTime
import com.progeo.toolbox.LocalAppGraph
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.progeo.lang.tr
import com.progeo.lang.trCount
import com.progeo.toolbox.core.bundle.BundleFormat
import com.progeo.toolbox.data.AppSettings
import com.progeo.toolbox.flash.FlashState
import com.progeo.core.ui.MessageCard
import com.progeo.core.ui.theme.StatusColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onFlash: () -> Unit, onBundles: () -> Unit, onPhotos: () -> Unit, onDragino: () -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val sync by graph.sync.state.collectAsState()
    val bundles by graph.bundles.bundles.collectAsState()
    val profiles by graph.profiles.profiles.collectAsState()
    val settings by graph.settings.settings.collectAsState(AppSettings())
    val devices by graph.usb.devices.collectAsState()
    val flash by graph.flash.state.collectAsState()
    val photos by graph.photoStore.photos.collectAsState()
    val dragino by graph.dragino.state.collectAsState()

    val usable = bundles.filter { it.signed || settings.developerMode }
    val newest = usable.maxByOrNull { it.created ?: "" }
    val channelLatest = sync.channel?.latestBundle
    val missingLatest = channelLatest != null && bundles.none { it.id == channelLatest.id }

    PullToRefreshBox(
        isRefreshing = sync.running,
        onRefresh = { scope.launch { graph.sync.sync() } },
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(APP_NAME, style = MaterialTheme.typography.headlineMedium)

            if (sync.appTooOld) {
                MessageCard(
                    tr(
                        "Update the app: this release list needs a newer app version. Bundles already on the phone still work.",
                        "Aktualisiere die App: Diese Release-Liste braucht eine neuere App-Version. Bundles, die schon auf dem Handy sind, funktionieren weiter.",
                    ),
                )
            }

            // Readiness card (PLAN.md section 4, step 2)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (newest != null) {
                        StatusLine(
                            Icons.Default.CheckCircle,
                            tr("Ready offline", "Offline bereit") + ": ${newest.release} (fw ${newest.firmware}) · " +
                                trCount(profiles.size, "profile", "profiles", "Profil", "Profile"),
                            StatusColors.ok,
                        )
                        if (!newest.signed) Text(tr("unsigned developer bundle", "unsigniertes Entwickler-Bundle"), color = MaterialTheme.colorScheme.error)
                    } else {
                        StatusLine(
                            Icons.Default.CloudDownload,
                            tr(
                                "No firmware on the phone yet. Connect to the internet and pull to sync.",
                                "Noch keine Firmware auf dem Handy. Verbinde dich mit dem Internet und zieh nach unten zum Synchronisieren.",
                            ),
                            StatusColors.warn,
                        )
                    }
                    if (missingLatest && channelLatest != null) {
                        if (channelLatest.configSchema > BundleFormat.SUPPORTED_CONFIG_SCHEMA) {
                            StatusLine(
                                Icons.Default.CloudDownload,
                                tr(
                                    "Release ${channelLatest.release} needs a newer version of this app. Update the app.",
                                    "Release ${channelLatest.release} braucht eine neuere Version dieser App. Aktualisiere die App.",
                                ),
                                StatusColors.warn,
                            )
                        } else {
                            StatusLine(
                                Icons.Default.CloudDownload,
                                tr(
                                    "Newer release available (${channelLatest.release}) — download before going on site",
                                    "Neueres Release verfügbar (${channelLatest.release}) — vor dem Einsatz vor Ort herunterladen",
                                ),
                                StatusColors.warn,
                            )
                        }
                    }
                    if (sync.notPublished) {
                        Text(tr("Nothing is released in the ${sync.channelName} channel yet.", "Im Kanal ${sync.channelName} ist noch nichts veröffentlicht."), style = MaterialTheme.typography.bodySmall)
                    }
                    sync.downloading?.let {
                        Text(tr("Downloading $it", "Lade $it herunter"), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(progress = { sync.downloadProgress }, modifier = Modifier.fillMaxWidth())
                    }
                    val last = sync.lastSuccess?.let { formatDateTime(it) }
                    Text(
                        tr("Channel", "Kanal") + " ${sync.channelName.ifEmpty { settings.channel }}" +
                            (last?.let { " · " + tr("synced $it", "synchronisiert $it") } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { scope.launch { graph.sync.sync() } }, enabled = !sync.running) { Text(tr("Sync now", "Jetzt synchronisieren")) }
                        OutlinedButton(onClick = onBundles) { Text("Bundles") }
                    }
                }
            }

            sync.error?.let { MessageCard(it) }

            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Usb, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            devices.firstOrNull()?.label?.let { "Adapter: $it" } ?: tr("No USB adapter connected", "Kein USB-Adapter angeschlossen"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    val active = flash != FlashState.Idle
                    Button(onClick = onFlash, enabled = active || usable.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.FlashOn, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (active) tr("Continue the running flash", "Zum laufenden Flashvorgang") else tr("Flash a board", "Board flashen"))
                    }
                }
            }
            Card(Modifier.fillMaxWidth().clickable(onClick = onPhotos)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("Photos", "Fotos"), style = MaterialTheme.typography.titleSmall)
                        val waiting = photos.count { !it.uploaded }
                        Text(
                            when {
                                photos.isEmpty() -> tr(
                                    "Photos of installations, for the server. Also on each router and profile.",
                                    "Fotos von Installationen, für den Server. Auch bei jedem Router und Profil.",
                                )
                                waiting > 0 -> trCount(photos.size, "photo", "photos", "Foto", "Fotos") + " · " +
                                    tr("$waiting waiting for the server", "$waiting warten auf den Server")
                                else -> trCount(photos.size, "photo", "photos", "Foto", "Fotos") + " · " + tr("all on the server", "alle auf dem Server")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (waiting > 0) StatusColors.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Card(Modifier.fillMaxWidth().clickable(onClick = onDragino)) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Sensors, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("Dragino PS-NB sensors", "Dragino-PS-NB-Sensoren"), style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (dragino.cable != null) tr("Cable connected – continue the series", "Kabel verbunden – Serie fortsetzen")
                            else tr(
                                "Configure point sensors for 1NCE over the USB-TTL cable (AT commands), with a CSV protocol.",
                                "Punktsensoren über das USB-TTL-Kabel für 1NCE einstellen (AT-Befehle), mit CSV-Protokoll.",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun StatusLine(icon: ImageVector, text: String, tint: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
    }
}
