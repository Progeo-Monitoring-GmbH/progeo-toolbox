package com.progeo.toolbox.router

import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.BackendNotFoundException
import com.progeo.teltonika.api.str
import com.progeo.teltonika.config.RouterTemplate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

/**
 * The router endpoints of the ProGeo backend (backend repo: docs/lua_flasher.md, under
 * `v1/flasher/`):
 *
 * - `GET  v1/flasher/routers/<serial>/`              record, with `credentials` if the account may read them; 404 if unknown
 * - `POST v1/flasher/routers/<serial>/`              create/update the record (no secrets)
 * - `POST v1/flasher/routers/<serial>/credentials/`  store the secrets (versioned on the server)
 * - `POST v1/flasher/routers/<serial>/backups/`      `{created, file_name, content_base64}`
 * - `POST v1/flasher/routers/<serial>/reports/`      installation report
 * - `POST v1/flasher/photos/`                        photos of installations ([com.progeo.toolbox.photos.PhotoSync])
 * - `GET  api/routers/templates/?model=…`            `{"templates": [RouterTemplate, …]}` - parked, the backend has none
 *
 * Every write is audited by the server (user from the token).
 */
class RouterBackend(private val backend: BackendClient) {

    /** The record, or null when the backend does not know the router. */
    suspend fun get(serial: String): RouterRecord? = try {
        (backend.get("${BASE}routers/$serial/") as? JsonObject)?.let(::parseRecord)
    } catch (e: BackendNotFoundException) {
        null
    }

    suspend fun saveRecord(record: RouterRecord) {
        val public = record.copy(
            password = null, pendingPassword = null, factoryPassword = null, templateWifiKey = null,
            access = record.access?.copy(wifiKey = null),
            pendingAccess = record.pendingAccess?.copy(wifiKey = null),
            factoryAccess = record.factoryAccess?.copy(wifiKey = null),
        )
        backend.post("${BASE}routers/${record.serial}/", body = RouterStore.json.encodeToJsonElement(public) as JsonObject)
    }

    suspend fun saveCredentials(record: RouterRecord) {
        val body = buildJsonObject {
            put("username", record.username)
            put("password", record.password)
            put("pending_password", record.pendingPassword)
            put("factory_password", record.factoryPassword)
            put("template_wifi_key", record.templateWifiKey)
            put("wifi_key", record.access?.wifiKey)
            put("pending_wifi_key", record.pendingAccess?.wifiKey)
            put("factory_wifi_key", record.factoryAccess?.wifiKey)
        }
        backend.post("${BASE}routers/${record.serial}/credentials/", body = body)
    }

    suspend fun uploadBackup(serial: String, created: String, fileName: String, content: ByteArray) {
        backend.post(
            "${BASE}routers/$serial/backups/",
            body = buildJsonObject {
                put("created", created)
                put("file_name", fileName)
                put("content_base64", Base64.Default.encode(content))
            },
        )
    }

    suspend fun sendReport(serial: String, report: JsonObject) {
        backend.post("${BASE}routers/$serial/reports/", body = report)
    }

    companion object {
        /** The LUA Flasher module of the backend. */
        const val BASE = "v1/flasher/"

        /** A record as the backend answers it (GET routers/<serial>/, GET assigned/), credentials merged in. */
        fun parseRecord(json: JsonObject): RouterRecord {
            val record = RouterStore.json.decodeFromJsonElement<RouterRecord>(JsonObject(json - "credentials" - "assigned_at"))
            val c = json["credentials"] as? JsonObject ?: return record
            return record.copy(
                username = c.str("username") ?: record.username,
                password = c.str("password"),
                pendingPassword = c.str("pending_password"),
                factoryPassword = c.str("factory_password"),
                templateWifiKey = c.str("template_wifi_key"),
                access = record.access?.copy(wifiKey = c.str("wifi_key")),
                pendingAccess = record.pendingAccess?.copy(wifiKey = c.str("pending_wifi_key")),
                factoryAccess = record.factoryAccess?.copy(wifiKey = c.str("factory_wifi_key")),
            )
        }
    }

    suspend fun templates(model: String?): List<RouterTemplate> {
        val json: JsonElement = backend.get("api/routers/templates/", model?.let { mapOf("model" to it) } ?: emptyMap())
        val list = (json as? JsonObject)?.get("templates") as? JsonArray ?: json as? JsonArray ?: return emptyList()
        return list.mapNotNull { runCatching { RouterTemplate.json.decodeFromJsonElement<RouterTemplate>(it) }.getOrNull() }
    }
}
