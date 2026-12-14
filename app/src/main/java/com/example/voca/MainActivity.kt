package com.example.voca

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale

// 학습 화면에서 화면 켜짐을 유지하다가, 아무 조작이 없으면 해제하는 시간 (분)
private const val IDLE_MINUTES = 20L
private const val KEEP_ON = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

sealed class Screen {
    object Home : Screen()
    object Settings : Screen()
    data class Study(val date: String) : Screen()
}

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
        val repo = Repo(applicationContext)
        val prefs = Prefs(applicationContext)
        setContent {
            MaterialTheme {
                AppRoot(repo, prefs)
            }
        }
    }
}

@Composable
fun AppRoot(repo: Repo, prefs: Prefs) {
    val context = LocalContext.current
    val speaker = remember { Speaker(context) }
    DisposableEffect(Unit) { onDispose { speaker.shutdown() } }

    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    when (val s = screen) {
        Screen.Home -> HomeScreen(
            repo = repo,
            onOpen = { screen = Screen.Study(it) },
            onSettings = { screen = Screen.Settings }
        )
        Screen.Settings -> SettingsScreen(prefs) { screen = Screen.Home }
        is Screen.Study -> StudyScreen(repo, prefs, speaker, s.date) { screen = Screen.Home }
    }
}

private fun pickDate(context: Context, onPicked: (String) -> Unit) {
    val c = Calendar.getInstance()
    DatePickerDialog(
        context,
        { _, y, m, d -> onPicked(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)) },
        c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)
    ).show()
}

@Composable
fun HomeScreen(repo: Repo, onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<String?>(null) }

    fun openDate(date: String) {
        repo.ensureBook(date)
        onOpen(date)
    }

    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("영단어", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onSettings) { Text("⚙ 설정") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { openDate(LocalDate.now().toString()) }, modifier = Modifier.weight(1f)) {
                Text("오늘 단어집")
            }
            OutlinedButton(
                onClick = { pickDate(context) { openDate(it) } },
                modifier = Modifier.weight(1f)
            ) { Text("날짜 선택") }
        }
        Text("날짜별 단어집", fontSize = 16.sp, fontWeight = FontWeight.Bold)

        val sorted = repo.books.sortedByDescending { it.date }
        if (sorted.isEmpty()) Text("아직 단어집이 없어요. 위 버튼으로 만들어 보세요.", fontSize = 14.sp)

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(sorted, key = { it.date }) { b ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onOpen(b.date) }
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.date, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text("${b.words.size}개 단어", fontSize = 14.sp)
                        }
                        TextButton(onClick = { deleteTarget = b.date }) { Text("삭제") }
                    }
                }
            }
        }
    }

    deleteTarget?.let { d ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("$d 단어집을 삭제할까요?") },
            text = { Text("안의 단어도 모두 지워져요.") },
            confirmButton = {
                TextButton(onClick = { repo.deleteBook(d); deleteTarget = null }) { Text("삭제") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("취소") } }
        )
    }
}

@Composable
fun SettingsScreen(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(prefs.apiKey) }
    var model by remember { mutableStateOf(prefs.model) }

    Column(
        modifier = Modifier.fillMaxSize().systemBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("← 뒤로") }
        Text("설정", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            "단어의 뜻을 자동으로 채우려면 Gemini API 키가 필요해요. " +
                "Google AI Studio(aistudio.google.com)에서 로그인 후 API 키를 만들 수 있어요. " +
                "키는 이 폰 안에만 저장돼요.",
            fontSize = 14.sp
        )
        OutlinedTextField(
            value = key, onValueChange = { key = it },
            label = { Text("Gemini API 키") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model, onValueChange = { model = it },
            label = { Text("모델 이름 (보통 바꾸지 않아도 돼요)") }, singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Button(
            onClick = {
                prefs.apiKey = key.trim()
                prefs.model = model.trim()
                Toast.makeText(context, "저장했어요", Toast.LENGTH_SHORT).show()
                onBack()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("저장") }
    }
}

@Composable
fun StudyScreen(repo: Repo, prefs: Prefs, speaker: Speaker, date: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val window = (context as Activity).window
    val scope = rememberCoroutineScope()
    val words = repo.books.find { it.date == date }?.words ?: emptyList()
    val blanks = words.filter { it.ko.isBlank() }

    var newEn by remember { mutableStateOf("") }
    var newKo by remember { mutableStateOf("") }
    var filling by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Word?>(null) }

    var keepOn by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // 이 화면이 보이는 동안만 화면 켜짐 유지, 화면을 떠나면 원래 설정으로 복귀
    DisposableEffect(Unit) {
        window.addFlags(KEEP_ON)
        onDispose { window.clearFlags(KEEP_ON) }
    }

    // 10초마다 확인해서 20분 동안 조작이 없으면 해제
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            if (keepOn && System.currentTimeMillis() - lastTouch >= IDLE_MINUTES * 60_000) {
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

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

    // 단어 하나의 뜻 찾기 (수정 창에서만 사용): 기억해 둔 뜻이 있으면 요청 없이 사용
    suspend fun lookup(en: String): String? {
        repo.cached(en)?.let { return it }
        if (prefs.apiKey.isBlank()) {
            toast("설정(⚙)에서 Gemini API 키를 먼저 넣어 주세요")
            return null
        }
        return try {
            Gemini.meaning(prefs.apiKey, prefs.model, en).also { repo.rememberMeaning(en, it) }
        } catch (e: Exception) {
            toast("뜻 자동 입력 실패: ${e.message}")
            null
        }
    }

    // 줄바꿈·쉼표로 구분된 여러 단어를 한 번에 추가 (요청은 보내지 않음)
    fun add() {
        val tokens = newEn.split('\n', ',', ';', '，')
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (tokens.isEmpty()) return
        val ko = newKo.trim()
        val base = System.nanoTime()
        // 입력한 순서 그대로 맨 위에 쌓이도록 거꾸로 추가
        tokens.reversed().forEachIndexed { i, en ->
            val k = if (tokens.size == 1) ko else ""
            repo.addWord(date, Word(base + i, en, k.ifEmpty { repo.cached(en) ?: "" }))
        }
        newEn = ""
        newKo = ""
    }

    // 뜻이 비어 있는 단어들을 요청 1회(50개씩)로 한꺼번에 채우기
    fun fillAll() {
        val targets = words.filter { it.ko.isBlank() }
        if (targets.isEmpty()) return
        filling = true
        scope.launch {
            var filled = 0
            val needApi = mutableListOf<Word>()
            for (w in targets) {
                val c = repo.cached(w.en)
                if (c != null) {
                    repo.fillMeaningIfBlank(date, w.id, c)
                    filled++
                } else needApi.add(w)
            }
            if (needApi.isNotEmpty()) {
                if (prefs.apiKey.isBlank()) {
                    toast("설정(⚙)에서 Gemini API 키를 먼저 넣어 주세요")
                } else {
                    try {
                        for (chunk in needApi.chunked(50)) {
                            val map = Gemini.meanings(prefs.apiKey, prefs.model, chunk.map { it.en })
                            for (w in chunk) {
                                val m = map[w.en.trim().lowercase()]
                                if (!m.isNullOrBlank()) {
                                    repo.rememberMeaning(w.en, m)
                                    repo.fillMeaningIfBlank(date, w.id, m)
                                    filled++
                                }
                            }
                        }
                    } catch (e: Exception) {
                        toast("뜻 자동 입력 실패: ${e.message}")
                    }
                }
            }
            if (filled > 0) toast("${filled}개 채웠어요")
            filling = false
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 목록") }
            Text(date, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            if (keepOn) "☀ 화면 켜짐 유지 중 (${IDLE_MINUTES}분 무조작 시 해제)"
            else "화면 켜짐 해제됨 · 터치하면 다시 유지돼요",
            fontSize = 13.sp
        )

        // 직접 입력 영역 (맨 위)
        OutlinedTextField(
            value = newEn, onValueChange = { newEn = it },
            label = { Text("영단어 (여러 개는 줄바꿈·쉼표로 구분)") },
            minLines = 1, maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newKo, onValueChange = { newKo = it },
                label = { Text("뜻 (선택)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { add() }) { Text("추가") }
        }

        if (blanks.isNotEmpty()) {
            Button(
                onClick = { fillAll() },
                enabled = !filling,
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (filling) "뜻 찾는 중…" else "✨ 뜻 없는 단어 ${blanks.size}개 한꺼번에 채우기") }
            if (prefs.apiKey.isBlank()) {
                Text("⚙ 설정에서 Gemini API 키를 넣으면 뜻을 자동으로 채울 수 있어요.", fontSize = 12.sp)
            }
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(words, key = { it.id }) { w ->
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(w.en, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                if (w.ko.isNotBlank()) Text(w.ko, fontSize = 16.sp)
                                else Text("뜻 없음", fontSize = 14.sp)
                            }
                            Button(onClick = { speaker.speak(w.en) }) { Text("🔊 듣기") }
                        }
                        Row {
                            TextButton(onClick = { editing = w }) { Text("수정") }
                            TextButton(onClick = { repo.deleteWord(date, w.id) }) { Text("삭제") }
                        }
                    }
                }
            }
        }
    }

    editing?.let { w ->
        var en by remember(w.id) { mutableStateOf(w.en) }
        var ko by remember(w.id) { mutableStateOf(w.ko) }
        var busy by remember(w.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("단어 수정") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = en, onValueChange = { en = it },
                        label = { Text("영단어") }, singleLine = true
                    )
                    OutlinedTextField(
                        value = ko, onValueChange = { ko = it },
                        label = { Text("뜻") }
                    )
                    TextButton(
                        enabled = !busy && en.isNotBlank(),
                        onClick = {
                            busy = true
                            scope.launch {
                                val m = lookup(en.trim())
                                if (m != null) ko = m
                                busy = false
                            }
                        }
                    ) { Text(if (busy) "찾는 중…" else "자동으로 뜻 찾기") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (en.isNotBlank()) repo.editWord(date, w.id, en.trim(), ko.trim())
                    editing = null
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("취소") } }
        )
    }
}
