package io.github.ranzlappen.synthpiano.midi

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the incremental MIDI byte-stream parser. Real hardware
 * exercises running status and message fragmentation constantly, so these
 * are the primary regression net for USB MIDI input.
 */
class MidiByteStreamParserTest {

    private class RecordingListener : MidiByteStreamParser.Listener {
        val events = mutableListOf<String>()
        override fun onNoteOn(channel: Int, note: Int, velocity: Int) {
            events += "on ch=$channel n=$note v=$velocity"
        }
        override fun onNoteOff(channel: Int, note: Int) {
            events += "off ch=$channel n=$note"
        }
        override fun onControlChange(channel: Int, controller: Int, value: Int) {
            events += "cc ch=$channel c=$controller v=$value"
        }
        override fun onChannelPressure(channel: Int, pressure: Int) {
            events += "pressure ch=$channel v=$pressure"
        }
        override fun onPitchBend(channel: Int, bend14: Int) {
            events += "bend ch=$channel v=$bend14"
        }
    }

    private fun feed(parser: MidiByteStreamParser, vararg bytes: Int) {
        val arr = ByteArray(bytes.size) { bytes[it].toByte() }
        parser.feed(arr, 0, arr.size)
    }

    @Test
    fun noteOnAndOff() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0x90, 0x3C, 0x64, 0x80, 0x3C, 0x40)
        assertEquals(listOf("on ch=0 n=60 v=100", "off ch=0 n=60"), listener.events)
    }

    @Test
    fun noteOnVelocityZeroIsNoteOff() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0x91, 0x3C, 0x00)
        assertEquals(listOf("off ch=1 n=60"), listener.events)
    }

    @Test
    fun runningStatusRun() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // One 0x90 status, then three note pairs without repeated status —
        // the standard idiom for fast chords from hardware keyboards.
        feed(parser, 0x90, 0x3C, 0x64, 0x3E, 0x50, 0x40, 0x45, 0x3C, 0x00)
        assertEquals(
            listOf(
                "on ch=0 n=60 v=100",
                "on ch=0 n=62 v=80",
                "on ch=0 n=64 v=69",
                "off ch=0 n=60",
            ),
            listener.events,
        )
    }

    @Test
    fun messageFragmentedAcrossCallbacks() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0x90, 0x3C)
        assertEquals(emptyList<String>(), listener.events)
        feed(parser, 0x64)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun runningStatusSurvivesCallbackBoundary() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0x90, 0x3C, 0x64)
        feed(parser, 0x3E, 0x50) // running status from the previous onSend
        assertEquals(listOf("on ch=0 n=60 v=100", "on ch=0 n=62 v=80"), listener.events)
    }

    @Test
    fun realTimeBytesAreTransparentMidMessage() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // MIDI clock (0xF8) interleaved between a note-on's data bytes must
        // not disturb framing or running status.
        feed(parser, 0x90, 0xF8, 0x3C, 0xF8, 0x64, 0xFE, 0x3E, 0x50)
        assertEquals(listOf("on ch=0 n=60 v=100", "on ch=0 n=62 v=80"), listener.events)
    }

    @Test
    fun sysExIsSwallowedIncludingAcrossCallbacks() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0xF0, 0x7E, 0x7F)
        feed(parser, 0x09, 0x01, 0xF7, 0x90, 0x3C, 0x64)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun statusByteTerminatesDanglingSysEx() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // Truncated SysEx (no 0xF7) followed by a channel message.
        feed(parser, 0xF0, 0x7E, 0x90, 0x3C, 0x64)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun systemCommonClearsRunningStatus() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // Song Select (0xF3) cancels running status; the data bytes after it
        // have no status to attach to and must be dropped, not misparsed.
        feed(parser, 0x90, 0x3C, 0x64, 0xF3, 0x05, 0x3E, 0x50)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun strayDataBytesWithoutStatusAreDropped() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0x3C, 0x64, 0x3E)
        assertEquals(emptyList<String>(), listener.events)
    }

    @Test
    fun controlChangeDispatch() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        feed(parser, 0xB0, 0x40, 0x7F, 0x0B, 0x33) // sustain on + expression, running status
        assertEquals(listOf("cc ch=0 c=64 v=127", "cc ch=0 c=11 v=51"), listener.events)
    }

    @Test
    fun channelPressureRunningStatus() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // 0xD0 takes one data byte; consecutive values reuse the status.
        feed(parser, 0xD2, 0x10, 0x20, 0x30)
        assertEquals(
            listOf("pressure ch=2 v=16", "pressure ch=2 v=32", "pressure ch=2 v=48"),
            listener.events,
        )
    }

    @Test
    fun pitchBendFourteenBitDecode() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // Center, min, max — max via running status.
        feed(parser, 0xE0, 0x00, 0x40, 0x00, 0x00, 0x7F, 0x7F)
        assertEquals(
            listOf("bend ch=0 v=8192", "bend ch=0 v=0", "bend ch=0 v=16383"),
            listener.events,
        )
    }

    @Test
    fun programChangeIsFramedButNotDispatched() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // 0xC0 takes exactly one data byte; the following note-on must parse.
        feed(parser, 0xC0, 0x05, 0x90, 0x3C, 0x64)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun polyAftertouchIsFramedButNotDispatched() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // 0xA0 takes two data bytes; framing must stay intact around it.
        feed(parser, 0xA0, 0x3C, 0x40, 0x90, 0x3C, 0x64)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }

    @Test
    fun offsetAndCountAreRespected() {
        val listener = RecordingListener()
        val parser = MidiByteStreamParser(listener)
        // android.media.midi hands us a sub-range of a larger buffer.
        val buf = byteArrayOf(0x00, 0x00, 0x90.toByte(), 0x3C, 0x64, 0x7F, 0x7F)
        parser.feed(buf, 2, 3)
        assertEquals(listOf("on ch=0 n=60 v=100"), listener.events)
    }
}
