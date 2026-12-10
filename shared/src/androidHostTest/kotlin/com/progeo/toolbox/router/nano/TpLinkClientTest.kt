package com.progeo.toolbox.router.nano

import com.progeo.toolbox.testHttpClient
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TpLinkCryptoTest {
    @Test
    fun `md5 matches the JDK`() {
        for (text in listOf("", "a", "adminTL-WR802N", "x".repeat(55), "y".repeat(56), "z".repeat(64), "ä€".repeat(40))) {
            val expected = MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            assertEquals(expected, TpLinkCrypto.md5Hex(text), text)
        }
    }

    @Test
    fun `aes cbc matches the JDK both ways`() {
        val r = Random(3)
        for (len in listOf(0, 1, 15, 16, 17, 100, 333)) {
            val key = r.nextBytes(16)
            val iv = r.nextBytes(16)
            val plain = r.nextBytes(len)
            val jdk = Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
                .doFinal(plain)
            assertContentEquals(jdk, TpLinkCrypto.aesCbcEncrypt(key, iv, plain))
            assertContentEquals(plain, TpLinkCrypto.aesCbcDecrypt(key, iv, jdk))
        }
    }

    @Test
    fun `raw rsa matches BigInteger and splits into key-sized chunks`() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(512) }.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val nHex = pub.modulus.toString(16).uppercase()
        val eHex = pub.publicExponent.toString(16).padStart(6, '0')
        val text = "key=1234567890123456&iv=6543210987654321&h=0123456789abcdef0123456789abcdef&s=316160620"
        val out = TpLinkCrypto.rsaNoPadding(text, nHex, eHex)
        assertEquals(256, out.length) // two 64-byte chunks
        val bytes = text.toByteArray()
        for (chunk in 0 until 2) {
            val m = ByteArray(64)
            System.arraycopy(bytes, chunk * 64, m, 0, minOf(64, bytes.size - chunk * 64))
            val expected = BigInteger(1, m).modPow(pub.publicExponent, pub.modulus).toString(16).padStart(128, '0')
            assertEquals(expected, out.substring(chunk * 128, chunk * 128 + 128))
        }
    }
}

/** A fake TL-WR802N: checks signature and encryption like the firmware and keeps a little state. */
class TpLinkClientTest {
    private val server = MockWebServer()
    private val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(512) }.generateKeyPair()
    private val pub = kp.public as RSAPublicKey
    private val priv = kp.private as RSAPrivateKey
    private val seq = 316160528L
    private var password: String? = null
    private var aesKey: String? = null
    private var aesIv: String? = null
    private val cookie = "JSESSIONID=5ed10a313549d6532fb5f0a9066315"
    private val requests = mutableListOf<String>()
    private var activated = false
    private var mode = "Router"
    private var ssid = "TP-Link_3F0A"
    private var psk = "12345678"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = handle(request)
        }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun client() = TpLinkClient(testHttpClient(), server.url("/").toString().trimEnd('/'), Random(1))

    private fun unsign(hex: String): String = hex.chunked(128).joinToString("") { c ->
        val m = BigInteger(c, 16).modPow(priv.privateExponent, priv.modulus).toByteArray().let { if (it.size > 64) it.copyOfRange(it.size - 64, it.size) else it }
        String(ByteArray(64 - m.size) + m).trimEnd('\u0000')
    }

    private fun aes(mode: Int, data: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding")
        .apply { init(mode, SecretKeySpec(aesKey!!.toByteArray(), "AES"), IvParameterSpec(aesIv!!.toByteArray())) }.doFinal(data)

    private fun handle(request: RecordedRequest): MockResponse {
        val body = request.body.readUtf8()
        assertEquals("/", Regex("^https?://[^/]+(/.*)$").find(request.getHeader("Referer")!!)!!.groupValues[1])
        return when (request.path) {
            "/cgi?1" -> plain("[0,0,0,0,0,0]0\r\nmode=$mode\r\nwebauth_first_login=${if (password == null) 1 else 0}\r\n[error]0\r\n")
            "/cgi?8" -> when {
                body.contains("/cgi/getParm") -> plain(
                    "[cgi]0\r\nvar ee=\"${pub.publicExponent.toString(16).padStart(6, '0')}\";\r\nvar nn=\"${pub.modulus.toString(16).uppercase()}\";\r\n" +
                        "var seq=\"$seq\";\r\n\$.ret=0;\r\n[error]0\r\n",
                )
                body.contains("/cgi/auth") -> {
                    assertTrue(body.contains("name=admin\r\noldPwd=admin\r\npwd="))
                    password = Regex("pwd=(.*)\r\n").find(body)!!.groupValues[1]
                    plain("[cgi]0\r\n\$.ret=0;\r\n[error]0\r\n")
                }
                else -> MockResponse().setResponseCode(500)
            }
            "/cgi_gdpr" -> gdpr(request, body)
            "/" -> {
                if (request.getHeader("Cookie") == cookie) activated = true
                MockResponse().setBody("<html>main</html>")
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    private fun plain(text: String) = MockResponse().setBody(text)

    private fun gdpr(request: RecordedRequest, body: String): MockResponse {
        val sign = Regex("sign=(\\w+)\r\n").find(body)!!.groupValues[1]
        val data = Regex("data=(\\S+)\r\n").find(body)!!.groupValues[1]
        val signed = unsign(sign)
        val login = signed.startsWith("key=")
        if (login) {
            if (request.getHeader("Cookie") != null) return MockResponse().setResponseCode(500)
            val parts = signed.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
            aesKey = parts["key"]
            aesIv = parts["iv"]
            assertEquals(16, aesKey!!.length)
        } else {
            assertEquals(cookie, request.getHeader("Cookie"))
            if (!activated) return MockResponse().setResponseCode(500)
        }
        val expectedHash = MessageDigest.getInstance("MD5").digest(("admin" + password).toByteArray()).joinToString("") { "%02x".format(it) }
        assertTrue(signed.endsWith("h=$expectedHash&s=${seq + data.length}"), signed)
        val plainText = String(aes(Cipher.DECRYPT_MODE, Base64.getDecoder().decode(data)))
        requests += plainText
        if (login) activated = false
        val answer = when {
            plainText.contains("/cgi/login") -> "[cgi]0\r\n\$.ret=0;\r\n[error]0\r\n"
            plainText.startsWith("5\r\n[LAN_WLAN") -> "[1,1,0,0,0,0]0\r\nname=wlan0\r\nSSID=$ssid\r\nenable=1\r\nX_TP_Band=2.4GHz\r\n" +
                "[1,2,0,0,0,0]0\r\nname=wlan5\r\nSSID=${ssid}_5G\r\nenable=0\r\nX_TP_Band=5GHz\r\n[error]0\r\n"
            plainText.startsWith("2&2\r\n[LAN_WLAN#1,1,0,0,0,0#") -> {
                ssid = Regex("SSID=(.*)\r\n").find(plainText)!!.groupValues[1]
                psk = Regex("X_TP_PreSharedKey=(.*)\r\n").find(plainText)!!.groupValues[1]
                "[error]0\r\n"
            }
            plainText.startsWith("2\r\n[MULTIMODE#") -> {
                mode = Regex("mode=(.*)\r\n").find(plainText)!!.groupValues[1]
                "[error]0\r\n"
            }
            else -> "[error]9999\r\n"
        }
        val response = MockResponse().setBody(Base64.getEncoder().encodeToString(aes(Cipher.ENCRYPT_MODE, answer.toByteArray())))
        return if (login) response.addHeader("Set-Cookie", "$cookie; Path=/; HttpOnly") else response
    }

    @Test
    fun `first login creates the password, then sets wifi and mode`() = runTest {
        val c = client()
        assertEquals(TpLinkState("Router", firstLogin = true), c.state())
        c.createPassword("TL-WR802N")
        assertEquals("TL-WR802N", password)
        assertFalse(c.state().firstLogin)

        c.login("TL-WR802N")
        val wlans = c.wlans()
        assertEquals(listOf("wlan0", "wlan5"), wlans.map { it.name })
        assertEquals("1,1,0,0,0,0", wlans[0].stack)
        assertTrue(wlans[0].enabled)

        c.setWifi(wlans[0], "smartex-7011", "geheim-123")
        assertEquals("smartex-7011", ssid)
        assertEquals("geheim-123", psk)
        val write = requests.last { it.startsWith("2&2") }
        assertTrue(write.contains("BeaconType=11i\r\nIEEE11iAuthenticationMode=PSKAuthentication\r\nIEEE11iEncryptionModes=AESEncryption\r\n"))
        assertTrue(write.contains("[LAN_WLAN#1,1,0,0,0,0#0,0,0,0,0,0]0,1\r\nSSID=smartex-7011\r\n[LAN_WLAN#1,1,0,0,0,0#0,0,0,0,0,0]1,5\r\n"))

        c.setMode("AP")
        assertEquals("AP", mode)
    }

    @Test
    fun `a wrong password is refused`() = runTest {
        password = "TL-WR802N"
        val c = client()
        // The fake signs with the real password's hash, so a wrong one fails its check: a 500 like the router.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path == "/cgi_gdpr") MockResponse().setResponseCode(500) else handle(request)
        }
        assertFailsWith<TpLinkException> { c.login("falsch-123") }
    }

    @Test
    fun `admin password rules`() {
        assertTrue(TpLinkClient.validAdminPassword("TL-WR802N"))
        assertFalse(TpLinkClient.validAdminPassword("abcdefgh")) // one kind only
        assertFalse(TpLinkClient.validAdminPassword("ab 12345")) // space
        assertFalse(TpLinkClient.validAdminPassword("a1-"))
        assertTrue(NanoLabels.validSsid("smartex-7011"))
        assertFalse(NanoLabels.validSsid(""))
        assertFalse(NanoLabels.validSsid("x".repeat(33)))
        assertFalse(NanoLabels.validKey("1234567\r\n"))
    }
}
