package com.mahfuz.englishcompanion.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahfuz.englishcompanion.Bus
import com.mahfuz.englishcompanion.Engine
import com.mahfuz.englishcompanion.PronPhase
import com.mahfuz.englishcompanion.Pronunciation
import com.mahfuz.englishcompanion.R
import com.mahfuz.englishcompanion.WordMark

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PronounceScreen() {
    val ctx = LocalContext.current
    val prefs = Engine.prefs
    val v = Bus.statsVersion
    val lvl = prefs.pronLevel
    val (avg, tries) = remember7(v)
    val phase = Pronunciation.phase
    val sentence = Pronunciation.current
    val result = Pronunciation.result

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) Pronunciation.startRecording(ctx)
    }
    fun record() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            Pronunciation.startRecording(ctx)
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(Unit) { Pronunciation.ensureLoaded() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Pronunciation", color = C.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (tries > 0) "This week: average $avg · $tries tries" else "Read the sentence aloud. I'll check each word.",
                    color = C.Muted, fontSize = 13.sp
                )
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(C.Purple.copy(alpha = 0.18f))
                    .border(1.dp, C.Purple.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) { Text("Level: ${Pronunciation.levelName(lvl)} · auto", color = C.Purple, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
        }

        // Sentence card
        val shape = RoundedCornerShape(22.dp)
        Box(
            Modifier.fillMaxWidth().clip(shape)
                .background(Brush.linearGradient(listOf(Color(0xFF1E2F6B), Color(0xFF221A55), C.Card)))
                .border(1.dp, Color(0xFF4C74FF).copy(alpha = 0.5f), shape)
                .padding(18.dp)
        ) {
            when {
                phase == PronPhase.LOADING -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), color = C.Cyan, strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Making sentences for you…", color = C.Text, fontSize = 15.sp)
                }
                sentence == null -> Text(
                    if (Pronunciation.error.isNotBlank()) Pronunciation.error else "Tap Next to get a sentence.",
                    color = C.Text, fontSize = 15.sp
                )
                else -> Column {
                    if (sentence.focus.isNotBlank())
                        Text("🎯 Practise: ${sentence.focus}", color = C.Cyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    if (result != null) ColoredSentence(result.words) else
                        Text(sentence.text, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, lineHeight = 32.sp)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Chip("▶  Hear it") { Engine.speaker.speak(sentence.text) }
                        Chip("🐢  Slowly") { speakSlow(sentence.text) }
                    }
                }
            }
        }

        // Mic
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val recording = phase == PronPhase.RECORDING
            val checking = phase == PronPhase.CHECKING
            val pulse by animateFloatAsState(if (recording) 1f + Pronunciation.level * 0.35f else 1f, tween(100), label = "p")
            Box(
                Modifier.size((84 * pulse).dp).clip(CircleShape)
                    .background(Brush.radialGradient(if (recording) listOf(C.Orange, Color(0xFFB4501A)) else listOf(C.Blue, C.BlueDeep)))
                    .border(3.dp, if (recording) C.Orange else C.Cyan, CircleShape)
                    .clickable(enabled = sentence != null && !checking && phase != PronPhase.LOADING) {
                        if (recording) Pronunciation.stopRecording() else record()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (checking) CircularProgressIndicator(Modifier.size(32.dp), color = Color.White, strokeWidth = 3.dp)
                else Ico(if (recording) R.drawable.ic_stop else R.drawable.ic_mic, Color.White, 36.dp)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                when (phase) {
                    PronPhase.RECORDING -> "Listening… read the sentence, I'll stop when you finish"
                    PronPhase.CHECKING -> "Checking your pronunciation…"
                    PronPhase.RESULT -> "Tap to try again"
                    else -> "Tap and read aloud"
                },
                color = C.Muted, fontSize = 13.sp, textAlign = TextAlign.Center
            )
        }

        if (Pronunciation.error.isNotBlank() && sentence != null) {
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF3A1420))
                    .border(1.dp, C.Red.copy(alpha = 0.5f), RoundedCornerShape(12.dp)).padding(10.dp)
            ) { Text("⚠ " + Pronunciation.error, color = Color(0xFFFFB3B3), fontSize = 13.sp) }
        }

        // Result
        if (result != null) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ScoreRing(result.score)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(scoreLabel(result.score), color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            if (result.tip.isNotBlank()) Text(result.tip, color = C.Muted, fontSize = 13.sp)
                            if (result.levelChange > 0) Text("🎉 Level up: ${Pronunciation.levelName(lvl)}", color = C.Green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            if (result.levelChange < 0) Text("Level changed to ${Pronunciation.levelName(lvl)} to practise more", color = C.Orange, fontSize = 13.sp)
                        }
                    }
                    val problems = result.words.filter { it.status != "good" }
                    if (problems.isNotEmpty()) {
                        Text("Words to practise", color = C.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        problems.forEach { w ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(colorFor(w.status)))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(w.word, color = C.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                    if (w.tip.isNotBlank()) Text(w.tip, color = C.Muted, fontSize = 12.sp)
                                }
                                Box(
                                    Modifier.size(38.dp).clip(CircleShape).background(C.CardHi).clickable { speakSlow(w.word) },
                                    contentAlignment = Alignment.Center
                                ) { Ico(R.drawable.ic_volume, C.Cyan, 18.dp) }
                            }
                        }
                    } else {
                        Text("Every word was clear. 👏", color = C.Green, fontSize = 14.sp)
                    }
                    if (result.heard.isNotBlank())
                        Text("I heard: “${result.heard}”", color = C.Muted, fontSize = 12.sp)
                }
            }
        }

        // Actions
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton("Try again", C.CardHi, Modifier.weight(1f), enabled = result != null) { Pronunciation.retry() }
            ActionButton("Next sentence  →", C.Blue, Modifier.weight(1f),
                enabled = phase != PronPhase.LOADING && phase != PronPhase.RECORDING && phase != PronPhase.CHECKING) { Pronunciation.next() }
        }
        Text(
            "💡 Colours: green = clear · orange = a bit unclear · red = wrong or missing. Level changes by itself as you improve.",
            color = C.Muted, fontSize = 12.sp
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun remember7(v: Int): Pair<Int, Int> =
    androidx.compose.runtime.remember(v) { Engine.prefs.pronStats(7) }

private fun speakSlow(text: String) {
    val sp = Engine.speaker
    val normal = Engine.prefs.speechRate
    sp.setRate(0.7f)
    sp.speak(text)
    // the rate applies when speech is queued, so it's safe to restore right away for later speech
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ sp.setRate(normal) }, 300)
}

private fun colorFor(status: String) = when (status) {
    "good" -> C.Green
    "unclear" -> C.Orange
    else -> C.Red
}

private fun scoreLabel(s: Int) = when {
    s >= 90 -> "Excellent!"
    s >= 70 -> "Good job"
    s >= 50 -> "Getting there"
    else -> "Let's try again"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColoredSentence(words: List<WordMark>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        words.forEach { w ->
            val c = colorFor(w.status)
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(c.copy(alpha = 0.16f))
                    .border(1.dp, c.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) { Text(w.word, color = if (w.status == "good") Color.White else c, fontSize = 20.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun ScoreRing(score: Int) {
    val p by animateFloatAsState(score / 100f, tween(900), label = "score")
    val col = when { score >= 85 -> C.Green; score >= 60 -> C.Orange; else -> C.Red }
    Box(contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(78.dp)) {
            drawArc(C.Border, 0f, 360f, false, style = Stroke(8.dp.toPx()))
            drawArc(col, -90f, 360f * p, false, style = Stroke(8.dp.toPx(), cap = StrokeCap.Round))
        }
        Text("$score", color = C.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f))
            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 8.dp)
    ) { Text(text, color = Color.White, fontSize = 14.sp) }
}

@Composable
private fun ActionButton(text: String, bg: Color, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.height(50.dp).clip(RoundedCornerShape(16.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.35f))
            .border(1.dp, C.Border, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) { Text(text, color = if (enabled) Color.White else C.Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}
