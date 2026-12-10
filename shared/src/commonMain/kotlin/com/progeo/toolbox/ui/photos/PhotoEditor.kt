package com.progeo.toolbox.ui.photos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.progeo.lang.tr
import com.progeo.toolbox.photos.CapturedPhoto
import com.progeo.toolbox.ui.PHOTO_THUMB_SIDE
import com.progeo.toolbox.ui.toJpeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A freehand line drawn on a photo. [points] are relative to the image (0..1 across, 0..1 down),
 * [width] relative to the image's width: the line lands on the stored photo exactly where it was drawn.
 */
class Marking(val color: Color, val width: Float, val points: SnapshotStateList<Offset> = mutableStateListOf())

/** The colors to draw with: red first (the usual "look here"), then for dark and light backgrounds. */
private val COLORS = listOf(Color(0xFFE53935), Color(0xFFFFD600), Color(0xFF00E5FF), Color.White, Color.Black)

/** Line widths, relative to the image width: thin and bold. */
private val WIDTHS = listOf(0.006f, 0.014f)

private fun Marking.path(width: Float, height: Float): Path = Path().apply {
    val first = points.firstOrNull() ?: return@apply
    moveTo(first.x * width, first.y * height)
    // A tap is a dot: a line of length zero with round ends.
    if (points.size == 1) lineTo(first.x * width, first.y * height)
    for (p in points.drop(1)) lineTo(p.x * width, p.y * height)
}

/** [source] with the [markings] burned in, at the source's size. */
fun burnIn(source: ImageBitmap, markings: List<Marking>): ImageBitmap {
    val out = ImageBitmap(source.width, source.height)
    val canvas = Canvas(out)
    canvas.drawImage(source, Offset.Zero, Paint())
    val w = source.width.toFloat()
    val h = source.height.toFloat()
    for (m in markings) {
        val paint = Paint().apply {
            color = m.color
            style = PaintingStyle.Stroke
            strokeWidth = m.width * w
            strokeCap = StrokeCap.Round
            strokeJoin = StrokeJoin.Round
            isAntiAlias = true
        }
        canvas.drawPath(m.path(w, h), paint)
    }
    return out
}

/** [source] scaled down so its longer side is at most [maxSide]. */
fun scaledDown(source: ImageBitmap, maxSide: Int): ImageBitmap {
    val factor = minOf(1f, maxSide.toFloat() / max(source.width, source.height))
    if (factor >= 1f) return source
    val size = IntSize((source.width * factor).roundToInt().coerceAtLeast(1), (source.height * factor).roundToInt().coerceAtLeast(1))
    val out = ImageBitmap(size.width, size.height)
    Canvas(out).drawImageRect(
        source,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(source.width, source.height),
        dstOffset = IntOffset.Zero,
        dstSize = size,
        paint = Paint().apply { filterQuality = FilterQuality.High },
    )
    return out
}

/**
 * The photo with the markings in it, as JPEG plus preview; unchanged without markings. [decoded]
 * is this photo's [jpeg] as already decoded for the editor: decoding it again would hold a second
 * full-size bitmap (about 12 MB) while saving.
 */
fun CapturedPhoto.marked(markings: List<Marking>, decoded: ImageBitmap): CapturedPhoto {
    if (markings.isEmpty()) return this
    val image = burnIn(decoded, markings)
    return CapturedPhoto(
        jpeg = image.toJpeg(88),
        thumbnail = scaledDown(image, PHOTO_THUMB_SIDE).toJpeg(75),
        width = image.width,
        height = image.height,
    )
}

/**
 * After the camera: draw on the photo with a finger to point at things, add an optional caption,
 * then save (the markings become part of the photo) or discard it.
 */
@Composable
fun PhotoEditor(captured: CapturedPhoto, onDiscard: () -> Unit, onSave: (CapturedPhoto, caption: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val image = remember(captured) { runCatching { captured.jpeg.decodeToImageBitmap() }.getOrNull() }
    val markings = remember(captured) { mutableStateListOf<Marking>() }
    var color by remember { mutableStateOf(COLORS.first()) }
    var width by remember { mutableStateOf(WIDTHS.first()) }
    var caption by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }

    fun save() {
        val decoded = image ?: return // the save button is only enabled with the image shown
        saving = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) { captured.marked(markings.toList(), decoded) }
                onSave(result, caption.trim())
            } catch (e: Exception) {
                error = tr("The markings could not be saved", "Die Markierungen konnten nicht gespeichert werden") + ": ${e.message}"
                saving = false
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) confirmDiscard = true },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { confirmDiscard = true }, enabled = !saving) {
                        Icon(Icons.Default.Close, contentDescription = tr("Discard", "Verwerfen"))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(tr("New photo", "Neues Foto"), style = MaterialTheme.typography.titleMedium)
                        Text(
                            tr("Draw with a finger to mark areas.", "Mit dem Finger zeichnen, um Bereiche zu markieren."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = ::save, enabled = !saving && image != null, modifier = Modifier.padding(end = 8.dp)) {
                        if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Text(tr("Save and send", "Speichern und senden"))
                    }
                }

                BoxWithConstraints(
                    Modifier.weight(1f).fillMaxWidth().background(Color.Black),
                    contentAlignment = Alignment.Center,
                ) {
                    if (image == null) {
                        Text(tr("The photo cannot be shown.", "Das Foto kann nicht angezeigt werden."), color = Color.White)
                    } else {
                        // The largest box with the photo's aspect ratio: touches map 1:1 onto the image.
                        val ratio = image.width.toFloat() / image.height
                        val fitWidth = minOf(maxWidth, maxHeight * ratio)
                        val fitHeight = fitWidth / ratio
                        Box(Modifier.size(fitWidth, fitHeight)) {
                            Image(image, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                            DrawingLayer(markings, color, width, enabled = !saving)
                        }
                    }
                }

                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        COLORS.forEach { c -> ColorDot(c, selected = c == color) { color = c } }
                        Spacer(Modifier.width(4.dp))
                        WIDTHS.forEach { w -> WidthChoice(w, selected = w == width, color = color) { width = w } }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { markings.removeLastOrNull() }, enabled = markings.isNotEmpty() && !saving) {
                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = tr("Undo", "Rückgängig"))
                        }
                        IconButton(onClick = { markings.clear() }, enabled = markings.isNotEmpty() && !saving) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = tr("Remove all markings", "Alle Markierungen entfernen"))
                        }
                    }
                    OutlinedTextField(
                        value = caption,
                        onValueChange = { caption = it.take(500) },
                        label = { Text(tr("Comment (optional)", "Kommentar (optional)")) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        maxLines = 3,
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(tr("Discard the photo?", "Foto verwerfen?")) },
            text = { Text(tr("The photo and its markings are not saved.", "Das Foto und seine Markierungen werden nicht gespeichert.")) },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; onDiscard() }) { Text(tr("Discard", "Verwerfen")) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(tr("Keep", "Behalten")) } },
        )
    }
}

/** Shows the markings and adds one per finger stroke. */
@Composable
private fun DrawingLayer(markings: SnapshotStateList<Marking>, color: Color, width: Float, enabled: Boolean) {
    var current by remember { mutableStateOf<Marking?>(null) }
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(color, width, enabled) {
                if (!enabled) return@pointerInput
                fun relative(p: Offset) = Offset(
                    (p.x / size.width).coerceIn(0f, 1f),
                    (p.y / size.height).coerceIn(0f, 1f),
                )
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val marking = Marking(color, width).also { it.points += relative(down.position) }
                    current = marking
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        marking.points += relative(change.position)
                        change.consume()
                    }
                    markings += marking
                    current = null
                }
            },
    ) {
        for (m in markings + listOfNotNull(current)) {
            drawPath(
                m.path(size.width, size.height),
                color = m.color,
                style = Stroke(width = m.width * size.width, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
private fun ColorDot(color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(32.dp)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
            .padding(4.dp)
            .background(color, CircleShape)
            .clickable(onClick = onClick),
    )
}

@Composable
private fun WidthChoice(width: Float, selected: Boolean, color: Color, onClick: () -> Unit) {
    val dot = (width * 1200).dp.coerceIn(4.dp, 18.dp)
    Box(
        Modifier
            .size(36.dp)
            .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(dot).background(color, CircleShape))
    }
}
