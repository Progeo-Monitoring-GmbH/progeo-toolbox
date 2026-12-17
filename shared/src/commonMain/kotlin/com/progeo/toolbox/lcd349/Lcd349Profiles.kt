package com.progeo.toolbox.lcd349

import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.BackendException
import com.progeo.core.auth.BackendResponse
import com.progeo.lang.tr
import com.progeo.toolbox.core.lcd349.Lcd349Config
import com.progeo.toolbox.data.StoreGuard
import com.progeo.toolbox.platform.isFile
import com.progeo.toolbox.platform.nowMillis
import com.progeo.toolbox.platform.randomUuid
import com.progeo.toolbox.platform.readText
import com.progeo.toolbox.platform.writeAtomically
import com.progeo.toolbox.router.RouterBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okio.FileSystem
import okio.Path

/** The settings of an Rx tester (ESP32-S3-Touch-LCD-3.49) as a profile of the backend (kind `lcd349`). */
@Serializable
data class Lcd349Profile(
    /** The UUID the app gives it; the server's key too. */
    val id: String,
    val name: String,
    val config: Lcd349Config,
    /** Version on the server; 0: not saved there yet. */
    val version: Int = 0,
    val updatedAt: String? = null,
    val updatedBy: String? = null,
    /** Changed on the phone and not yet on the server. */
    val unsent: Boolean = false,
)

data class Lcd349SyncState(
    val running: Boolean = false,
    /** When the server list was loaded last (ms). */
    val lastSuccess: Long? = null,
    val error: String? = null,
    /** The server refused a save: someone changed the profile in the meantime. */
    val conflict: Lcd349Conflict? = null,
)

/** A save the server refused (409): its current copy, null if it was deleted there. */
data class Lcd349Conflict(val id: String, val server: Lcd349Profile?, val serverVersion: Int)

/**
 * The tester profiles: the server is where they live (`v1/flasher/profiles/`, docs/specs/lua_flasher.md
 * section 4 of the backend), the phone keeps an encrypted copy for sites without network.
 *
 * - Saving stores on the phone first (marked unsent) and then sends it with the version it is based on;
 *   offline it is sent with the next sync. A 409 (changed on the server meanwhile) leaves the phone's copy
 *   alone and shows both; the user takes the server's copy or overwrites it.
 * - Loading takes the server's list: a profile the phone has unsent changes for is kept, every other one
 *   follows the server (also when it is gone there).
 */
class Lcd349Profiles(
    private val fs: FileSystem,
    private val file: Path,
    /** Android Keystore / iOS keychain (SecretCipher): the configs hold the token and Wi-Fi passwords. */
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String,
    private val backend: BackendClient,
) {
    @Serializable
    private data class StoredFile(val format: Int = 1, val profiles: String)

    private val mutex = Mutex()
    private val syncMutex = Mutex()
    private val guard = StoreGuard(fs, file)
    private val _profiles = MutableStateFlow<List<Lcd349Profile>>(emptyList())
    val profiles: StateFlow<List<Lcd349Profile>> = _profiles.asStateFlow()
    private val _sync = MutableStateFlow(Lcd349SyncState())
    val sync: StateFlow<Lcd349SyncState> = _sync.asStateFlow()

    /** Why the file could not be read; while set, nothing is saved (see [StoreGuard]). */
    val loadError: StateFlow<String?> = guard.error

    fun get(id: String?): Lcd349Profile? = _profiles.value.firstOrNull { it.id == id }

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    private fun loadLocked() {
        try {
            _profiles.value = if (fs.isFile(file)) {
                val stored = json.decodeFromString<StoredFile>(fs.readText(file))
                json.decodeFromString<List<Lcd349Profile>>(decrypt(stored.profiles)).sorted()
            } else {
                emptyList()
            }
            guard.loadedOk()
        } catch (e: Exception) {
            guard.loadFailed(e)
        }
    }

    private suspend fun write(change: (List<Lcd349Profile>) -> List<Lcd349Profile>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            guard.checkWritable(::loadLocked)
            val updated = change(_profiles.value).sorted()
            val plain = json.encodeToString(updated)
            fs.writeAtomically(file, json.encodeToString(StoredFile(profiles = encrypt(plain))).encodeToByteArray())
            _profiles.value = updated
        }
    }

    private fun List<Lcd349Profile>.sorted() = sortedBy { it.name.lowercase() }

    // ------------------------------------------------------------------ changes on the phone

    /** Stores a new ([id] null) or changed profile on the phone and sends it. Returns the profile. */
    suspend fun save(id: String?, name: String, config: Lcd349Config): Lcd349Profile {
        val old = id?.let(::get)
        val profile = (old ?: Lcd349Profile(randomUuid(), name, config)).copy(name = name, config = config, unsent = true)
        write { list -> list.filter { it.id != profile.id } + profile }
        push(profile.id)
        return get(profile.id) ?: profile
    }

    /** Removes the profile on the server (if it is there) and on the phone. */
    suspend fun delete(id: String): Result<Unit> = syncMutex.withLock {
        val profile = get(id) ?: return Result.success(Unit)
        if (profile.version > 0) {
            val failure = call { backend.request("DELETE", path(id)) }.fold(
                onSuccess = { r -> if (r.isSuccessful || r.code == 404) null else BackendException(reason(r)) },
                onFailure = { it },
            )
            if (failure != null) {
                _sync.update { it.copy(error = failure.userText()) }
                return Result.failure(failure)
            }
        }
        write { list -> list.filter { it.id != id } }
        _sync.update { it.copy(error = null, conflict = it.conflict?.takeIf { c -> c.id != id }) }
        Result.success(Unit)
    }

    /** After a conflict: the server's copy replaces the phone's (or the profile goes, if deleted there). */
    suspend fun takeServerCopy(id: String) {
        val conflict = _sync.value.conflict?.takeIf { it.id == id } ?: return
        val server = conflict.server
        write { list -> list.filter { it.id != id } + listOfNotNull(server) }
        _sync.update { it.copy(conflict = null) }
    }

    /** After a conflict: the phone's copy is sent again, based on the server's current version. */
    suspend fun overwriteServer(id: String) {
        val conflict = _sync.value.conflict?.takeIf { it.id == id } ?: return
        write { list -> list.map { if (it.id == id) it.copy(version = conflict.serverVersion, unsent = true) else it } }
        _sync.update { it.copy(conflict = null) }
        push(id)
    }

    // ------------------------------------------------------------------ server

    /** Sends the unsent profiles, then loads the server's list. Offline or logged out: the error says so. */
    suspend fun refresh(): Result<Unit> = syncMutex.withLock {
        _sync.update { it.copy(running = true) }
        try {
            for (p in _profiles.value.filter { it.unsent }) pushLocked(p.id)
            val answer = call { backend.get(PATH) }.getOrElse { e ->
                _sync.update { it.copy(error = e.userText()) }
                return Result.failure(e)
            }
            val remote = parseList(answer as? JsonObject)
            write { local -> merge(local, remote) }
            _sync.update { it.copy(lastSuccess = nowMillis(), error = it.error.takeIf { _ -> _profiles.value.any { p -> p.unsent } }) }
            Result.success(Unit)
        } finally {
            _sync.update { it.copy(running = false) }
        }
    }

    /** Sends one profile with the version it is based on. Failure stays in [sync]. */
    suspend fun push(id: String) = syncMutex.withLock { pushLocked(id) }

    private suspend fun pushLocked(id: String) {
        val profile = get(id)?.takeIf { it.unsent } ?: return
        val body = buildJsonObject {
            put("kind", KIND)
            put("name", profile.name)
            put("config", profile.config.toJson())
            put("config_py", JsonNull)
            put("board_read_at", JsonNull)
            put("base_version", profile.version)
        }
        val r = call { backend.request("PUT", path(id), body = body) }.getOrElse { e ->
            _sync.update { it.copy(error = tr("Not on the server yet", "Noch nicht auf dem Server") + ": " + e.userText()) }
            return
        }
        when {
            r.isSuccessful -> {
                val saved = (r.json as? JsonObject)?.let(::parseProfile) ?: return
                write { list ->
                    list.map {
                        when {
                            it.id != id -> it
                            // Edited again while this was on its way: that edit is still unsent.
                            it.name != profile.name || it.config != profile.config -> it.copy(version = saved.version)
                            else -> saved
                        }
                    }
                }
                _sync.update { it.copy(error = null) }
            }
            r.code == 409 -> {
                val current = (r.json as? JsonObject)?.get("current") as? JsonObject
                val conflict = Lcd349Conflict(
                    id = id,
                    server = current?.let(::parseProfile),
                    serverVersion = (current?.get("version") as? JsonPrimitive)?.intOrNull ?: profile.version,
                )
                _sync.update { it.copy(conflict = conflict, error = null) }
            }
            else -> _sync.update { it.copy(error = tr("Not saved on the server", "Nicht auf dem Server gespeichert") + ": " + reason(r)) }
        }
    }

    private suspend fun <T> call(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: BackendException) {
        Result.failure(e)
    }

    private fun Throwable.userText(): String = (this as? BackendException)?.userMessage ?: message ?: toString()

    private fun reason(r: BackendResponse): String {
        val o = r.json as? JsonObject
        (o?.get("reason") as? JsonPrimitive)?.contentOrNull?.let { return it }
        (o?.get("missing_permissions") as? JsonArray)?.let {
            return tr("Missing permission: ", "Fehlendes Recht: ") + it.joinToString { p -> (p as? JsonPrimitive)?.content.orEmpty() }
        }
        return tr("Server error (HTTP ${r.code}).", "Serverfehler (HTTP ${r.code}).")
    }

    companion object {
        const val KIND = "lcd349"
        const val PATH = "${RouterBackend.BASE}profiles/"
        private fun path(id: String) = "$PATH$id/"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** The tester profiles of a `GET profiles/` answer; other kinds, deleted stubs and broken entries are skipped. */
        fun parseList(answer: JsonObject?): List<Lcd349Profile> =
            ((answer?.get("profiles") as? JsonArray) ?: emptyList()).mapNotNull { (it as? JsonObject)?.let(::parseProfile) }

        /** A server profile of kind `lcd349`, or null. */
        fun parseProfile(o: JsonObject): Lcd349Profile? {
            fun str(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
            if (str("kind") != KIND || (o["deleted"] as? JsonPrimitive)?.booleanOrNull == true) return null
            val config = (o["config"] as? JsonObject)?.let { runCatching { Lcd349Config.fromJson(it) }.getOrNull() } ?: return null
            return Lcd349Profile(
                id = str("id") ?: return null,
                name = str("name") ?: return null,
                config = config,
                version = (o["version"] as? JsonPrimitive)?.intOrNull ?: return null,
                updatedAt = str("updated_at"),
                updatedBy = str("updated_by"),
            )
        }

        /**
         * The phone's list after loading [remote]: unsent changes stay; everything else follows the server,
         * so a profile that was on the server and is no longer in its list goes.
         */
        fun merge(local: List<Lcd349Profile>, remote: List<Lcd349Profile>): List<Lcd349Profile> {
            val kept = local.filter { it.unsent }
            val keptIds = kept.map { it.id }.toSet()
            return kept + remote.filter { it.id !in keptIds }
        }
    }
}
