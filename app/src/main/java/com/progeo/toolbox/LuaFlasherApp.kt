package com.progeo.toolbox

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.progeo.core.i18n.ProGeoLanguages
import com.progeo.core.security.SecretCipher
import com.progeo.toolbox.data.PhotoUploadWorker
import com.progeo.toolbox.data.SyncWorker
import com.progeo.toolbox.flash.FlashService
import com.progeo.toolbox.platform.AppBuild
import com.progeo.toolbox.platform.AppPlatform
import com.progeo.toolbox.platform.BackgroundWork
import com.progeo.toolbox.router.AndroidRouterNetwork
import com.progeo.toolbox.router.RouterService
import com.progeo.toolbox.router.wifi.AndroidWifiProbes
import com.progeo.toolbox.usb.UsbSerialManager
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.OkHttpClient
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** What only Android can do, for the common app in :shared. */
class AndroidPlatform(private val context: Context) : AppPlatform {
    override val fileSystem: FileSystem = FileSystem.SYSTEM
    override val filesDir = context.filesDir.toOkioPath()
    override val noBackupDir = context.noBackupFilesDir.toOkioPath()
    override val cacheDir = context.cacheDir.toOkioPath()

    // From keys/ via the build (FirmwareKeysTask): debug builds may carry test keys on top.
    override val firmwareKeysJson: String =
        context.assets.open("firmware-signing.pub.json").use { it.readBytes().decodeToString() }

    override val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"

    private val okHttp = OkHttpClient()

    override fun secretCipher(alias: String) = SecretCipher(alias)

    override fun httpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(OkHttp) {
        engine { preconfigured = okHttp }
        block()
    }

    override val serialPorts = UsbSerialManager(context)
    override val routerNetwork = AndroidRouterNetwork(context, okHttp)
    override val wifiProbes = AndroidWifiProbes(context)

    override fun keepAlive(work: BackgroundWork) {
        when (work) {
            BackgroundWork.FLASH -> ContextCompat.startForegroundService(context, Intent(context, FlashService::class.java))
            BackgroundWork.ROUTER -> RouterService.start(context)
        }
    }

    override fun schedulePhotoUpload() = PhotoUploadWorker.enqueue(context)
}

class LuaFlasherApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        AppBuild.debug = BuildConfig.DEBUG
        // The app speaks German and English; progeo-core's texts follow.
        ProGeoLanguages.offered = setOf(ProGeoLanguages.ENGLISH, ProGeoLanguages.GERMAN)
        graph = AppGraph(AndroidPlatform(this))
        graph.start()
        SyncWorker.schedule(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as LuaFlasherApp).graph
