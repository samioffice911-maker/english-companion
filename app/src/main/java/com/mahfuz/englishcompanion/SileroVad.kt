package com.mahfuz.englishcompanion

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Silero VAD: a small neural network that tells human speech apart from noise
 * (fans, traffic, music hum). Runs fully on the phone, ~1 ms per 32 ms of audio.
 * Model: silero_vad.onnx (MIT licence, via github.com/gkonovalov/android-vad).
 */
class SileroVad private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession
) : AutoCloseable {

    private var h = FloatArray(128)
    private var c = FloatArray(128)

    /** Speech probability 0..1 for exactly [FRAME] samples of 16 kHz mono audio. */
    fun probability(frame: ShortArray): Float {
        val input = FloatArray(FRAME) { i -> if (i < frame.size) frame[i] / 32767f else 0f }
        val tensors = mapOf(
            "input" to OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, FRAME.toLong())),
            "sr" to OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16000L)), longArrayOf(1)),
            "h" to OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(2, 1, 64)),
            "c" to OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(2, 1, 64)),
        )
        try {
            session.run(tensors).use { result ->
                @Suppress("UNCHECKED_CAST")
                val out = result.get(0).value as Array<FloatArray>
                (result.get(1).value as? Array<Array<FloatArray>>)?.let { h = flatten(it) }
                (result.get(2).value as? Array<Array<FloatArray>>)?.let { c = flatten(it) }
                return out[0][0]
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    /** Forget what was heard before (call when a new listening session starts). */
    fun reset() {
        h = FloatArray(128); c = FloatArray(128)
    }

    private fun flatten(a: Array<Array<FloatArray>>): FloatArray {
        val out = FloatArray(128)
        var k = 0
        for (x in a) for (y in x) for (v in y) { if (k < out.size) out[k++] = v }
        return out
    }

    override fun close() {
        try { session.close() } catch (_: Exception) { }
    }

    companion object {
        const val FRAME = 512          // 32 ms at 16 kHz

        /** Returns null if the model can't be loaded (the app then falls back to loudness detection). */
        fun create(context: Context): SileroVad? = try {
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val bytes = context.assets.open("silero_vad.onnx").use { it.readBytes() }
            SileroVad(env, env.createSession(bytes, opts)).also {
                android.util.Log.i("EnglishCompanion", "SILERO_VAD_LOADED")
            }
        } catch (e: Throwable) {
            android.util.Log.e("EnglishCompanion", "SILERO_VAD_FAILED: ${e.message}")
            DebugLog.event("vad_load_failed", "msg" to e.message)
            null
        }
    }
}
