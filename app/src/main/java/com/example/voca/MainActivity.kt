package com.example.voca

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

// 화면 켜짐을 유지하다가, 아무 조작이 없으면 해제하는 시간 (분)
private const val IDLE_MINUTES = 20L
private const val KEEP_ON = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

data class Word(val en: String, val ko: String)

class Speaker(context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                ready = true
            }
        }
    }

    fun speak(text: String) {
        if (ready) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "word")
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                StudyScreen()
            }
        }
    }
}

@Composable
fun StudyScreen() {
    val context = LocalContext.current
    val window = (context as Activity).window
    val speaker = remember { Speaker(context) }

    val words = remember {
        mutableStateListOf(
            Word("apple", "사과"),
            Word("beautiful", "아름다운"),
            Word("library", "도서관"),
        )
    }
    var newEn by remember { mutableStateOf("") }
    var newKo by remember { mutableStateOf("") }

    var keepOn by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // 이 화면이 보이는 동안 화면 켜짐 유지, 화면을 떠나면 원래 설정으로 복귀
    DisposableEffect(Unit) {
        window.addFlags(KEEP_ON)
        onDispose {
            window.clearFlags(KEEP_ON)
            speaker.shutdown()
        }
    }

    // 10초마다 확인해서 20분 동안 조작이 없으면 해제
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            val idle = System.currentTimeMillis() - lastTouch
            if (keepOn && idle >= IDLE_MINUTES * 60_000) {
                window.clearFlags(KEEP_ON)
                keepOn = false
            }
        }
    }

    val onTouch: () -> Unit = {
        lastTouch = System.currentTimeMillis()
        if (!keepOn) {
            window.addFlags(KEEP_ON)
            keepOn = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(16.dp)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        onTouch()
                    }
                }
            },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("오늘의 단어", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            if (keepOn) "☀ 화면 켜짐 유지 중 (${IDLE_MINUTES}분 무조작 시 해제)"
            else "화면 켜짐 해제됨 · 터치하면 다시 유지돼요",
            fontSize = 13.sp
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newEn, onValueChange = { newEn = it },
                label = { Text("영단어") }, singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = newKo, onValueChange = { newKo = it },
                label = { Text("뜻") }, singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = {
                if (newEn.isNotBlank()) {
                    words.add(Word(newEn.trim(), newKo.trim()))
                    newEn = ""
                    newKo = ""
                }
            }) { Text("추가") }
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(words) { w ->
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(w.en, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            if (w.ko.isNotEmpty()) Text(w.ko, fontSize = 16.sp)
                        }
                        Button(onClick = { speaker.speak(w.en) }) { Text("🔊 듣기") }
                    }
                }
            }
        }
    }
}
