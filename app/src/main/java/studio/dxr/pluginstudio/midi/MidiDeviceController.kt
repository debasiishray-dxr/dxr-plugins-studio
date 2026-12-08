package studio.dxr.pluginstudio.midi

import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiDeviceStatus
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.dxr.pluginstudio.model.MidiDeviceUiInfo
import studio.dxr.pluginstudio.model.MidiNoteUtils

/**
 * Interfaces strictly with Android's native android.media.midi.MidiManager.
 * Discovers real USB, Bluetooth, and virtual MIDI input devices, reports actual hardware
 * connection state without simulation, and routes Note On / Note Off messages to the MIDI engine.
 */
class MidiDeviceController(
    context: Context,
    private val onNoteOn: (midiNote: Int, velocity: Int, channel: Int, source: String) -> Unit,
    private val onNoteOff: (midiNote: Int, channel: Int, source: String) -> Unit,
    private val onPitchBend: (normalizedBend: Float, channel: Int, source: String) -> Unit = { _, _, _ -> },
    private val onControlChange: (cc: Int, value: Int, channel: Int, source: String) -> Unit = { _, _, _, _ -> }
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hasMidiFeature: Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)
    private val midiManager: MidiManager? =
        if (hasMidiFeature) context.getSystemService(Context.MIDI_SERVICE) as? MidiManager else null

    private val _isSupported = MutableStateFlow(hasMidiFeature && midiManager != null)
    val isSupported: StateFlow<Boolean> = _isSupported.asStateFlow()

    private val _devices = MutableStateFlow<List<MidiDeviceUiInfo>>(emptyList())
    val devices: StateFlow<List<MidiDeviceUiInfo>> = _devices.asStateFlow()

    private val _lastMidiActivity = MutableStateFlow<String?>(null)
    val lastMidiActivity: StateFlow<String?> = _lastMidiActivity.asStateFlow()

    private val openDevices = mutableMapOf<Int, MidiDevice>()
    private val openPorts = mutableMapOf<Int, MidiOutputPort>()
    private val openErrors = mutableMapOf<Int, String>()
    private val deviceNames = mutableMapOf<Int, String>()

    private fun createReceiverForDevice(deviceName: String) = object : MidiReceiver() {
        private var runningStatus = 0

        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
            if (count <= 0) return
            var i = offset
            val end = offset + count
            while (i < end) {
                val raw = msg[i].toInt() and 0xFF
                val status = if (raw >= 0x80) {
                    if (raw < 0xF0) runningStatus = raw
                    i++
                    raw
                } else {
                    runningStatus
                }

                val command = status and 0xF0
                val channel = (status and 0x0F) + 1
                when (command) {
                    0x90 -> {
                        if (i + 1 < end) {
                            val note = msg[i].toInt() and 0x7F
                            val vel = msg[i + 1].toInt() and 0x7F
                            i += 2
                            if (vel > 0) {
                                _lastMidiActivity.value = "$deviceName · Note On ${MidiNoteUtils.noteName(note)} (vel $vel · ch $channel)"
                                onNoteOn(note, vel, channel, deviceName)
                            } else {
                                _lastMidiActivity.value = "$deviceName · Note Off ${MidiNoteUtils.noteName(note)} (ch $channel)"
                                onNoteOff(note, channel, deviceName)
                            }
                        } else break
                    }
                    0x80 -> {
                        if (i + 1 < end) {
                            val note = msg[i].toInt() and 0x7F
                            i += 2
                            _lastMidiActivity.value = "$deviceName · Note Off ${MidiNoteUtils.noteName(note)} (ch $channel)"
                            onNoteOff(note, channel, deviceName)
                        } else break
                    }
                    0xB0 -> {
                        // Control Change (e.g., CC#1 Modulation Wheel, CC#123 All Notes Off)
                        if (i + 1 < end) {
                            val cc = msg[i].toInt() and 0x7F
                            val value = msg[i + 1].toInt() and 0x7F
                            i += 2
                            _lastMidiActivity.value = "$deviceName · CC#$cc = $value (ch $channel)"
                            onControlChange(cc, value, channel, deviceName)
                        } else break
                    }
                    0xE0 -> {
                        // 14-bit Pitch Bend (LSB, MSB) centered at 8192 -> -1.0..+1.0
                        if (i + 1 < end) {
                            val lsb = msg[i].toInt() and 0x7F
                            val msb = msg[i + 1].toInt() and 0x7F
                            i += 2
                            val raw14 = (msb shl 7) or lsb
                            val normalized = ((raw14 - 8192) / 8192f).coerceIn(-1f, 1f)
                            _lastMidiActivity.value = "$deviceName · Pitch Bend ${String.format(java.util.Locale.US, "%+.2f", normalized)} (ch $channel)"
                            onPitchBend(normalized, channel, deviceName)
                        } else break
                    }
                    0xA0 -> i += 2
                    0xC0, 0xD0 -> i += 1
                    else -> {
                        if (raw < 0x80) i++
                    }
                }
            }
        }
    }

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            refreshDevices()
            connectDeviceIfOutput(device)
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            disconnectDevice(device.id)
            refreshDevices()
        }

        override fun onDeviceStatusChanged(status: MidiDeviceStatus) {
            refreshDevicesStateOnly()
        }
    }

    fun start() {
        val manager = midiManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.registerDeviceCallback(
                    MidiManager.TRANSPORT_MIDI_BYTE_STREAM,
                    { r -> mainHandler.post(r) },
                    deviceCallback
                )
            } else {
                @Suppress("DEPRECATION")
                manager.registerDeviceCallback(deviceCallback, mainHandler)
            }
            refreshDevices()
        } catch (_: Exception) {
        }
    }

    fun refreshDevices() {
        val manager = midiManager ?: return
        try {
            val rawInfos: List<MidiDeviceInfo> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList()
            } else {
                @Suppress("DEPRECATION")
                manager.devices.toList()
            }

            rawInfos.forEach { info ->
                if (!openDevices.containsKey(info.id) && info.outputPortCount > 0) {
                    connectDeviceIfOutput(info)
                }
            }

            _devices.value = rawInfos.map { info -> mapDeviceInfo(info) }
        } catch (_: Exception) {
            _devices.value = emptyList()
        }
    }

    private fun mapDeviceInfo(info: MidiDeviceInfo): MidiDeviceUiInfo {
        val props = info.properties
        val name = props.getString(MidiDeviceInfo.PROPERTY_NAME)
            ?: props.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: "MIDI Device #${info.id}"
        val mfg = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER) ?: "Generic MIDI"
        val transport = when (info.type) {
            MidiDeviceInfo.TYPE_USB -> "USB MIDI"
            MidiDeviceInfo.TYPE_BLUETOOTH -> "Bluetooth MIDI"
            MidiDeviceInfo.TYPE_VIRTUAL -> "Virtual MIDI"
            else -> "MIDI Device"
        }
        val connected = openPorts.containsKey(info.id)
        val statusText = when {
            connected -> "Connected · Receiving MIDI"
            openErrors.containsKey(info.id) -> "Error: ${openErrors[info.id]}"
            info.outputPortCount == 0 -> "Output Only (No MIDI Key Input)"
            else -> "Detected · Connecting..."
        }
        deviceNames[info.id] = name
        return MidiDeviceUiInfo(
            id = info.id,
            name = name,
            manufacturer = mfg,
            transportType = transport,
            inputPortCount = info.inputPortCount,
            outputPortCount = info.outputPortCount,
            isConnected = connected,
            connectionStatus = statusText
        )
    }

    private fun connectDeviceIfOutput(info: MidiDeviceInfo) {
        val manager = midiManager ?: return
        if (info.outputPortCount <= 0) return
        val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME)
            ?: info.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: "MIDI #${info.id}"

        manager.openDevice(info, { device ->
            if (device == null) {
                openErrors[info.id] = "Permission or device open failed"
                refreshDevicesStateOnly()
                return@openDevice
            }
            openErrors.remove(info.id)
            openDevices[info.id] = device
            try {
                // In Android MIDI API, a keyboard's outgoing MIDI messages arrive on its MidiOutputPort
                val outPort = device.openOutputPort(0)
                if (outPort != null) {
                    outPort.connect(createReceiverForDevice(name))
                    openPorts[info.id] = outPort
                } else {
                    openErrors[info.id] = "Port 0 busy"
                }
            } catch (e: Exception) {
                openErrors[info.id] = e.message ?: "Port open error"
            }
            refreshDevicesStateOnly()
        }, mainHandler)
    }

    private fun refreshDevicesStateOnly() {
        _devices.update { current ->
            current.map { dev ->
                val connected = openPorts.containsKey(dev.id)
                val statusText = when {
                    connected -> "Connected · Receiving MIDI"
                    openErrors.containsKey(dev.id) -> "Error: ${openErrors[dev.id]}"
                    dev.outputPortCount == 0 -> "Output Only (No MIDI Key Input)"
                    else -> "Detected"
                }
                dev.copy(isConnected = connected, connectionStatus = statusText)
            }
        }
    }

    private fun disconnectDevice(id: Int) {
        openErrors.remove(id)
        try {
            openPorts.remove(id)?.close()
            openDevices.remove(id)?.close()
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            midiManager?.unregisterDeviceCallback(deviceCallback)
        } catch (_: Exception) {
        }
        openPorts.keys.toList().forEach { disconnectDevice(it) }
    }
}
