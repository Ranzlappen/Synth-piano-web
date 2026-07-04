package io.github.ranzlappen.synthpiano.midi

/**
 * Incremental MIDI 1.0 byte-stream parser.
 *
 * `android.media.midi` delivers raw bytes with no message framing: one
 * `onSend` may carry several messages, a single message may be split
 * across two callbacks, and hardware routinely uses running status
 * (consecutive same-type messages omit the status byte). This parser keeps
 * all of that state across [feed] calls and invokes [Listener] exactly
 * once per complete message.
 *
 * Dispatched: Note On/Off, Control Change, Channel Pressure, Pitch Bend.
 * Polyphonic aftertouch and Program Change are consumed (so the stream
 * stays framed) but not dispatched. System Real-Time bytes (0xF8..0xFF)
 * are transparent per the MIDI spec — they may arrive between the bytes
 * of another message without disturbing it. SysEx payloads are swallowed.
 *
 * Not thread-safe: each MidiReceiver owns its own parser instance.
 */
class MidiByteStreamParser(private val listener: Listener) {

    interface Listener {
        fun onNoteOn(channel: Int, note: Int, velocity: Int)
        fun onNoteOff(channel: Int, note: Int)
        fun onControlChange(channel: Int, controller: Int, value: Int)
        fun onChannelPressure(channel: Int, pressure: Int)

        /** [bend14] is the raw 14-bit value in 0..16383; 8192 = center. */
        fun onPitchBend(channel: Int, bend14: Int)
    }

    private var runningStatus = 0 // 0 = none
    private var data0 = 0
    private var haveData0 = false
    private var inSysEx = false

    fun feed(bytes: ByteArray, offset: Int, count: Int) {
        for (i in 0 until count) {
            val b = bytes[offset + i].toInt() and 0xFF
            when {
                b >= 0xF8 -> Unit // System Real-Time: transparent
                b == 0xF0 -> {
                    inSysEx = true
                    runningStatus = 0
                    haveData0 = false
                }
                b == 0xF7 -> inSysEx = false
                b >= 0xF1 -> {
                    // System Common terminates SysEx and clears running
                    // status. Their own data bytes then arrive with no
                    // status to attach to and are dropped — safe resync.
                    inSysEx = false
                    runningStatus = 0
                    haveData0 = false
                }
                b >= 0x80 -> {
                    // Channel status byte (also terminates a dangling SysEx).
                    inSysEx = false
                    runningStatus = b
                    haveData0 = false
                }
                else -> {
                    if (inSysEx) continue
                    val status = runningStatus
                    if (status == 0) continue // stray data byte
                    if ((status and 0xF0) == 0xC0 || (status and 0xF0) == 0xD0) {
                        dispatch(status, b, 0)
                    } else if (!haveData0) {
                        data0 = b
                        haveData0 = true
                    } else {
                        // Running status: keep runningStatus, reset the data
                        // counter so the next data byte starts a new message.
                        haveData0 = false
                        dispatch(status, data0, b)
                    }
                }
            }
        }
    }

    private fun dispatch(status: Int, d0: Int, d1: Int) {
        val channel = status and 0x0F
        when (status and 0xF0) {
            0x80 -> listener.onNoteOff(channel, d0)
            0x90 ->
                if (d1 == 0) listener.onNoteOff(channel, d0)
                else listener.onNoteOn(channel, d0, d1)
            0xB0 -> listener.onControlChange(channel, d0, d1)
            0xD0 -> listener.onChannelPressure(channel, d0)
            0xE0 -> listener.onPitchBend(channel, (d1 shl 7) or d0)
            // 0xA0 (poly aftertouch) and 0xC0 (program change): framed, not dispatched.
        }
    }
}
