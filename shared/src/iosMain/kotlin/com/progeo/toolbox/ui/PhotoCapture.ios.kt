package com.progeo.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import com.progeo.toolbox.photos.CapturedPhoto
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import com.progeo.toolbox.platform.toByteArray
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.darwin.NSObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Keeps the picker's delegate alive while it is shown (UIKit holds it weakly). */
private class CameraDelegate(private val done: (UIImage?) -> Unit) :
    NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {

    override fun imagePickerController(picker: UIImagePickerController, didFinishPickingMediaWithInfo: Map<Any?, *>) {
        val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
        picker.dismissViewControllerAnimated(true, completion = null)
        done(image)
    }

    override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
        picker.dismissViewControllerAnimated(true, completion = null)
        done(null)
    }
}

@Composable
actual fun rememberPhotoCapture(onResult: (PhotoResult) -> Unit): () -> Unit {
    val callback by rememberUpdatedState(onResult)
    val scope = rememberCoroutineScope()
    val holder = remember { arrayOfNulls<CameraDelegate>(1) }
    return open@{
        val camera = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
        if (!UIImagePickerController.isSourceTypeAvailable(camera)) {
            callback(PhotoResult.Failed(IllegalStateException("no camera")))
            return@open
        }
        val status = AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)
        if (status == AVAuthorizationStatusDenied || status == AVAuthorizationStatusRestricted) {
            callback(PhotoResult.Denied)
            return@open
        }
        val picker = UIImagePickerController()
        picker.sourceType = camera
        val delegate = CameraDelegate { image ->
            holder[0] = null
            if (image == null) {
                callback(PhotoResult.Cancelled)
            } else {
                scope.launch {
                    val result = try {
                        PhotoResult.Taken(withContext(Dispatchers.Default) { process(image) })
                    } catch (e: Exception) {
                        PhotoResult.Failed(e)
                    }
                    callback(result)
                }
            }
        }
        holder[0] = delegate
        picker.delegate = delegate
        topViewController()?.presentViewController(picker, animated = true, completion = null)
            ?: callback(PhotoResult.Failed(IllegalStateException("no window")))
    }
}

/** Upright (drawing applies the orientation), scaled, re-encoded: no EXIF data left. */
private fun process(image: UIImage): CapturedPhoto {
    val photo = image.scaledTo(PHOTO_MAX_SIDE)
    val thumb = photo.scaledTo(PHOTO_THUMB_SIDE)
    val jpeg = UIImageJPEGRepresentation(photo, 0.85)?.toByteArray() ?: error("JPEG encoding failed")
    val small = UIImageJPEGRepresentation(thumb, 0.75)?.toByteArray() ?: error("JPEG encoding failed")
    val (w, h) = photo.pixelSize()
    return CapturedPhoto(jpeg = jpeg, thumbnail = small, width = w, height = h)
}

@OptIn(ExperimentalForeignApi::class)
private fun UIImage.pixelSize(): Pair<Int, Int> =
    size.useContents { (width * scale).toInt() to (height * scale).toInt() }

@OptIn(ExperimentalForeignApi::class)
private fun UIImage.scaledTo(maxSide: Int): UIImage {
    val (w, h) = size.useContents { width * scale to height * scale }
    val factor = min(1.0, maxSide / max(w, h))
    val tw = floor(w * factor)
    val th = floor(h * factor)
    val format = UIGraphicsImageRendererFormat.defaultFormat()
    format.scale = 1.0
    format.opaque = true
    val renderer = UIGraphicsImageRenderer(size = CGSizeMake(tw, th), format = format)
    return renderer.imageWithActions { drawInRect(CGRectMake(0.0, 0.0, tw, th)) }
}

actual fun ImageBitmap.toJpeg(quality: Int): ByteArray =
    Image.makeFromBitmap(asSkiaBitmap()).encodeToData(EncodedImageFormat.JPEG, quality)?.bytes
        ?: error("JPEG encoding failed")
