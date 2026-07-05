package io.github.ranzlappen.synthpiano.data

import io.github.ranzlappen.synthpiano.audio.Waveform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Locks in backward compatibility of the preset JSON schema: user presets
 * saved before the FX bus existed must load with all FX fields at their
 * bypass defaults, and the new schema must round-trip.
 */
class SoundPresetCompatTest {

    /** Verbatim shape of a user preset saved before the FX fields existed. */
    private val preFxJson = """
        [{"name":"My Lead","waveform":"SAW","attack":0.01,"decay":0.2,
          "sustain":0.7,"release":0.18,"curve":0.3,"cutoffHz":5200.0,
          "resonance":0.55,"velocitySensitivity":0.8,"glideSec":0.04,
          "masterAmp":0.55,"polyCompensation":1.0,"drive":0.2,"builtin":false}]
    """.trimIndent()

    @Test
    fun preFxPresetJsonLoadsWithBypassDefaults() {
        val list = SoundPreset.json.decodeFromString(SoundPreset.listSerializer, preFxJson)
        assertEquals(1, list.size)
        val p = list[0]
        assertEquals("My Lead", p.name)
        assertEquals(Waveform.SAW, p.waveform)
        assertEquals(0.2f, p.drive)
        // FX fields must land on their bypass defaults.
        assertEquals(0f, p.stereoSpread)
        assertEquals(0f, p.chorusWet)
        assertEquals(0f, p.delayWet)
        assertEquals(0f, p.reverbWet)
        assertEquals(1f, p.headroom)
        assertEquals(16, p.maxPolyphony)
        // And the resolved FxSettings is a bit-exact bypass.
        val fx = p.fx()
        assertEquals(0f, fx.stereoSpread)
        assertEquals(0f, fx.chorus.wet)
        assertEquals(0f, fx.delay.wet)
        assertEquals(0f, fx.reverb.wet)
    }

    @Test
    fun fxFieldsRoundTripThroughJson() {
        val original = SoundPreset(
            name = "Wide Pad",
            waveform = Waveform.TRIANGLE,
            stereoSpread = 0.6f,
            chorusRate = 0.4f, chorusDepth = 0.5f, chorusWet = 0.3f,
            delayTime = 0.45f, delayFeedback = 0.4f, delayWet = 0.2f, delayPingPong = false,
            reverbSize = 0.8f, reverbDamp = 0.35f, reverbWet = 0.4f,
            headroom = 0.9f, maxPolyphony = 8,
        )
        val json = SoundPreset.json.encodeToString(
            SoundPreset.listSerializer, listOf(original),
        )
        val decoded = SoundPreset.json.decodeFromString(SoundPreset.listSerializer, json)[0]
        assertEquals(original, decoded)
    }

    @Test
    fun builtInPresetsStayInEngineRanges() {
        for (p in BuiltInPresets.all) {
            assertTrue("${p.name} spread", p.stereoSpread in 0f..1f)
            assertTrue("${p.name} chorus rate", p.chorusRate in 0.05f..3f)
            assertTrue("${p.name} chorus wet", p.chorusWet in 0f..1f)
            assertTrue("${p.name} delay time", p.delayTime in 0.05f..1f)
            assertTrue("${p.name} delay fb", p.delayFeedback in 0f..0.9f)
            assertTrue("${p.name} delay wet", p.delayWet in 0f..1f)
            assertTrue("${p.name} reverb wet", p.reverbWet in 0f..1f)
            assertTrue("${p.name} headroom", p.headroom in 0.5f..1.5f)
            assertTrue("${p.name} polyphony", p.maxPolyphony in 1..16)
        }
    }
}
