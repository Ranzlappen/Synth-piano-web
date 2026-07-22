package io.github.ranzlappen.synthpiano.midi

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper
import io.github.ranzlappen.synthpiano.audio.NoteSource
import io.github.ranzlappen.synthpiano.audio.SynthController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.pow

/**
 * Connects to any USB MIDI device exposed via android.media.midi and
 * forwards Note On / Note Off / All Notes Off to [SynthController].
 *
 * [attach] is idempotent — call it from your activity's STARTED state.
 * [detach] releases all open MIDI ports and devices.
 */
class MidiManager(
    private val context: Context,
    private val synth: SynthController,
) {
    private val sysManager: MidiManager? =
        context.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val handler = Handler(Looper.getMainLooper())

    private val openDevices = mutableListOf<MidiDevice>()
    private val openPorts = mutableListOf<MidiOutputPort>()

    private val _connectedDeviceNames = MutableStateFlow<List<String>>(emptyList())
    val connectedDeviceNames: StateFlow<List<String>> = _connectedDeviceNames.asStateFlow()

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) { handler.post { connect(device) } }
        override fun onDeviceRemoved(device: MidiDeviceInfo) { handler.post { refreshDevices() } }
    }

    fun attach() {
        val mgr = sysManager ?: return
        // Get a snapshot of currently attached devices.
        for (info in mgr.devices) connect(info)
        @Suppress("DEPRECATION")
        mgr.registerDeviceCallback(deviceCallback, handler)
    }

    fun detach() {
        sysManager?.unregisterDeviceCallback(deviceCallback)
        for (p in openPorts) try { p.close() } catch (_: Throwable) {}
        openPorts.clear()
        for (d in openDevices) try { d.close() } catch (_: Throwable) {}
        openDevices.clear()
        _connectedDeviceNames.value = emptyList()
    }

    fun refreshDevices() {
        val mgr = sysManager ?: return
        for (p in openPorts) try { p.close() } catch (_: Throwable) {}
        for (d in openDevices) try { d.close() } catch (_: Throwable) {}
        openPorts.clear()
        openDevices.clear()
        _connectedDeviceNames.value = emptyList()
        for (info in mgr.devices) connect(info)
    }

    private fun connect(info: MidiDeviceInfo) {
        val mgr = sysManager ?: return
        if (info.outputPortCount == 0) return  // we only care about devices that send to us
        mgr.openDevice(info, { device ->
            if (device == null) return@openDevice
            handler.post {
                openDevices.add(device)
                val output = device.openOutputPort(0) ?: return@post
                output.connect(SynthMidiReceiver(synth))
                openPorts.add(output)
                val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device"
                _connectedDeviceNames.value = _connectedDeviceNames.value + name
            }
        }, handler)
    }
}

/**
 * Feeds raw MIDI bytes through a stateful [MidiByteStreamParser] (running
 * status and messages split across onSend callbacks are handled there) and
 * maps complete messages onto the synth. The channel nibble is ignored —
 * the engine is mono-timbral, so all channels merge.
 */
private class SynthMidiReceiver(private val synth: SynthController) : MidiReceiver() {
    private val parser = MidiByteStreamParser(object : MidiByteStreamParser.Listener {
        override fun onNoteOn(channel: Int, note: Int, velocity: Int) {
            synth.noteOn(note, velocity / 127f, NoteSource.MIDI)
        }

        override fun onNoteOff(channel: Int, note: Int) {
            synth.noteOff(note)
        }

        override fun onControlChange(channel: Int, controller: Int, value: Int) {
            when (controller) {
                1 -> synth.setModWheel(value / 127f, NoteSource.MIDI)
                7 -> synth.setMasterAmp(value / 127f)
                11 -> synth.setExpression(value / 127f, NoteSource.MIDI)
                64 -> synth.setSustainPedal(value >= 64, NoteSource.MIDI)
                // CC#71/74 are the GM2 "sound controller" pair most hardware
                // maps to its filter knobs: 74 = cutoff (brightness),
                // 71 = resonance (timbre). Cutoff follows the Sound tab's
                // log taper so a hardware knob and the on-screen slider
                // travel the same curve.
                71 -> synth.setFilter(synth.filter.value.cutoffHz, value / 127f)
                74 -> {
                    val hz = 50f * (18_000f / 50f).pow(value / 127f)
                    synth.setFilter(hz, synth.filter.value.resonance)
                }
                // 120 = All Sound Off, 123 = All Notes Off. The engine has a
                // single panic path, which is the right behavior for both.
                120, 123 -> synth.allNotesOff()
                // Other CCs are ignored at the engine layer today.
            }
        }

        override fun onChannelPressure(channel: Int, pressure: Int) {
            synth.setChannelPressure(pressure / 127f, NoteSource.MIDI)
        }

        override fun onPitchBend(channel: Int, bend14: Int) {
            synth.setPitchBend((bend14 - 8192) / 8192f, NoteSource.MIDI)
        }
    })

    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
        parser.feed(msg, offset, count)
    }
}
