package io.github.ranzlappen.synthpiano.audio.dj

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** Result of decoding one track into a deck's native PCM buffer. */
sealed interface DecodeResult {
    data class Success(
        val sampleRate: Int,
        val channels: Int,
        val frames: Long,
        val durationMs: Long,
        /** Interleaved (min, max) pairs per overview bucket, values -1..1. */
        val waveform: FloatArray,
        val framesPerBucket: Long,
        val truncated: Boolean,
        /** Detected tempo at 0% pitch; null when no clear pulse was found. */
        val bpm: Float?,
    ) : DecodeResult

    data class Failure(val message: String) : DecodeResult
}

/**
 * Decodes any framework-supported audio file (mp3/aac/flac/ogg/wav…) into a
 * deck's native 16-bit PCM buffer via MediaExtractor + MediaCodec, streaming
 * chunks over JNI as they decode and folding a min/max waveform overview on
 * the fly. Runs entirely on [Dispatchers.IO]; cancellation-aware between
 * codec iterations. Errors surface as [DecodeResult.Failure] — never
 * swallowed.
 */
object TrackDecoder {

    /** Hard cap per deck (~132 MB at 48 kHz stereo): longer tracks truncate. */
    const val MAX_TRACK_SECONDS: Long = 12L * 60L

    /** Overview resolution for the waveform strip. */
    const val OVERVIEW_BUCKETS: Int = 2048

    private const val TAG = "TrackDecoder"
    private const val TIMEOUT_US = 10_000L

    suspend fun decode(
        context: Context,
        uri: Uri,
        deck: Int,
        native: DjNative,
        onProgress: (Float) -> Unit,
    ): DecodeResult = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                return@withContext DecodeResult.Failure("no audio track in file")
            }
            extractor.selectTrack(trackIndex)

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            val durationUs =
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION)
                else 0L

            // Duration metadata is an estimate (VBR mp3 lies); the native
            // buffer adds slack on top and drops overflow. No duration at
            // all → allocate the full cap.
            val capFrames = MAX_TRACK_SECONDS * sampleRate
            val estimatedFrames = if (durationUs > 0) {
                min(durationUs * sampleRate / 1_000_000L, capFrames)
            } else {
                capFrames
            }
            if (!native.beginLoad(deck, sampleRate, channels, estimatedFrames)) {
                return@withContext DecodeResult.Failure("could not allocate track buffer")
            }

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val waveform = FloatArray(2 * OVERVIEW_BUCKETS)
            val framesPerBucket = max(1L, estimatedFrames / OVERVIEW_BUCKETS)
            var bpmEstimator = BpmEstimator(sampleRate)
            var framesAppended = 0L
            var truncated = false
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = codec.outputFormat
                        val newSr = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val newCh = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                        if ((newSr != sampleRate || newCh != channels) && framesAppended == 0L) {
                            // Container metadata lied; restart the native
                            // buffer with the codec's actual output shape.
                            sampleRate = newSr
                            channels = newCh
                            bpmEstimator = BpmEstimator(sampleRate)
                            if (!native.beginLoad(deck, sampleRate, channels, estimatedFrames)) {
                                return@withContext DecodeResult.Failure(
                                    "could not allocate track buffer",
                                )
                            }
                        }
                    }
                    outIdx >= 0 -> {
                        if (info.size > 0 && framesAppended < capFrames) {
                            val outBuf = codec.getOutputBuffer(outIdx)!!
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shorts = ShortArray(info.size / 2)
                            outBuf.order(java.nio.ByteOrder.nativeOrder())
                                .asShortBuffer().get(shorts)
                            var frames = shorts.size / channels
                            if (framesAppended + frames > capFrames) {
                                frames = (capFrames - framesAppended).toInt()
                                truncated = true
                            }
                            if (frames > 0) {
                                native.appendPcm(deck, shorts, frames)
                                foldWaveform(
                                    waveform, shorts, frames, channels,
                                    framesAppended, framesPerBucket,
                                )
                                bpmEstimator.feed(shorts, frames, channels)
                                framesAppended += frames
                                onProgress(
                                    (framesAppended.toFloat() / estimatedFrames).coerceIn(0f, 1f),
                                )
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 ||
                            framesAppended >= capFrames
                        ) {
                            outputDone = true
                            truncated = truncated || framesAppended >= capFrames
                        }
                    }
                }
            }

            if (framesAppended <= 0L || !native.finishLoad(deck)) {
                return@withContext DecodeResult.Failure("decoder produced no audio")
            }
            Log.i(TAG, "Decoded $framesAppended frames @${sampleRate}Hz ch=$channels (uri=$uri)")
            DecodeResult.Success(
                sampleRate = sampleRate,
                channels = channels,
                frames = framesAppended,
                durationMs = framesAppended * 1000L / sampleRate,
                waveform = waveform,
                framesPerBucket = framesPerBucket,
                truncated = truncated,
                bpm = bpmEstimator.estimate(),
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "Decode failed for $uri", t)
            DecodeResult.Failure(t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Fold one decoded chunk into the min/max overview. Bucket layout is
     * [min0, max0, min1, max1, …]; samples are mono-folded.
     */
    fun foldWaveform(
        waveform: FloatArray,
        shorts: ShortArray,
        frames: Int,
        channels: Int,
        startFrame: Long,
        framesPerBucket: Long,
    ) {
        val buckets = waveform.size / 2
        for (f in 0 until frames) {
            val bucket = ((startFrame + f) / framesPerBucket).toInt()
            if (bucket >= buckets) return
            val base = f * channels
            var s = shorts[base].toFloat()
            if (channels == 2) s = (s + shorts[base + 1]) * 0.5f
            s /= 32768f
            val i = bucket * 2
            if (s < waveform[i]) waveform[i] = s
            if (s > waveform[i + 1]) waveform[i + 1] = s
        }
    }
}
