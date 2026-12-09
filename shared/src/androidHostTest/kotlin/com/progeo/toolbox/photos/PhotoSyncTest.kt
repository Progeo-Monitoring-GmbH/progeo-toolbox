package com.progeo.toolbox.photos

import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.InMemoryTokenStore
import com.progeo.core.auth.Tokens
import com.progeo.toolbox.okio
import com.progeo.toolbox.testFs
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import java.util.Collections
import kotlin.io.encoding.Base64
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhotoSyncTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val posted = Collections.synchronizedList(ArrayList<JsonObject>())

    /** Ids the fake server answers 200 without "stored" (a proxy, an old server). */
    private val unconfirmed = Collections.synchronizedSet(HashSet<String>())

    /** Ids the fake server refuses with 400. */
    private val refuse = Collections.synchronizedSet(HashSet<String>())
    private var offline = false

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.encodedPath != "/v1/flasher/photos/" || request.method != "POST") return json(404, "{}")
                val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                val id = body["id"]!!.jsonPrimitive.content
                if (id in refuse) return json(400, """{"reason":"Not a JPEG or PNG image."}""")
                if (id in unconfirmed) return json(200, """{"detail":"ok"}""")
                posted += body
                return json(201, """{"stored":true,"id":"$id","new":true}""")
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun store() = PhotoStore(testFs, tmp.root.okio / "photos")

    private fun sync(store: PhotoStore) = PhotoSync(
        store,
        BackendClient(
            { if (offline) "http://127.0.0.1:1/" else server.url("/").toString() },
            InMemoryTokenStore(Tokens("x.e30.sig", "refresh")),
            OkHttpClient(),
        ),
    )

    private fun captured(seed: Byte) = CapturedPhoto(ByteArray(1000) { seed }, ByteArray(10) { seed }, width = 40, height = 30)

    private fun photo(id: String, at: String, serial: String? = "1234567890") =
        Photo(id = id, serial = serial, caption = "Mast $id", takenAt = at, width = 0, height = 0, size = 0)

    @Test
    fun `store keeps files and index across a restart`() = runTest {
        val s = store()
        s.load()
        val stored = s.add(photo("a", "2026-12-09T10:00:00+01:00"), captured(1))
        assertEquals(40, stored.width)
        assertEquals(1000, stored.size)
        s.add(photo("b", "2026-12-09T11:00:00+01:00"), captured(2))

        val again = store()
        again.load()
        assertEquals(listOf("b", "a"), again.photos.value.map { it.id }) // newest first
        assertContentEquals(ByteArray(1000) { 1 }, again.imageBytes("a"))
        assertContentEquals(ByteArray(10) { 2 }, again.thumbnailBytes("b"))

        again.delete("a")
        assertNull(again.imageBytes("a"))
        assertEquals(listOf("b"), again.photos.value.map { it.id })
    }

    @Test
    fun `flush sends oldest first and marks them uploaded`() = runTest {
        val s = store()
        s.load()
        s.add(photo("new", "2026-12-09T11:00:00+01:00"), captured(2))
        s.add(photo("old", "2026-12-09T10:00:00+01:00"), captured(1))

        assertTrue(sync(s).flush())
        assertEquals(listOf("old", "new"), posted.map { it["id"]!!.jsonPrimitive.content })
        val first = posted.first()
        assertEquals("1234567890", first["serial"]!!.jsonPrimitive.content)
        assertEquals("Mast old", first["caption"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", first["content_type"]!!.jsonPrimitive.content)
        assertContentEquals(ByteArray(1000) { 1 }, Base64.Default.decode(first["content_base64"]!!.jsonPrimitive.content))
        assertTrue(s.photos.value.all { it.uploaded })
        assertTrue(s.pending.isEmpty())

        // Nothing left: a second flush sends nothing.
        assertTrue(sync(s).flush())
        assertEquals(2, posted.size)
    }

    @Test
    fun `a refused photo stays queued and the others still go`() = runTest {
        val s = store()
        s.load()
        s.add(photo("bad", "2026-12-09T10:00:00+01:00"), captured(1))
        s.add(photo("good", "2026-12-09T11:00:00+01:00"), captured(2))
        refuse += "bad"
        val sync = sync(s)

        assertFalse(sync.flush())
        assertEquals(listOf("good"), posted.map { it["id"]!!.jsonPrimitive.content })
        assertEquals(listOf("bad"), s.pending.map { it.id })
        assertEquals("Not a JPEG or PNG image.", sync.state.value.lastError)
    }

    @Test
    fun `an answer without stored keeps the photo queued`() = runTest {
        val s = store()
        s.load()
        s.add(photo("a", "2026-12-09T10:00:00+01:00"), captured(1))
        unconfirmed += "a"
        val sync = sync(s)
        assertFalse(sync.flush())
        assertEquals(listOf("a"), s.pending.map { it.id })
        assertNotNull(sync.state.value.lastError)
    }

    @Test
    fun `offline nothing is lost`() = runTest {
        val s = store()
        s.load()
        s.add(photo("a", "2026-12-09T10:00:00+01:00", serial = null).copy(profileId = "p-1", deviceHash = "7011-03"), captured(1))
        offline = true
        val sync = sync(s)
        assertFalse(sync.flush())
        assertNotNull(sync.state.value.lastError)
        assertEquals(listOf("a"), s.pending.map { it.id })

        offline = false
        assertTrue(sync.flush())
        val body = posted.single()
        assertNull(body["serial"])
        assertEquals("p-1", body["profile_id"]!!.jsonPrimitive.content)
        assertEquals("7011-03", body["device_hash"]!!.jsonPrimitive.content)
    }
}
