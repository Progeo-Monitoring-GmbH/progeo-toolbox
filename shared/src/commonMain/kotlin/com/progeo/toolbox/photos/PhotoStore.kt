package com.progeo.toolbox.photos

import com.progeo.toolbox.data.StoreGuard
import com.progeo.toolbox.platform.deleteAll
import com.progeo.toolbox.platform.isFile
import com.progeo.toolbox.platform.readBytes
import com.progeo.toolbox.platform.readText
import com.progeo.toolbox.platform.writeAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import okio.FileSystem
import okio.Path

/**
 * A photo taken in the app, for a router ([serial]) and/or a device profile ([profileId]). The
 * [id] is made on the phone and is the photo's id on the server too: sending it twice stores it once.
 */
@Serializable
data class Photo(
    val id: String,
    val serial: String? = null,
    val profileId: String? = null,
    /** The profile's device hash when the photo was taken (the server knows devices by it). */
    val deviceHash: String? = null,
    val profileName: String? = null,
    val caption: String = "",
    /** ISO 8601 with the phone's offset. */
    val takenAt: String,
    val width: Int,
    val height: Int,
    val size: Long,
    /** When the server confirmed it; null while it waits in the queue. */
    val uploadedAt: String? = null,
) {
    val uploaded: Boolean get() = uploadedAt != null
}

/** What the camera gave: the photo as JPEG (EXIF removed, upright) and a small preview. */
class CapturedPhoto(val jpeg: ByteArray, val thumbnail: ByteArray, val width: Int, val height: Int)

/**
 * The photos on the phone: `<id>.jpg`, `<id>.thumb.jpg` and an index in [dir]. Photos stay on the
 * phone after the upload until the user removes them; the queue is every photo without [Photo.uploadedAt].
 */
class PhotoStore(private val fs: FileSystem, private val dir: Path) {

    @Serializable
    private data class Index(val format: Int = 1, val photos: List<Photo> = emptyList())

    private val file = dir / "photos.json"
    private val mutex = Mutex()
    private val guard = StoreGuard(fs, file)

    /** Why the index could not be read; while set, nothing is saved (see [StoreGuard]). */
    val loadError: StateFlow<String?> = guard.error
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())

    /** Newest first. */
    val photos: StateFlow<List<Photo>> = _photos.asStateFlow()

    val pending: List<Photo> get() = _photos.value.filter { !it.uploaded }

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    private fun loadLocked() {
        try {
            if (fs.isFile(file)) {
                val index = json.decodeFromString<Index>(fs.readText(file))
                // A photo whose file is gone (cleared storage) cannot be sent or shown.
                _photos.value = index.photos.filter { fs.isFile(image(it.id)) }.sortedByDescending { it.takenAt }
            }
            guard.loadedOk()
        } catch (e: Exception) {
            guard.loadFailed(e)
        }
    }

    fun image(id: String): Path = dir / "$id.jpg"

    fun thumbnail(id: String): Path = dir / "$id.thumb.jpg"

    suspend fun imageBytes(id: String): ByteArray? = withContext(Dispatchers.IO) {
        image(id).takeIf { fs.isFile(it) }?.let { fs.readBytes(it) }
    }

    suspend fun thumbnailBytes(id: String): ByteArray? = withContext(Dispatchers.IO) {
        (thumbnail(id).takeIf { fs.isFile(it) } ?: image(id).takeIf { fs.isFile(it) })?.let { fs.readBytes(it) }
    }

    /** Saves the files first, then the index: a photo in the index always has its file. */
    suspend fun add(photo: Photo, captured: CapturedPhoto): Photo = write { list ->
        fs.createDirectories(dir)
        fs.writeAtomically(image(photo.id), captured.jpeg, sync = true)
        fs.writeAtomically(thumbnail(photo.id), captured.thumbnail)
        val stored = photo.copy(size = captured.jpeg.size.toLong(), width = captured.width, height = captured.height)
        (list.filter { it.id != photo.id } + stored) to stored
    }

    suspend fun markUploaded(id: String, at: String) = write { list ->
        list.map { if (it.id == id) it.copy(uploadedAt = at) else it } to Unit
    }

    /** Removes the photo from the phone (a photo already on the server stays there). */
    suspend fun delete(id: String) = write { list ->
        fs.deleteAll(image(id))
        fs.deleteAll(thumbnail(id))
        list.filter { it.id != id } to Unit
    }

    private suspend fun <T> write(change: (List<Photo>) -> Pair<List<Photo>, T>): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            guard.checkWritable(::loadLocked)
            fs.createDirectories(dir)
            val (list, result) = change(_photos.value)
            val sorted = list.sortedByDescending { it.takenAt }
            fs.writeAtomically(file, json.encodeToString(Index.serializer(), Index(photos = sorted)).encodeToByteArray(), sync = true)
            _photos.value = sorted
            result
        }
    }

    companion object {
        @OptIn(ExperimentalSerializationApi::class)
        val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            namingStrategy = JsonNamingStrategy.SnakeCase
        }
    }
}
