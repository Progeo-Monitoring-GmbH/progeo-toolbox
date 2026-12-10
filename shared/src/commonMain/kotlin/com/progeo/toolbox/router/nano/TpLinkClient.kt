package com.progeo.toolbox.router.nano

import com.progeo.lang.tr
import com.progeo.teltonika.api.RouterException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.io.IOException
import kotlin.io.encoding.Base64
import kotlin.random.Random

open class TpLinkException(message: String, detail: String = message) : RouterException(message, detail)

/** The HTTP exchange broke (a refused request, or the router restarting its Wi-Fi). */
class TpLinkConnectionException(message: String, detail: String) : TpLinkException(message, detail)

/** One radio of the router (LAN_WLAN): [stack] addresses it in writes. */
data class TpLinkWlan(val stack: String, val name: String, val ssid: String, val enabled: Boolean, val band: String) {
    override fun toString() = "TpLinkWlan($stack, $name, $ssid, $band, enabled=$enabled)"
}

/** What the router tells before a login. */
data class TpLinkState(val mode: String, val firstLogin: Boolean)

/**
 * The web protocol of the TL-WR802N V4 (TP-Link's "GDPR" firmware), as its pages speak it:
 *
 * - Requests are blocks `[OID#stack#parentStack]index,count` with `name=value` lines, POSTed
 *   to `/cgi?<types>`; the answer has the same blocks and ends with `[error]<code>`.
 * - Before a login only a few are open (operation mode, the RSA key, creating the first
 *   password). The login sends an AES key (random digits) inside an RSA signature; from then
 *   on requests go to `/cgi_gdpr` AES-encrypted and signed with the MD5 of user and password,
 *   and the session is the `JSESSIONID` cookie. The session works only after the start page
 *   was loaded with it once (as the browser does after the login); before, and with a stale
 *   cookie, the router answers HTTP 500 with a broken body.
 * - The router allows one admin session at a time; the web view's session ends when the app
 *   logs in, and the other way round.
 */
class TpLinkClient(
    private val http: HttpClient,
    private val base: String = NANO_WEB_URL.trimEnd('/'),
    private val random: Random = Random.Default,
) {
    private var session: Session? = null

    private class Session(val key: String, val iv: String, val hash: String, val seq: Long, val nn: String, val ee: String, val cookie: String)

    /** Operation mode and whether the admin password still has to be created. Needs no login. */
    suspend fun state(): TpLinkState {
        val answer = plain(listOf(Act(ACT_GET, "MULTIMODE")))
        val values = parse(answer).firstOrNull()?.values.orEmpty()
        return TpLinkState(values["mode"].orEmpty(), values["webauth_first_login"] == "1")
    }

    /** The first login of a factory-new router: it asks for an admin password to be created. */
    suspend fun createPassword(password: String) {
        require(validAdminPassword(password)) { "admin password does not meet the router's rules" }
        plain(listOf(Act(ACT_CGI, "/cgi/auth", attrs = listOf("name=$USER", "oldPwd=admin", "pwd=$password"))))
    }

    /** Logs in; [TpLinkException] if the router refuses (wrong password, other admin logged in). */
    suspend fun login(password: String) {
        session = null
        val parm = plain(listOf(Act(ACT_CGI, "/cgi/getParm")))
        val nn = Regex("nn=\"(\\w+)\"").find(parm)?.groupValues?.get(1)
        val ee = Regex("ee=\"(\\w+)\"").find(parm)?.groupValues?.get(1)
        val seq = Regex("seq=\"(\\d+)\"").find(parm)?.groupValues?.get(1)?.toLongOrNull()
        if (nn == null || ee == null || seq == null) throw TpLinkException(protocolError(), "no RSA key in getParm")
        val keys = Session(digits(16), digits(16), TpLinkCrypto.md5Hex(USER + password), seq, nn, ee, cookie = "")
        val (text, cookie) = encrypted(keys, listOf(Act(ACT_CGI, "/cgi/login", attrs = listOf("username=$USER", "password=$password"))), login = true)
        if (!text.contains("\$.ret=0;") || cookie == null) {
            throw TpLinkException(
                tr(
                    "The router did not accept the admin password (or someone else is logged in to its web interface).",
                    "Der Router hat das Admin-Passwort nicht angenommen (oder jemand anderes ist an seiner Weboberfläche angemeldet).",
                ),
                "login refused",
            )
        }
        // The router activates the session when its start page is loaded with the new cookie.
        val start = request {
            http.get("$base/") {
                header("Referer", "$base/")
                header("Cookie", cookie)
            }
        }
        if (start.status.value != 200) throw TpLinkException(protocolError(), "start page HTTP ${start.status.value}")
        session = Session(keys.key, keys.iv, keys.hash, keys.seq, nn, ee, cookie)
    }

    /** The radios (the TL-WR802N has one, 2.4 GHz; a disabled 5 GHz entry is listed too). */
    suspend fun wlans(): List<TpLinkWlan> = parse(secure(listOf(Act(ACT_GL, "LAN_WLAN", attrs = listOf("name", "SSID", "enable", "X_TP_Band")))))
        .map { TpLinkWlan(it.stack, it.values["name"].orEmpty(), it.values["SSID"].orEmpty(), it.values["enable"] == "1", it.values["X_TP_Band"].orEmpty()) }

    /** Sets the Wi-Fi name and a WPA2-PSK (AES) key. The router restarts its Wi-Fi afterwards. */
    suspend fun setWifi(wlan: TpLinkWlan, ssid: String, key: String) {
        require(NanoLabels.validSsid(ssid) && NanoLabels.validKey(key)) { "invalid Wi-Fi name or key" }
        secure(
            listOf(
                Act(ACT_SET, "LAN_WLAN", wlan.stack, listOf("SSID=$ssid")),
                Act(
                    ACT_SET, "LAN_WLAN", wlan.stack,
                    listOf(
                        "BeaconType=11i", "IEEE11iAuthenticationMode=PSKAuthentication", "IEEE11iEncryptionModes=AESEncryption",
                        "X_TP_PreSharedKey=$key", "X_TP_GroupKeyUpdateInterval=0",
                    ),
                ),
            ),
        )
    }

    /** Switches the operation mode ("Router", "AP"); the router reboots by itself. */
    suspend fun setMode(mode: String) {
        secure(listOf(Act(ACT_SET, "MULTIMODE", attrs = listOf("mode=$mode"))))
    }

    /** Ends the session, so the web interface can log in again. */
    suspend fun logout() {
        if (session == null) return
        runCatching { secure(listOf(Act(ACT_CGI, "/cgi/logout"))) }
        session = null
    }

    private class Act(val type: Int, val oid: String, val stack: String = ZERO, val attrs: List<String> = emptyList())

    private class Block(val stack: String, val values: Map<String, String>)

    private suspend fun plain(acts: List<Act>): String {
        val response = request {
            http.post("$base/cgi?" + acts.joinToString("&") { it.type.toString() }) {
                header("Referer", "$base/")
                setBody(TextContent(frame(acts), ContentType("text", "plain")))
            }
        }
        if (response.status.value != 200) throw TpLinkException(protocolError(), "HTTP ${response.status.value}")
        return checked(response.bodyAsText())
    }

    private suspend fun secure(acts: List<Act>): String {
        val s = session ?: throw TpLinkException(protocolError(), "not logged in")
        return encrypted(s, acts, login = false).first
    }

    /** One request to /cgi_gdpr: the answer (decrypted, checked) and the session cookie it set. */
    private suspend fun encrypted(s: Session, acts: List<Act>, login: Boolean): Pair<String, String?> {
        val plainText = acts.joinToString("&") { it.type.toString() } + "\r\n" + frame(acts)
        val data = Base64.encode(TpLinkCrypto.aesCbcEncrypt(s.key.encodeToByteArray(), s.iv.encodeToByteArray(), plainText.encodeToByteArray()))
        val signed = (if (login) "key=${s.key}&iv=${s.iv}&" else "") + "h=${s.hash}&s=${s.seq + data.length}"
        val sign = TpLinkCrypto.rsaNoPadding(signed, s.nn, s.ee)
        val response = request {
            http.post("$base/cgi_gdpr") {
                header("Referer", "$base/")
                if (s.cookie.isNotEmpty()) header("Cookie", s.cookie)
                setBody(TextContent("sign=$sign\r\ndata=$data\r\n", ContentType("text", "plain")))
            }
        }
        if (response.status.value != 200) {
            session = null
            throw TpLinkException(
                tr("The router ended the session. Try again.", "Der Router hat die Sitzung beendet. Versuch es noch einmal."),
                "HTTP ${response.status.value}",
            )
        }
        val cookie = response.headers.getAll("Set-Cookie").orEmpty()
            .map { it.substringBefore(';').trim() }
            .lastOrNull { it.startsWith("JSESSIONID=") && it != "JSESSIONID=deleted" }
        val text = try {
            TpLinkCrypto.aesCbcDecrypt(s.key.encodeToByteArray(), s.iv.encodeToByteArray(), Base64.decode(response.bodyAsText().trim()))
                .decodeToString()
        } catch (e: IllegalArgumentException) {
            throw TpLinkException(protocolError(), "undecryptable answer")
        }
        return checked(text) to cookie
    }

    /**
     * One HTTP exchange. The router answers a refused request with HTTP 500 and a body that is not
     * valid HTTP (chunked without chunks), which the HTTP client reports as an I/O error.
     */
    private suspend fun request(block: suspend () -> HttpResponse): HttpResponse = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        session = null
        throw TpLinkConnectionException(
            tr(
                "The router refused the request (session ended or another admin logged in). Try again.",
                "Der Router hat die Anfrage abgewiesen (Sitzung beendet oder ein anderer Admin angemeldet). Versuch es noch einmal.",
            ),
            "HTTP exchange failed: ${e.message}",
        )
    }

    private fun digits(n: Int) = (1..n).joinToString("") { random.nextInt(10).toString() }

    companion object {
        const val USER = "admin"
        private const val ACT_GET = 1
        private const val ACT_SET = 2
        private const val ACT_GL = 5
        private const val ACT_CGI = 8
        private const val ZERO = "0,0,0,0,0,0"

        private fun frame(acts: List<Act>): String = buildString {
            acts.forEachIndexed { i, a ->
                append("[${a.oid}#${a.stack}#$ZERO]$i,${a.attrs.size}\r\n")
                a.attrs.forEach { append(it).append("\r\n") }
            }
        }

        /** The answer if it reports no error: `[error]0` and, in script blocks, `$.ret=0`. */
        private fun checked(text: String): String {
            val error = Regex("\\[error](\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
            val ret = Regex("\\$\\.ret=(\\d+);").findAll(text).map { it.groupValues[1].toInt() }.firstOrNull { it != 0 }
            val code = error?.takeIf { it != 0 } ?: ret
            if (error == null || code != null) {
                throw TpLinkException(
                    tr("The router refused the request (error ${code ?: "?"}).", "Der Router hat die Anfrage abgelehnt (Fehler ${code ?: "?"})."),
                    "router error ${code ?: "missing"}",
                )
            }
            return text
        }

        /** The `[stack]index` blocks with their `name=value` lines (script and error blocks left out). */
        private fun parse(text: String): List<Block> {
            val blocks = mutableListOf<Block>()
            var stack: String? = null
            var values = mutableMapOf<String, String>()
            fun flush() {
                stack?.let { blocks += Block(it, values) }
                stack = null
                values = mutableMapOf()
            }
            for (raw in text.split('\n')) {
                val line = raw.trimEnd('\r')
                if (line.startsWith("[")) {
                    flush()
                    val s = line.substring(1, line.indexOf(']').coerceAtLeast(1))
                    if (s != "error" && s != "cgi") stack = s
                } else if (stack != null && line.contains('=')) {
                    values[line.substringBefore('=')] = line.substringAfter('=')
                }
            }
            flush()
            return blocks
        }

        /** The router's rule for the admin password: 6 to 32 characters of two kinds (digits, letters, signs), no spaces. */
        fun validAdminPassword(p: String): Boolean {
            if (p.length !in 6..32 || p.any { it.code !in 0x21..0x7e }) return false
            val kinds = listOf(p.any { it.isDigit() }, p.any { it in 'a'..'z' || it in 'A'..'Z' }, p.any { !it.isLetterOrDigit() })
            return kinds.count { it } > 1
        }

        private fun protocolError() = tr(
            "The router's web interface answered unexpectedly.",
            "Die Weboberfläche des Routers hat unerwartet geantwortet.",
        )

        /** For tests: the frame of one block. */
        internal fun frameForTest(type: Int, oid: String, stack: String, attrs: List<String>) = frame(listOf(Act(type, oid, stack, attrs)))
    }
}
