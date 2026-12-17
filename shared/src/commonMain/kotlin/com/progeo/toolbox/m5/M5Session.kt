package com.progeo.toolbox.m5

import com.progeo.lang.tr
import com.progeo.toolbox.core.FlasherException
import com.progeo.toolbox.core.m5.M5Config
import com.progeo.toolbox.core.m5.M5DeviceInfo
import com.progeo.toolbox.core.m5.M5Installer
import com.progeo.toolbox.core.m5.M5Step
import com.progeo.toolbox.flash.FlashSession
import com.progeo.toolbox.usb.SerialPorts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What to do with the connected M5. */
data class M5Job(
    /** Profile whose config.py is written; null = leave config.py as it is. */
    val profileId: String? = null,
    /** Release to install; null = keep the firmware. */
    val bundleId: String? = null,
    /** Also write /flash/main.py so the firmware starts at boot. */
    val autostart: Boolean = false,
    /** Write config.py even though the M5 has one for another device hash. */
    val overwriteOtherDevice: Boolean = false,
) {
    val readOnly: Boolean get() = profileId == null && bundleId == null
}

data class M5SessionState(
    val running: Boolean = false,
    val step: M5Step? = null,
    /** 0..1 while copying firmware. */
    val progress: Float? = null,
    val log: List<String> = emptyList(),
    /** What the M5 reported when the last job connected. */
    val device: M5DeviceInfo? = null,
    val done: String? = null,
    val error: String? = null,
    /** config.py on the M5 belongs to another device: ask before overwriting (hash on the M5, hash of the profile). */
    val otherDevice: Pair<String, String>? = null,
    /** Profile saved by the last job (read from the M5, or the backup of an overwritten config.py). */
    val savedProfileId: String? = null,
    /** The job that ran last, for Retry. */
    val lastJob: M5Job? = null,
)

/**
 * Runs one job at a time on the M5 at the USB port, in the app scope so it survives leaving the
 * screen. Owns the port for the whole job and never runs while a LUA flash job holds it (and vice
 * versa, via [isActive]). Always ends with a restart once connected, so the M5 goes back to work
 * even after a failed step (an interrupted firmware copy leaves the old firmware active).
 */
class M5Session(
    private val scope: CoroutineScope,
    private val usb: SerialPorts,
    private val flash: FlashSession,
    private val firmware: M5FirmwareStore,
    private val profiles: M5ProfileStore,
) {
    private val _state = MutableStateFlow(M5SessionState())
    val state: StateFlow<M5SessionState> = _state.asStateFlow()
    private var job: Job? = null

    val isActive: Boolean get() = _state.value.running

    /** Another job besides a LUA flash holds the USB port (the tester session). */
    var portBusy: () -> Boolean = { false }

    private fun log(line: String) = _state.update { it.copy(log = (it.log + line).takeLast(MAX_LOG)) }

    fun clear() {
        if (!isActive) _state.value = M5SessionState()
    }

    fun start(request: M5Job) {
        if (isActive) return
        _state.value = M5SessionState(running = true, lastJob = request)
        job = scope.launch {
            try {
                run(request)
            } catch (e: CancellationException) {
                _state.update { it.copy(error = tr("Cancelled.", "Abgebrochen.")) }
                throw e
            } catch (e: FlasherException) {
                log(tr("Error", "Fehler") + ": ${e.message}")
                _state.update { it.copy(error = e.userMessage) }
            } catch (e: Exception) {
                log(tr("Error", "Fehler") + ": $e")
                _state.update { it.copy(error = e.message ?: e::class.simpleName) }
            } finally {
                _state.update { it.copy(running = false, step = null, progress = null) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun run(request: M5Job) {
        if (flash.isActive || portBusy()) {
            throw FlasherException(
                tr(
                    "A flash job holds the USB port. Finish or cancel it first.",
                    "Ein Flash-Auftrag belegt den USB-Port. Schließ ihn erst ab oder brich ihn ab.",
                ),
            )
        }
        val profile = request.profileId?.let {
            profiles.get(it) ?: throw FlasherException(
                tr("The profile is gone. Scan the QR code again.", "Das Profil ist weg. Scann den QR-Code erneut."),
            )
        }
        // Open the release before touching the M5: a missing or damaged file fails here.
        val bundle = request.bundleId?.let { firmware.open(it) }

        val device = usb.firstDevice()
        log("USB: ${device.label}")
        usb.requestPermission(device)
        val port = usb.open(device)
        var connected = false
        var succeeded = false
        val installer = M5Installer(
            port,
            onStep = { s ->
                _state.update { it.copy(step = s) }
                log(s.label + "…")
            },
            onLog = ::log,
        )
        try {
            val info = installer.connect()
            connected = true
            _state.update { it.copy(device = info) }

            if (request.readOnly) {
                val text = info.configText ?: throw FlasherException(
                    tr(
                        "This M5 has no config.py yet. Scan its config QR code instead.",
                        "Dieser M5 hat noch keine config.py. Scann stattdessen seinen Konfigurations-QR-Code.",
                    ),
                )
                val config = try {
                    M5Config.parse(text)
                } catch (e: FlasherException) {
                    throw FlasherException(
                        tr(
                            "The M5's config.py could not be read: ${e.userMessage}",
                            "Die config.py des M5 konnte nicht gelesen werden: ${e.userMessage}",
                        ),
                    )
                }
                val saved = profiles.saveConfig(config, M5Source.DEVICE)
                _state.update {
                    it.copy(
                        savedProfileId = saved.id,
                        done = tr("Read config.py of ${saved.name}.", "config.py von ${saved.name} gelesen."),
                    )
                }
                succeeded = true
                return
            }

            if (profile != null) {
                val onDevice = info.deviceHash
                val wanted = profile.deviceHash
                if (onDevice != null && wanted != null && onDevice != wanted && !request.overwriteOtherDevice) {
                    _state.update { it.copy(otherDevice = onDevice to wanted) }
                    throw FlasherException(
                        tr(
                            "This M5 is configured as $onDevice, the profile is for $wanted. Nothing was changed.",
                            "Dieser M5 ist als $onDevice konfiguriert, das Profil ist für $wanted. Es wurde nichts geändert.",
                        ),
                    )
                }
            }

            if (bundle != null) {
                installer.installFirmware(bundle, request.autostart) { done, total ->
                    _state.update { it.copy(progress = done.toFloat() / total.coerceAtLeast(1)) }
                }
                _state.update { it.copy(progress = null) }
            }
            if (profile != null) {
                val previous = installer.writeConfig(profile.config)
                // Keep a different config.py that was overwritten as its own profile (it holds that device's token).
                previous?.let { text ->
                    runCatching { M5Config.parse(text) }.getOrNull()
                        ?.takeIf { it.deviceHash != null && it.deviceHash != profile.deviceHash && profiles.profiles.value.none { p -> p.name == it.deviceHash } }
                        ?.let { old ->
                            // The M5 is written already: a profile that cannot be stored must not fail the run.
                            runCatching { profiles.saveConfig(old, M5Source.DEVICE) }
                                .onSuccess { log(tr("Previous config.py kept as profile ${it.name}", "Bisherige config.py als Profil ${it.name} behalten")) }
                                .onFailure { log(
                                        tr(
                                            "Previous config.py (${old.deviceHash}) could NOT be kept: ${it.message}",
                                            "Bisherige config.py (${old.deviceHash}) konnte NICHT behalten werden: ${it.message}",
                                        ),
                                    ) }
                        }
                }
            }
            val what = listOfNotNull(
                bundle?.let { tr("firmware ${it.manifest.firmware}", "Firmware ${it.manifest.firmware}") },
                profile?.let { tr("config.py for ${it.name}", "config.py für ${it.name}") },
            ).joinToString(tr(" and ", " und "))
            _state.update {
                it.copy(
                    done = tr(
                        "Done: $what. The M5 restarts and goes back to work.",
                        "Fertig: $what. Der M5 startet neu und arbeitet weiter.",
                    ),
                )
            }
            succeeded = true
        } finally {
            // Once stopped, the firmware only runs again after a reset: always restart, also after an error.
            if (connected) {
                runCatching { if (succeeded) installer.restart() else installer.recoverAndRestart() }
                    .onSuccess { log(tr("Restarted.", "Neu gestartet.")) }
                    .onFailure { log(
                            tr(
                                "Restart failed: ${it.message}. Switch the M5 off and on.",
                                "Neustart fehlgeschlagen: ${it.message}. Schalte den M5 aus und wieder ein.",
                            ),
                        ) }
            }
            port.close()
        }
    }

    companion object {
        private const val MAX_LOG = 200
    }
}
