package com.progeo.toolbox.platform

import com.progeo.core.security.SecretCipher
import com.progeo.toolbox.BuildInfo
import com.progeo.toolbox.router.RouterNetwork
import com.progeo.toolbox.router.wifi.WifiProbes
import com.progeo.toolbox.usb.SerialPorts
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import okio.FileSystem
import okio.Path
import kotlin.concurrent.Volatile

/**
 * What the app needs from Android or iOS. `:app` implements it for Android, `IosPlatform` for
 * iOS. Everything else (stores, sync, sessions, screens) is common code on top of it.
 */
interface AppPlatform {
    val fileSystem: FileSystem

    /** Private app files. */
    val filesDir: Path

    /** Private files that never leave the device (no cloud backup): tokens, router records. */
    val noBackupDir: Path

    /** Files the system may delete. */
    val cacheDir: Path

    /** The firmware signing keys (keys/firmware-signing.pub.json; Android debug builds may add test keys). */
    val firmwareKeysJson: String get() = BuildInfo.FIRMWARE_KEYS_JSON

    /** "Manufacturer model" of the phone, for reports. */
    val deviceName: String

    /** Encrypts secrets at rest with a key of this device (Android Keystore, iOS Keychain). */
    fun secretCipher(alias: String): SecretCipher

    /** An HTTP client for the internet (backend, release server), configured further by [block]. */
    fun httpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient

    /** USB serial adapters (none on iOS). */
    val serialPorts: SerialPorts

    /** The path to a router: its Wi-Fi or a cable. */
    val routerNetwork: RouterNetwork

    /** Pings and radio values for the Wi-Fi measurement. */
    val wifiProbes: WifiProbes

    /**
     * A long job started ([work]): keep the app running while it lasts (Android: foreground
     * service with a notification). The job's state flow tells the service when it ends.
     */
    fun keepAlive(work: BackgroundWork)

    /**
     * Photos wait for the server: send them once the phone is online, also if the app is closed
     * by then (Android: WorkManager job). Default: only while the app runs.
     */
    fun schedulePhotoUpload() {}
}

enum class BackgroundWork { FLASH, ROUTER }

/** Facts of the running build that only the platform knows. */
object AppBuild {
    /** A debug build: developer mode and demo states exist only there. */
    @Volatile
    var debug: Boolean = false
}
