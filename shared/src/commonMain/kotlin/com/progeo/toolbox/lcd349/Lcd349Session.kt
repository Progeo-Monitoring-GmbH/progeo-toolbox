package com.progeo.toolbox.lcd349

import com.progeo.lang.tr
import com.progeo.toolbox.core.FlasherException
import com.progeo.toolbox.core.lcd349.Lcd349DeviceInfo
import com.progeo.toolbox.core.lcd349.Lcd349Installer
import com.progeo.toolbox.core.lcd349.Lcd349Step
import com.progeo.toolbox.usb.SerialPorts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class Lcd349SessionState(
    val running: Boolean = false,
    val step: Lcd349Step? = null,
    val log: List<String> = emptyList(),
    /** The profile of the last job. */
    val profileId: String? = null,
    /** What the tester had before the job. */
    val before: Lcd349DeviceInfo? = null,
    /** What it reports after writing. */
    val after: Lcd349DeviceInfo? = null,
    val done: String? = null,
    val error: String? = null,
)

/**
 * Writes a tester profile to the Rx tester at the USB port, in the app scope so it survives leaving
 * the screen. Never runs while another job ([portBusy]: LUA flash, M5) holds the port.
 */
class Lcd349Session(
    private val scope: CoroutineScope,
    private val usb: SerialPorts,
    private val profiles: Lcd349Profiles,
) {
    private val _state = MutableStateFlow(Lcd349SessionState())
    val state: StateFlow<Lcd349SessionState> = _state.asStateFlow()
    private var job: Job? = null

    /** Another job holds the USB port. */
    var portBusy: () -> Boolean = { false }

    val isActive: Boolean get() = _state.value.running

    private fun log(line: String) = _state.update { it.copy(log = (it.log + line).takeLast(MAX_LOG)) }

    fun clear() {
        if (!isActive) _state.value = Lcd349SessionState()
    }

    fun start(profileId: String) {
        if (isActive) return
        _state.value = Lcd349SessionState(running = true, profileId = profileId)
        job = scope.launch {
            try {
                run(profileId)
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
                _state.update { it.copy(running = false, step = null) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private suspend fun run(profileId: String) {
        if (portBusy()) {
            throw FlasherException(
                tr(
                    "Another job holds the USB port. Finish or cancel it first.",
                    "Ein anderer Auftrag belegt den USB-Port. Schließ ihn erst ab oder brich ihn ab.",
                ),
            )
        }
        val profile = profiles.get(profileId) ?: throw FlasherException(tr("The profile is gone.", "Das Profil ist nicht mehr da."))
        val problems = profile.config.problems()
        if (problems.isNotEmpty()) throw FlasherException(problems.joinToString("; "))

        val device = usb.firstDevice()
        log("USB: ${device.label}")
        usb.requestPermission(device)
        val port = usb.open(device)
        try {
            val installer = Lcd349Installer(
                port,
                onStep = { s ->
                    _state.update { it.copy(step = s) }
                    log(s.label + "…")
                },
                onLog = ::log,
            )
            val before = installer.connect()
            _state.update { it.copy(before = before) }
            val after = installer.apply(profile.config)
            _state.update {
                it.copy(
                    after = after,
                    done = tr(
                        "Done: the tester has the settings of ${profile.name}. It keeps measuring; uploads use them right away.",
                        "Fertig: Das Prüfgerät hat die Einstellungen von ${profile.name}. Es misst weiter; Uploads nutzen sie sofort.",
                    ),
                )
            }
        } finally {
            port.close()
        }
    }

    companion object {
        private const val MAX_LOG = 300
    }
}
