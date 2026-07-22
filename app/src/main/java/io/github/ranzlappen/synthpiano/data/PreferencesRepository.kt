package io.github.ranzlappen.synthpiano.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.ranzlappen.synthpiano.audio.Adsr
import io.github.ranzlappen.synthpiano.audio.ChorusSettings
import io.github.ranzlappen.synthpiano.audio.DelaySettings
import io.github.ranzlappen.synthpiano.audio.FilterSettings
import io.github.ranzlappen.synthpiano.audio.FxSettings
import io.github.ranzlappen.synthpiano.audio.LfoSettings
import io.github.ranzlappen.synthpiano.audio.ReverbSettings
import io.github.ranzlappen.synthpiano.audio.VoiceShaping
import io.github.ranzlappen.synthpiano.audio.Waveform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore(name = "synth_settings")

private object Keys {
    val WAVEFORM = stringPreferencesKey("waveform")
    val ATTACK = floatPreferencesKey("adsr_attack")
    val DECAY = floatPreferencesKey("adsr_decay")
    val SUSTAIN = floatPreferencesKey("adsr_sustain")
    val RELEASE = floatPreferencesKey("adsr_release")
    val MASTER_AMP = floatPreferencesKey("master_amp")
    val ADSR_CURVE = floatPreferencesKey("adsr_curve")
    val FILTER_CUTOFF = floatPreferencesKey("filter_cutoff_hz")
    val FILTER_RES = floatPreferencesKey("filter_resonance")
    val VEL_SENS = floatPreferencesKey("velocity_sensitivity")
    val GLIDE_SEC = floatPreferencesKey("glide_sec")
    val USER_PRESETS_JSON = stringPreferencesKey("user_presets_json")
    val LAST_PRESET_NAME = stringPreferencesKey("last_preset_name")
    val OCTAVE = intPreferencesKey("octave")
    val KEYBOARD_LEFT_C = intPreferencesKey("keyboard_left_c")
    val KEYMAP_JSON = stringPreferencesKey("keymap_json")
    val LAST_SCORE_URI = stringPreferencesKey("last_score_uri")
    val TEMPO_BPM = intPreferencesKey("tempo_bpm")
    val THEME_ACCENT = stringPreferencesKey("theme_accent")
    val CHORD_MOD_STICKY = stringPreferencesKey("chord_mod_sticky")
    val CHORD_INV_STICKY = stringPreferencesKey("chord_inv_sticky")
    val PIANO_ZOOM = floatPreferencesKey("piano_zoom")
    val PIANO_ZOOM_MAP = stringPreferencesKey("piano_zoom_map")
    val PIANO_SCROLL_X = intPreferencesKey("piano_scroll_x")
    val PIANO_SCROLL_X_MAP = stringPreferencesKey("piano_scroll_x_map")
    val MODIFIER_SCROLL_Y_MAP = stringPreferencesKey("modifier_scroll_y_map")
    val COMPOSER_EDITOR_W = floatPreferencesKey("composer_editor_weight")
    val COMPOSER_EDITOR_H = floatPreferencesKey("composer_editor_height")
    val KEYBOARD_LAYOUT_JSON = stringPreferencesKey("keyboard_layout_json")
    val USER_LAYOUTS_JSON = stringPreferencesKey("user_layouts_json")
    val HAS_SEEN_LAYOUT_ONBOARDING = booleanPreferencesKey("has_seen_layout_onboarding")
    val LANGUAGE_TAG = stringPreferencesKey("language_tag")
    val ADVANCED_EXPANDED = stringPreferencesKey("advanced_expanded_csv")
    val DJ_RECENT_JSON = stringPreferencesKey("dj_recent_json")
    val DRIVE = floatPreferencesKey("drive")
    val POLY_COMP = floatPreferencesKey("poly_compensation")
    val HEADROOM = floatPreferencesKey("headroom")
    val MAX_POLYPHONY = intPreferencesKey("max_polyphony")
    val FX_SPREAD = floatPreferencesKey("fx_stereo_spread")
    val FX_CHORUS_RATE = floatPreferencesKey("fx_chorus_rate_hz")
    val FX_CHORUS_DEPTH = floatPreferencesKey("fx_chorus_depth")
    val FX_CHORUS_WET = floatPreferencesKey("fx_chorus_wet")
    val FX_DELAY_TIME = floatPreferencesKey("fx_delay_time_sec")
    val FX_DELAY_FB = floatPreferencesKey("fx_delay_feedback")
    val FX_DELAY_WET = floatPreferencesKey("fx_delay_wet")
    val FX_DELAY_PINGPONG = booleanPreferencesKey("fx_delay_pingpong")
    val FX_REVERB_SIZE = floatPreferencesKey("fx_reverb_size")
    val FX_REVERB_DAMP = floatPreferencesKey("fx_reverb_damp")
    val FX_REVERB_WET = floatPreferencesKey("fx_reverb_wet")
    val LFO_RATE_HZ = floatPreferencesKey("lfo_rate_hz")
    val LFO_VIBRATO = floatPreferencesKey("lfo_vibrato_semis")
    val LFO_FILTER = floatPreferencesKey("lfo_filter_depth")
    val LFO_TREMOLO = floatPreferencesKey("lfo_tremolo_depth")
    val PITCH_BEND_RANGE = floatPreferencesKey("pitch_bend_range")
}

/**
 * DataStore-backed persistence for user-tunable settings.
 *
 * Reads expose Flows; writes are suspend functions. UI uses Compose's
 * collectAsState. Pre-flow snapshots are available via blockingSnapshot()
 * for code paths that can't suspend (HwKeyboardMapper init).
 */
class PreferencesRepository(private val context: Context) {

    val waveform: Flow<Waveform> =
        context.dataStore.data.map { prefs ->
            runCatching { Waveform.valueOf(prefs[Keys.WAVEFORM] ?: Waveform.SINE.name) }
                .getOrDefault(Waveform.SINE)
        }

    val adsr: Flow<Adsr> = context.dataStore.data.map { prefs ->
        Adsr(
            attackSec = prefs[Keys.ATTACK] ?: 0.005f,
            decaySec = prefs[Keys.DECAY] ?: 0.150f,
            sustain = prefs[Keys.SUSTAIN] ?: 0.700f,
            releaseSec = prefs[Keys.RELEASE] ?: 0.250f,
            curve = (prefs[Keys.ADSR_CURVE] ?: 0f).coerceIn(-1f, 1f),
        )
    }

    val masterAmp: Flow<Float> =
        context.dataStore.data.map { it[Keys.MASTER_AMP] ?: 0.7f }

    val filter: Flow<FilterSettings> = context.dataStore.data.map { prefs ->
        FilterSettings(
            cutoffHz = (prefs[Keys.FILTER_CUTOFF] ?: 18000f).coerceIn(20f, 20000f),
            resonance = (prefs[Keys.FILTER_RES] ?: 0f).coerceIn(0f, 1f),
        )
    }

    val voiceShaping: Flow<VoiceShaping> = context.dataStore.data.map { prefs ->
        VoiceShaping(
            velocitySensitivity = (prefs[Keys.VEL_SENS] ?: 1f).coerceIn(0f, 1f),
            glideSec = (prefs[Keys.GLIDE_SEC] ?: 0f).coerceIn(0f, 0.5f),
        )
    }

    val drive: Flow<Float> =
        context.dataStore.data.map { (it[Keys.DRIVE] ?: 0f).coerceIn(0f, 1f) }

    val polyComp: Flow<Float> =
        context.dataStore.data.map { (it[Keys.POLY_COMP] ?: 1f).coerceIn(0f, 1f) }

    val headroom: Flow<Float> =
        context.dataStore.data.map { (it[Keys.HEADROOM] ?: 1f).coerceIn(0.5f, 1.5f) }

    val maxPolyphony: Flow<Int> =
        context.dataStore.data.map { (it[Keys.MAX_POLYPHONY] ?: 16).coerceIn(1, 16) }

    /** Master FX bus (spread + chorus + delay + reverb). Defaults = bypass. */
    val fx: Flow<FxSettings> = context.dataStore.data.map { prefs ->
        FxSettings(
            stereoSpread = prefs[Keys.FX_SPREAD] ?: 0f,
            chorus = ChorusSettings(
                rateHz = prefs[Keys.FX_CHORUS_RATE] ?: 0.8f,
                depth = prefs[Keys.FX_CHORUS_DEPTH] ?: 0.35f,
                wet = prefs[Keys.FX_CHORUS_WET] ?: 0f,
            ),
            delay = DelaySettings(
                timeSec = prefs[Keys.FX_DELAY_TIME] ?: 0.3f,
                feedback = prefs[Keys.FX_DELAY_FB] ?: 0.35f,
                wet = prefs[Keys.FX_DELAY_WET] ?: 0f,
                pingPong = prefs[Keys.FX_DELAY_PINGPONG] ?: true,
            ),
            reverb = ReverbSettings(
                size = prefs[Keys.FX_REVERB_SIZE] ?: 0.5f,
                damp = prefs[Keys.FX_REVERB_DAMP] ?: 0.5f,
                wet = prefs[Keys.FX_REVERB_WET] ?: 0f,
            ),
        ).sanitized()
    }

    /** Engine-wide LFO (rate + per-target depths). Defaults = no modulation. */
    val lfo: Flow<LfoSettings> = context.dataStore.data.map { prefs ->
        LfoSettings(
            rateHz = prefs[Keys.LFO_RATE_HZ] ?: 5f,
            vibratoSemis = prefs[Keys.LFO_VIBRATO] ?: 0f,
            filterDepth = prefs[Keys.LFO_FILTER] ?: 0f,
            tremoloDepth = prefs[Keys.LFO_TREMOLO] ?: 0f,
        ).sanitized()
    }

    /** Pitch-bend wheel range in semitones. */
    val pitchBendRange: Flow<Float> =
        context.dataStore.data.map { (it[Keys.PITCH_BEND_RANGE] ?: 2f).coerceIn(1f, 24f) }

    val userPresetsJson: Flow<String?> =
        context.dataStore.data.map { it[Keys.USER_PRESETS_JSON] }

    val lastPresetName: Flow<String?> =
        context.dataStore.data.map { it[Keys.LAST_PRESET_NAME] }

    val octave: Flow<Int> =
        context.dataStore.data.map { it[Keys.OCTAVE] ?: 0 }

    /** MIDI note number of the leftmost C the piano keyboard should show. */
    val keyboardLeftC: Flow<Int> =
        context.dataStore.data.map { it[Keys.KEYBOARD_LEFT_C] ?: 48 }

    val keymapJson: Flow<String?> =
        context.dataStore.data.map { it[Keys.KEYMAP_JSON] }

    val lastScoreUri: Flow<String?> =
        context.dataStore.data.map { it[Keys.LAST_SCORE_URI] }

    /** Recently loaded DJ tracks, serialized as a JSON list (most recent first). */
    val djRecentJson: Flow<String?> =
        context.dataStore.data.map { it[Keys.DJ_RECENT_JSON] }

    val tempoBpm: Flow<Int> =
        context.dataStore.data.map { it[Keys.TEMPO_BPM] ?: 120 }

    val themeAccent: Flow<String> =
        context.dataStore.data.map { it[Keys.THEME_ACCENT] ?: "AURORA" }

    /** Sticky chord modifiers (LOCK row of the perform-tab modifier strip). */
    val chordModSticky: Flow<Set<ChordQuality>> =
        context.dataStore.data.map { parseChordModifierSet(it[Keys.CHORD_MOD_STICKY]) }

    /** Sticky chord inversion (LOCK row's inversion column). */
    val chordInvSticky: Flow<ChordInversion> =
        context.dataStore.data.map { prefs ->
            runCatching {
                ChordInversion.valueOf(prefs[Keys.CHORD_INV_STICKY] ?: ChordInversion.NONE.name)
            }.getOrDefault(ChordInversion.NONE)
        }

    /** Piano keyboard zoom factor (white-key width multiplier). Legacy global. */
    val pianoZoom: Flow<Float> =
        context.dataStore.data.map { (it[Keys.PIANO_ZOOM] ?: 1.0f).coerceIn(0.1f, 2.0f) }

    /**
     * Per-keyboard zoom factor. Each KeyboardPanel gets its own independently
     * persisted zoom keyed by [KeyboardPanel.id]. Falls back to the legacy
     * single-float [Keys.PIANO_ZOOM] for any panel not yet present in the new
     * map (preserves prior session for users on the default layout).
     */
    fun pianoZoomFor(panelId: String): Flow<Float> =
        context.dataStore.data.map { prefs ->
            val map = decodeZoomMap(prefs[Keys.PIANO_ZOOM_MAP])
            val v = map[panelId] ?: prefs[Keys.PIANO_ZOOM] ?: 1.0f
            v.coerceIn(0.1f, 2.0f)
        }

    /**
     * Per-keyboard horizontal scroll offset (px). Each KeyboardPanel gets its
     * own independently persisted scroll position keyed by [KeyboardPanel.id].
     * Falls back to the legacy single-int [Keys.PIANO_SCROLL_X] for any panel
     * not yet present in the new map (preserves prior session for users on
     * the default layout).
     */
    fun pianoScrollX(panelId: String): Flow<Int> =
        context.dataStore.data.map { prefs ->
            val map = decodeScrollMap(prefs[Keys.PIANO_SCROLL_X_MAP])
            val v = map[panelId] ?: prefs[Keys.PIANO_SCROLL_X] ?: 0
            v.coerceAtLeast(0)
        }

    /**
     * Per-modifier-pad vertical scroll offset (px). Each ModifierPanel gets
     * its own independently persisted scroll position keyed by
     * [ModifierPanel.id]. Defaults to 0 (no scroll) when absent.
     */
    fun modifierScrollY(padId: String): Flow<Int> =
        context.dataStore.data.map { prefs ->
            val map = decodeScrollMap(prefs[Keys.MODIFIER_SCROLL_Y_MAP])
            (map[padId] ?: 0).coerceAtLeast(0)
        }

    /** Composer editor pane weight in side-by-side layout (>=900dp). */
    val composerEditorWeight: Flow<Float> =
        context.dataStore.data.map { (it[Keys.COMPOSER_EDITOR_W] ?: 0.667f).coerceIn(0.2f, 0.85f) }

    /** Composer editor pane height (dp) in stacked layout (<900dp). */
    val composerEditorHeightDp: Flow<Float> =
        context.dataStore.data.map { (it[Keys.COMPOSER_EDITOR_H] ?: 600f).coerceIn(120f, 4000f) }

    /** Active on-screen keyboard layout (panels + positions). */
    val keyboardLayout: Flow<KeyboardLayout> =
        context.dataStore.data.map { prefs ->
            prefs[Keys.KEYBOARD_LAYOUT_JSON]
                ?.let(::parseKeyboardLayoutJson)
                ?: BuiltInLayouts.DEFAULT
        }

    /** JSON for the list of user-saved (named) layouts. */
    val userLayoutsJson: Flow<String?> =
        context.dataStore.data.map { it[Keys.USER_LAYOUTS_JSON] }

    /** Whether the first-launch layout onboarding dialog has been seen. */
    val hasSeenLayoutOnboarding: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.HAS_SEEN_LAYOUT_ONBOARDING] ?: false }

    /** User-selected language tag (e.g. "en", "de", "es", "fr") or null = follow system. */
    val languageTag: Flow<String?> =
        context.dataStore.data.map { it[Keys.LANGUAGE_TAG] }

    /** Set of card IDs whose "Advanced" section the user has opted to expand. */
    val advancedExpanded: Flow<Set<String>> =
        context.dataStore.data.map { prefs ->
            prefs[Keys.ADVANCED_EXPANDED]
                ?.split(',')
                ?.filter { it.isNotBlank() }
                ?.toSet()
                .orEmpty()
        }

    suspend fun setWaveform(w: Waveform) =
        edit { it[Keys.WAVEFORM] = w.name }

    suspend fun setAdsr(a: Adsr) = edit {
        it[Keys.ATTACK] = a.attackSec
        it[Keys.DECAY] = a.decaySec
        it[Keys.SUSTAIN] = a.sustain
        it[Keys.RELEASE] = a.releaseSec
        it[Keys.ADSR_CURVE] = a.curve
    }

    suspend fun setMasterAmp(v: Float) = edit { it[Keys.MASTER_AMP] = v }

    suspend fun setFilter(f: FilterSettings) = edit {
        it[Keys.FILTER_CUTOFF] = f.cutoffHz
        it[Keys.FILTER_RES] = f.resonance
    }

    suspend fun setVoiceShaping(s: VoiceShaping) = edit {
        it[Keys.VEL_SENS] = s.velocitySensitivity
        it[Keys.GLIDE_SEC] = s.glideSec
    }

    suspend fun setDrive(v: Float) = edit { it[Keys.DRIVE] = v.coerceIn(0f, 1f) }

    suspend fun setPolyComp(v: Float) = edit { it[Keys.POLY_COMP] = v.coerceIn(0f, 1f) }

    suspend fun setHeadroom(v: Float) = edit { it[Keys.HEADROOM] = v.coerceIn(0.5f, 1.5f) }

    suspend fun setMaxPolyphony(n: Int) = edit { it[Keys.MAX_POLYPHONY] = n.coerceIn(1, 16) }

    suspend fun setFx(fx: FxSettings) = edit {
        val safe = fx.sanitized()
        it[Keys.FX_SPREAD] = safe.stereoSpread
        it[Keys.FX_CHORUS_RATE] = safe.chorus.rateHz
        it[Keys.FX_CHORUS_DEPTH] = safe.chorus.depth
        it[Keys.FX_CHORUS_WET] = safe.chorus.wet
        it[Keys.FX_DELAY_TIME] = safe.delay.timeSec
        it[Keys.FX_DELAY_FB] = safe.delay.feedback
        it[Keys.FX_DELAY_WET] = safe.delay.wet
        it[Keys.FX_DELAY_PINGPONG] = safe.delay.pingPong
        it[Keys.FX_REVERB_SIZE] = safe.reverb.size
        it[Keys.FX_REVERB_DAMP] = safe.reverb.damp
        it[Keys.FX_REVERB_WET] = safe.reverb.wet
    }

    suspend fun setLfo(lfo: LfoSettings) = edit {
        val safe = lfo.sanitized()
        it[Keys.LFO_RATE_HZ] = safe.rateHz
        it[Keys.LFO_VIBRATO] = safe.vibratoSemis
        it[Keys.LFO_FILTER] = safe.filterDepth
        it[Keys.LFO_TREMOLO] = safe.tremoloDepth
    }

    suspend fun setPitchBendRange(semis: Float) =
        edit { it[Keys.PITCH_BEND_RANGE] = semis.coerceIn(1f, 24f) }

    suspend fun setUserPresetsJson(json: String) = edit { it[Keys.USER_PRESETS_JSON] = json }

    suspend fun setLastPresetName(name: String?) = edit {
        if (name == null) it.remove(Keys.LAST_PRESET_NAME) else it[Keys.LAST_PRESET_NAME] = name
    }

    suspend fun setOctave(v: Int) = edit { it[Keys.OCTAVE] = v }

    suspend fun setKeyboardLeftC(midi: Int) = edit { it[Keys.KEYBOARD_LEFT_C] = midi }

    suspend fun setKeymapJson(json: String) = edit { it[Keys.KEYMAP_JSON] = json }

    suspend fun setLastScoreUri(uri: String?) = edit {
        if (uri == null) it.remove(Keys.LAST_SCORE_URI) else it[Keys.LAST_SCORE_URI] = uri
    }

    suspend fun setTempoBpm(bpm: Int) = edit { it[Keys.TEMPO_BPM] = bpm.coerceIn(20, 300) }

    suspend fun setDjRecentJson(json: String) = edit { it[Keys.DJ_RECENT_JSON] = json }

    suspend fun setThemeAccent(name: String) = edit { it[Keys.THEME_ACCENT] = name }

    suspend fun setChordModSticky(s: Set<ChordQuality>) =
        edit { it[Keys.CHORD_MOD_STICKY] = s.toPrefString() }

    suspend fun setChordInvSticky(inv: ChordInversion) =
        edit { it[Keys.CHORD_INV_STICKY] = inv.name }

    suspend fun setPianoZoom(z: Float) =
        edit { it[Keys.PIANO_ZOOM] = z.coerceIn(0.1f, 2.0f) }

    /**
     * Persist the zoom for a single keyboard panel. Writes through the new
     * per-id map and clears the legacy single-float key on the first such
     * write so subsequent reads no longer fall back to it.
     */
    suspend fun setPianoZoom(panelId: String, z: Float) = edit { prefs ->
        val map = decodeZoomMap(prefs[Keys.PIANO_ZOOM_MAP]).toMutableMap()
        map[panelId] = z.coerceIn(0.1f, 2.0f)
        prefs[Keys.PIANO_ZOOM_MAP] = encodeZoomMap(map)
        prefs.remove(Keys.PIANO_ZOOM)
    }

    /**
     * Persist the horizontal scroll for a single keyboard panel. Writes
     * through the new per-id map and clears the legacy single-int key on
     * the first such write so subsequent reads no longer fall back to it.
     */
    suspend fun setPianoScrollX(panelId: String, px: Int) = edit { prefs ->
        val map = decodeScrollMap(prefs[Keys.PIANO_SCROLL_X_MAP]).toMutableMap()
        map[panelId] = px.coerceAtLeast(0)
        prefs[Keys.PIANO_SCROLL_X_MAP] = encodeScrollMap(map)
        prefs.remove(Keys.PIANO_SCROLL_X)
    }

    /** Persist the vertical scroll for a single modifier pad. */
    suspend fun setModifierScrollY(padId: String, px: Int) = edit { prefs ->
        val map = decodeScrollMap(prefs[Keys.MODIFIER_SCROLL_Y_MAP]).toMutableMap()
        map[padId] = px.coerceAtLeast(0)
        prefs[Keys.MODIFIER_SCROLL_Y_MAP] = encodeScrollMap(map)
    }

    /**
     * Drop scroll- and zoom-state entries whose owning panel/pad has been
     * removed from the active layout. Called from PerformTab whenever the
     * layout changes to keep the persisted maps from growing without bound.
     */
    suspend fun pruneScrollKeys(
        keepKeyboardIds: Set<String>,
        keepPadIds: Set<String>,
    ) = edit { prefs ->
        val kbMap = decodeScrollMap(prefs[Keys.PIANO_SCROLL_X_MAP])
            .filterKeys { it in keepKeyboardIds }
        if (kbMap.isEmpty()) prefs.remove(Keys.PIANO_SCROLL_X_MAP)
        else prefs[Keys.PIANO_SCROLL_X_MAP] = encodeScrollMap(kbMap)

        val padMap = decodeScrollMap(prefs[Keys.MODIFIER_SCROLL_Y_MAP])
            .filterKeys { it in keepPadIds }
        if (padMap.isEmpty()) prefs.remove(Keys.MODIFIER_SCROLL_Y_MAP)
        else prefs[Keys.MODIFIER_SCROLL_Y_MAP] = encodeScrollMap(padMap)

        val zoomMap = decodeZoomMap(prefs[Keys.PIANO_ZOOM_MAP])
            .filterKeys { it in keepKeyboardIds }
        if (zoomMap.isEmpty()) prefs.remove(Keys.PIANO_ZOOM_MAP)
        else prefs[Keys.PIANO_ZOOM_MAP] = encodeZoomMap(zoomMap)
    }

    suspend fun setComposerEditorWeight(w: Float) =
        edit { it[Keys.COMPOSER_EDITOR_W] = w.coerceIn(0.2f, 0.85f) }

    suspend fun setComposerEditorHeightDp(dp: Float) =
        edit { it[Keys.COMPOSER_EDITOR_H] = dp.coerceIn(120f, 4000f) }

    suspend fun setKeyboardLayout(layout: KeyboardLayout) = edit {
        it[Keys.KEYBOARD_LAYOUT_JSON] = layout.toJsonString()
    }

    suspend fun clearKeyboardLayout() = edit { it.remove(Keys.KEYBOARD_LAYOUT_JSON) }

    suspend fun setUserLayoutsJson(json: String) = edit { it[Keys.USER_LAYOUTS_JSON] = json }

    suspend fun setHasSeenLayoutOnboarding(v: Boolean) = edit {
        it[Keys.HAS_SEEN_LAYOUT_ONBOARDING] = v
    }

    suspend fun setLanguageTag(tag: String?) = edit {
        if (tag.isNullOrBlank()) it.remove(Keys.LANGUAGE_TAG) else it[Keys.LANGUAGE_TAG] = tag
    }

    /** Toggle one card's Advanced section persistence. */
    suspend fun setAdvancedExpanded(cardId: String, expanded: Boolean) = edit { prefs ->
        val current = prefs[Keys.ADVANCED_EXPANDED]
            ?.split(',')
            ?.filter { it.isNotBlank() }
            ?.toMutableSet()
            ?: mutableSetOf()
        if (expanded) current.add(cardId) else current.remove(cardId)
        if (current.isEmpty()) prefs.remove(Keys.ADVANCED_EXPANDED)
        else prefs[Keys.ADVANCED_EXPANDED] = current.joinToString(",")
    }

    /** Synchronous snapshot of the keymap JSON for non-suspending init paths. */
    fun blockingKeymapJson(): String? = runBlocking { keymapJson.first() }

    /** Synchronous snapshot of the language tag for use during Activity startup. */
    fun blockingLanguageTag(): String? = runBlocking { languageTag.first() }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit { prefs -> block(prefs) }
    }

    private fun decodeScrollMap(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { scrollMapJson.decodeFromString(scrollMapSerializer, raw) }
            .getOrDefault(emptyMap())
    }

    private fun encodeScrollMap(map: Map<String, Int>): String =
        scrollMapJson.encodeToString(scrollMapSerializer, map)

    private fun decodeZoomMap(raw: String?): Map<String, Float> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching { scrollMapJson.decodeFromString(zoomMapSerializer, raw) }
            .getOrDefault(emptyMap())
    }

    private fun encodeZoomMap(map: Map<String, Float>): String =
        scrollMapJson.encodeToString(zoomMapSerializer, map)

    /** Test/debug helper: erase everything. */
    suspend fun clear() {
        context.dataStore.edit { it.clear() }
    }

    @Suppress("unused")
    fun keysSnapshot(): Set<Preferences.Key<*>> = setOf(
        Keys.WAVEFORM, Keys.ATTACK, Keys.DECAY, Keys.SUSTAIN, Keys.RELEASE,
        Keys.MASTER_AMP, Keys.ADSR_CURVE, Keys.FILTER_CUTOFF, Keys.FILTER_RES,
        Keys.VEL_SENS, Keys.GLIDE_SEC, Keys.USER_PRESETS_JSON, Keys.LAST_PRESET_NAME,
        Keys.OCTAVE, Keys.KEYBOARD_LEFT_C, Keys.KEYMAP_JSON,
        Keys.LAST_SCORE_URI, Keys.TEMPO_BPM, Keys.THEME_ACCENT,
        Keys.CHORD_MOD_STICKY, Keys.CHORD_INV_STICKY, Keys.PIANO_ZOOM, Keys.PIANO_ZOOM_MAP,
        Keys.PIANO_SCROLL_X, Keys.PIANO_SCROLL_X_MAP, Keys.MODIFIER_SCROLL_Y_MAP,
        Keys.COMPOSER_EDITOR_W, Keys.COMPOSER_EDITOR_H,
        Keys.KEYBOARD_LAYOUT_JSON, Keys.USER_LAYOUTS_JSON,
        Keys.HAS_SEEN_LAYOUT_ONBOARDING, Keys.LANGUAGE_TAG,
        Keys.ADVANCED_EXPANDED,
        Keys.DRIVE, Keys.POLY_COMP, Keys.HEADROOM, Keys.MAX_POLYPHONY,
        Keys.FX_SPREAD, Keys.FX_CHORUS_RATE, Keys.FX_CHORUS_DEPTH, Keys.FX_CHORUS_WET,
        Keys.FX_DELAY_TIME, Keys.FX_DELAY_FB, Keys.FX_DELAY_WET, Keys.FX_DELAY_PINGPONG,
        Keys.FX_REVERB_SIZE, Keys.FX_REVERB_DAMP, Keys.FX_REVERB_WET,
    )
}

private val scrollMapJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = false
}

private val scrollMapSerializer = MapSerializer(String.serializer(), Int.serializer())
private val zoomMapSerializer = MapSerializer(String.serializer(), Float.serializer())
