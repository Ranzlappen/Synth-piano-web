package io.github.ranzlappen.synthpiano

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.ranzlappen.synthpiano.audio.SynthController
import io.github.ranzlappen.synthpiano.input.HwKeyboardMapper
import io.github.ranzlappen.synthpiano.midi.MidiManager
import io.github.ranzlappen.synthpiano.ui.SynthAppRoot
import io.github.ranzlappen.synthpiano.ui.settings.LocaleManager
import io.github.ranzlappen.synthpiano.ui.theme.SynthPianoTheme
import io.github.ranzlappen.synthpiano.ui.theme.ThemeAccent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Extends [AppCompatActivity] (not [androidx.activity.ComponentActivity])
 * so [androidx.appcompat.app.AppCompatDelegate.setApplicationLocales] can
 * apply per-app locales on API 26-32 via the AndroidX backfill. On API 33+
 * the system handles per-app language directly via the platform LocaleManager
 * and [androidx.appcompat.app.AppCompatDelegate.setApplicationLocales]
 * forwards to it.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var synth: SynthController
    private lateinit var midi: MidiManager
    private lateinit var hwKeys: HwKeyboardMapper

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply the persisted language tag before super so AppCompatDelegate
        // can install the right locale list before the activity recreates
        // its resources.
        LocaleManager.applyLocale(SynthApp.get().prefs.blockingLanguageTag())

        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val app = SynthApp.get()
        synth = app.synth
        midi = MidiManager(applicationContext, synth)
        hwKeys = HwKeyboardMapper(synth, app.prefs)

        // Hydrate engine state from persisted prefs before composing the UI,
        // so collectAsState observes the loaded values instead of the
        // SynthController defaults (which would otherwise overwrite prefs
        // via the LaunchedEffect persistence chain in SoundTab).
        runBlocking {
            val w = app.prefs.waveform.first()
            val a = app.prefs.adsr.first()
            val ma = app.prefs.masterAmp.first()
            val f = app.prefs.filter.first()
            val v = app.prefs.voiceShaping.first()
            synth.setWaveform(w)
            synth.setAdsr(a.attackSec, a.decaySec, a.sustain, a.releaseSec, a.curve)
            synth.setMasterAmp(ma)
            synth.setFilter(f.cutoffHz, f.resonance)
            synth.setVelocitySensitivity(v.velocitySensitivity)
            synth.setGlideSec(v.glideSec)
            synth.setDrive(app.prefs.drive.first())
            synth.setPolyCompensation(app.prefs.polyComp.first())
            synth.setHeadroom(app.prefs.headroom.first())
            synth.setMaxPolyphony(app.prefs.maxPolyphony.first())
            synth.setFx(app.prefs.fx.first())
            synth.setLfo(app.prefs.lfo.first())
            synth.setPitchBendRange(app.prefs.pitchBendRange.first())
        }

        setContent {
            val accentName by app.prefs.themeAccent.collectAsState(initial = "AURORA")
            val accent = ThemeAccent.fromName(accentName)
            SynthPianoTheme(accent = accent) {
                SynthAppRoot(
                    synth = synth,
                    prefs = app.prefs,
                    presets = app.presets,
                    layouts = app.layouts,
                    midi = midi,
                    hwKeys = hwKeys,
                )
            }
        }

        // Engine starts when the activity is in the foreground; it's paused
        // when backgrounded so we don't burn CPU/battery on the audio thread.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                synth.start()
                midi.attach()
                hwKeys.refreshFromPrefs()
            }
        }

        intent?.let(::handleIntent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.action == "android.hardware.usb.action.USB_DEVICE_ATTACHED") {
            midi.refreshDevices()
        }
    }

    override fun onPause() {
        super.onPause()
        synth.allNotesOff()
    }

    override fun onStop() {
        super.onStop()
        // DJ decks pause when the app is backgrounded; djOrNull() avoids
        // spinning up the engine just to pause nothing.
        SynthApp.get().djOrNull()?.pauseAll()
    }

    override fun onDestroy() {
        midi.detach()
        synth.stop()
        if (isFinishing) SynthApp.get().djOrNull()?.shutdown()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return hwKeys.dispatch(event) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return hwKeys.dispatch(event) || super.onKeyUp(keyCode, event)
    }
}
