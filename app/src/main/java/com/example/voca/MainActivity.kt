package com.example.voca

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale

// 학습 화면에서 화면 켜짐을 유지하다가, 아무 조작이 없으면 해제하는 시간 (분)
private const val IDLE_MINUTES = 20L
private const val KEEP_ON = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

sealed class Screen {
    object Home : Screen()
    object Settings : Screen()
    object Scan : Screen()
    data class Test(val date: String) : Screen()
    data class Study(val date: String) : Screen()
}

sealed class ScanState {
    object Loading : ScanState()
    data class Error(val msg: String) : ScanState()
    data class Done(val rows: List<ScanRow>) : ScanState()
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

    fun speak(text: String, rate: Float = 1.0f) {
        if (ready) {
            tts?.setSpeechRate(rate)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "word")
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var vol: AppVolume

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = Repo(applicationContext)
        val prefs = Prefs(applicationContext)
        vol = AppVolume(applicationContext, prefs)
        setContent {
            MaterialTheme {
                AppRoot(repo, prefs, vol)
            }
        }
    }

    // 앱이 화면에 있는 동안만 앱 전용 볼륨 적용, 나가면 원래 볼륨 복귀
    override fun onResume() {
        super.onResume()
        vol.onResume()
    }

    override fun onPause() {
        vol.onPause()
        super.onPause()
    }
}

@Composable
fun AppRoot(repo: Repo, prefs: Prefs, vol: AppVolume) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val speaker = remember { Speaker(context) }
    val store = remember { AudioStore(context) }
    val pron = remember { Pronouncer(prefs, store, scope, speaker) }
    DisposableEffect(Unit) { onDispose { pron.release(); speaker.shutdown() } }

    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var scanDate by remember { mutableStateOf(LocalDate.now().toString()) }
    var scanState by remember { mutableStateOf<ScanState>(ScanState.Loading) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var cameraUri by remember { mutableStateOf<Uri?>(null) }

    fun startScan(uri: Uri) {
        scanState = ScanState.Loading
        screen = Screen.Scan
        scanJob?.cancel()
        scanJob = scope.launch {
            try {
                val jpeg = withContext(Dispatchers.IO) { ImageUtil.toJpeg(context, uri) }
                val rows = Gemini.scanSheet(prefs.apiKey, prefs.model, jpeg, prefs.level)
                scanState = ScanState.Done(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                scanState = ScanState.Error(e.message ?: "알 수 없는 오류")
            }
        }
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = cameraUri
        if (ok && u != null) startScan(u)
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startScan(uri)
    }

    fun launchScan(date: String, camera: Boolean) {
        if (prefs.apiKey.isBlank()) {
            Toast.makeText(context, "설정(⚙)에서 Gemini API 키를 먼저 넣어 주세요", Toast.LENGTH_LONG).show()
            return
        }
        scanDate = date
        if (camera) {
            context.cacheDir.listFiles()?.filter { it.name.startsWith("sheet_") }?.forEach { it.delete() }
            val f = File(context.cacheDir, "sheet_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            cameraUri = uri
            takePicture.launch(uri)
        } else {
            pickImage.launch("image/*")
        }
    }

    BackHandler(enabled = screen != Screen.Home) {
        val cur = screen
        if (cur == Screen.Scan) scanJob?.cancel()
        screen = if (cur is Screen.Test) Screen.Study(cur.date) else Screen.Home
    }

    when (val s = screen) {
        Screen.Home -> HomeScreen(
            repo = repo,
            onOpen = { screen = Screen.Study(it) },
            onSettings = { screen = Screen.Settings },
            onScan = { camera -> launchScan(LocalDate.now().toString(), camera) }
        )
        Screen.Settings -> SettingsScreen(prefs, store, pron, vol) { screen = Screen.Home }
        Screen.Scan -> ScanScreen(
            state = scanState,
            initialDate = scanDate,
            repo = repo,
            onCancel = { scanJob?.cancel(); screen = Screen.Home },
            onSaved = { d, n ->
                Toast.makeText(context, "${n}개 저장했어요", Toast.LENGTH_SHORT).show()
                screen = Screen.Study(d)
            }
        )
        is Screen.Study -> StudyScreen(
            repo = repo, prefs = prefs, pron = pron, store = store, date = s.date,
            onScan = { camera -> launchScan(s.date, camera) },
            onTest = { screen = Screen.Test(s.date) },
            onBack = { screen = Screen.Home }
        )
        is Screen.Test -> TestScreen(repo, pron, store, s.date) { screen = Screen.Study(s.date) }
    }
}

@Composable
fun SelectBtn(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}

/** 태블릿처럼 넓은 화면에서 내용이 가로로 너무 늘어나지 않게 가운데에 모아 줍니다. */
@Composable
fun Centered(maxWidth: Dp, scroll: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .fillMaxSize()
                .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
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

// ───────────────────────── 홈 ─────────────────────────

@Composable
fun HomeScreen(
    repo: Repo,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onScan: (Boolean) -> Unit
) {
    val context = LocalContext.current
    var deleteTarget by remember { mutableStateOf<String?>(null) }

    fun openDate(date: String) {
        repo.ensureBook(date)
        onOpen(date)
    }

    Centered(720.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("영단어", fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onSettings) { Text("⚙ 설정") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onScan(true) }, modifier = Modifier.weight(1f)) { Text("📷 사진으로 만들기") }
            OutlinedButton(onClick = { onScan(false) }, modifier = Modifier.weight(1f)) { Text("🖼 앨범에서") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { openDate(LocalDate.now().toString()) }, modifier = Modifier.weight(1f)) {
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

// ───────────────────────── 설정 ─────────────────────────

@Composable
fun SettingsScreen(prefs: Prefs, store: AudioStore, pron: Pronouncer, vol: AppVolume, onBack: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf(prefs.apiKey) }
    var model by remember { mutableStateOf(prefs.model) }
    var accent by remember { mutableStateOf(prefs.accent) }
    var speed by remember { mutableStateOf(prefs.speed) }
    var level by remember { mutableStateOf(prefs.level) }
    var showEx by remember { mutableStateOf(prefs.showExamples) }
    var volOn by remember { mutableStateOf(prefs.volumeEnabled) }
    var volume by remember { mutableStateOf(prefs.appVolume) }
    var usage by remember { mutableStateOf(store.usage()) }
    val mb = String.format(Locale.US, "%.1f", usage.second / 1048576.0)
    fun isSpeed(v: Float) = kotlin.math.abs(speed - v) < 0.01f

    Centered(560.dp, scroll = true) {
        TextButton(onClick = onBack) { Text("← 뒤로") }
        Text("설정", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text(
            "뜻 자동 입력과 사진 인식에는 Gemini API 키가 필요해요. " +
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

        Text("발음 우선", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectBtn("미국 발음", accent == "us", Modifier.weight(1f)) { accent = "us"; prefs.accent = "us" }
            SelectBtn("영국 발음", accent == "uk", Modifier.weight(1f)) { accent = "uk"; prefs.accent = "uk" }
        }

        Text("발음 속도", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectBtn("아주 느리게", isSpeed(0.6f), Modifier.weight(1f)) { speed = 0.6f; prefs.speed = 0.6f }
            SelectBtn("느리게", isSpeed(0.8f), Modifier.weight(1f)) { speed = 0.8f; prefs.speed = 0.8f }
            SelectBtn("보통", isSpeed(1.0f), Modifier.weight(1f)) { speed = 1.0f; prefs.speed = 1.0f }
        }
        OutlinedButton(onClick = { pron.play("apple") }, modifier = Modifier.fillMaxWidth()) {
            Text("🔊 apple 들어보기")
        }

        Text("예문", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text("AI가 이 수준의 쉬운 단어로 예문을 만들어요. (바꾸면 앞으로 새로 만드는 예문부터 적용돼요)", fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectBtn("초등 저학년", level == "low", Modifier.weight(1f)) { level = "low"; prefs.level = "low" }
            SelectBtn("초등 고학년", level == "high", Modifier.weight(1f)) { level = "high"; prefs.level = "high" }
            SelectBtn("중등", level == "mid", Modifier.weight(1f)) { level = "mid"; prefs.level = "mid" }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = showEx, onCheckedChange = { showEx = it; prefs.showExamples = it })
            Text("예문 항상 펼쳐서 보기", fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
        }

        Text("앱 전용 볼륨", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Text(
            "켜면 이 앱을 여는 동안만 미디어 볼륨이 아래 값으로 바뀌고, 앱을 나가면 원래 볼륨으로 돌아가요. " +
                "앱 안에서 볼륨 버튼으로 바꾼 값도 기억해요.",
            fontSize = 12.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(
                checked = volOn,
                onCheckedChange = { volOn = it; prefs.volumeEnabled = it; vol.refresh() }
            )
            Text(
                if (volOn) "켜짐" else "꺼짐",
                fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp)
            )
        }
        if (volOn) {
            Text("볼륨 ${(volume * 100).toInt()}%", fontSize = 14.sp)
            Slider(
                value = volume,
                onValueChange = { volume = it; prefs.appVolume = it },
                onValueChangeFinished = { vol.refresh(); pron.play("apple") },
                valueRange = 0.05f..1f
            )
        }

        Text(
            "저장된 발음 음성: ${usage.first}개 · ${mb}MB (최대 100MB, 넘으면 오래 안 들은 것부터 자동 삭제)",
            fontSize = 12.sp
        )
        OutlinedButton(onClick = { store.clear(); usage = store.usage() }) { Text("발음 음성 지우기") }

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

// ───────────────────────── 사진 인식 ─────────────────────────

@Composable
fun ScanScreen(
    state: ScanState,
    initialDate: String,
    repo: Repo,
    onCancel: () -> Unit,
    onSaved: (String, Int) -> Unit
) {
    when (state) {
        ScanState.Loading -> Box(
            Modifier.fillMaxSize().systemBarsPadding(),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text("사진을 분석하는 중이에요… (10~30초)", fontSize = 16.sp)
                TextButton(onClick = onCancel) { Text("취소") }
            }
        }
        is ScanState.Error -> Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("분석에 실패했어요", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(state.msg, fontSize = 14.sp)
            Spacer(Modifier.height(12.dp))
            Text(
                "다시 시도해도 안 되면: 한 페이지씩, 글자가 똑바로 보이게 가까이서 찍어 보세요. " +
                    "한 장에 단어가 너무 많으면 반으로 나눠 찍는 게 좋아요.",
                fontSize = 12.sp
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onCancel) { Text("돌아가기") }
        }
        is ScanState.Done -> ReviewScreen(state.rows, initialDate, repo, onCancel, onSaved)
    }
}

@Composable
fun ReviewScreen(
    initial: List<ScanRow>,
    initialDate: String,
    repo: Repo,
    onCancel: () -> Unit,
    onSaved: (String, Int) -> Unit
) {
    val context = LocalContext.current
    val rows = remember { mutableStateListOf<ScanRow>().apply { addAll(initial) } }
    var date by remember { mutableStateOf(initialDate) }

    Centered(720.dp) {
        Text("인식 결과 확인", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "틀린 부분은 고친 뒤 저장하세요. '추정'은 뜻과 힌트를 보고 AI가 짐작한 영단어예요.",
            fontSize = 12.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("저장할 단어집: $date", fontSize = 15.sp, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { pickDate(context) { date = it } }) { Text("날짜 변경") }
        }
        if (rows.isEmpty()) {
            Text("인식된 단어가 없어요. 밝은 곳에서 글자가 선명하게 다시 찍어 보세요.", fontSize = 14.sp)
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(rows.size) { i ->
                val r = rows[i]
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Column(Modifier.padding(8.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = r.en, onValueChange = { rows[i] = r.copy(en = it) },
                                label = { Text("영단어") }, singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = r.ko, onValueChange = { rows[i] = r.copy(ko = it) },
                                label = { Text("뜻") }, singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { rows.removeAt(i) }) { Text("✕", fontSize = 18.sp) }
                        }
                        if (r.ex.isNotBlank()) {
                            Text(
                                r.ex, fontSize = 12.sp, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (r.guess || r.child.isNotBlank()) {
                            val label = buildString {
                                if (r.guess) append("추정")
                                if (r.child.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append("아이 답: ${r.child} → ")
                                    append(if (r.wrong) "오답" else "정답")
                                }
                            }
                            Text(
                                label, fontSize = 12.sp,
                                color = if (r.wrong) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        val saveCount = rows.count { it.en.isNotBlank() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("취소") }
            Button(
                enabled = saveCount > 0,
                onClick = {
                    val ws = rows.filter { it.en.isNotBlank() }.mapIndexed { i, r ->
                        Word(System.nanoTime() + i, r.en.trim(), r.ko.trim(), r.wrong, r.ex.trim(), r.exKo.trim())
                    }
                    val added = repo.addWords(date, ws)
                    onSaved(date, added)
                },
                modifier = Modifier.weight(1f)
            ) { Text("${saveCount}개 저장") }
        }
    }
}

// ───────────────────────── 학습(단어 목록) ─────────────────────────

@Composable
fun StudyScreen(
    repo: Repo,
    prefs: Prefs,
    pron: Pronouncer,
    store: AudioStore,
    date: String,
    onScan: (Boolean) -> Unit,
    onTest: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val window = (context as Activity).window
    val scope = rememberCoroutineScope()
    val words = repo.books.find { it.date == date }?.words ?: emptyList()
    val blanks = words.filter { it.ko.isBlank() || it.ex.isBlank() }

    var newEn by remember { mutableStateOf("") }
    var newKo by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var showPlus by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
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

    // 화면 너비에 따라 열 수와 글자 크기를 자동으로 조절 (폰 1열, 태블릿 2~3열)
    val widthDp = LocalConfiguration.current.screenWidthDp
    val cols = when {
        widthDp >= 840 -> 3
        widthDp >= 600 -> 2
        else -> 1
    }
    val big = widthDp >= 600

    // 단어집을 열면 아직 없는 발음을 미리 내려받기 (3번 연속 실패하면 중단)
    val enKey = words.joinToString("|") { it.en }
    LaunchedEffect(enKey) {
        val gate = Semaphore(3)
        var fails = 0
        coroutineScope {
            for (w in words) {
                if (store.isReady(w.en, prefs.accent)) continue
                launch {
                    gate.withPermit {
                        if (fails >= 3) return@withPermit
                        try {
                            store.ensureAudio(w.en, prefs.accent)
                            fails = 0
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            fails++
                        }
                    }
                }
            }
        }
    }

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

    // 단어 하나의 뜻·예문 찾기 (수정 창에서만 사용): 기억해 둔 게 모두 있으면 요청 없이 사용
    suspend fun lookup(en: String, knownKo: String): Entry? {
        val ck = repo.cached(en)
        val cx = repo.cachedExample(en)
        if (ck != null && cx != null) return Entry(ck, cx.first, cx.second)
        if (prefs.apiKey.isBlank()) {
            toast("설정(⚙)에서 Gemini API 키를 먼저 넣어 주세요")
            return null
        }
        return try {
            val got = Gemini.entries(
                prefs.apiKey, prefs.model, prefs.level,
                listOf(en to knownKo.ifBlank { ck ?: "" })
            )[en.trim().lowercase()]
            if (got == null) {
                toast("결과를 받지 못했어요")
                null
            } else {
                if (knownKo.isBlank() && got.ko.isNotBlank()) repo.rememberMeaning(en, got.ko)
                if (got.ex.isNotBlank()) repo.rememberExample(en, got.ex, got.exKo)
                got
            }
        } catch (e: Exception) {
            toast("자동 입력 실패: ${e.message}")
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
            val cx = repo.cachedExample(en)
            repo.addWord(
                date,
                Word(base + i, en, k.ifEmpty { repo.cached(en) ?: "" }, false, cx?.first ?: "", cx?.second ?: "")
            )
        }
        newEn = ""
        newKo = ""
        showAdd = false
    }

    // 뜻 또는 예문이 비어 있는 단어들을 요청 1회(40개씩)로 한꺼번에 채우기
    fun fillAll() {
        val targets = words.filter { it.ko.isBlank() || it.ex.isBlank() }
        if (targets.isEmpty()) return
        filling = true
        scope.launch {
            var filled = 0
            val needApi = mutableListOf<Word>()
            // 1) 폰에 기억해 둔 뜻/예문부터 채움 (요청 없음)
            for (w in targets) {
                val ck = if (w.ko.isBlank()) repo.cached(w.en) else null
                val cx = if (w.ex.isBlank()) repo.cachedExample(w.en) else null
                repo.fillIfBlank(date, w.id, ck ?: "", cx?.first ?: "", cx?.second ?: "")
                val koLeft = w.ko.isBlank() && ck == null
                val exLeft = w.ex.isBlank() && cx == null
                if (koLeft || exLeft) needApi.add(w) else filled++
            }
            // 2) 나머지는 한꺼번에 AI에게 요청
            if (needApi.isNotEmpty()) {
                if (prefs.apiKey.isBlank()) {
                    toast("설정(⚙)에서 Gemini API 키를 먼저 넣어 주세요")
                } else {
                    try {
                        for (chunk in needApi.chunked(40)) {
                            val items = chunk.map { cw -> cw.en to cw.ko.ifBlank { repo.cached(cw.en) ?: "" } }
                            val map = Gemini.entries(prefs.apiKey, prefs.model, prefs.level, items)
                            for (cw in chunk) {
                                val e = map[cw.en.trim().lowercase()] ?: continue
                                if (cw.ko.isBlank() && e.ko.isNotBlank()) repo.rememberMeaning(cw.en, e.ko)
                                if (e.ex.isNotBlank()) repo.rememberExample(cw.en, e.ex, e.exKo)
                                repo.fillIfBlank(date, cw.id, e.ko, e.ex, e.exKo)
                                filled++
                            }
                        }
                    } catch (e: Exception) {
                        toast("자동 입력 실패: ${e.message}")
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
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        onTouch()
                    }
                }
            },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // 한 줄 헤더: ← 날짜 / ☀(켜짐 유지) / ✨(뜻 채우기) / 📷 / ＋
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("←", fontSize = 20.sp)
            }
            Box(modifier = Modifier.weight(1f)) {
                Text(
                    "$date ▾", fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { showSort = true }
                )
                DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                    DropdownMenuItem(
                        text = { Text("알파벳순으로 정렬") },
                        onClick = { showSort = false; repo.sortWords(date, "abc") }
                    )
                    DropdownMenuItem(
                        text = { Text("✗오답 먼저") },
                        onClick = { showSort = false; repo.sortWords(date, "wrong") }
                    )
                    DropdownMenuItem(
                        text = { Text("뜻 없는 단어 먼저") },
                        onClick = { showSort = false; repo.sortWords(date, "nomeaning") }
                    )
                    DropdownMenuItem(
                        text = { Text("순서 뒤집기") },
                        onClick = { showSort = false; repo.sortWords(date, "reverse") }
                    )
                }
            }
            Text(if (keepOn) "☀" else "🌙", fontSize = 18.sp)
            if (blanks.isNotEmpty()) {
                TextButton(
                    onClick = { fillAll() }, enabled = !filling,
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) { Text(if (filling) "…" else "✨${blanks.size}", fontSize = 16.sp) }
            }
            TextButton(
                onClick = {
                    if (words.isEmpty()) toast("단어를 먼저 추가해 주세요") else onTest()
                },
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) { Text("📝", fontSize = 18.sp) }
            Box {
                Button(
                    onClick = { showPlus = true },
                    contentPadding = PaddingValues(horizontal = 14.dp)
                ) { Text("＋", fontSize = 18.sp) }
                DropdownMenu(expanded = showPlus, onDismissRequest = { showPlus = false }) {
                    DropdownMenuItem(
                        text = { Text("✏ 직접 추가") },
                        onClick = { showPlus = false; showAdd = true }
                    )
                    DropdownMenuItem(
                        text = { Text("📷 사진 찍기") },
                        onClick = { showPlus = false; onScan(true) }
                    )
                    DropdownMenuItem(
                        text = { Text("🖼 앨범에서 선택") },
                        onClick = { showPlus = false; onScan(false) }
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            gridItems(words, key = { it.id }) { w ->
                var menuOpen by remember(w.id) { mutableStateOf(false) }
                var expanded by remember(w.id) { mutableStateOf(false) }
                val showEx = w.ex.isNotBlank() && (expanded || prefs.showExamples)
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .clickable { expanded = !expanded }
                ) {
                    Column {
                        Row(
                            modifier = Modifier.padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        w.en, fontSize = if (big) 24.sp else 20.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    val ipa = store.ipa(w.en)
                                    if (ipa.isNotEmpty()) {
                                        Text(
                                            ipa, fontSize = if (big) 15.sp else 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp)
                                        )
                                    }
                                    if (w.wrong) {
                                        Text(
                                            "  ✗오답", fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                Text(
                                    if (w.ko.isNotBlank()) w.ko else "뜻 없음",
                                    fontSize = if (big) 16.sp else 14.sp, maxLines = 2
                                )
                                if (w.ex.isNotBlank() && !showEx) {
                                    Text(
                                        "예문 보기 ▾", fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Button(
                                onClick = { pron.play(w.en) },
                                contentPadding = PaddingValues(horizontal = 14.dp)
                            ) { Text("🔊 듣기", fontSize = 14.sp) }
                            Box {
                                IconButton(onClick = { menuOpen = true }) { Text("⋮", fontSize = 20.sp) }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("수정") },
                                        onClick = { menuOpen = false; editing = w }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("↑ 위로") },
                                        onClick = { menuOpen = false; repo.moveWord(date, w.id, -1) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("↓ 아래로") },
                                        onClick = { menuOpen = false; repo.moveWord(date, w.id, 1) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("⤒ 맨 위로") },
                                        onClick = { menuOpen = false; repo.moveToEdge(date, w.id, true) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("⤓ 맨 아래로") },
                                        onClick = { menuOpen = false; repo.moveToEdge(date, w.id, false) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("삭제") },
                                        onClick = { menuOpen = false; repo.deleteWord(date, w.id) }
                                    )
                                }
                            }
                        }
                        if (showEx) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 4.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(highlighted(w.ex, w.en), fontSize = if (big) 17.sp else 15.sp)
                                    if (w.exKo.isNotBlank()) {
                                        Text(
                                            w.exKo, fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = { pron.playSentence(w.ex) },
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) { Text("🔊", fontSize = 18.sp) }
                            }
                        }
                    }
                }
            }
        }
    }

    // ＋ 단어 추가 창
    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text("단어 추가") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newEn, onValueChange = { newEn = it },
                        label = { Text("영단어 (여러 개는 줄바꿈·쉼표로 구분)") },
                        minLines = 2, maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newKo, onValueChange = { newKo = it },
                        label = { Text("뜻 (선택 · 한 단어일 때만)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("뜻을 비워 두면 위쪽 ✨ 버튼으로 한꺼번에 채울 수 있어요.", fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = { add() }) { Text("추가") } },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text("닫기") } }
        )
    }

    editing?.let { w ->
        var en by remember(w.id) { mutableStateOf(w.en) }
        var ko by remember(w.id) { mutableStateOf(w.ko) }
        var ex by remember(w.id) { mutableStateOf(w.ex) }
        var exKo by remember(w.id) { mutableStateOf(w.exKo) }
        var busy by remember(w.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("단어 수정") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = en, onValueChange = { en = it },
                        label = { Text("영단어") }, singleLine = true
                    )
                    OutlinedTextField(
                        value = ko, onValueChange = { ko = it },
                        label = { Text("뜻") }
                    )
                    OutlinedTextField(
                        value = ex, onValueChange = { ex = it },
                        label = { Text("영어 예문") }
                    )
                    OutlinedTextField(
                        value = exKo, onValueChange = { exKo = it },
                        label = { Text("예문 해석") }
                    )
                    TextButton(
                        enabled = !busy && en.isNotBlank(),
                        onClick = {
                            busy = true
                            scope.launch {
                                val r = lookup(en.trim(), ko)
                                if (r != null) {
                                    if (ko.isBlank() && r.ko.isNotBlank()) ko = r.ko
                                    if (r.ex.isNotBlank()) {
                                        ex = r.ex
                                        exKo = r.exKo
                                    }
                                }
                                busy = false
                            }
                        }
                    ) { Text(if (busy) "찾는 중…" else "자동으로 뜻·예문 찾기") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (en.isNotBlank()) {
                        repo.editWord(date, w.id, en.trim(), ko.trim(), ex.trim(), exKo.trim())
                    }
                    editing = null
                }) { Text("저장") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("취소") } }
        )
    }
}
