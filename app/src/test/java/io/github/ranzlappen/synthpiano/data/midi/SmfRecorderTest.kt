package io.github.ranzlappen.synthpiano.data.midi

import io.github.ranzlappen.synthpiano.audio.ControlCaptureEvent
import io.github.ranzlappen.synthpiano.audio.NoteCaptureEvent
import io.github.ranzlappen.synthpiano.audio.NoteSource
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SmfRecorderTest {

    // Mirror SynthController's flow shape: replay=0 is what makes the
    // subscription timing matter.
    private fun noteFlow() = MutableSharedFlow<NoteCaptureEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private fun controlFlow() = MutableSharedFlow<ControlCaptureEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    @Test
    fun noteEmittedImmediatelyAfterStartIsCaptured() = runTest {
        val notes = noteFlow()
        val controls = controlFlow()
        val recorder = SmfRecorder(notes, controls, this)
        val file = File.createTempFile("smf-recorder-test", ".mid")
        file.deleteOnExit()

        recorder.start(file.absolutePath, bpm = 100)
        // Emit before the test scheduler has run anything: with replay=0
        // this is only captured if start() subscribed synchronously.
        val t0 = System.nanoTime()
        assertTrue(notes.tryEmit(NoteCaptureEvent(60, 0.8f, NoteSource.MIDI, on = true, tNanos = t0)))
        assertTrue(
            notes.tryEmit(
                NoteCaptureEvent(60, 0f, NoteSource.MIDI, on = false, tNanos = t0 + 500_000_000L),
            ),
        )
        testScheduler.advanceUntilIdle()

        val path = recorder.stop(title = "test")
        assertNotNull("recorder should write a file", path)
        val score = SmfReader.read(File(path!!).readBytes())
        assertEquals(1, score.notes.size)
        assertEquals(60, score.notes[0].midi)
        // 0.8 velocity → 101/127.
        assertEquals(101, score.notes[0].velocity)
        // 500 ms at 100 BPM = 5/6 quarter note.
        val expectedTicks = MidiTiming.microsToTicks(500_000L, 100, MidiTiming.DEFAULT_PPQ)
        assertEquals(expectedTicks.toLong(), score.notes[0].durationTicks.toLong())
    }

    @Test
    fun recordingBpmIsWrittenToTempoMap() = runTest {
        val notes = noteFlow()
        val recorder = SmfRecorder(notes, controlFlow(), this)
        val file = File.createTempFile("smf-recorder-bpm", ".mid")
        file.deleteOnExit()

        recorder.start(file.absolutePath, bpm = 90)
        val t0 = System.nanoTime()
        notes.tryEmit(NoteCaptureEvent(64, 1f, NoteSource.TOUCH, on = true, tNanos = t0))
        notes.tryEmit(NoteCaptureEvent(64, 0f, NoteSource.TOUCH, on = false, tNanos = t0 + 100_000_000L))
        testScheduler.advanceUntilIdle()

        val path = recorder.stop()
        assertNotNull(path)
        val score = SmfReader.read(File(path!!).readBytes())
        assertEquals(MidiTiming.bpmToMicrosPerQuarter(90), score.tempoMap.first().microsPerQuarter)
    }
}
