package com.mahfuz.englishcompanion

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.sqrt

data class PronSentence(val text: String, val focus: String)
data class WordMark(val word: String, val status: String, val tip: String)
data class PronResult(
    val score: Int,
    val heard: String,
    val words: List<WordMark>,
    val tip: String,
    val levelChange: Int,
)

enum class PronPhase { IDLE, LOADING, READY, RECORDING, CHECKING, RESULT, ERROR }

/**
 * Pronunciation mode: the AI writes a sentence, you read it aloud, the AI judges each word.
 * Level goes up after 3 scores of 85+, down after 2 scores under 50.
 */
object Pronunciation {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val client = GeminiClient()

    var phase by mutableStateOf(PronPhase.IDLE)
        private set
    var current by mutableStateOf<PronSentence?>(null)
        private set
    var result by mutableStateOf<PronResult?>(null)
        private set
    var error by mutableStateOf("")
        private set
    var level by mutableFloatStateOf(0f)
        private set

    private val queue = ArrayList<PronSentence>()
    private val recent = ArrayList<String>()
    @Volatile private var recording = false
    @Volatile private var stopRequested = false
    private var pausedCompanion = false

    private fun ui(block: () -> Unit) = main.post(block)

    fun levelName(l: Int) = when (l) { 1 -> "Easy"; 2 -> "Medium"; else -> "Hard" }

    /** Show a sentence (loading new ones from the AI when the list runs out). */
    fun next() {
        result = null
        error = ""
        synchronized(queue) {
            if (queue.isNotEmpty()) {
                current = queue.removeAt(0)
                phase = PronPhase.READY
                if (queue.size < 2) loadMore(silent = true)
                return
            }
        }
        loadMore(silent = false)
    }

    fun ensureLoaded() {
        if (current == null && phase != PronPhase.LOADING) next()
    }

    private fun loadMore(silent: Boolean) {
        val key = Engine.prefs.apiKey
        if (key.isBlank()) { phase = PronPhase.ERROR; error = "Add your Gemini API key in Settings first."; return }
        if (!silent) phase = PronPhase.LOADING
        val lvl = Engine.prefs.pronLevel
        val avoid = synchronized(recent) { recent.takeLast(20).joinToString(" | ") }
        worker.execute {
            try {
                val sys = "You write short English sentences for pronunciation practice for a native Bangla (Bengali) speaker from Bangladesh. Return JSON only."
                val ask = """
Level: ${levelName(lvl)}.
Write 5 different natural, everyday English sentences that a person would really say.
- Easy: 5-8 words, common words.
- Medium: 8-12 words.
- Hard: 12-18 words, include harder words.
Each sentence must practise sounds that Bangla speakers often find hard, e.g.: v vs w/b (very, wine), th (think, this), z (zoo, busy), sh vs s (she, see), f vs ph, final consonant clusters (asked, texts, months), -ed endings, word stress (PHOtograph vs phoTOgraphy).
Do not reuse these sentences: $avoid
Return: {"sentences":[{"text":"...","focus":"2-4 words naming the sounds practised, e.g. v and w"}]}
""".trim()
                val j = client.callJson(key, Engine.prefs.model, sys,
                    JSONArray().put(JSONObject().put("text", ask)))
                val arr = j.optJSONArray("sentences") ?: JSONArray()
                val list = ArrayList<PronSentence>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optString("text").trim()
                    if (t.isNotEmpty()) list.add(PronSentence(t, o.optString("focus").trim()))
                }
                if (list.isEmpty()) throw IllegalStateException("The AI didn't send any sentences.")
                DebugLog.event("pron_sentences", "level" to lvl, "count" to list.size)
                ui {
                    synchronized(queue) { queue.addAll(list) }
                    if (!silent || current == null) {
                        synchronized(queue) { current = queue.removeAt(0) }
                        phase = PronPhase.READY
                    }
                }
            } catch (e: Exception) {
                DebugLog.event("error", "type" to "pron_sentences", "msg" to e.message)
                if (!silent) ui { phase = PronPhase.ERROR; error = friendly(e) }
            }
        }
    }

    // ---------- recording ----------
    fun startRecording(context: Context) {
        val s = current ?: return
        if (recording) return
        result = null; error = ""
        // the background companion uses the mic too: pause it while practising
        if (Bus.isRunning && !Engine.micPaused) { Engine.micPaused = true; pausedCompanion = true }
        recording = true
        stopRequested = false
        phase = PronPhase.RECORDING
        Thread({ record(context.applicationContext, s) }, "pron-mic").start()
    }

    fun stopRecording() { stopRequested = true }

    @SuppressLint("MissingPermission")
    private fun record(ctx: Context, s: PronSentence) {
        val rate = 16000
        val frame = ShortArray(SileroVad.FRAME)
        val out = ByteArrayOutputStream()
        val vad = SileroVad.create(ctx)
        var rec: AudioRecord? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192))
            if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("Microphone is busy or not allowed.")
            rec.startRecording()
            var heardVoice = false
            var silentMs = 0
            var totalMs = 0
            while (!stopRequested && totalMs < 15_000) {
                var n = 0
                while (n < frame.size) { val r = rec.read(frame, n, frame.size - n); if (r <= 0) break; n += r }
                if (n < frame.size) continue
                totalMs += 32
                val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
                var sum = 0.0
                for (i in 0 until n) { bb.putShort(frame[i]); sum += frame[i].toDouble() * frame[i] }
                out.write(bb.array())
                val rms = sqrt(sum / n)
                ui { level = (rms / 2500.0).toFloat().coerceIn(0f, 1f) }
                val voice = vad?.probability(frame)?.let { it > 0.5f } ?: (rms > 500)
                if (voice) { heardVoice = true; silentMs = 0 } else silentMs += 32
                // stop automatically 1.5 s after you finish reading
                if (heardVoice && silentMs > 1500) break
                if (!heardVoice && totalMs > 8000) break
            }
            rec.stop()
            ui { level = 0f }
            if (!heardVoice && !stopRequested) {
                finishRecording()
                ui { phase = PronPhase.READY; error = "I didn't hear anything. Tap the mic and read the sentence aloud." }
                return
            }
            evaluate(out.toByteArray(), s)
        } catch (e: Exception) {
            ui { phase = PronPhase.ERROR; error = friendly(e) }
        } finally {
            try { rec?.release() } catch (_: Exception) { }
            vad?.close()
            recording = false
            finishRecording()
        }
    }

    private fun finishRecording() {
        if (pausedCompanion) { pausedCompanion = false; ui { if (Bus.isRunning) Engine.micPaused = false } }
    }

    private fun evaluate(pcm: ByteArray, s: PronSentence) {
        ui { phase = PronPhase.CHECKING }
        val key = Engine.prefs.apiKey
        worker.execute {
            try {
                val audio = AudioCodec.encode(pcm)
                val sys = "You are a kind, accurate English pronunciation coach for a native Bangla (Bengali) speaker. You judge pronunciation only, not grammar. Return JSON only."
                val ask = """
Target sentence: "${s.text}"
The audio is the learner reading this sentence aloud. Compare it word by word.
Be fair to a Bangladeshi accent: mark a word "good" if a native English listener would understand it easily;
"unclear" if understandable but noticeably off (wrong vowel, v/w swap, th as d/t, z as j, missing final sound, wrong stress);
"wrong" if it sounds like a different word; "missing" if it was skipped.
For every word that is not "good", give a very short how-to-say tip (max 12 words), e.g. "very: touch top teeth to lower lip for v".
score = 0-100 for the whole sentence (90+ = clear and natural, 70-89 = good with a few issues, 50-69 = several unclear words, below 50 = hard to understand).
If the audio is silence or a different sentence, score 0 and say so in tip.
Return: {"heard":"what you heard","score":0,"words":[{"word":"...","status":"good|unclear|wrong|missing","tip":""}],"tip":"one short overall tip"}
""".trim()
                val parts = JSONArray()
                    .put(JSONObject().put("inlineData", JSONObject().put("mimeType", audio.mime)
                        .put("data", Base64.encodeToString(audio.bytes, Base64.NO_WRAP))))
                    .put(JSONObject().put("text", ask))
                val j = client.callJson(key, Engine.prefs.model, sys, parts)
                val score = j.optInt("score", 0).coerceIn(0, 100)
                val words = ArrayList<WordMark>()
                val arr = j.optJSONArray("words") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    words.add(WordMark(o.optString("word"), o.optString("status", "good").lowercase(), o.optString("tip")))
                }
                val change = Engine.prefs.addPronScore(score)
                synchronized(recent) { recent.add(s.text) }
                DebugLog.event("pron_result", "score" to score, "level" to Engine.prefs.pronLevel,
                    "sentence" to s.text, "heard" to DebugLog.text(j.optString("heard")),
                    "audio_kb" to audio.bytes.size / 1024, "took_ms" to client.timing.totalMs)
                val r = PronResult(score, j.optString("heard"), words, j.optString("tip"), change)
                ui {
                    result = r
                    phase = PronPhase.RESULT
                    Bus.statsChanged()
                }
                Cues.play(if (score >= 70) Cues.Cue.RESUMED else Cues.Cue.SENT)
            } catch (e: Exception) {
                DebugLog.event("error", "type" to "pron_eval", "msg" to e.message)
                ui { phase = PronPhase.ERROR; error = friendly(e) }
            }
        }
    }

    fun retry() { result = null; error = ""; if (current != null) phase = PronPhase.READY }

    /** Used only by the automatic screenshot test. */
    fun showDemo() {
        current = PronSentence("I think we should visit the village very soon.", "th, v and w")
        result = PronResult(
            78, "I tink we should wisit the village very soon.",
            listOf(
                WordMark("I", "good", ""), WordMark("think", "unclear", "think: tongue between teeth for th"),
                WordMark("we", "good", ""), WordMark("should", "good", ""),
                WordMark("visit", "wrong", "visit: top teeth on lower lip for v"),
                WordMark("the", "good", ""), WordMark("village", "good", ""),
                WordMark("very", "good", ""), WordMark("soon", "good", "")
            ),
            "Slow down on th and v sounds.", 0
        )
        phase = PronPhase.RESULT
    }

    private fun friendly(e: Exception): String = when (e) {
        is ApiException -> when (e.code) {
            429 -> "Free AI limit reached for now. Try again in a minute."
            400, 403 -> "Check your Gemini API key in Settings."
            else -> "AI error ${e.code}."
        }
        is java.net.UnknownHostException -> "No internet connection."
        is java.net.SocketTimeoutException -> "The AI took too long (slow internet?). Try again."
        else -> e.message ?: "Something went wrong."
    }
}
