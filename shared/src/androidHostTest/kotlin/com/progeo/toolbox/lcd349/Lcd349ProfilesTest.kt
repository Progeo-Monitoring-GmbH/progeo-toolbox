package com.progeo.toolbox.lcd349

import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.InMemoryTokenStore
import com.progeo.core.auth.Tokens
import com.progeo.toolbox.core.lcd349.Lcd349Config
import com.progeo.toolbox.core.lcd349.Lcd349Mode
import com.progeo.toolbox.core.lcd349.Lcd349Wifi
import com.progeo.toolbox.okio
import com.progeo.toolbox.testFs
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The tester profiles against a fake of the backend's `v1/flasher/profiles/` (progeo/flasher/profiles.py). */
class Lcd349ProfilesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private var offline = false

    /** The server's profiles by id: the stored answer (without base_version). */
    private val stored = ConcurrentHashMap<String, JsonObject>()
    private val deleted = ConcurrentHashMap.newKeySet<String>()

    private val config = Lcd349Config(
        projectId = "7011",
        serverUrl = "https://example.invalid/dm/",
        serverToken = "geraete-token-abcdef",
        wifi = listOf(Lcd349Wifi("Buero", "WLAN-Passwort-7011")),
        mode = Lcd349Mode.WERK,
    )

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun serverProfile(id: String, name: String, config: JsonObject?, version: Int, kind: String = "lcd349", by: String = "j.mueller") =
        buildJsonObject {
            put("id", id)
            put("kind", kind)
            put("name", name)
            put("device_hash", null as String?)
            put("project_id", "7011")
            config?.let { put("config", it) }
            put("config_py", null as String?)
            put("board_read_at", null as String?)
            put("version", version)
            put("updated_at", "2026-12-17T12:00:00+01:00")
            put("updated_by", by)
        }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                if (path == "/v1/flasher/profiles/" && request.method == "GET") {
                    val list = stored.values.filter { it["id"]!!.jsonPrimitive.content !in deleted }
                    return json(200, """{"profiles":[${list.joinToString(",")}]}""")
                }
                val id = Regex("^/v1/flasher/profiles/([^/]+)/$").find(path)?.groupValues?.get(1) ?: return json(404, "{}")
                return when (request.method) {
                    "PUT" -> {
                        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                        val current = stored[id]
                        val version = current?.get("version")?.jsonPrimitive?.int ?: 0
                        val base = body["base_version"]!!.jsonPrimitive.int
                        if (current != null && base != version) {
                            json(409, """{"reason":"Das Profil wurde inzwischen geändert.","current":$current}""")
                        } else {
                            val saved = serverProfile(id, body["name"]!!.jsonPrimitive.content, body["config"]!!.jsonObject, version + 1, by = "ich")
                            stored[id] = saved
                            deleted -= id
                            json(200, saved.toString())
                        }
                    }
                    "DELETE" -> if (stored.containsKey(id)) {
                        deleted += id
                        json(200, """{"deleted":true}""")
                    } else {
                        json(404, """{"detail":"Unknown profile."}""")
                    }
                    else -> json(405, "{}")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun profiles() = Lcd349Profiles(
        testFs,
        tmp.root.okio / "lcd349-profiles.json",
        { "enc:" + it.reversed() },
        { it.removePrefix("enc:").reversed() },
        BackendClient(
            { if (offline) "http://127.0.0.1:1/" else server.url("/").toString() },
            InMemoryTokenStore(Tokens("x.e30.sig", "refresh")),
            OkHttpClient(),
        ),
    )

    @Test
    fun `refresh loads the tester profiles and skips other kinds`() = runTest {
        stored["a"] = serverProfile("a", "Prüfgerät A", config.toJson(), 3)
        stored["m5"] = serverProfile("m5", "7011-M5", null, 1, kind = "m5")
        stored["broken"] = serverProfile("broken", "kaputt", buildJsonObject { put("wifi", "nicht eine Liste") }, 1)
        val p = profiles()
        p.load()

        assertTrue(p.refresh().isSuccess)
        val list = p.profiles.value
        assertEquals(listOf("a"), list.map { it.id })
        assertEquals(config, list[0].config)
        assertEquals(3, list[0].version)
        assertEquals("j.mueller", list[0].updatedBy)
        assertFalse(list[0].unsent)
        assertNotNull(p.sync.value.lastSuccess)
    }

    @Test
    fun `a new profile is created on the server and kept encrypted on the phone`() = runTest {
        val p = profiles()
        p.load()
        val saved = p.save(null, "Prüfgerät Werk", config)

        assertEquals(1, saved.version)
        assertFalse(saved.unsent)
        assertEquals(config.toJson(), stored[saved.id]!!["config"])

        // Encrypted on disk: no token, no Wi-Fi password.
        val file = (tmp.root.okio / "lcd349-profiles.json").toFile().readText()
        assertFalse("geraete-token" in file || "WLAN-Passwort" in file)

        // And readable again after a restart.
        val again = profiles()
        again.load()
        assertEquals(listOf(saved), again.profiles.value)
    }

    @Test
    fun `offline a save waits on the phone and goes with the next refresh`() = runTest {
        val p = profiles()
        p.load()
        offline = true
        val saved = p.save(null, "Baustelle", config)
        assertTrue(saved.unsent)
        assertEquals(0, saved.version)
        assertNotNull(p.sync.value.error)
        assertTrue(stored.isEmpty())

        offline = false
        assertTrue(p.refresh().isSuccess)
        val now = p.get(saved.id)!!
        assertFalse(now.unsent)
        assertEquals(1, now.version)
        assertNull(p.sync.value.error)
        assertEquals(1, stored.size)
    }

    @Test
    fun `an edit on an outdated version is a conflict - keep mine or take the server's`() = runTest {
        stored["a"] = serverProfile("a", "Prüfgerät A", config.toJson(), 1)
        val p = profiles()
        p.load()
        p.refresh()
        // Someone else saves version 2 meanwhile.
        stored["a"] = serverProfile("a", "Prüfgerät A", config.copy(serverToken = "neu").toJson(), 2, by = "kollege")

        p.save("a", "Prüfgerät A", config.copy(wifi = emptyList()))
        val conflict = p.sync.value.conflict
        assertEquals("a", conflict?.id)
        assertEquals(2, conflict?.serverVersion)
        assertEquals("neu", conflict?.server?.config?.serverToken)
        assertTrue(p.get("a")!!.unsent)
        // A refresh keeps the phone's unsent copy.
        p.refresh()
        assertEquals(emptyList(), p.get("a")!!.config.wifi)

        p.overwriteServer("a")
        assertNull(p.sync.value.conflict)
        assertEquals(3, p.get("a")!!.version)
        assertEquals(emptyList<Any>(), Lcd349Config.fromJson(stored["a"]!!["config"]!!.jsonObject).wifi)

        // The other way: take the server's copy.
        stored["a"] = serverProfile("a", "Prüfgerät A", config.toJson(), 4, by = "kollege")
        p.save("a", "Prüfgerät A", config.copy(mode = null))
        assertEquals("a", p.sync.value.conflict?.id)
        p.takeServerCopy("a")
        assertEquals(4, p.get("a")!!.version)
        assertEquals(config, p.get("a")!!.config)
        assertFalse(p.get("a")!!.unsent)
    }

    @Test
    fun `a profile gone from the server goes from the phone unless it has unsent changes`() = runTest {
        stored["a"] = serverProfile("a", "A", config.toJson(), 1)
        stored["b"] = serverProfile("b", "B", config.toJson(), 1)
        val p = profiles()
        p.load()
        p.refresh()
        assertEquals(2, p.profiles.value.size)

        stored.remove("a")
        offline = true
        p.save("b", "B neu", config)
        offline = false
        stored.remove("b")
        // b's unsent change is sent first (and creates it again), a follows the server.
        p.refresh()
        assertEquals(listOf("B neu"), p.profiles.value.map { it.name })
    }

    @Test
    fun `delete removes it on the server and on the phone`() = runTest {
        val p = profiles()
        p.load()
        val saved = p.save(null, "Weg damit", config)
        assertTrue(p.delete(saved.id).isSuccess)
        assertTrue(saved.id in deleted)
        assertEquals(emptyList(), p.profiles.value)

        // Offline: nothing is deleted, the error says why.
        val other = p.save(null, "Bleibt", config)
        offline = true
        assertTrue(p.delete(other.id).isFailure)
        assertEquals(listOf(other.id), p.profiles.value.map { it.id })
    }

    @Test
    fun `merge keeps unsent changes and follows the server otherwise`() {
        val a = Lcd349Profile("a", "A", config, version = 1)
        val b = Lcd349Profile("b", "B", config, version = 2, unsent = true)
        val c = Lcd349Profile("c", "C", config, version = 1)
        val remoteA = a.copy(version = 5)
        val remoteB = b.copy(version = 3, unsent = false, name = "B server")
        assertEquals(listOf(b, remoteA), Lcd349Profiles.merge(listOf(a, b, c), listOf(remoteA, remoteB)))
    }
}
