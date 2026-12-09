package com.progeo.toolbox.photos

import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.BackendException
import com.progeo.core.auth.BackendNotFoundException
import com.progeo.core.auth.BackendUnreachableException
import com.progeo.core.auth.NotLoggedInException
import com.progeo.toolbox.platform.nowIso
import com.progeo.toolbox.platform.nowMillis
import com.progeo.toolbox.router.RouterBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

data class PhotoSyncState(val running: Boolean = false, val lastError: String? = null, val lastSuccess: Long? = null)

/**
 * Sends the photos waiting on the phone to `POST v1/flasher/photos/` (backend repo:
 * docs/specs/lua_flasher.md). The phone's id makes a repeated upload harmless.
 */
class PhotoSync(private val store: PhotoStore, private val backend: BackendClient) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PhotoSyncState())
    val state: StateFlow<PhotoSyncState> = _state.asStateFlow()

    /**
     * Sends every waiting photo, oldest first. A photo the server refuses stays in the queue and
     * the others still go; without a connection or login it stops. Returns true when none waits.
     */
    suspend fun flush(): Boolean = mutex.withLock {
        _state.value = _state.value.copy(running = true)
        var error: String? = null
        try {
            for (photo in store.pending.sortedBy { it.takenAt }) {
                val bytes = store.imageBytes(photo.id) ?: continue
                try {
                    val answer = backend.post("${RouterBackend.BASE}photos/", body = body(photo, bytes))
                    // Only a clear "stored" counts: anything else (a proxy, an old server) keeps it queued.
                    if ((answer as? JsonObject)?.get("stored")?.jsonPrimitive?.booleanOrNull != true) {
                        throw BackendException("The server did not confirm the photo.", answer.toString())
                    }
                    store.markUploaded(photo.id, nowIso())
                } catch (e: BackendUnreachableException) {
                    throw e
                } catch (e: NotLoggedInException) {
                    throw e
                } catch (e: BackendNotFoundException) {
                    throw e // the server has no photo endpoint (module off, older version)
                } catch (e: BackendException) {
                    error = e.userMessage
                }
            }
        } catch (e: BackendException) {
            error = e.userMessage
        } finally {
            _state.value = PhotoSyncState(lastError = error, lastSuccess = if (error == null) nowMillis() else _state.value.lastSuccess)
        }
        store.pending.isEmpty()
    }

    companion object {
        fun body(photo: Photo, jpeg: ByteArray): JsonObject = buildJsonObject {
            put("id", photo.id)
            photo.serial?.let { put("serial", it) }
            photo.profileId?.let { put("profile_id", it) }
            photo.deviceHash?.let { put("device_hash", it) }
            photo.profileName?.let { put("profile_name", it) }
            put("caption", photo.caption)
            put("taken_at", photo.takenAt)
            put("file_name", "${photo.id}.jpg")
            put("content_type", "image/jpeg")
            put("content_base64", Base64.Default.encode(jpeg))
        }
    }
}
