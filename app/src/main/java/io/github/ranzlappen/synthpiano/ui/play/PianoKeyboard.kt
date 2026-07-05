package io.github.ranzlappen.synthpiano.ui.play

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.ranzlappen.synthpiano.audio.NoteSource
import io.github.ranzlappen.synthpiano.ui.theme.KeyBlack
import io.github.ranzlappen.synthpiano.ui.theme.KeyLabel
import io.github.ranzlappen.synthpiano.ui.theme.KeyWhite
import io.github.ranzlappen.synthpiano.ui.theme.SourceHwKey
import io.github.ranzlappen.synthpiano.ui.theme.SourceMidi
import io.github.ranzlappen.synthpiano.ui.theme.SourceScore
import io.github.ranzlappen.synthpiano.ui.theme.SourceTouch
import kotlin.math.max

/** Lowest white-key MIDI note rendered (A0). */
const val PIANO_FIRST_MIDI: Int = 21

/** Total white keys A0..C8 inclusive. */
const val PIANO_WHITE_KEY_COUNT: Int = 52

/** Width of one white key at 1.0× zoom, in dp. */
val PIANO_WHITE_KEY_DP: Dp = 56.dp

/** Zoom clamps for the +/- buttons in PerformTab. */
internal const val ZOOM_MIN = 0.1f
internal const val ZOOM_MAX = 2.0f

/** White-key pitch classes (C, D, E, F, G, A, B). */
private val WHITE_KEY_PCS: Set<Int> = setOf(0, 2, 4, 5, 7, 9, 11)

/**
 * Single source of truth for black-key placement, shared by the Canvas
 * drawing pass, the touch hit-test, and the [KeyboardNavigator] minimap.
 * Draw and hit-test MUST use these values so they can never drift apart.
 *
 * Offsets follow real piano grouping: C#/D# huddle inside the C-D-E
 * cluster (C# pulled left, D# pushed right) and F#/G#/A# spread across
 * the F-G-A-B cluster.
 */
internal object BlackKeyGeometry {
    /** Black-key width as a fraction of the white-key width. */
    const val WIDTH_FRACTION = 0.62f

    /** Black-key height as a fraction of the full keyboard height. */
    const val HEIGHT_FRACTION = 0.60f

    /**
     * Left edge of the black key for [pitchClass], as a fraction of the
     * white-key width measured from the left edge of the white key below
     * and left of it (C for C#, D for D#, F for F#, ...).
     */
    fun leftEdgeFraction(pitchClass: Int): Float = when (pitchClass) {
        1 -> 0.60f   // C#
        3 -> 0.72f   // D#
        6 -> 0.57f   // F#
        8 -> 0.66f   // G#
        10 -> 0.74f  // A#
        else -> 0.65f // Not a black-key pitch class; centered fallback.
    }
}

/**
 * Maps white-key column index -> MIDI note for a panel starting at
 * [firstMidi]. Works for any firstMidi (not just A0), so layout panels can
 * render arbitrary slices. Shared with [KeyboardNavigator] so the minimap's
 * black-key pattern matches the real keyboard.
 */
internal fun buildWhiteMidis(firstMidi: Int, whiteKeyCount: Int): IntArray {
    val out = IntArray(whiteKeyCount)
    var i = 0
    var m = firstMidi
    while (m < 128 && (m % 12) !in WHITE_KEY_PCS) m++
    while (i < whiteKeyCount && m < 128) {
        if ((m % 12) in WHITE_KEY_PCS) {
            out[i] = m
            i++
        }
        m++
    }
    // If firstMidi was high enough that we ran off the end, pad by repeating last.
    while (i < whiteKeyCount) { out[i] = out[(i - 1).coerceAtLeast(0)]; i++ }
    return out
}

/** A black key keyed to the white-key column on its left. */
private data class BlackKeyDef(val midi: Int, val leftWhiteIndex: Int)

// Rendering colors derived once at load; the per-frame draw loop only
// assembles Brushes from these (cheap) — no color math per key.
private val KeyWhiteTop = lerp(KeyWhite, Color.Black, 0.12f)
private val KeyBlackTop = lerp(KeyBlack, Color.White, 0.14f)
private val KeyBottomEdge = KeyLabel.copy(alpha = 0.45f)

/**
 * Multi-touch piano keyboard with per-source key coloring.
 * Renders a fixed-pitch, full-piano-range Canvas wrapped in a horizontal
 * scroll container so the user can pan from A0 to C8.
 *
 * Each pointer is mapped to one MIDI note; sliding between keys releases
 * the previous note and triggers the new one. Pressed keys color according
 * to which input device fired them. N-finger play is unrestricted — there
 * is no in-keyboard zoom gesture; zoom is driven by external buttons and
 * the [KeyboardNavigator] minimap.
 *
 * Note-on velocity is derived from WHERE the key is struck: near the key
 * top plays soft, near the bottom edge loud (mimics hammer leverage). If
 * the device reports a real pressure value in (0, 1) exclusive it is
 * blended in via max(); the common sentinel readings of exactly 0 or 1
 * are ignored.
 *
 * @param scrollState hoisted scroll state so the parent can derive the
 * leftmost visible C and persist scroll position.
 * @param heldBySource Map of pressed MIDI note → source for coloring.
 * @param zoom Current zoom factor (clamped to [ZOOM_MIN]..[ZOOM_MAX]).
 * @param onNoteOn invoked with the struck MIDI note and a velocity in
 * 0.05..1 computed from strike position (and pressure when available).
 */
@Composable
fun PianoKeyboard(
    modifier: Modifier = Modifier,
    scrollState: ScrollState,
    heldBySource: Map<Int, NoteSource>,
    zoom: Float,
    onNoteOn: (midi: Int, velocity: Float) -> Unit,
    onNoteOff: (Int) -> Unit,
    firstMidi: Int = PIANO_FIRST_MIDI,
    whiteKeyCount: Int = PIANO_WHITE_KEY_COUNT,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val pointerNotes = remember { mutableMapOf<Long, Int>() }
    var size by remember { mutableStateOf(IntSize.Zero) }

    // Forward latest note callbacks via rememberUpdatedState so the
    // long-lived pointerInput block always invokes the freshest closure
    // (which reads current sticky/held modifier sets in PerformTab).
    val currentOnNoteOn by rememberUpdatedState(onNoteOn)
    val currentOnNoteOff by rememberUpdatedState(onNoteOff)

    val effectiveKeyDp = PIANO_WHITE_KEY_DP * zoom.coerceIn(ZOOM_MIN, ZOOM_MAX)
    val totalWidthDp = effectiveKeyDp * whiteKeyCount

    // Build white/black key mappings for this panel's range.
    val whiteMidis = remember(firstMidi, whiteKeyCount) {
        buildWhiteMidis(firstMidi, whiteKeyCount)
    }
    val blackKeys: List<BlackKeyDef> = remember(whiteMidis) {
        val list = mutableListOf<BlackKeyDef>()
        for (idx in 0 until whiteMidis.size - 1) {
            if (whiteMidis[idx + 1] - whiteMidis[idx] == 2) {
                list += BlackKeyDef(midi = whiteMidis[idx] + 1, leftWhiteIndex = idx)
            }
        }
        list
    }

    fun whiteKeyIndexFromX(x: Float, w: Float): Int {
        val keyW = w / whiteKeyCount
        return (x / keyW).toInt().coerceIn(0, whiteKeyCount - 1)
    }

    fun midiAt(x: Float, y: Float, w: Float, h: Float): Int {
        val keyW = w / whiteKeyCount
        if (y < h * BlackKeyGeometry.HEIGHT_FRACTION) {
            val bw = keyW * BlackKeyGeometry.WIDTH_FRACTION
            for (bk in blackKeys) {
                val left = (bk.leftWhiteIndex +
                    BlackKeyGeometry.leftEdgeFraction(bk.midi % 12)) * keyW
                if (x >= left && x < left + bw) return bk.midi
            }
        }
        return whiteMidis[whiteKeyIndexFromX(x, w)]
    }

    /**
     * Strike velocity from vertical position within the struck key:
     * v = 0.35 + 0.65 * (y / keyHeight), clamped to 0.05..1, where
     * keyHeight is the black-key height for black keys and the full
     * white-key height otherwise. Real pressure readings in (0, 1)
     * exclusive are blended via max(); exact 0 / 1 readings (sentinels
     * on many devices) are ignored.
     */
    fun velocityAt(midi: Int, y: Float, h: Float, pressure: Float): Float {
        val isBlack = (midi % 12) !in WHITE_KEY_PCS
        val keyH = if (isBlack) h * BlackKeyGeometry.HEIGHT_FRACTION else h
        val vFromY = (0.35f + 0.65f * (y / keyH)).coerceIn(0.05f, 1f)
        return if (pressure > 0f && pressure < 1f) max(vFromY, pressure) else vFromY
    }

    Box(
        modifier = modifier
            .horizontalScroll(scrollState),
    ) {
        Box(
            modifier = Modifier
                .width(totalWidthDp)
                .fillMaxHeight()
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    keyboardPlayLoop(
                        onDown = { id, pos, pressure ->
                            val h = size.height.toFloat()
                            val midi = midiAt(pos.x, pos.y, size.width.toFloat(), h)
                            pointerNotes[id]?.let { currentOnNoteOff(it) }
                            pointerNotes[id] = midi
                            currentOnNoteOn(midi, velocityAt(midi, pos.y, h, pressure))
                        },
                        onMove = { id, pos, pressure ->
                            val h = size.height.toFloat()
                            val midi = midiAt(pos.x, pos.y, size.width.toFloat(), h)
                            val prev = pointerNotes[id]
                            if (prev != midi) {
                                prev?.let { currentOnNoteOff(it) }
                                pointerNotes[id] = midi
                                // Slide retrigger uses the same position-based
                                // velocity as a fresh strike.
                                currentOnNoteOn(midi, velocityAt(midi, pos.y, h, pressure))
                            }
                        },
                        onUp = { id ->
                            pointerNotes.remove(id)?.let { currentOnNoteOff(it) }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxHeight().width(totalWidthDp)) {
                val w = this.size.width
                val h = this.size.height
                val keyW = w / whiteKeyCount
                val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                val edgeH = 2.dp.toPx()

                // Brushes shared by every unpressed key are built once per
                // frame (all keys start at y = 0, so one canvas-space
                // gradient serves them all); only pressed keys allocate a
                // per-key gradient, and only while held.
                val whiteBrush = Brush.verticalGradient(
                    0f to KeyWhiteTop,
                    0.25f to KeyWhite,
                    1f to KeyWhite,
                    startY = 0f,
                    endY = h,
                )
                // Translucent dark overlay strongest at the top: gives
                // pressed white keys a slightly inset look on top of the
                // source-color highlight.
                val pressedInsetBrush = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.22f),
                    0.4f to Color.Transparent,
                    startY = 0f,
                    endY = h,
                )
                val outlineStroke = Stroke(width = 1f)

                // White keys.
                for (i in 0 until whiteKeyCount) {
                    val midi = whiteMidis[i]
                    val pressedColor = heldBySource[midi]?.let(::sourceColor)
                    val topLeft = Offset(i * keyW, 0f)
                    val keySize = Size(keyW, h)
                    if (pressedColor == null) {
                        drawRoundRect(
                            brush = whiteBrush,
                            topLeft = topLeft,
                            size = keySize,
                            cornerRadius = corner,
                        )
                    } else {
                        drawRoundRect(
                            color = pressedColor,
                            topLeft = topLeft,
                            size = keySize,
                            cornerRadius = corner,
                        )
                        drawRoundRect(
                            brush = pressedInsetBrush,
                            topLeft = topLeft,
                            size = keySize,
                            cornerRadius = corner,
                        )
                    }
                    // Thin darker bottom edge suggests key depth.
                    drawRect(
                        color = KeyBottomEdge,
                        topLeft = Offset(i * keyW, h - edgeH),
                        size = Size(keyW, edgeH),
                    )
                    drawRoundRect(
                        color = KeyLabel.copy(alpha = 0.35f),
                        topLeft = topLeft,
                        size = keySize,
                        cornerRadius = corner,
                        style = outlineStroke,
                    )
                    if ((midi % 12) == 0) {
                        val label = "C${(midi / 12) - 1}"
                        drawText(
                            textMeasurer = measurer,
                            text = AnnotatedString(label),
                            topLeft = Offset(i * keyW + 4f, h - with(density) { 18.sp.toPx() }),
                            style = TextStyle(color = KeyLabel, fontSize = 11.sp),
                        )
                    }
                }

                // Black keys: real piano grouping via BlackKeyGeometry (the
                // same helper the hit-test uses).
                val blackH = h * BlackKeyGeometry.HEIGHT_FRACTION
                val blackW = keyW * BlackKeyGeometry.WIDTH_FRACTION
                val blackBrush = Brush.verticalGradient(
                    0f to KeyBlackTop,
                    1f to KeyBlack,
                    startY = 0f,
                    endY = blackH,
                )
                for (bk in blackKeys) {
                    val xPos = (bk.leftWhiteIndex +
                        BlackKeyGeometry.leftEdgeFraction(bk.midi % 12)) * keyW
                    val pressedColor = heldBySource[bk.midi]?.let(::sourceColor)
                    // Pressed black keys render slightly taller + brighter.
                    val keyH = if (pressedColor != null) blackH * 1.04f else blackH
                    if (pressedColor == null) {
                        drawRoundRect(
                            brush = blackBrush,
                            topLeft = Offset(xPos, 0f),
                            size = Size(blackW, keyH),
                            cornerRadius = corner,
                        )
                    } else {
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                0f to lerp(pressedColor, Color.White, 0.25f),
                                1f to pressedColor,
                                startY = 0f,
                                endY = keyH,
                            ),
                            topLeft = Offset(xPos, 0f),
                            size = Size(blackW, keyH),
                            cornerRadius = corner,
                        )
                    }
                    // Subtle gloss highlight band near the top.
                    val glossInset = blackW * 0.12f
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.10f),
                        topLeft = Offset(xPos + glossInset, keyH * 0.05f),
                        size = Size(blackW - 2 * glossInset, keyH * 0.10f),
                        cornerRadius = corner,
                    )
                }
            }
        }
    }

}

private fun sourceColor(s: NoteSource): Color = when (s) {
    NoteSource.TOUCH -> SourceTouch
    NoteSource.MIDI -> SourceMidi
    NoteSource.SCORE -> SourceScore
    NoteSource.HW_KEYBOARD -> SourceHwKey
}

/**
 * Play-only multi-touch loop: every active pointer maps to one note.
 * No mode switching, so two-, three-, four-finger play all sustain.
 * Down/move callbacks also carry the pointer's raw pressure reading so
 * the caller can factor it into strike velocity.
 */
private suspend fun PointerInputScope.keyboardPlayLoop(
    onDown: (Long, Offset, Float) -> Unit,
    onMove: (Long, Offset, Float) -> Unit,
    onUp: (Long) -> Unit,
) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            for (change in event.changes) {
                handleChange(change, change.id.value, onDown, onMove, onUp)
            }
        }
    }
}

private fun handleChange(
    change: PointerInputChange,
    id: Long,
    onDown: (Long, Offset, Float) -> Unit,
    onMove: (Long, Offset, Float) -> Unit,
    onUp: (Long) -> Unit,
) {
    if (change.changedToDown()) {
        onDown(id, change.position, change.pressure)
        change.consume()
    } else if (change.changedToUp()) {
        onUp(id)
        change.consume()
    } else if (change.pressed) {
        onMove(id, change.position, change.pressure)
    }
}

private fun PointerInputChange.changedToDown(): Boolean =
    this.pressed && !this.previousPressed

private fun PointerInputChange.changedToUp(): Boolean =
    !this.pressed && this.previousPressed
