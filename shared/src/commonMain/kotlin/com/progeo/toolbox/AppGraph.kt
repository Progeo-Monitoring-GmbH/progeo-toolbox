package com.progeo.toolbox

import androidx.compose.runtime.staticCompositionLocalOf
import com.progeo.core.auth.AuthState
import com.progeo.core.auth.BackendClient
import com.progeo.core.auth.EncryptedTokenStore
import com.progeo.lang.Lang
import com.progeo.toolbox.core.bundle.PublicKeys
import com.progeo.toolbox.core.bundle.SignatureVerifier
import com.progeo.toolbox.core.config.ConfigTemplate
import com.progeo.toolbox.core.config.FieldKind
import com.progeo.toolbox.data.AppSettings
import com.progeo.toolbox.data.AssignedSync
import com.progeo.toolbox.data.BackupService
import com.progeo.toolbox.data.BundleStore
import com.progeo.toolbox.data.ChannelClient
import com.progeo.toolbox.data.ProfileStore
import com.progeo.toolbox.data.SettingsRepository
import com.progeo.toolbox.data.SyncRepository
import com.progeo.toolbox.flash.BoardConfigReader
import com.progeo.toolbox.flash.FlashSession
import com.progeo.toolbox.dragino.DraginoProtocol
import com.progeo.toolbox.dragino.DraginoSession
import com.progeo.toolbox.lcd349.Lcd349Profiles
import com.progeo.toolbox.lcd349.Lcd349Session
import com.progeo.toolbox.m5.M5FirmwareStore
import com.progeo.toolbox.m5.M5ProfileStore
import com.progeo.toolbox.m5.M5Session
import com.progeo.toolbox.photos.PhotoStore
import com.progeo.toolbox.photos.PhotoSync
import com.progeo.toolbox.platform.AppPlatform
import com.progeo.toolbox.platform.BackgroundWork
import com.progeo.toolbox.router.Phase
import com.progeo.toolbox.router.RouterBackend
import com.progeo.toolbox.router.RouterController
import com.progeo.toolbox.router.RouterFirmwareStore
import com.progeo.toolbox.router.RouterStore
import com.progeo.toolbox.router.RouterSync
import com.progeo.toolbox.router.nano.NanoRouterCheck
import com.progeo.toolbox.router.nano.NanoRouterSession
import com.progeo.toolbox.router.nano.NanoRouterStore
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/** The app's objects, built once per process on top of the [platform]. Screens get it through [LocalAppGraph]. */
class AppGraph(val platform: AppPlatform) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fs = platform.fileSystem
    private val files = platform.filesDir
    private val noBackup = platform.noBackupDir

    // Same file as Android's preferencesDataStore("settings") always used.
    val settings = SettingsRepository(files / "datastore" / "settings.preferences_pb")
    val publicKeys: PublicKeys = PublicKeys.parse(platform.firmwareKeysJson)

    /**
     * LUA_WLAN bundles and router firmware: every key except the M5 pipeline keys (`mstack-*`). Those sit
     * in the m5-stack CI, so they may only ever vouch for M5 releases.
     */
    val verifier = SignatureVerifier(PublicKeys(publicKeys.keys.filterKeys { !it.startsWith(M5_KEY_PREFIX) }))

    /** M5 releases (mstack channel): every key. */
    private val m5Verifier = SignatureVerifier(publicKeys)

    // No cookies: the backend authenticates with the bearer header only (API.md).
    private val http = platform.httpClient {
        // The backend answers its texts ("reason") in the app's language.
        defaultRequest { header(HttpHeaders.AcceptLanguage, Lang.code) }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 30_000
        }
    }

    /** Template for the profile editor when no bundle is on the phone yet. */
    val fallbackTemplate: String = BuildInfo.CONFIG_TEMPLATE
    private val fallback = ConfigTemplate.parse(fallbackTemplate)

    /** Field types from the built-in template, to read old dotted-path profiles. */
    val fieldKind: (String) -> FieldKind? = { path -> fallback.field(path)?.kind }

    val bundles = BundleStore(fs, files / "bundles")
    val channels = ChannelClient(http, verifier, fs, files / "channels")
    val sync = SyncRepository(settings, channels, bundles, fs, files / "downloads", BuildInfo.VERSION_CODE)

    // Same key alias as before the move to progeo-core: existing profiles stay readable.
    val profiles = ProfileStore(fs, files / "profiles.json", platform.secretCipher("profile-secrets"), fieldKind)
    val usb = platform.serialPorts
    val flash = FlashSession({ platform.keepAlive(BackgroundWork.FLASH) }, bundles, usb, settings)
    val boardReader = BoardConfigReader(usb, flash)

    // M5Stack with the MicroPython firmware: profiles from its config QR code, releases from the mstack channel.
    val m5Profiles = M5ProfileStore(fs, files / "m5-profiles.json", platform.secretCipher("profile-secrets"))
    val m5Firmware = M5FirmwareStore(http, m5Verifier, fs, files / "m5-firmware", BuildInfo.VERSION_CODE)
    val m5 = M5Session(appScope, usb, flash, m5Firmware, m5Profiles)

    /** Syncs the M5 releases with the current firmware base URL. */
    suspend fun syncM5(): Result<Unit> = m5Firmware.sync(settings.current().baseUrl)

    @Volatile
    var backendUrl: String = AppSettings.DEFAULT_BACKEND_URL
        private set
    val backend = BackendClient(
        baseUrl = { backendUrl },
        tokens = EncryptedTokenStore(noBackup / "backend-tokens.bin", platform.secretCipher("backend-tokens"), fs),
        http = http,
    )

    // Rx testers (ESP32-S3-Touch-LCD-3.49): profiles on the server (kind lcd349), written over USB.
    private val lcd349Cipher = platform.secretCipher("profile-secrets")
    val lcd349Profiles = Lcd349Profiles(fs, files / "lcd349-profiles.json", lcd349Cipher::encrypt, lcd349Cipher::decrypt, backend)
    val lcd349 = Lcd349Session(appScope, usb, lcd349Profiles)

    // Dragino PS-NB sensors: AT settings over the CP210x cable, protocol (with PINs) encrypted on the phone.
    private val draginoCipher = platform.secretCipher("dragino-protocol")
    val dragino = DraginoSession(
        appScope,
        usb,
        DraginoProtocol(fs, files / "dragino-protocol.json", draginoCipher::encrypt, draginoCipher::decrypt),
    ).also { sensors ->
        // One job at a time on the USB port.
        flash.portBusy = { m5.isActive || lcd349.isActive || sensors.isActive }
        m5.portBusy = { lcd349.isActive || sensors.isActive }
        lcd349.portBusy = { flash.isActive || m5.isActive || sensors.isActive }
        sensors.portBusy = { flash.isActive || m5.isActive || lcd349.isActive }
    }

    // Routers (DRAFT.md): records and outbox encrypted on the phone, firmware from the release server.
    private val routerCipher = platform.secretCipher("router-secrets")
    val routerStore = RouterStore(fs, noBackup / "routers.bin", routerCipher)
    val routerSync = RouterSync(routerStore, RouterBackend(backend), fs)
    val backup = BackupService(profiles, m5Profiles, routerStore)

    /** Photos of installations: kept on the phone, sent to the server (v1/flasher/photos/). */
    val photoStore = PhotoStore(fs, noBackup / "photos")
    val photoSync = PhotoSync(photoStore, backend)

    /** Sends the waiting photos now and, if that fails, once the phone is online. */
    fun uploadPhotos() {
        appScope.launch { if (!photoSync.flush()) platform.schedulePhotoUpload() }
    }

    /** What staff assigned to this user on the server: profiles and routers, loaded on their own. */
    val assigned = AssignedSync(backend, profiles, m5Profiles, routerSync)
    val router = RouterController(
        network = platform.routerNetwork,
        probes = platform.wifiProbes,
        keepAlive = platform::keepAlive,
        deviceName = platform.deviceName,
        scope = appScope,
        store = routerStore,
        sync = routerSync,
        backend = RouterBackend(backend),
        firmware = RouterFirmwareStore(http, verifier, fs, files / "router-firmware"),
        settings = settings,
        profiles = profiles,
        cipher = routerCipher,
        fs = fs,
        backupDir = noBackup / "router-backups",
    )

    /** TP-Link nano routers (TL-WR802N), known by their label: phone only for now. */
    val nanoRouters = NanoRouterStore(fs, noBackup / "nano-routers.bin", routerCipher)
    val nanoSession = NanoRouterSession(platform.routerNetwork, nanoRouters) { router.state.value.phase != Phase.IDLE }
    val nanoCheck = NanoRouterCheck(platform.routerNetwork, nanoRouters) { router.state.value.phase != Phase.IDLE || nanoSession.isOpen }

    init {
        appScope.launch { settings.settings.collect { backendUrl = it.backendUrl } }
    }

    /**
     * Loads the stores, then syncs: call once at app start. Offline the sync fails quietly and
     * the cache stays in use.
     */
    fun start() {
        appScope.launch {
            profiles.load()
            m5Profiles.load()
            lcd349Profiles.load()
            dragino.protocol.load()
            m5Firmware.loadCached()
            routerStore.load()
            photoStore.load()
            nanoRouters.load()
            router.firmware.loadCached()
            sync.loadCached()
            // The configurations assigned to this user: now (if logged in) and after each login.
            watchAssignments()
            sync.sync()
            syncM5()
            if (photoStore.pending.isNotEmpty()) uploadPhotos()
        }
    }

    /**
     * Checks the assignments now and after every login (another user may get other ones). Call
     * after the stores are loaded: the merge compares with what is on the phone.
     */
    fun watchAssignments() {
        appScope.launch {
            backend.state
                // The user while logged in (null: logged out) - a new login is a new value.
                .map { state -> (state as? AuthState.LoggedIn)?.let { it.username.orEmpty() } }
                .distinctUntilChanged()
                .filterNotNull()
                .collect { assigned.check() }
        }
    }

    /** The template of the newest bundle on the phone, else the built-in copy. */
    suspend fun currentTemplate(): ConfigTemplate {
        val newest = bundles.bundles.value.maxByOrNull { it.created ?: "" }
        val source = newest?.let { runCatching { bundles.load(it.id).template }.getOrNull() } ?: fallbackTemplate
        return ConfigTemplate.parse(source)
    }

    companion object {
        /** Key IDs of the M5 release pipeline (keys/firmware-signing.pub.json). */
        const val M5_KEY_PREFIX = "mstack-"
    }
}

/** The app graph for the screens; provided by the platform's entry point (MainActivity, MainViewController). */
val LocalAppGraph = staticCompositionLocalOf<AppGraph> { error("No AppGraph provided") }
