package com.progeo.toolbox.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.progeo.core.permission.hasPermission
import com.progeo.toolbox.photos.CapturedPhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Where the camera app writes the photo (cache/photos/, shared through the FileProvider). */
private fun captureFile(context: Context): File = File(File(context.cacheDir, "photos").apply { mkdirs() }, "capture.jpg")

@Composable
actual fun rememberPhotoCapture(onResult: (PhotoResult) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onResult)

    val take = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val file = captureFile(context)
        if (!saved || !file.isFile || file.length() == 0L) {
            file.delete()
            callback(PhotoResult.Cancelled)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = try {
                PhotoResult.Taken(withContext(Dispatchers.Default) { processPhoto(file) })
            } catch (e: Exception) {
                PhotoResult.Failed(e)
            } finally {
                file.delete()
            }
            callback(result)
        }
    }

    fun open() {
        val file = captureFile(context).apply { delete() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        try {
            take.launch(uri)
        } catch (e: ActivityNotFoundException) {
            callback(PhotoResult.Failed(e))
        }
    }

    // The app declares CAMERA (QR scanner), so the camera app may only be started with it granted.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) open() else callback(PhotoResult.Denied)
    }

    return {
        if (context.hasPermission(Manifest.permission.CAMERA)) open() else permission.launch(Manifest.permission.CAMERA)
    }
}

/**
 * The camera's file as an upright JPEG of at most [PHOTO_MAX_SIDE] pixels plus a preview.
 * Re-encoding drops the EXIF data (location, device).
 */
internal fun processPhoto(file: File): CapturedPhoto {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "not an image" }
    // Decode at a power of two at or above the target size, then scale exactly.
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_MAX_SIDE) sample *= 2
    val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: error("not an image")
    val rotation = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
    // Bitmap pixels live in native memory, which the GC frees only late: recycle each bitmap as soon
    // as it is done with. The full decode alone is up to about 48 MB (4000 × 3000 px).
    val photo = scaled(decoded, PHOTO_MAX_SIDE, rotation)
    if (photo !== decoded) decoded.recycle()
    try {
        val thumb = scaled(photo, PHOTO_THUMB_SIDE, 0f)
        try {
            return CapturedPhoto(jpeg = photo.jpeg(85), thumbnail = thumb.jpeg(75), width = photo.width, height = photo.height)
        } finally {
            if (thumb !== photo) thumb.recycle()
        }
    } finally {
        photo.recycle()
    }
}

private fun scaled(src: Bitmap, maxSide: Int, rotation: Float): Bitmap {
    val scale = min(1f, maxSide.toFloat() / max(src.width, src.height))
    if (scale == 1f && rotation == 0f) return src
    val matrix = Matrix().apply {
        postScale(scale, scale)
        postRotate(rotation)
    }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
}

private fun Bitmap.jpeg(quality: Int): ByteArray =
    ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

actual fun ImageBitmap.toJpeg(quality: Int): ByteArray = asAndroidBitmap().jpeg(quality)
