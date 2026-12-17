package com.progeo.toolbox.core.lcd349

import com.progeo.toolbox.core.fakes.FakeLcd349
import com.progeo.toolbox.core.lcd349.Lcd349Installer.Companion.redacted
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Lcd349Test {
    private val config = Lcd349Config(
        projectId = "7011",
        serverUrl = "https://example.invalid/dm/",
        serverToken = "geraete-token-abcdef",
        wifi = listOf(Lcd349Wifi("Buero", "WLAN-Passwort-7011"), Lcd349Wifi("Mein Hotspot", ""), Lcd349Wifi("Halle 3", "pass wort 99")),
        mode = Lcd349Mode.BAUSTELLE,
    )

    // ------------------------------------------------------------------ config

    @Test
    fun `json is the backend's format`() {
        val json = config.toJson()
        assertEquals(
            Json.parseToJsonElement(
                """{"project_id":"7011","server_url":"https://example.invalid/dm/","server_token":"geraete-token-abcdef",
                   "wifi":[{"ssid":"Buero","pwd":"WLAN-Passwort-7011"},{"ssid":"Mein Hotspot","pwd":""},{"ssid":"Halle 3","pwd":"pass wort 99"}],
                   "mode":"baustelle"}""",
            ),
            json,
        )
        assertEquals(config, Lcd349Config.fromJson(json))
        // No mode: the key is left out, the tester keeps its mode.
        assertFalse("mode" in config.copy(mode = null).toJson())
        // Unknown keys of a newer app don't break the parse.
        assertEquals(Lcd349Config(projectId = "1"), Lcd349Config.fromJson(Json.parseToJsonElement("""{"project_id":"1","later":true}""") as JsonObject))
    }

    @Test
    fun `commands quote names with spaces and clear empty values`() {
        assertEquals(
            listOf(
                "server https://example.invalid/dm/",
                "token geraete-token-abcdef",
                "wlan clear",
                "wlan add Buero WLAN-Passwort-7011",
                "wlan add \"Mein Hotspot\"",
                "wlan add \"Halle 3\" pass wort 99",
                "mode baustelle",
            ),
            config.commands(),
        )
        assertEquals(listOf("server -", "token -", "wlan clear"), Lcd349Config(projectId = "1").commands())
    }

    @Test
    fun `a good config has no problems`() {
        assertEquals(emptyList(), config.problems())
        assertEquals(emptyList(), Lcd349Config(projectId = "7011").problems())
    }

    @Test
    fun `problems name what the tester could not take`() {
        fun problems(c: Lcd349Config) = c.problems().joinToString()
        assertTrue("Project" in problems(config.copy(projectId = "")))
        assertTrue("Project" in problems(config.copy(projectId = "70a")))
        assertTrue("Server URL" in problems(config.copy(serverUrl = "ftp://x")))
        assertTrue("Server URL" in problems(config.copy(serverUrl = "https://a b")))
        assertTrue("Token" in problems(config.copy(serverToken = "a b")))
        assertTrue("Token" in problems(config.copy(serverToken = "-")))
        assertTrue("At most 5" in problems(config.copy(wifi = (1..6).map { Lcd349Wifi("n$it") })))
        assertTrue("twice" in problems(config.copy(wifi = listOf(Lcd349Wifi("a"), Lcd349Wifi("a")))))
        assertTrue("quotes" in problems(config.copy(wifi = listOf(Lcd349Wifi("a\"b")))))
        assertTrue("quotes" in problems(config.copy(wifi = listOf(Lcd349Wifi(" a")))))
        assertTrue("32 bytes" in problems(config.copy(wifi = listOf(Lcd349Wifi("ä".repeat(17))))))
        assertTrue("8 to 63" in problems(config.copy(wifi = listOf(Lcd349Wifi("a", "kurz")))))
        assertTrue("ends" in problems(config.copy(wifi = listOf(Lcd349Wifi("a", "passwort ")))))
        assertEquals(emptyList(), config.copy(wifi = listOf(Lcd349Wifi("a", "0123456789abcdef".repeat(4)))).problems())
        // The firmware keeps 128 bytes of a line: a longer one would be cut without a word.
        assertEquals(emptyList(), config.copy(serverToken = "t".repeat(122)).problems())
        assertTrue("at most 128 bytes" in problems(config.copy(serverToken = "t".repeat(123))))
        assertTrue("at most 128 bytes" in problems(config.copy(serverUrl = "https://" + "u".repeat(114))))
    }

    @Test
    fun `the log never shows token or passwords`() {
        assertEquals("token ••••", "token abc".redacted())
        assertEquals("token -", "token -".redacted())
        assertEquals("wlan add Buero ••••", "wlan add Buero geheim123".redacted())
        assertEquals("wlan add \"Mein Netz\" ••••", "wlan add \"Mein Netz\" geheim 123".redacted())
        assertEquals("wlan add \"Mein Netz\"", "wlan add \"Mein Netz\"".redacted())
        assertEquals("wlan add Offen", "wlan add Offen".redacted())
        assertEquals("server https://x", "server https://x".redacted())
    }

    // ------------------------------------------------------------------ installer

    @Test
    fun `apply writes every setting and reads it back`() = runTest {
        val device = FakeLcd349(chatty = true).apply {
            url = "http://alt"
            token = "alt"
            nets += "Alt" to "altpasswort"
        }
        val log = ArrayList<String>()
        val installer = Lcd349Installer(device, onLog = { log += it })

        val before = installer.connect()
        assertEquals(Lcd349DeviceInfo("http://alt", true, listOf("Alt")), before)

        val after = installer.apply(config)
        assertEquals(Lcd349DeviceInfo(config.serverUrl, true, listOf("Buero", "Mein Hotspot", "Halle 3")), after)
        assertEquals(config.serverUrl, device.url)
        assertEquals(config.serverToken, device.token)
        assertEquals(listOf("Buero" to "WLAN-Passwort-7011", "Mein Hotspot" to "", "Halle 3" to "pass wort 99"), device.nets)
        assertTrue(device.site)
        assertTrue(log.none { "geraete-token" in it || "WLAN-Passwort" in it || "pass wort" in it }, log.joinToString("\n"))
    }

    @Test
    fun `empty values clear the tester and keep its mode`() = runTest {
        val device = FakeLcd349().apply {
            url = "http://alt"
            token = "alt"
            site = true
            nets += "Alt" to "altpasswort"
        }
        val installer = Lcd349Installer(device)
        installer.connect()
        val after = installer.apply(Lcd349Config(projectId = "7011"))
        assertEquals(Lcd349DeviceInfo("", false, emptyList()), after)
        assertEquals("" to "", device.url to device.token)
        assertTrue(device.site)
        assertTrue(device.received.none { it.startsWith("mode") })
    }

    @Test
    fun `a tester that is still booting is found`() = runTest {
        val device = FakeLcd349(ignoreLines = 3)
        assertEquals(Lcd349DeviceInfo("", false, emptyList()), Lcd349Installer(device).connect())
    }

    @Test
    fun `the banner names the firmware`() = runTest {
        val device = FakeLcd349(banner = true)
        assertEquals("2.2.0", Lcd349Installer(device).connect().firmware)
        assertNull(Lcd349Installer(FakeLcd349()).connect().firmware)
    }

    @Test
    fun `no answer and old firmware are told apart`() = runTest {
        assertFailsWith<Lcd349NoAnswerException> { Lcd349Installer(FakeLcd349(dead = true)).connect() }
        assertFailsWith<Lcd349FirmwareTooOldException> { Lcd349Installer(FakeLcd349(old = true)).connect() }
    }

    @Test
    fun `a tester that stops answering stops the run`() = runTest {
        val device = FakeLcd349()
        val installer = Lcd349Installer(device)
        installer.connect()
        device.dead = true
        val e = assertFailsWith<Lcd349CommandException> { installer.apply(config) }
        assertTrue("server" in e.userMessage)
    }

    @Test
    fun `a config the tester could not take is not sent`() = runTest {
        val device = FakeLcd349()
        val installer = Lcd349Installer(device)
        installer.connect()
        assertFailsWith<IllegalArgumentException> { installer.apply(config.copy(serverToken = "a b")) }
        assertEquals(listOf("server", "wlan list"), device.received)
    }
}
