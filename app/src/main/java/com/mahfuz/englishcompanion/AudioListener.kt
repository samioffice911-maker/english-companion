package com.mahfuz.englishcompanion

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Lets the screen's mic button control the listener: start now / send now. */
object MicControl {
    @Volatile var forceStart = false
    @Volatile var forceEnd = false
}

/**
 * Listens to the microphone, notices when the user starts and stops talking,
 * and hands each finished sentence (as WAV audio) to [onUtterance].
 * Audio is kept only in memory and thrown away after it is sent.
 *
 * Voice detection: the Silero neural network decides "is this a human voice?" (so fans, traffic and
 * hum are ignored); loudness is only used as a backup if the model can't load.
 */
class AudioListener(
    private val vad: SileroVad?,
    private val sensitivity: () -> Int,
    private val pauseMs: () -> Int,
    private val shouldIgnore: () -> Boolean,
    /** true when the earbud mic ("call" audio) is in use */
    private val callSource: () -> Boolean,
    /** true while the AI is speaking (and we are allowed to listen anyway) */
    private val aiSpeaking: () -> Boolean,
    /** called the moment the user starts talking (used to stop the AI mid-sentence) */
    private val onSpeechStart: () -> Unit,
    /** pcm, clip length (s), seconds of actual voice in it */
    private val onUtterance: (pcm: ByteArray, seconds: Float, voiced: Float) -> Unit
) {
    private val sampleRate = 16000
    private val frameSamples = SileroVad.FRAME   // 512 samples = 32 ms
    private val frameMs = 32
    private val maxMs = 12_000                // long clips are slow -> send every 12 s at most
    private val preRollFrames = 10            // keep ~320 ms before speech starts

    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "mic").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(1500)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val useCall = callSource()
        // VOICE_COMMUNICATION follows the Bluetooth call link and turns on the phone's echo/noise filters
        val source = if (useCall) MediaRecorder.AudioSource.VOICE_COMMUNICATION
                     else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val recorder = try {
            AudioRecord(
                source, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, frameSamples * 2 * 10)
            )
        } catch (e: Exception) {
            Bus.post(Kind.ERROR, "Cannot open microphone: ${e.message}")
            running = false
            return
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            Bus.post(Kind.ERROR, "Microphone is busy or not allowed.")
            recorder.release()
            running = false
            return
        }

        // Built-in noise filter, if the phone has one
        var ns: android.media.audiofx.NoiseSuppressor? = null
        try {
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                ns = android.media.audiofx.NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }
        } catch (_: Exception) { }
        vad?.reset()
        DebugLog.event("mic_open", "source" to (if (useCall) "earbud(call)" else "phone"),
            "noise_filter" to (ns != null), "voice_detector" to (if (vad != null) "silero" else "loudness"))

        val frame = ShortArray(frameSamples)
        val preRoll = ArrayDeque<ShortArray>()
        val speech = ByteArrayOutputStream()
        var noiseFloor = 150.0
        var speechLevel = 0.0
        var inSpeech = false
        var forced = false
        var recentLoud = 0                     // loud frames in the last 5 frames (approx.)
        var silentMs = 0
        var voicedMs = 0
        var totalMs = 0
        var frameCount = 0
        var peak = 0.0
        var startedWhileAi = false
        var lastProb = 0f

        recorder.startRecording()
        try {
            while (running) {
                var n = 0
                while (n < frameSamples && running) {
                    val r = recorder.read(frame, n, frameSamples - n)
                    if (r <= 0) break
                    n += r
                }
                if (n < frameSamples) continue
                frameCount++

                val rms = rms(frame, n)
                if (frameCount % 3 == 0) Bus.level(min(1f, (rms / 2500.0).toFloat()))

                // While the companion itself is talking, don't listen (avoids hearing itself)
                if (shouldIgnore()) {
                    if (inSpeech) { speech.reset(); inSpeech = false; Bus.capturing(false) }
                    preRoll.clear(); recentLoud = 0
                    MicControl.forceStart = false; MicControl.forceEnd = false
                    continue
                }

                val minLevel = when (sensitivity()) { 0 -> 900.0; 2 -> 250.0; else -> 450.0 }
                // Neural voice check (Silero). Sensitivity = how sure it must be that it's a voice.
                val prob = try { vad?.probability(frame) } catch (e: Exception) { null }
                if (prob != null) lastProb = prob
                val voiceThreshold = when (sensitivity()) { 0 -> 0.75f; 2 -> 0.4f; else -> 0.55f }
                // a very quiet sound is never a voice talking to us
                val audible = rms > (if (prob != null) minLevel * 0.3 else 0.0)

                if (!inSpeech) {
                    // Learn the background noise: drop quickly, rise slowly
                    noiseFloor = if (rms < noiseFloor) noiseFloor * 0.9 + rms * 0.1
                                 else noiseFloor * 0.995 + rms * 0.005
                    noiseFloor = max(noiseFloor, 40.0)

                    preRoll.addLast(frame.copyOf(n))
                    if (preRoll.size > preRollFrames) preRoll.removeFirst()

                    val startThreshold = max(minLevel, noiseFloor * 3.0)
                    val voice = if (prob != null) (prob >= voiceThreshold && audible) else rms > startThreshold
                    recentLoud = if (voice) min(recentLoud + 1, 5) else max(recentLoud - 1, 0)

                    // every ~15 s write the background noise level to the log
                    if (frameCount % 470 == 0) DebugLog.event("mic_stats", "noise_floor" to noiseFloor.toInt(),
                        "min_level" to minLevel.toInt(), "voice_prob" to lastProb)

                    val tapped = MicControl.forceStart
                    // While the AI talks, need a bit more evidence that it's really the user
                    val needed = if (aiSpeaking()) 3 else 2
                    if (recentLoud >= needed || tapped) {
                        MicControl.forceStart = false
                        MicControl.forceEnd = false
                        inSpeech = true
                        forced = tapped
                        speech.reset()
                        preRoll.forEach { writeShorts(speech, it, it.size) }
                        preRoll.clear()
                        silentMs = 0
                        voicedMs = if (tapped) 0 else 64
                        totalMs = 0
                        speechLevel = max(rms, minLevel)
                        peak = rms
                        startedWhileAi = aiSpeaking()
                        DebugLog.event("speech_start", "tapped" to tapped, "rms" to rms.toInt(), "voice_prob" to prob,
                            "noise_floor" to noiseFloor.toInt(), "threshold" to startThreshold.toInt(),
                            "ai_speaking" to startedWhileAi)
                        onSpeechStart()
                        Bus.capturing(true)
                        Bus.status("Hearing you… (tap mic when done)")
                    }
                } else {
                    writeShorts(speech, frame, n)
                    totalMs += frameMs
                    if (rms > peak) peak = rms

                    // End threshold follows both the noise and how loud the user is speaking
                    val endThreshold = maxOf(minLevel * 0.5, noiseFloor * 2.0, speechLevel * 0.15)
                    // with Silero: still a voice if probability stays above a lower bar (hysteresis)
                    val stillVoice = if (prob != null) (prob >= voiceThreshold - 0.2f && audible) else rms > endThreshold
                    if (stillVoice) {
                        silentMs = 0
                        voicedMs += frameMs
                        speechLevel = speechLevel * 0.95 + rms * 0.05
                    } else {
                        silentMs += frameMs
                    }

                    val tapEnd = MicControl.forceEnd
                    // When the user tapped to start, wait a little longer for silence
                    val pause = if (forced) pauseMs() + 600 else pauseMs()
                    if (tapEnd || silentMs >= pause || totalMs >= maxMs) {
                        MicControl.forceEnd = false
                        inSpeech = false
                        recentLoud = 0
                        Bus.capturing(false)
                        val reason = when { tapEnd -> "tap"; totalMs >= maxMs -> "max_length"; else -> "silence" }
                        val keep = voicedMs >= 300 || (tapEnd && totalMs >= 600)
                        DebugLog.event("speech_end", "reason" to reason, "total_ms" to totalMs, "voiced_ms" to voicedMs,
                            "peak" to peak.toInt(), "speech_level" to speechLevel.toInt(),
                            "noise_floor" to noiseFloor.toInt(), "kept" to keep, "started_while_ai" to startedWhileAi)
                        if (keep) {
                            val pcm = trimTrailingSilence(speech.toByteArray(), if (tapEnd) 0 else silentMs)
                            onUtterance(pcm, pcm.size / (sampleRate * 2f), voicedMs / 1000f)
                        } else {
                            Bus.status("Listening…")
                        }
                        speech.reset()
                        // a long, continuous speaker: keep listening straight away
                        if (totalMs >= maxMs && !tapEnd) MicControl.forceStart = true
                    }
                }
            }
        } finally {
            try { recorder.stop() } catch (_: Exception) { }
            try { ns?.release() } catch (_: Exception) { }
            recorder.release()
            Bus.level(0f)
            Bus.capturing(false)
        }
    }

    /** Cut most of the silence at the end so less audio is uploaded (keep 250 ms). */
    private fun trimTrailingSilence(pcm: ByteArray, silentMs: Int): ByteArray {
        val cutMs = silentMs - 250
        if (cutMs <= 0) return pcm
        val cutBytes = (cutMs * sampleRate / 1000) * 2
        val keep = pcm.size - cutBytes
        return if (keep > sampleRate) pcm.copyOf(keep) else pcm
    }

    private fun rms(buf: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        return sqrt(sum / n)
    }

    private fun writeShorts(out: ByteArrayOutputStream, data: ShortArray, n: Int) {
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) bb.putShort(data[i])
        out.write(bb.array(), 0, n * 2)
    }
}
