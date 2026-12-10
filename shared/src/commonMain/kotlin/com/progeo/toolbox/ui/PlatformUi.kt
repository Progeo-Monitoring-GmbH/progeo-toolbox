package com.progeo.toolbox.ui

import androidx.compose.runtime.Composable

// What the screens need from the platform's UI: share sheet, documents, screen lock, toast, sound.

/** Shares a text file (log, boot log) through the system share sheet. */
@Composable
expect fun rememberShareText(): (fileName: String, text: String) -> Unit

/** Keeps the screen on while [on] (a sleeping phone may suspend USB or Wi-Fi). */
@Composable
expect fun KeepScreenOn(on: Boolean)

/** A document the user picked; read it with [readBytes]. */
interface PickedDocument {
    val name: String?

    /** The content; [DocumentTooLargeException] if it has more than [limit] bytes. */
    suspend fun readBytes(limit: Long = Long.MAX_VALUE): ByteArray
}

class DocumentTooLargeException : Exception("document too large")

/**
 * The system's document picker for [mimeTypes]; [onPicked] gets the chosen documents (empty if
 * cancelled). Call the returned function to open it.
 */
@Composable
expect fun rememberDocumentPicker(
    mimeTypes: List<String>,
    multiple: Boolean,
    onPicked: (List<PickedDocument>) -> Unit,
): () -> Unit

sealed interface SaveResult {
    data object Saved : SaveResult
    data object Cancelled : SaveResult
    data class Failed(val error: Throwable) : SaveResult
}

/**
 * Lets the user save a document (Android: "create document", iOS: export to Files). The returned
 * function takes the suggested name and the content; [onResult] says what happened. Android reads
 * the file back and fails if it differs.
 */
@Composable
expect fun rememberDocumentSaver(
    mimeType: String,
    onResult: (SaveResult) -> Unit,
): (suggestedName: String, content: ByteArray) -> Unit

/** Whether the screen is only being recreated (Android: rotation); then a job must not end. */
@Composable
expect fun rememberConfigurationChange(): () -> Boolean

/** A short message that does not need a place on the screen (Android: toast). */
@Composable
expect fun rememberToast(): (String) -> Unit

/** Short beeps for the antenna mode. */
interface Beeper {
    fun beep(durationMs: Int)
    fun release()
}

expect fun createBeeper(): Beeper

/** What the camera gave back. */
sealed interface PhotoResult {
    data class Taken(val photo: com.progeo.toolbox.photos.CapturedPhoto) : PhotoResult
    data object Cancelled : PhotoResult

    /** The camera permission was refused (Android: for good, only the settings can help). */
    data object Denied : PhotoResult
    data class Failed(val error: Throwable) : PhotoResult
}

/** Longest side of a stored photo, in pixels: enough to read a label, small enough for mobile data. */
const val PHOTO_MAX_SIDE = 2048

/** Longest side of the preview kept next to it. */
const val PHOTO_THUMB_SIDE = 320

/**
 * The system camera for one photo (Android: camera app, iOS: UIImagePickerController). The
 * result is upright, at most [PHOTO_MAX_SIDE] pixels and without EXIF data (no location). Call
 * the returned function to open the camera; it asks for the permission first if needed.
 */
@Composable
expect fun rememberPhotoCapture(onResult: (PhotoResult) -> Unit): () -> Unit

/** The image as JPEG ([quality] 0..100), for photos with markings drawn on them. */
expect fun androidx.compose.ui.graphics.ImageBitmap.toJpeg(quality: Int): ByteArray

/**
 * Asks for what a Wi-Fi search needs (Android: precise location), then
 * calls [onResult] with whether it may search. iOS: always false (no app may scan).
 */
@Composable
expect fun rememberWifiScanPermission(onResult: (Boolean) -> Unit): () -> Unit

/**
 * A web page in the app (a router's web interface). The back key goes back in the page's history.
 * Changing [reload] reloads the page. Android: debuggable from Chrome (chrome://inspect) in
 * debug builds.
 */
@Composable
expect fun RouterWebView(url: String, reload: Int, modifier: androidx.compose.ui.Modifier)
