package com.progeo.toolbox.ui.photos

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.progeo.core.ui.MessageCard
import com.progeo.core.ui.theme.StatusColors
import com.progeo.lang.tr
import com.progeo.lang.trCount
import com.progeo.toolbox.AppGraph
import com.progeo.toolbox.LocalAppGraph
import com.progeo.toolbox.photos.CapturedPhoto
import com.progeo.toolbox.photos.Photo
import com.progeo.toolbox.platform.nowIso
import com.progeo.toolbox.platform.randomUuid
import com.progeo.toolbox.ui.PhotoResult
import com.progeo.toolbox.ui.rememberPhotoCapture
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.decodeToImageBitmap

/** What the photos on a screen belong to: a router, a device profile, or nothing (all photos). */
data class PhotoSubject(val serial: String? = null, val profileId: String? = null) {
    val all: Boolean get() = serial == null && profileId == null

    fun matches(p: Photo): Boolean = all || (serial != null && p.serial == serial) || (profileId != null && p.profileId == profileId)
}

/**
 * Photos of a router or a device profile (or all photos on the phone): take one, give it a
 * caption, and it goes to the server - right away when online, otherwise later on its own.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotosScreen(subject: PhotoSubject, onBack: () -> Unit) {
    val graph = LocalAppGraph.current
    val scope = rememberCoroutineScope()
    val photos by graph.photoStore.photos.collectAsState()
    val sync by graph.photoSync.state.collectAsState()
    val loadError by graph.photoStore.loadError.collectAsState()
    val profiles by graph.profiles.profiles.collectAsState()
    val profile = subject.profileId?.let { id -> profiles.firstOrNull { it.id == id } }
    val shown = photos.filter(subject::matches)
    val waiting = shown.count { !it.uploaded }

    var captured by remember { mutableStateOf<CapturedPhoto?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<Photo?>(null) }

    val takePhoto = rememberPhotoCapture { result ->
        when (result) {
            is PhotoResult.Taken -> { captured = result.photo; message = null }
            PhotoResult.Cancelled -> Unit
            PhotoResult.Denied -> message = tr(
                "The app may not use the camera. Allow it in the system settings (app info → permissions).",
                "Die App darf die Kamera nicht nutzen. Erlaube es in den Systemeinstellungen (App-Info → Berechtigungen).",
            )
            is PhotoResult.Failed -> message = tr("The photo could not be taken", "Das Foto konnte nicht aufgenommen werden") +
                (result.error.message?.let { ": $it" } ?: ".")
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(tr("Photos", "Fotos"))
                    val sub = when {
                        subject.serial != null -> "Router ${subject.serial}"
                        profile != null -> tr("Profile", "Profil") + " ${profile.name}"
                        else -> tr("all photos on this phone", "alle Fotos auf diesem Handy")
                    }
                    Text(sub, style = MaterialTheme.typography.bodySmall)
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back", "Zurück")) }
            },
        )
        Box(Modifier.fillMaxSize()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                loadError?.let { item(span = { GridItemSpan(maxLineSpan) }) { MessageCard(it) } }
                message?.let { item(span = { GridItemSpan(maxLineSpan) }) { MessageCard(it) } }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    UploadStatus(waiting, sync.running, sync.lastError, onSend = { graph.uploadPhotos() })
                }
                if (shown.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            tr(
                                "No photos yet. Take photos of the installation (mounting place, labels, cabling) and mark what matters.",
                                "Noch keine Fotos. Fotografiere die Installation (Montageort, Etiketten, Verkabelung) und markiere das Wichtige.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(shown, key = { it.id }) { photo -> PhotoTile(graph, photo, onClick = { open = photo }) }
            }
            ExtendedFloatingActionButton(
                onClick = takePhoto,
                icon = { Icon(Icons.Default.PhotoCamera, contentDescription = null) },
                text = { Text(tr("Take photo", "Foto aufnehmen")) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }

    captured?.let { c ->
        PhotoEditor(
            captured = c,
            onDiscard = { captured = null },
            onSave = { photo, caption ->
                captured = null
                scope.launch {
                    try {
                        graph.photoStore.add(
                            Photo(
                                id = randomUuid(),
                                serial = subject.serial,
                                profileId = profile?.id,
                                deviceHash = profile?.deviceHash,
                                profileName = profile?.name,
                                caption = caption,
                                takenAt = nowIso(),
                                width = photo.width,
                                height = photo.height,
                                size = photo.jpeg.size.toLong(),
                            ),
                            photo,
                        )
                        graph.uploadPhotos()
                    } catch (e: Exception) {
                        message = tr("The photo could not be saved", "Das Foto konnte nicht gespeichert werden") + ": ${e.message}"
                    }
                }
            },
        )
    }

    open?.let { photo ->
        PhotoDialog(graph, photo, onDismiss = { open = null }, onDelete = {
            open = null
            scope.launch { graph.photoStore.delete(photo.id) }
        })
    }
}

@Composable
private fun UploadStatus(waiting: Int, running: Boolean, error: String?, onSend: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (running) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    if (waiting == 0) Icons.Default.CloudDone else Icons.Default.CloudUpload,
                    contentDescription = null,
                    tint = if (waiting == 0) StatusColors.ok else StatusColors.warn,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    running -> tr("Sending…", "Wird gesendet…")
                    waiting == 0 -> tr("All photos are on the server.", "Alle Fotos sind auf dem Server.")
                    else -> trCount(waiting, "photo waits", "photos wait", "Foto wartet", "Fotos warten") +
                        tr(" for the server.", " auf den Server.")
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (waiting > 0 && !running) TextButton(onClick = onSend) { Text(tr("Send now", "Jetzt senden")) }
        }
        if (waiting > 0 && error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** A photo file decoded for the screen; null while loading or if it cannot be read. */
@Composable
private fun rememberPhotoBitmap(graph: AppGraph, id: String, full: Boolean): ImageBitmap? {
    val bitmap by produceState<ImageBitmap?>(null, id, full) {
        val bytes = if (full) graph.photoStore.imageBytes(id) else graph.photoStore.thumbnailBytes(id)
        value = bytes?.let { runCatching { it.decodeToImageBitmap() }.getOrNull() }
    }
    return bitmap
}

@Composable
private fun PhotoTile(graph: AppGraph, photo: Photo, onClick: () -> Unit) {
    val bitmap = rememberPhotoBitmap(graph, photo.id, full = false)
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        bitmap?.let {
            Image(it, contentDescription = photo.caption.ifEmpty { null }, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Icon(
            if (photo.uploaded) Icons.Default.CloudDone else Icons.Default.CloudUpload,
            contentDescription = if (photo.uploaded) tr("on the server", "auf dem Server") else tr("waits for the server", "wartet auf den Server"),
            tint = if (photo.uploaded) StatusColors.ok else StatusColors.warn,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), RoundedCornerShape(50))
                .padding(3.dp)
                .size(16.dp),
        )
    }
}

@Composable
private fun PhotoDialog(graph: AppGraph, photo: Photo, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val bitmap = rememberPhotoBitmap(graph, photo.id, full = true)
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(photo.width.toFloat() / photo.height.coerceAtLeast(1)), contentAlignment = Alignment.Center) {
                    if (bitmap == null) CircularProgressIndicator() else Image(bitmap, contentDescription = photo.caption.ifEmpty { null }, modifier = Modifier.fillMaxSize())
                }
                if (photo.caption.isNotEmpty()) Text(photo.caption, style = MaterialTheme.typography.bodyLarge)
                val details = listOfNotNull(
                    photo.takenAt.take(16).replace('T', ' '),
                    photo.serial?.let { "Router $it" },
                    photo.profileName?.let { tr("profile $it", "Profil $it") },
                ).joinToString(" · ")
                Text(details, style = MaterialTheme.typography.bodySmall)
                Text(
                    if (photo.uploaded) tr("On the server.", "Auf dem Server.") else tr("Waits for the server.", "Wartet auf den Server."),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (photo.uploaded) StatusColors.ok else StatusColors.warn,
                )
                if (confirm) {
                    Text(
                        if (photo.uploaded) {
                            tr("Remove it from this phone? The server keeps its copy.", "Vom Handy entfernen? Der Server behält seine Kopie.")
                        } else {
                            tr(
                                "This photo has not reached the server yet. Removing it deletes it for good.",
                                "Dieses Foto hat den Server noch nicht erreicht. Entfernen löscht es endgültig.",
                            )
                        },
                        color = if (photo.uploaded) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Close", "Schließen")) } },
        dismissButton = {
            if (confirm) {
                OutlinedButton(onClick = onDelete) { Text(tr("Remove", "Entfernen")) }
            } else {
                TextButton(onClick = { confirm = true }) { Text(tr("Remove from phone", "Vom Handy entfernen")) }
            }
        },
    )
}
